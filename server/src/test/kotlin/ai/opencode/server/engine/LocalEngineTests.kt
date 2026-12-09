package ai.opencode.server.engine

import ai.opencode.core.testing.TestIsolationRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class LocalEngineTests {
    @get:Rule val isolation = TestIsolationRule()

    @Test
    fun checksumFormatParses() {
        val text = """
            # comment
            ${"a".repeat(64)}  opencode-termux-1.0.0-aarch64.tar.gz
            ${"b".repeat(64)} *opencode-termux-installer.sh

        """.trimIndent()
        val map = EngineChecksums.parse(text)
        assertEquals("a".repeat(64), map["opencode-termux-1.0.0-aarch64.tar.gz"])
        assertEquals("b".repeat(64), map["opencode-termux-installer.sh"])
    }

    @Test
    fun sha256MatchesKnownVector() {
        val file = File.createTempFile("sha", ".txt")
        try {
            file.writeText("abc")
            assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                EngineChecksums.sha256Hex(file),
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun tarNamesAreConfined() {
        assertEquals("vendor/opencode", EngineTar.normalize("./vendor/opencode"))
        assertEquals("vendor/ld-musl.so", EngineTar.normalize("vendor/ld-musl.so"))
        assertNull(EngineTar.normalize("../../etc/passwd"))
        assertNull(EngineTar.normalize("/data/local/tmp/x"))
        assertNull(EngineTar.normalize("C:/windows/x"))
    }

    @Test
    fun interpRoundTripOnSyntheticElf() {
        val file = File.createTempFile("elf", ".bin")
        try {
            val bytes = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
            bytes.put(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1))
            bytes.position(32); bytes.putLong(64)
            bytes.position(54); bytes.putShort(56)
            bytes.position(56); bytes.putShort(2)
            bytes.position(64 + 56)
            bytes.putInt(3)
            bytes.position(64 + 56 + 8); bytes.putLong(200)
            bytes.position(64 + 56 + 32); bytes.putLong(32)
            bytes.position(200); bytes.put("/lib/ld-musl-aarch64.so.1".toByteArray()); bytes.put(0)
            file.writeBytes(bytes.array())

            assertEquals("/lib/ld-musl-aarch64.so.1", EngineElf.readInterp(file)?.value)
            assertFalse(EngineElf.fitsInPlace(file, "/data/data/ai.opencode.local/files/engine/vendor/ld-musl.so"))
            assertTrue(EngineElf.fitsInPlace(file, "/data/data/a.b/l.so"))
            assertTrue(EngineElf.patchInPlace(file, "/data/data/a.b/l.so"))
            assertEquals("/data/data/a.b/l.so", EngineElf.readInterp(file)?.value)
        } finally {
            file.delete()
        }
    }

    @Test
    fun vendorLinksAreRepaired() {
        val dir = Files.createTempDirectory("vendor").toFile()
        try {
            File(dir, "ld-musl.so").writeText("loader")
            File(dir, "libstdc++.so.6.0.34").writeText("cxx")
            try {
                Files.createSymbolicLink(
                    File(dir, "libc.musl-aarch64.so.1").toPath(),
                    java.nio.file.Paths.get("opencode-termux/ld-musl.so"),
                )
                Files.createSymbolicLink(
                    File(dir, "libstdc++.so.6").toPath(),
                    java.nio.file.Paths.get("opencode-termux/libstdc++.so.6.0.34"),
                )
            } catch (_: Exception) {
                return
            }
            val plan = VendorLinks.plan(dir).associate { it.link to it.target }
            assertEquals("ld-musl.so", plan["libc.musl-aarch64.so.1"])
            assertEquals("libstdc++.so.6.0.34", plan["libstdc++.so.6"])
            VendorLinks.apply(dir)
            assertTrue(File(dir, "libc.musl-aarch64.so.1").canonicalFile.isFile)
            assertTrue(File(dir, "libstdc++.so.6").canonicalFile.isFile)
            assertTrue(VendorLinks.plan(dir).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun loaderDnsPathsAreRepointed() {
        val file = File.createTempFile("ld-musl", ".so")
        try {
            val raw = (
                "x".repeat(10) +
                    "/data/data/com.termux/files/usr/etc/resolv.conf" + "\u0000" +
                    "y".repeat(7) +
                    "/data/data/com.termux/files/usr/etc/hosts" + "\u0000" +
                    "z".repeat(10)
                ).toByteArray(Charsets.UTF_8)
            file.writeBytes(raw)
            assertEquals(2, EngineDnsPatch.patch(file))
            val patched = file.readText(Charsets.UTF_8)
            assertTrue(patched.contains("etc/resolv.conf"))
            assertTrue(patched.contains("etc/hosts"))
            assertFalse(patched.contains("com.termux"))
            assertEquals(0, EngineDnsPatch.patch(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun serviceJsonLivesUnderHome() {
        val root = Files.createTempDirectory("engine-paths").toFile()
        try {
            val paths = EnginePaths(filesDir = root, cacheDir = root)
            assertEquals(
                File(root, "home/.local/state/opencode/service.json").path,
                paths.serviceJson.path,
            )
            assertFalse(paths.installed)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun engineEnvPointsAtTermuxPrefix() {
        val root = Files.createTempDirectory("engine-env").toFile()
        try {
            val paths = EnginePaths(filesDir = root, cacheDir = root)
            val env = EngineProcesses.env(paths, paths.vendorDir)
            val prefix = paths.prefixDir.absolutePath
            assertEquals(prefix, env["PREFIX"])
            assertEquals(prefix, env["TERMUX_PREFIX"])
            assertTrue(env["PATH"]!!.startsWith("$prefix/bin:"))
            assertEquals("$prefix/bin/bash", env["SHELL"])
            assertEquals("$prefix/etc/apt/opencode.conf", env["APT_CONFIG"])
            assertEquals("$prefix/var/lib/dpkg", env["DPKG_ADMINDIR"])
            assertEquals("${paths.vendorDir.absolutePath}:$prefix/lib", env["LD_LIBRARY_PATH"])
            assertEquals(File(root, "home/.cache/opencode/tmp").path, paths.termuxTmpDir.path)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun storeReportsNotInstalledWithoutBinary() = runTest {
        val root = Files.createTempDirectory("engine-store").toFile()
        try {
            val store = LocalEngineStore(
                paths = EnginePaths(filesDir = root, cacheDir = root),
                startService = {},
                stopService = {},
            )
            assertEquals(EngineState.NotInstalled, store.state())
            assertNull(store.ensureLocalServer())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun storeReadsInstalledMarker() {
        val root = Files.createTempDirectory("engine-store").toFile()
        try {
            val paths = EnginePaths(filesDir = root, cacheDir = root)
            File(paths.vendorDir, "opencode").apply { parentFile.mkdirs(); writeText("engine") }
            paths.installedMarker.writeText("opencode-termux-1.20.23-aarch64.tar.gz abc123\n")
            val store = LocalEngineStore(paths = paths, startService = {}, stopService = {})
            assertEquals(
                EngineState.Installed("opencode-termux-1.20.23-aarch64.tar.gz abc123"),
                store.state(),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun latestUpdateFallsBackToTheSecondSource() = runTest {
        val root = Files.createTempDirectory("engine-store").toFile()
        val server = MockWebServer()
        try {
            server.start()
            val sha = "a".repeat(64)
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setBody("$sha  opencode-termux-2.4.5-aarch64.tar.gz\n"))
            val mirror = server.url("/ours").toString().trimEnd('/')
            val upstream = server.url("/nemoobc").toString().trimEnd('/')
            val store = LocalEngineStore(
                paths = EnginePaths(filesDir = root, cacheDir = root),
                startService = {},
                stopService = {},
                http = OkHttpClient(),
                releaseBases = listOf(mirror, upstream),
            )
            assertEquals(EngineUpdateInfo("opencode-termux-2.4.5-aarch64.tar.gz", sha), store.latestUpdate())
        } finally {
            server.shutdown()
            root.deleteRecursively()
        }
    }
}
