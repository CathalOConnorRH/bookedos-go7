// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Resources
import java.io.File
import java.io.IOException

/**
 * MOBI, PRC and AZW (the KF7 text form) and AZW3 (KF8) files, read into HTML plus metadata and resources for the
 * shared HTML parser. Our own code, from the public descriptions of the format: the PalmDB, PalmDOC, MOBI, EXTH
 * and index tables on the MobileRead wiki and the public account of the KF8 additions (FDST flows, skeleton and
 * fragment indices, kindle: links). A hybrid file (both forms) is read as KF8. Any encryption stops the reader:
 * the message says the book is protected. Damaged input answers with a [MobiException] and nothing else.
 */
object Mobi {

    fun open(file: File): MobiBook {
        val bytes = try { file.readBytes() } catch (e: IOException) { throw MobiException("cannot read ${file.name}: ${e.message}") }
        return open(bytes)
    }

    fun open(bytes: ByteArray): MobiBook {
        try {
            return read(bytes)
        } catch (e: MobiException) {
            throw e
        } catch (e: RuntimeException) {
            // Anything a damaged file provokes in the parser becomes the one exception callers handle.
            throw MobiException("the file is damaged (${e.javaClass.simpleName}: ${e.message ?: "no detail"})")
        }
    }

    private fun read(bytes: ByteArray): MobiBook {
        val db = PalmDb(bytes)
        if (db.type != "BOOK" || db.creator != "MOBI") throw MobiException("not a MOBI file (type ${db.type}, creator ${db.creator})")
        val first = MobiHeader(db.record(0))
        // A hybrid file names its KF8 half through EXTH 121; that half has its own record 0 and its record
        // numbers count from there.
        var base = 0
        var header = first
        val boundary = first.exth.int(Exth.KF8_BOUNDARY)
        if (boundary != null && boundary > 0) {
            for (candidate in listOf(boundary, boundary + 1)) {
                if (!db.has(candidate) || !Bytes.startsWith(db.record(candidate), "MOBI", 16)) continue
                val h = MobiHeader(db.record(candidate))
                if (h.version >= 8) { base = candidate; header = h; break }
            }
        }
        if (first.encryption != 0 || header.encryption != 0) throw MobiException("this book is encrypted (DRM)")
        val text = Text.unpack(db, header, base)
        val kf8 = header.isKf8
        val firstImage = firstImage(db, header, first, base)
        val charset = header.charset
        val result = if (kf8) {
            val r = Kf8.build(text, header, db, base); r.html to r.toc
        } else {
            val r = Kf7.build(text, MobiIndex.read(db, header.ncxIndex)); r.html to r.toc
        }
        val html = String(result.first.toByteArray(Charsets.ISO_8859_1), charset)
        val meta = Meta(
            title = header.exth.text(Exth.TITLE, charset) ?: first.exth.text(Exth.TITLE, first.charset)
                ?: header.fullName.ifEmpty { first.fullName }.ifEmpty { db.name },
            author = (header.exth.texts(Exth.AUTHOR, charset) + first.exth.texts(Exth.AUTHOR, first.charset)).distinct().joinToString(", "),
            cover = cover(db, firstImage, header.exth.int(Exth.COVER_OFFSET) ?: first.exth.int(Exth.COVER_OFFSET)),
        )
        val resources = Resources { href -> image(db, firstImage, href) }
        return MobiBook(html, meta, resources, kf8, result.second)
    }

    /**
     * The record images count from. In a hybrid file the KF8 header's number may count from the boundary like
     * its other record numbers, or from the start of the file where the shared images sit: the one that lands on
     * a picture or resource wins, the KF7 header's own number is the last resort.
     */
    private fun firstImage(db: PalmDb, header: MobiHeader, first: MobiHeader, base: Int): Int {
        val rel = header.firstImage
        if (rel == Bytes.NONE || rel <= 0) return first.firstImage
        if (base == 0) return rel
        for (candidate in listOf(base + rel, rel)) if (db.has(candidate) && looksLikeResource(db.record(candidate))) return candidate
        return if (db.has(base + rel)) base + rel else rel
    }

    private fun looksLikeResource(r: ByteArray): Boolean =
        isImage(r) || db4(r) in setOf("RESC", "FONT", "CRES", "CONT", "kind")

    private fun db4(r: ByteArray): String = Bytes.ascii(r, 0, 4)

    private fun isImage(r: ByteArray): Boolean {
        if (r.size < 4) return false
        val b0 = r[0].toInt() and 0xFF
        val b1 = r[1].toInt() and 0xFF
        val b2 = r[2].toInt() and 0xFF
        return (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) || (b0 == 0x89 && db4(r).endsWith("PNG")) ||
            db4(r) == "GIF8" || (b0 == 'B'.code && b1 == 'M'.code) || db4(r) == "RIFF"
    }

    private fun cover(db: PalmDb, firstImage: Int, offset: Int?): ByteArray? {
        if (offset == null || firstImage == Bytes.NONE || offset < 0) return null
        val i = firstImage + offset
        if (!db.has(i)) return null
        val r = db.record(i)
        return if (isImage(r)) r else null
    }

    /** "imgN" is the Nth image record (1-based) from the first image record; anything else is not a resource here. */
    private fun image(db: PalmDb, firstImage: Int, href: String): ByteArray? {
        val n = href.removePrefix("img").toIntOrNull() ?: return null
        if (!href.startsWith("img") || n < 1 || firstImage == Bytes.NONE) return null
        val i = firstImage + n - 1
        if (!db.has(i) || db.recordLength(i) < 4) return null
        // Markers that share the tail of the file with the images are not pictures.
        if (db.tag(i) in setOf("FLIS", "FCIS", "FDST", "DATP", "INDX", "RESC", "SRCS", "CMET", "BOUN", "EOF\u0000", "é\u008E\r\n")) return null
        return db.record(i)
    }
}

/**
 * What a MOBI file becomes: one HTML text (KF7 as it is with ids for its offset links and hrefs to them, KF8
 * reassembled and merged into one document with its stylesheets in the head), the title, author and cover,
 * the image records behind "imgN" hrefs, and the contents as (title, element id) pairs when the file has a
 * contents index or a guide, empty otherwise.
 */
class MobiBook(
    val html: String,
    val meta: Meta,
    val resources: Resources,
    val kf8: Boolean,
    val toc: List<Pair<String, String>>,
)
