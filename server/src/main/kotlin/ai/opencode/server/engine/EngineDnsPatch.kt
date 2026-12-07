package ai.opencode.server.engine

import java.io.File

/**
 * The bundle's musl loader reads DNS from the Termux prefix
 * (`/data/data/com.termux/files/usr/etc/resolv.conf`), which this app cannot read.
 * Repoint both hardcoded paths at relative `etc/…` ones the installer provisions
 * under the engine's home and working directories. Shorter replacements only:
 * the padded remainder is NULs, so segment sizes never move.
 */
object EngineDnsPatch {
    private val replacements = listOf(
        "/data/data/com.termux/files/usr/etc/resolv.conf" to "etc/resolv.conf",
        "/data/data/com.termux/files/usr/etc/hosts" to "etc/hosts",
    )

    /** Returns how many of the loader's DNS paths were repointed. */
    fun patch(loader: File): Int {
        val out = loader.readBytes()
        var count = 0
        for ((oldPath, newPath) in replacements) {
            val old = oldPath.toByteArray(Charsets.UTF_8)
            val neu = newPath.toByteArray(Charsets.UTF_8)
            val idx = indexOf(out, old) ?: continue
            neu.copyInto(out, idx)
            for (i in idx + neu.size until idx + old.size) out[i] = 0
            count++
        }
        if (count > 0) loader.writeBytes(out)
        return count
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int? {
        if (needle.isEmpty() || needle.size > haystack.size) return null
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return null
    }
}
