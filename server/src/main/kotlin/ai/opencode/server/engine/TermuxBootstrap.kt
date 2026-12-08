package ai.opencode.server.engine

import ai.opencode.core.log.AppLog
import java.io.File
import java.io.InputStream

object TermuxBootstrap {
    fun ensure(paths: EnginePaths, openAsset: () -> InputStream?): Boolean {
        if (paths.prefixReady) return true
        val input = try {
            openAsset()
        } catch (_: Exception) {
            null
        } ?: return false
        return try {
            if (paths.prefixStagingDir.exists()) paths.prefixStagingDir.deleteRecursively()
            input.use { EngineTar.extract(it, paths.prefixStagingDir) }
            if (paths.prefixOldDir.exists()) paths.prefixOldDir.deleteRecursively()
            val hadPrefix = paths.prefixDir.exists()
            if (hadPrefix && !paths.prefixDir.renameTo(paths.prefixOldDir)) return false
            if (!paths.prefixStagingDir.renameTo(paths.prefixDir)) {
                if (hadPrefix) paths.prefixOldDir.renameTo(paths.prefixDir)
                return false
            }
            val bash = File(paths.prefixDir, "bin/bash")
            val (exit, _) = EngineProcesses.runCapturing(
                listOf(bash.absolutePath, "-c", "true"), paths.workDir,
                EngineProcesses.env(paths, paths.vendorDir), timeoutSec = 30,
            )
            if (exit != 0 || !bash.isFile) {
                paths.prefixDir.deleteRecursively()
                if (hadPrefix) paths.prefixOldDir.renameTo(paths.prefixDir)
                AppLog.app.error { "termux: prefix smoke failed (exit $exit)" }
                return false
            }
            paths.prefixOldDir.deleteRecursively()
            AppLog.app.info { "termux: prefix ready" }
            true
        } catch (error: Exception) {
            AppLog.app.error { "termux: prefix failed (${error::class.java.simpleName})" }
            paths.prefixStagingDir.deleteRecursively()
            false
        }
    }
}
