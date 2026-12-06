package ai.opencode.server.engine

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Just enough ELF64 to read and, when it fits, rewrite `PT_INTERP`. */
object EngineElf {
    private const val PT_INTERP = 3

    data class Interp(val offset: Long, val fileSize: Long, val value: String)

    fun readInterp(file: File): Interp? = RandomAccessFile(file, "r").use { raf ->
        val eh = ByteArray(64)
        if (raf.read(eh) != 64) return null
        if (eh[0] != 0x7F.toByte() || eh[1] != 'E'.code.toByte() || eh[2] != 'L'.code.toByte() || eh[3] != 'F'.code.toByte()) return null
        if (eh[4] != 2.toByte() || eh[5] != 1.toByte()) return null
        val bb = ByteBuffer.wrap(eh).order(ByteOrder.LITTLE_ENDIAN)
        val phoff = bb.getLong(32)
        val phentsize = bb.getShort(54).toInt() and 0xffff
        val phnum = bb.getShort(56).toInt() and 0xffff
        for (i in 0 until phnum) {
            raf.seek(phoff + i.toLong() * phentsize)
            val ph = ByteArray(phentsize)
            if (raf.read(ph) != phentsize) return null
            val p = ByteBuffer.wrap(ph).order(ByteOrder.LITTLE_ENDIAN)
            if (p.getInt(0) == PT_INTERP) {
                val offset = p.getLong(8)
                val fileSize = p.getLong(32)
                if (fileSize > 4096) return null
                val bytes = ByteArray(fileSize.toInt())
                raf.seek(offset)
                if (raf.read(bytes) != bytes.size) return null
                val end = bytes.indexOf(0.toByte()).let { if (it < 0) bytes.size else it }
                return Interp(offset, fileSize, bytes.copyOfRange(0, end).toString(Charsets.UTF_8))
            }
        }
        null
    }

    fun fitsInPlace(file: File, newPath: String): Boolean {
        val interp = readInterp(file) ?: return false
        return newPath.toByteArray(Charsets.UTF_8).size + 1 <= interp.fileSize
    }

    fun patchInPlace(file: File, newPath: String): Boolean {
        val interp = readInterp(file) ?: return false
        val bytes = newPath.toByteArray(Charsets.UTF_8)
        if (bytes.size + 1 > interp.fileSize) return false
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(interp.offset)
            raf.write(bytes)
            raf.write(ByteArray((interp.fileSize - bytes.size).toInt()))
        }
        return readInterp(file)?.value == newPath
    }
}
