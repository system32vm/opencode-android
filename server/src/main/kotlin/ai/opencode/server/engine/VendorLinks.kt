package ai.opencode.server.engine

import ai.opencode.core.log.AppLog
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Repairs the soname symlinks of an extracted engine bundle. The published tars carry
 * `libstdc++.so.6 -> opencode-termux/libstdc++.so.6.0.34` and
 * `libc.musl-<arch>.so.1 -> opencode-termux/ld-musl.so`: both dangle once extracted.
 * The npm installer recreates them correctly on the device; we do the same here.
 * Bundles that ship with no soname links at all (ours) get the missing ones created.
 */
object VendorLinks {
    data class Fix(val link: String, val target: String)

    private val libstdcxxReal = Regex("libstdc\\+\\+\\.so\\.6\\.\\d+.*")

    fun plan(vendor: File): List<Fix> {
        val names = vendor.list()?.toSet() ?: return emptyList()
        if ("ld-musl.so" !in names) return emptyList()
        val found = ArrayList<Fix>()
        for (name in names.sorted()) {
            val file = File(vendor, name)
            if (file.canonicalFile.exists()) continue
            when {
                name.startsWith("libc.musl-") && name.endsWith(".so.1") ->
                    found += Fix(name, "ld-musl.so")
                name == "libstdc++.so.6" ->
                    names.firstOrNull { libstdcxxReal.matches(it) }?.let { found += Fix(name, it) }
            }
        }
        // Bundles assembled without any soname links (ours) still need them: patchelf itself
        // is linked against libstdc++ and the loader soname, so without these it cannot start.
        if ("libstdc++.so.6" !in names) {
            names.firstOrNull { libstdcxxReal.matches(it) }?.let { found += Fix("libstdc++.so.6", it) }
        }
        for (arch in listOf("aarch64", "x86_64")) {
            val muslName = "libc.musl-$arch.so.1"
            if (muslName !in names) found += Fix(muslName, "ld-musl.so")
        }
        return found
    }

    fun apply(vendor: File) {
        for (fix in plan(vendor)) {
            val link = File(vendor, fix.link)
            link.delete()
            try {
                Files.createSymbolicLink(link.toPath(), Paths.get(fix.target))
                AppLog.app.info { "engine: relinked ${fix.link}" }
            } catch (e: Exception) {
                val target = File(vendor, fix.target)
                if (target.isFile) {
                    target.copyTo(link, overwrite = true)
                    AppLog.app.info { "engine: copied ${fix.target} as ${fix.link} (${e::class.java.simpleName})" }
                }
            }
        }
    }
}
