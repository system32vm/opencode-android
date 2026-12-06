package ai.opencode.server.engine

import java.io.File
import java.security.MessageDigest

/** `SHA256SUMS.txt` parsing and streaming SHA-256. */
object EngineChecksums {
    fun parse(text: String): Map<String, String> =
        text.lineSequence().mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@mapNotNull null
            val parts = trimmed.split(Regex("\\s+"), limit = 2)
            if (parts.size != 2 || parts[0].length != 64) return@mapNotNull null
            parts[1].removePrefix("*").trim() to parts[0].lowercase()
        }.toMap()

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { b -> "%02x".format(b) }
    }
}
