package ai.opencode.server.engine

import java.io.File
import java.util.concurrent.TimeUnit

/** Process specs and the one captured-run helper the installer and the service share. */
object EngineProcesses {
    data class Spec(val command: List<String>, val workDir: File, val env: Map<String, String>)

    fun env(homeDir: File, vendorDir: File, tmpDir: File): Map<String, String> {
        homeDir.mkdirs()
        tmpDir.mkdirs()
        return linkedMapOf(
            "HOME" to homeDir.absolutePath,
            "TMPDIR" to tmpDir.absolutePath,
            // The interp-only patch (no RPATH, which segfaults this binary): vendor serves libstdc++/libgcc.
            "LD_LIBRARY_PATH" to vendorDir.absolutePath,
            "PATH" to "/system/bin:/system/xbin",
            "TERM" to "xterm-256color",
        )
    }

    fun serveSpec(paths: EnginePaths): Spec {
        paths.workDir.mkdirs()
        return Spec(
            command = listOf(
                paths.engineBinary.absolutePath, "serve", "--service",
                "--hostname", "127.0.0.1", "--port", "4096",
            ),
            workDir = paths.workDir,
            env = env(paths.homeDir, paths.vendorDir, File(paths.cacheDir, "tmp")),
        )
    }

    fun start(spec: Spec): Process {
        spec.workDir.mkdirs()
        val pb = ProcessBuilder(spec.command)
        pb.directory(spec.workDir)
        pb.redirectErrorStream(true)
        pb.environment().apply {
            putAll(spec.env)
            remove("LD_PRELOAD")
        }
        return pb.start()
    }

    /** Runs to completion (or [timeoutSec]), returning exit code and merged output. Null exit on timeout. */
    fun runCapturing(command: List<String>, workDir: File, env: Map<String, String>, timeoutSec: Long): Pair<Int?, String> {
        val spec = Spec(command, workDir, env)
        val process = try {
            start(spec)
        } catch (_: Exception) {
            return null to ""
        }
        val output = StringBuilder()
        val reader = Thread {
            process.inputStream.bufferedReader().forEachLine { output.appendLine(it) }
        }.apply { isDaemon = true; start() }
        val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            process.waitFor(5, TimeUnit.SECONDS)
        }
        reader.join(5_000)
        return (if (finished) process.exitValue() else null) to output.toString()
    }
}
