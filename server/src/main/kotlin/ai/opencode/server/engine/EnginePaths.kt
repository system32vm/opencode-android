package ai.opencode.server.engine

import java.io.File

/** Where the embedded engine and its home live, under the app's files dir. */
class EnginePaths(
    val filesDir: File,
    val cacheDir: File,
) {
    val engineDir: File = File(filesDir, "engine")
    val stagingDir: File = File(filesDir, "engine.new")
    val oldDir: File = File(filesDir, "engine.old")
    val homeDir: File = File(filesDir, "home")
    val workDir: File = File(filesDir, "work")
    val bundleCacheDir: File = File(cacheDir, "engine-bundle")
    val prefixDir: File = File(filesDir, "usr")
    val prefixStagingDir: File = File(filesDir, "usr.new")
    val prefixOldDir: File = File(filesDir, "usr.old")
    val termuxTmpDir: File = File(homeDir, ".cache/opencode/tmp")

    val serviceJson: File get() = File(homeDir, ".local/state/opencode/service.json")
    val installedMarker: File get() = File(engineDir, "INSTALLED")
    val engineBinary: File get() = File(engineDir, "vendor/opencode")
    val loader: File get() = File(engineDir, "vendor/ld-musl.so")
    val patchelf: File get() = File(engineDir, "vendor/patchelf")
    val vendorDir: File get() = File(engineDir, "vendor")

    val installed: Boolean get() = engineBinary.isFile
    val prefixReady: Boolean
        get() = File(prefixDir, ".bootstrap-version").isFile && File(prefixDir, "bin/bash").isFile

    fun installedBundle(): String? =
        installedMarker.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
}
