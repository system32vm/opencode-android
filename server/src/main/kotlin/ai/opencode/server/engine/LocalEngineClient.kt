package ai.opencode.server.engine

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.shared
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.ServerSharedKeys
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * The embedded engine: downloads the official musl bundle, patches its interpreter,
 * runs it as a foreground service and hands back the local server to connect to.
 * The password only ever travels service.json -> [OpenCodeServer]; it is never logged.
 */
data class LocalEngineClient(
    val state: () -> EngineState,
    val epoch: () -> Int,
    val changed: suspend (since: Int) -> Unit,
    val install: suspend (onProgress: (downloaded: Long, total: Long?) -> Unit) -> Result<Unit>,
    val ensureLocalServer: suspend () -> OpenCodeServer?,
    val start: () -> Unit,
    val stop: () -> Unit,
    val uninstall: suspend () -> Unit,
    val latestUpdate: suspend () -> EngineUpdateInfo?,
    val updateNow: suspend (onProgress: (downloaded: Long, total: Long?) -> Unit) -> Result<Unit>,
    val reportRunning: () -> Unit,
    val reportFailed: (exitCode: Int) -> Unit,
    val reportStopped: () -> Unit,
    val hasAllFilesAccess: () -> Boolean,
    val openAllFilesAccess: () -> Unit,
    val sourceInfos: suspend () -> List<EngineSourceInfo>,
) {
    companion object Key : DependencyKey<LocalEngineClient> {
        fun live(store: LocalEngineStore): LocalEngineClient = LocalEngineClient(
            state = { store.state() },
            epoch = { store.epoch() },
            changed = { store.changed(it) },
            install = { store.install(it) },
            ensureLocalServer = { store.ensureLocalServer() },
            start = { store.start() },
            stop = { store.stop() },
            uninstall = { store.uninstall() },
            latestUpdate = { store.latestUpdate() },
            updateNow = { store.install(it) },
            reportRunning = { store.reportRunning() },
            reportFailed = { store.reportFailed(it) },
            reportStopped = { store.reportStopped() },
            hasAllFilesAccess = { Environment.isExternalStorageManager() },
            openAllFilesAccess = {},
            sourceInfos = { store.sourceInfos() },
        )

        override val liveValue: LocalEngineClient by lazy {
            val context = dependency(AppContext).applicationContext
            val store = LocalEngineStore(
                paths = EnginePaths(context.filesDir, context.cacheDir),
                openTermuxBootstrap = { runCatching { context.assets.open("termux-bootstrap.tar") }.getOrNull() },
                startService = {
                    context.startForegroundService(Intent(context, EngineService::class.java))
                },
                stopService = {
                    context.stopService(Intent(context, EngineService::class.java))
                },
            )
            live(store).copy(
                openAllFilesAccess = {
                    val flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    val perApp = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                    runCatching { context.startActivity(perApp.addFlags(flags)) }
                        .recoverCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(flags)) }
                },
            )
        }

        override val testValue: LocalEngineClient = LocalEngineClient(
            state = { EngineState.NotInstalled },
            epoch = { 0 },
            changed = { awaitCancellation() },
            install = { Result.failure(IllegalStateException("engine is inert under tests")) },
            ensureLocalServer = { null },
            start = {},
            stop = {},
            uninstall = {},
            latestUpdate = { null },
            updateNow = { Result.failure(IllegalStateException("engine is inert under tests")) },
            reportRunning = {},
            reportFailed = {},
            reportStopped = {},
            hasAllFilesAccess = { false },
            openAllFilesAccess = {},
            sourceInfos = { emptyList() },
        )
    }
}

/** The live memory behind [LocalEngineClient]. */
class LocalEngineStore(
    private val paths: EnginePaths,
    private val startService: () -> Unit,
    private val stopService: () -> Unit,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build(),
    private val releaseBases: List<String> = DEFAULT_RELEASE_BASES,
    private val openTermuxBootstrap: () -> InputStream? = { null },
) {
    private val lock = Any()

    @Volatile
    private var current: EngineState =
        if (paths.installed) EngineState.Installed(paths.installedBundle() ?: "") else EngineState.NotInstalled

    private val epochFlow = MutableStateFlow(0)
    private val installMutex = Mutex()

    fun state(): EngineState = current

    fun epoch(): Int = epochFlow.value

    suspend fun changed(since: Int) {
        epochFlow.first { it != since }
    }

    private fun setState(next: EngineState) {
        synchronized(lock) {
            current = next
            epochFlow.value += 1
        }
    }

    fun start() {
        if (!paths.installed || current is EngineState.Running) return
        setState(EngineState.Starting)
        runCatching { startService() }
            .onFailure { error ->
                AppLog.app.error { "engine: service start failed (${error::class.java.simpleName})" }
                setState(EngineState.Failed(EngineState.Failure.EngineStart))
            }
    }

    fun stop() {
        runCatching { stopService() }
    }

    suspend fun uninstall() {
        stop()
        withContext(Dispatchers.IO) {
            delay(300)
            paths.engineDir.deleteRecursively()
        }
        setState(EngineState.NotInstalled)
    }

    fun reportRunning() {
        setState(EngineState.Running(paths.installedBundle() ?: ""))
    }

    fun reportFailed(exitCode: Int) {
        AppLog.app.error { "engine: exited (code $exitCode)" }
        setState(EngineState.Failed(EngineState.Failure.EngineStart))
    }

    fun reportStopped() {
        setState(
            if (paths.installed) EngineState.Installed(paths.installedBundle() ?: "")
            else EngineState.NotInstalled,
        )
    }

    suspend fun ensureLocalServer(): OpenCodeServer? {
        if (!paths.installed) return null
        start()
        return withTimeoutOrNull(30_000) {
            var found: OpenCodeServer? = null
            while (found == null) {
                found = registration()
                if (found == null) delay(250)
            }
            val server = checkNotNull(found)
            // The server answers 503 while it is still coming up; hand it over only once /api/info is healthy.
            while (!withContext(Dispatchers.IO) { healthy(server) }) {
                delay(500)
            }
            server
        }
    }

    private fun healthy(server: OpenCodeServer): Boolean = runCatching {
        val request = Request.Builder()
            .url("${server.url.trimEnd('/')}/api/info")
            .header("Authorization", okhttp3.Credentials.basic(server.username, server.password))
            .header("User-Agent", UA)
            .build()
        http.newCall(request).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun registration(): OpenCodeServer? {
        val file = paths.serviceJson
        if (!file.isFile) return null
        return runCatching {
            val obj = Json.parseToJsonElement(file.readText()).jsonObject
            val password = obj["password"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return null
            val url = obj["url"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                ?: "http://127.0.0.1:4096"
            OpenCodeServer(url = url.trimEnd('/'), username = "opencode", password = password)
        }.getOrNull()
    }

    suspend fun latestUpdate(): EngineUpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val (_, sums, bundle) = fetchBundle()
            val info = EngineUpdateInfo(bundle, sums.getValue(bundle))
            if (paths.installedBundle() == "$bundle ${info.sha256}") null else info
        }.getOrNull()
    }

    /** Each source's newest published bundle; a source that cannot be reached is simply absent. */
    suspend fun sourceInfos(): List<EngineSourceInfo> = withContext(Dispatchers.IO) {
        listOf(
            EngineSource.OURS to "system32vm/opencode-engine",
            EngineSource.NEMOOBC to "nemoobc/opencode-termux",
        ).mapNotNull { (source, repo) -> runCatching { sourceInfo(source, repo) }.getOrNull() }
    }

    private fun sourceInfo(source: EngineSource, repo: String): EngineSourceInfo {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases/latest")
            .header("User-Agent", UA)
            .build()
        return http.newCall(request).execute().use { response ->
            check(response.isSuccessful)
            val obj = Json.parseToJsonElement(checkNotNull(response.body).string()).jsonObject
            val tag = obj["tag_name"]?.jsonPrimitive?.content ?: error("no tag_name")
            val published = obj["published_at"]?.jsonPrimitive?.content ?: error("no published_at")
            EngineSourceInfo(
                source = source,
                version = tag.removePrefix("engine-").removePrefix("v"),
                updatedAtEpochMs = Instant.parse(published).toEpochMilli(),
            )
        }
    }

    /** The user-chosen source first, the other as fallback (an explicitly injected list keeps its order). */
    private fun orderedBases(): List<String> {
        if (releaseBases != DEFAULT_RELEASE_BASES) return releaseBases
        return when (shared(ServerSharedKeys.engineSource).value) {
            EngineSource.OURS -> DEFAULT_RELEASE_BASES
            EngineSource.NEMOOBC -> DEFAULT_RELEASE_BASES.reversed()
        }
    }

    /** The first source whose sums name a bundle for this arch, in the user's preferred order. */
    private fun fetchBundle(): Triple<String, Map<String, String>, String> {
        var lastError: Throwable? = null
        for (base in orderedBases()) {
            try {
                val sums = EngineChecksums.parse(fetchText("$base/SHA256SUMS.txt"))
                val bundle = sums.keys.firstOrNull { bundlePattern().matches(it) }
                if (bundle != null) return Triple(base, sums, bundle)
            } catch (error: Throwable) {
                lastError = error
            }
        }
        throw lastError ?: IllegalStateException("no engine source")
    }

    suspend fun install(onProgress: (downloaded: Long, total: Long?) -> Unit): Result<Unit> =
        installMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching { installLocked(onProgress) }
                    .onFailure { error ->
                        AppLog.app.error { "engine: install failed (${error::class.java.simpleName})" }
                        setState(EngineState.Failed(failureKind(error)))
                    }
            }
        }

    // Download to temp, verify, probe, and only then swap: a failed install never
    // touches the engine that is running today.
    private suspend fun installLocked(onProgress: (downloaded: Long, total: Long?) -> Unit) {
        val wasRunning = current is EngineState.Running
        setState(EngineState.Starting)
        val (base, sums, bundleName) = fetchBundle()
        val expected = sums.getValue(bundleName)
        AppLog.app.info { "engine: bundle ${bundleName.length} name bytes, sha ${expected.take(12)}…" }

        paths.bundleCacheDir.mkdirs()
        val cached = File(paths.bundleCacheDir, bundleName)
        if (!cached.isFile || EngineChecksums.sha256Hex(cached) != expected) {
            download("$base/$bundleName", cached, onProgress)
        }
        if (EngineChecksums.sha256Hex(cached) != expected) {
            throw EngineInstallException(EngineState.Failure.Checksum, "sha mismatch")
        }
        AppLog.app.info { "engine: sha256 ok (${cached.length()} bytes)" }

        if (paths.stagingDir.exists()) paths.stagingDir.deleteRecursively()
        cached.inputStream().buffered().use { EngineTar.extract(it, paths.stagingDir) }
        val root = findBundleRoot(paths.stagingDir)
            ?: throw EngineInstallException(EngineState.Failure.Layout, "bundle root not found")
        val vendor = File(root, "vendor")
        VendorLinks.apply(vendor)
        val patchedDns = EngineDnsPatch.patch(File(root, "vendor/ld-musl.so"))
        AppLog.app.info { "engine: loader dns paths repointed ($patchedDns)" }
        writeDnsFiles()
        val prefixReady = TermuxBootstrap.ensure(paths, openTermuxBootstrap)
        AppLog.app.info { "engine: termux prefix ready=$prefixReady" }
        ensureSharedStorageLink()
        val engine = File(root, "vendor/opencode")
        val loader = File(root, "vendor/ld-musl.so")
        if (!engine.isFile || !loader.isFile) {
            throw EngineInstallException(EngineState.Failure.Layout, "bundle layout")
        }
        AppLog.app.info { "engine: extracted (${engine.length()} bytes)" }

        patchInterp(engine, loader, File(root, "vendor/patchelf"), vendor)
        if (probeVersion(root, directOnly = false) != 0) {
            throw EngineInstallException(EngineState.Failure.EngineStart, "smoke failed")
        }

        if (paths.oldDir.exists()) paths.oldDir.deleteRecursively()
        if (paths.engineDir.exists() && !paths.engineDir.renameTo(paths.oldDir)) error("cannot move current engine aside")
        if (!root.renameTo(paths.engineDir)) {
            paths.oldDir.renameTo(paths.engineDir)
            error("cannot move staged engine into place")
        }
        try {
            // The staging path is gone: the interp must point at the final install, or the
            // engine's own re-exec (its background server) breaks with ENOENT.
            val finalLoader = paths.loader
            if (EngineElf.readInterp(paths.engineBinary)?.value != finalLoader.absolutePath) {
                patchInterp(paths.engineBinary, finalLoader, paths.patchelf, paths.vendorDir)
            }
            if (probeVersion(paths.engineDir, directOnly = true) != 0) {
                throw EngineInstallException(EngineState.Failure.EngineStart, "final smoke failed")
            }
            val apt = File(paths.prefixDir, "bin/apt")
            if (apt.isFile) {
                val (aptExit, _) = EngineProcesses.runCapturing(
                    listOf(apt.absolutePath, "--version"), paths.workDir,
                    EngineProcesses.env(paths, paths.vendorDir), timeoutSec = 30,
                )
                AppLog.app.info { "engine: termux apt probe exit=$aptExit" }
            }
            paths.installedMarker.writeText("$bundleName $expected\n")
            // Only the current bundle stays cached; older tarballs are dead weight (~130 MB each).
            paths.bundleCacheDir.listFiles()?.forEach { if (it.name != bundleName) it.delete() }
        } catch (error: Throwable) {
            paths.engineDir.deleteRecursively()
            paths.oldDir.renameTo(paths.engineDir)
            throw error
        }
        paths.oldDir.deleteRecursively()
        if (root != paths.stagingDir) paths.stagingDir.deleteRecursively()
        setState(EngineState.Installed("$bundleName $expected"))
        AppLog.app.info { "engine: installed" }
        if (wasRunning) {
            // Restart into the new binary; the old process finishing its shutdown is the only race.
            setState(EngineState.Starting)
            stopService()
            delay(500)
            runCatching { startService() }
        }
    }

    // The loader reads resolv.conf/hosts relative to the cwd, which is the work dir at
    // spawn and the home dir after the server chdirs there: provision both.
    private fun writeDnsFiles() {
        val files = linkedMapOf(
            "resolv.conf" to "nameserver 1.1.1.1\nnameserver 8.8.8.8\n",
            "hosts" to "127.0.0.1 localhost\n",
        )
        for (dir in listOf(File(paths.homeDir, "etc"), File(paths.workDir, "etc"))) {
            dir.mkdirs()
            for ((name, content) in files) File(dir, name).writeText(content)
        }
        val prefixEtc = File(paths.prefixDir, "etc")
        if (prefixEtc.isDirectory) {
            for ((name, content) in files) {
                val file = File(prefixEtc, name)
                if (!Files.isSymbolicLink(file.toPath())) file.writeText(content)
            }
        }
    }

    private fun ensureSharedStorageLink() {
        if (!Environment.isExternalStorageManager()) return
        val storage = File(paths.homeDir, "storage")
        storage.mkdirs()
        val link = File(storage, "shared")
        if (link.exists() || Files.isSymbolicLink(link.toPath())) return
        runCatching {
            Files.createSymbolicLink(link.toPath(), File("/storage/emulated/0").toPath())
        }
    }

    private fun fetchText(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", UA).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw EngineInstallException(EngineState.Failure.Download, "http ${response.code}")
            }
            return response.body?.string() ?: error("empty body")
        }
    }

    private fun download(url: String, dest: File, onProgress: (Long, Long?) -> Unit) {
        val request = Request.Builder().url(url).header("User-Agent", UA).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw EngineInstallException(EngineState.Failure.Download, "http ${response.code}")
            }
            val body = response.body ?: error("empty body")
            val total = body.contentLength().takeIf { it > 0 }
            val part = File(dest.parentFile, dest.name + ".part")
            body.byteStream().use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var lastLog = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                        if (done - lastLog >= 10L * 1024 * 1024) {
                            lastLog = done
                            AppLog.app.info { "engine: downloaded $done bytes" }
                        }
                    }
                }
            }
            check(part.renameTo(dest)) { "rename download" }
        }
    }

    private fun patchInterp(engine: File, loader: File, patchelf: File, vendor: File) {
        val target = loader.absolutePath
        if (EngineElf.readInterp(engine)?.value == target) return
        if (EngineElf.patchInPlace(engine, target)) {
            AppLog.app.info { "engine: interp patched in place" }
            return
        }
        check(patchelf.isFile) { throw EngineInstallException(EngineState.Failure.EngineStart, "interp does not fit and no patchelf") }
        val env = EngineProcesses.env(paths, vendor)
        val (exit, _) = EngineProcesses.runCapturing(
            listOf(
                loader.absolutePath, "--library-path", vendor.absolutePath,
                patchelf.absolutePath, "--set-interpreter", target, engine.absolutePath,
            ),
            paths.workDir, env, timeoutSec = 120,
        )
        if (exit != 0) throw EngineInstallException(EngineState.Failure.EngineStart, "patchelf failed")
        if (EngineElf.readInterp(engine)?.value != target) {
            throw EngineInstallException(EngineState.Failure.EngineStart, "interp not updated")
        }
        AppLog.app.info { "engine: interp patched with patchelf" }
    }

    private fun probeVersion(root: File, directOnly: Boolean): Int? {
        val engine = File(root, "vendor/opencode")
        val vendor = File(root, "vendor")
        val env = EngineProcesses.env(paths, vendor)
        paths.workDir.mkdirs()
        val (exit, _) = EngineProcesses.runCapturing(
            listOf(engine.absolutePath, "--version"), paths.workDir, env, timeoutSec = 60,
        )
        if (exit == 0 || directOnly) return exit
        val loader = File(root, "vendor/ld-musl.so")
        val (fallback, _) = EngineProcesses.runCapturing(
            listOf(loader.absolutePath, "--library-path", vendor.absolutePath, engine.absolutePath, "--version"),
            paths.workDir, env, timeoutSec = 60,
        )
        return fallback
    }

    private fun findBundleRoot(staging: File): File? {
        if (File(staging, "vendor/opencode").isFile) return staging
        return staging.listFiles()?.filter { it.isDirectory }
            ?.firstOrNull { File(it, "vendor/opencode").isFile }
    }

    private fun bundlePattern(): Regex =
        Regex("opencode-termux-.*-${Regex.escape(bundleArch())}\\.tar\\.gz")

    private fun bundleArch(): String = when (Build.SUPPORTED_ABIS?.firstOrNull()) {
        "x86_64" -> "x86_64"
        else -> "aarch64"
    }

    private fun failureKind(error: Throwable): EngineState.Failure =
        (error as? EngineInstallException)?.kind
            ?: if (error is java.io.IOException) EngineState.Failure.Download else EngineState.Failure.Unknown

    private companion object {
        /** Our own assembled bundles first; nemoobc's published bundles remain the fallback. */
        val DEFAULT_RELEASE_BASES = listOf(
            "https://github.com/system32vm/opencode-engine/releases/latest/download",
            "https://github.com/nemoobc/opencode-termux/releases/latest/download",
        )
        const val UA = "opencode-android"
    }
}

private class EngineInstallException(
    val kind: EngineState.Failure,
    message: String,
) : Exception(message)
