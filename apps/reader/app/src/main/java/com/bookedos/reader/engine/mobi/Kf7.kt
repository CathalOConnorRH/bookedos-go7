// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

/**
 * The older text form (KF7, "MOBI" version 6 and below): one HTML stream where links name a byte offset in it
 * (filepos=N, per the MOBI page on the MobileRead wiki) and images name a record (recindex=N, counted from the
 * header's first image record). The reader turns each referenced offset into an element id, so the shared HTML
 * parser can resolve "#posN" like any fragment, and each recindex into a resource href "imgN".
 *
 * All positional work happens on a Latin-1 view of the bytes (one char per byte), so offsets stay byte offsets
 * whatever the text encoding; the caller converts the result back to bytes and decodes it properly.
 */
internal object Kf7 {

    class Result(val html: String, val toc: List<Pair<String, String>>)

    private val FILEPOS = Regex("""filepos="?0*(\d+)"?""")
    private val RECINDEX = Regex("""\b(?:hi|low)?recindex="?0*(\d+)"?""")
    private val GUIDE_TOC = Regex("""<reference\s[^>]*type="toc"[^>]*>""", RegexOption.IGNORE_CASE)
    private val TITLE_ATTR = Regex("""title="([^"]*)"""")

    fun build(text: ByteArray, ncx: MobiIndex): Result {
        val latin = String(text, Charsets.ISO_8859_1)
        val marks = ArrayList<Anchors.Mark>()
        for (m in FILEPOS.findAll(latin)) m.groupValues[1].toIntOrNull()?.let { marks.add(Anchors.Mark(it, it)) }
        val toc = ArrayList<Pair<String, String>>()
        for (e in ncx.entries) {
            val pos = e.value(1)?.toInt() ?: continue
            val label = ncx.string(e.value(3))
            if (label.isBlank()) continue
            toc.add(label to Anchors.id(pos))
            marks.add(Anchors.Mark(pos, pos))
        }
        if (toc.isEmpty()) {
            // No contents index: the guide's "toc" reference at least names where the book's own contents page is.
            GUIDE_TOC.find(latin)?.let { ref ->
                val pos = FILEPOS.find(ref.value)?.groupValues?.get(1)?.toIntOrNull()
                if (pos != null) toc.add((TITLE_ATTR.find(ref.value)?.groupValues?.get(1)?.ifBlank { null } ?: "Contents") to Anchors.id(pos))
            }
        }
        var html = Anchors.insert(latin, marks)
        html = FILEPOS.replace(html) { "href=\"#${Anchors.id(it.groupValues[1].toInt())}\"" }
        html = RECINDEX.replace(html) { "src=\"img${it.groupValues[1].toInt()}\"" }
        return Result(html, toc)
    }
}

/** Empty anchors carrying the ids that byte-offset links and contents entries point at. */
internal object Anchors {

    /** [id] is the offset the links name; [at] is where the anchor goes (the same offset, or a local one in KF8). */
    class Mark(val id: Int, val at: Int)

    fun id(pos: Int): String = "pos$pos"

    /**
     * [text] with one anchor per distinct id (a spot both a link and the contents name gets one anchor). Marks
     * are moved to the front of a tag they would otherwise land inside of.
     */
    fun insert(text: String, marks: List<Mark>): String {
        if (marks.isEmpty()) return text
        val placed = marks.distinctBy { it.id }.map { Mark(it.id, settle(text, it.at.coerceIn(0, text.length))) }.sortedBy { it.at }
        val sb = StringBuilder(text.length + placed.size * 24)
        var last = 0
        for (m in placed) {
            sb.append(text, last, m.at)
            sb.append("<a id=\"").append(id(m.id)).append("\"></a>")
            last = m.at
        }
        sb.append(text, last, text.length)
        return sb.toString()
    }

    /**
     * The offset itself when it is at a tag start or in text; the enclosing tag's start when it is inside one.
     * In text, an offset on a UTF-8 continuation byte (0x80 to 0xBF in the byte view) backs up to the character's
     * first byte so the anchor does not split it.
     */
    private fun settle(text: String, at: Int): Int {
        if (at < text.length && text[at] == '<') return at
        var k = at - 1
        val floor = maxOf(0, at - 4096)
        while (k >= floor) {
            when (text[k]) {
                '>' -> break
                '<' -> return k
            }
            k--
        }
        var p = at
        while (p > 0 && p < text.length && text[p].code in 0x80..0xBF) p--
        return p
    }
}
