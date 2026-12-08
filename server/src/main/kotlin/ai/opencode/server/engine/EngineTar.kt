package ai.opencode.server.engine

import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** Minimal tar extractor (gzip or plain; ustar + GNU longname + pax path). Entries stay inside [dest]. */
object EngineTar {
    private const val BLOCK = 512

    fun extract(gz: InputStream, dest: File, onEntry: (String) -> Unit = {}) {
        dest.mkdirs()
        val destCanonical = dest.canonicalFile
        val pushback = java.io.PushbackInputStream(gz, 2)
        val b1 = pushback.read()
        val b2 = if (b1 >= 0) pushback.read() else -1
        if (b2 >= 0) pushback.unread(b2)
        if (b1 >= 0) pushback.unread(b1)
        val input: InputStream = if (b1 == 0x1f && b2 == 0x8b) GZIPInputStream(pushback, 1 shl 16) else pushback
        val symlinks = ArrayList<Pair<String, String>>()
        var longName: String? = null
        var paxPath: String? = null
        var zeroBlocks = 0
        while (true) {
            val header = readBlock(input) ?: break
            if (header.all { it == 0.toByte() }) {
                zeroBlocks++
                if (zeroBlocks >= 2) break
                continue
            }
            zeroBlocks = 0
            val prefix = cString(header, 345, 155)
            val rawName = cString(header, 0, 100)
            var name = if (prefix.isEmpty()) rawName else "$prefix/$rawName"
            val size = parseSize(header, 124, 12)
            val type = header[156].toInt().toChar()

            when (type) {
                'L' -> { longName = readData(input, size).toString(Charsets.UTF_8).trimEnd('\u0000'); continue }
                'K', 'g' -> { readData(input, size); continue }
                'x' -> { paxPath = paxPath(readData(input, size).toString(Charsets.UTF_8)); continue }
            }
            longName?.let { name = it; longName = null }
            paxPath?.let { name = it; paxPath = null }

            val relative = normalize(name)
            if (relative == null) {
                skipData(input, size)
                continue
            }
            val out = File(destCanonical, relative)
            if (!out.canonicalFile.toPath().startsWith(destCanonical.toPath())) {
                skipData(input, size)
                continue
            }
            when (type) {
                '0', '\u0000', '7' -> {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { writeData(input, it, size) }
                    applyMode(out, parseMode(header))
                    onEntry(relative)
                }
                '5' -> {
                    out.mkdirs()
                    skipData(input, size)
                }
                '2' -> {
                    // Created after extraction, only when it stays inside dest.
                    symlinks += relative to cString(header, 157, 100)
                    skipData(input, size)
                }
                else -> skipData(input, size)
            }
        }
        for ((link, target) in symlinks) createSymlink(destCanonical, File(destCanonical, link), target)
    }

    private fun createSymlink(root: File, link: File, target: String) {
        if (target.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(target)) return
        val resolved = File(link.parentFile, target).canonicalFile
        if (!resolved.toPath().startsWith(root.toPath())) return
        link.parentFile?.mkdirs()
        link.delete()
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), java.nio.file.Paths.get(target))
        } catch (_: Exception) {
            if (resolved.isFile) resolved.copyTo(link, overwrite = true)
        }
    }

    /** Rejects absolute paths, drive letters and `..`; collapses `.` and empty segments. */
    fun normalize(name: String): String? {
        val cleaned = name.replace('\\', '/')
        if (cleaned.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(cleaned)) return null
        val parts = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    private fun readBlock(input: InputStream): ByteArray? {
        val block = ByteArray(BLOCK)
        var read = 0
        while (read < BLOCK) {
            val n = input.read(block, read, BLOCK - read)
            if (n < 0) return if (read == 0) null else error("truncated tar header")
            read += n
        }
        return block
    }

    private fun cString(block: ByteArray, offset: Int, length: Int): String {
        val end = (offset until offset + length).firstOrNull { block[it] == 0.toByte() } ?: offset + length
        return block.copyOfRange(offset, end).toString(Charsets.UTF_8)
    }

    private fun parseSize(header: ByteArray, offset: Int, length: Int): Long {
        if (header[offset].toInt() and 0x80 != 0) {
            var value = (header[offset].toInt() and 0x7f).toLong()
            for (i in 1 until length) value = (value shl 8) or (header[offset + i].toLong() and 0xff)
            return value
        }
        val text = cString(header, offset, length).trim()
        return if (text.isEmpty()) 0 else text.toLong(8)
    }

    // The mode's executable bit is what makes the engine runnable.
    private fun parseMode(header: ByteArray): Int {
        val text = cString(header, 100, 8).trim()
        return if (text.isEmpty()) 0b110_100_100 else text.toInt(8) and 0b111_111_111
    }

    private fun applyMode(file: File, mode: Int) {
        if (mode == 0) return
        try {
            val view = java.nio.file.Files.getFileAttributeView(
                file.toPath(),
                java.nio.file.attribute.PosixFileAttributeView::class.java,
            )
            if (view != null) {
                view.setPermissions(java.nio.file.attribute.PosixFilePermissions.fromString(modeString(mode)))
            }
        } catch (_: Exception) {
            // Filesystem without POSIX attributes: the fallback below still applies.
        }
        runCatching {
            file.setReadable(mode and 0b100_100_100 != 0, false)
            file.setWritable(mode and 0b010_010_010 != 0, false)
            file.setExecutable(mode and 0b001_001_001 != 0, false)
        }
    }

    private fun modeString(mode: Int): String = buildString(9) {
        for (shift in intArrayOf(6, 3, 0)) {
            val bits = (mode shr shift) and 0b111
            append(if (bits and 0b100 != 0) 'r' else '-')
            append(if (bits and 0b010 != 0) 'w' else '-')
            append(if (bits and 0b001 != 0) 'x' else '-')
        }
    }

    private fun paxPath(records: String): String? {
        var rest = records
        while (rest.isNotEmpty()) {
            val space = rest.indexOf(' ')
            if (space <= 0) return null
            val len = rest.substring(0, space).toIntOrNull() ?: return null
            val record = rest.substring(0, minOf(len, rest.length))
            val body = record.substringAfter(' ', "")
            if (body.startsWith("path=")) return body.removePrefix("path=").trimEnd('\u0000')
            rest = rest.substring(record.length)
        }
        return null
    }

    private fun readData(input: InputStream, size: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        writeData(input, out, size)
        return out.toByteArray()
    }

    private fun writeData(input: InputStream, out: java.io.OutputStream, size: Long) {
        var remaining = size
        val buf = ByteArray(1 shl 16)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) error("truncated tar data")
            out.write(buf, 0, n)
            remaining -= n
        }
        skipPadding(input, size)
    }

    private fun skipData(input: InputStream, size: Long) {
        var remaining = size
        val buf = ByteArray(1 shl 16)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) error("truncated tar data")
            remaining -= n
        }
        skipPadding(input, size)
    }

    private fun skipPadding(input: InputStream, size: Long) {
        var pad = (BLOCK - size % BLOCK) % BLOCK
        while (pad > 0) {
            if (input.read() < 0) return
            pad--
        }
    }
}
