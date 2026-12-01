// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.epub

import com.bookedos.reader.engine.model.Resources
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Paths inside the container. EPUB (OCF 3.x section 3.1 and the Publications spec) says every href is a relative
 * URL resolved against the document that holds it, so `../images/a.jpg` from `OEBPS/text/ch1.xhtml` is
 * `OEBPS/images/a.jpg`, and `%20` in an href is a space in the zip entry name (RFC 3986 section 2.1).
 */
internal object ZipPaths {

    /** The directory part of a zip path, without a trailing slash; "" at the root. */
    fun dir(path: String): String = path.substringBeforeLast('/', "")

    /** [ref] resolved against the document at [base]: a leading slash means the container root. */
    fun resolve(base: String, ref: String): String {
        val r = percentDecode(ref.trim())
        if (r.startsWith("/")) return normalize(r)
        val d = dir(base)
        return normalize(if (d.isEmpty()) r else "$d/$r")
    }

    /** Collapses `.` and `..` segments, repeated slashes and a leading slash. Segments above the root fall away. */
    fun normalize(path: String): String {
        val out = ArrayList<String>()
        for (seg in path.replace('\\', '/').split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out.add(seg)
            }
        }
        return out.joinToString("/")
    }

    /** [path] written relative to [dir] (both normalised), climbing with `..` when it lies outside. */
    fun relative(dir: String, path: String): String {
        if (dir.isEmpty()) return path
        if (path.startsWith("$dir/")) return path.substring(dir.length + 1)
        val up = dir.split('/').filter { it.isNotEmpty() }
        val down = path.split('/').filter { it.isNotEmpty() }
        var common = 0
        while (common < up.size && common < down.size && up[common] == down[common]) common++
        val climb = List(up.size - common) { ".." }
        return (climb + down.drop(common)).joinToString("/")
    }

    /** `%XX` sequences to the characters they encode, as UTF-8; anything malformed stays as written. */
    fun percentDecode(s: String): String {
        if (s.indexOf('%') < 0) return s
        val bytes = ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) { bytes.write(hex); i += 3; continue }
            }
            bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /** Text of an XML or HTML entry: honours a byte-order mark, then an `encoding=` or `charset=` in the first bytes, else UTF-8. */
    fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        val head = String(bytes, 0, minOf(bytes.size, 400), Charsets.ISO_8859_1)
        val declared = Regex("""(?:encoding|charset)\s*=\s*["']?\s*([A-Za-z0-9_.:-]+)""").find(head)?.groupValues?.get(1)
        if (declared != null && !declared.equals("utf-8", ignoreCase = true)) {
            try { if (Charset.isSupported(declared)) return String(bytes, Charset.forName(declared)) } catch (e: RuntimeException) { /* an unknown name: fall through to UTF-8 */ }
        }
        return String(bytes, Charsets.UTF_8)
    }
}

/** The entries of an open zip, found by exact name first and by case-folded name second (some books link `Images/` as `images/`). */
internal class ZipEntries(private val zip: ZipFile) {
    private val exact = HashMap<String, ZipEntry>()
    private val folded = HashMap<String, ZipEntry>()

    init {
        val all = zip.entries()
        while (all.hasMoreElements()) {
            val e = all.nextElement()
            if (e.isDirectory) continue
            exact[e.name] = e
            folded.putIfAbsent(e.name.lowercase(), e)
        }
    }

    fun has(path: String): Boolean = entry(path) != null

    fun entry(path: String): ZipEntry? = exact[path] ?: folded[path.lowercase()]

    fun bytes(path: String): ByteArray? = entry(path)?.let { e -> zip.getInputStream(e).use { it.readBytes() } }

    fun text(path: String): String? = bytes(path)?.let { ZipPaths.decodeText(it) }
}

/**
 * Bytes for a chapter's image (or any other entry) by href relative to the package document. The zip is opened per
 * read and closed again: a Doc has no lifetime of its own, and opening a container's directory costs little next to
 * decoding a picture. A plain zip path is accepted too, for callers that already hold one.
 */
internal class ZipResources(private val file: File, private val opfDir: String) : Resources {
    override fun read(href: String): ByteArray? {
        val decoded = ZipPaths.percentDecode(href.trim())
        val relative = ZipPaths.normalize(if (opfDir.isEmpty() || decoded.startsWith("/")) decoded else "$opfDir/$decoded")
        val asIs = ZipPaths.normalize(decoded)
        return try {
            ZipFile(file).use { zip ->
                val entries = ZipEntries(zip)
                entries.bytes(relative) ?: entries.bytes(asIs)
            }
        } catch (e: Exception) { null }
    }
}
