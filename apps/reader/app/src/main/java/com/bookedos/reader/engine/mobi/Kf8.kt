// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

/**
 * The KF8 text form (AZW3, "MOBI" version 8), as Amazon's format is described publicly: the text is cut into
 * flows by the FDST record (flow 0 is the XHTML, the rest are stylesheets and the like); flow 0 is a run of
 * skeletons (the SKEL index: where each one starts, how long it is, how many fragments it takes) each followed
 * by its fragments (the FRAG index: the position the fragment is inserted at, its skeleton, its own start relative
 * to the skeleton's end, its length). Reassembling puts every fragment back into its skeleton at its insert
 * position, which is counted in the reassembled stream. Links are "kindle:pos:fid:FFFF:off:OOOOOOOOOO" in base 32
 * (digits then A to V): fragment FFFF's insert position plus the offset, again in the reassembled stream. Images
 * are "kindle:embed:NNNN", the Nth resource record; stylesheets are "kindle:flow:NNNN", the Nth flow.
 *
 * Every skeleton is a whole XHTML document, so the output merges them: one head with the stylesheets, one body
 * holding each skeleton's body as a div, page breaks between them, the same way the KF7 text marks its breaks.
 * Positional work happens on a Latin-1 view of the bytes so offsets stay byte offsets.
 */
internal object Kf8 {

    class Result(val html: String, val toc: List<Pair<String, String>>)

    private class Skeleton(val start: Int, val length: Int) { var built: String = ""; var rebuiltLength = length }
    private class Fragment(val insertPos: Int, val skeleton: Int, val relStart: Int, val length: Int)

    private val POS_LINK = Regex("""kindle:pos:fid:([0-9A-Va-v]{4}):off:([0-9A-Va-v]{10})""")
    private val EMBED = Regex("""kindle:embed:([0-9A-Va-v]{4})(?:\?[^"')\s]*)?""")
    private val FLOW_LINK = Regex("""<link\b[^>]*kindle:flow:([0-9A-Va-v]{4})[^>]*>""", RegexOption.IGNORE_CASE)
    private val FLOW_IMPORT = Regex("""@import\s+(?:url\()?\s*["']?kindle:flow:([0-9A-Va-v]{4})[^;]*;""")
    private val STYLE = Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HEAD = Regex("""<head\b[^>]*>(.*?)</head>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val BODY_OPEN = Regex("""<body\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val BODY_CLOSE = Regex("""</body\s*>""", RegexOption.IGNORE_CASE)

    fun build(raw: ByteArray, header: MobiHeader, db: PalmDb, base: Int): Result {
        val latin = String(raw, Charsets.ISO_8859_1)
        val flows = flows(db, header, base, latin)
        val text = flows[0]
        val skeletons = skeletons(MobiIndex.read(db, base + header.skelIndex), text.length)
        val fragments = fragments(MobiIndex.read(db, base + header.fragIndex), skeletons)
        rebuild(text, skeletons, fragments)

        // Every position a link or the contents names, in reassembled-stream terms, before anything moves.
        val targets = LinkedHashSet<Int>()
        for (m in POS_LINK.findAll(text)) resolve(m, fragments)?.let { targets.add(it) }
        val toc = contents(MobiIndex.read(db, base + header.ncxIndex), fragments)
        for ((_, id) in toc) id.removePrefix("pos").toIntOrNull()?.let { targets.add(it) }

        val styles = LinkedHashMap<String, String>()
        val bodies = ArrayList<String>()
        for (s in skeletons) {
            val local = targets.filter { it >= s.start && it < s.start + s.rebuiltLength }.map { Anchors.Mark(it, it - s.start) }
            bodies.add(body(s, local, flows, styles))
        }
        val sb = StringBuilder(text.length + 4096)
        sb.append("<html><head><meta charset=\"utf-8\"/>")
        for ((key, css) in styles) sb.append("<style type=\"text/css\" data-flow=\"").append(key).append("\">\n").append(css).append("\n</style>")
        sb.append("</head><body>")
        for ((i, b) in bodies.withIndex()) {
            if (i > 0) sb.append("<mbp:pagebreak/>")
            sb.append(b)
        }
        sb.append("</body></html>")
        var html = POS_LINK.replace(sb) { m -> resolve(m, fragments)?.let { "#" + Anchors.id(it) } ?: "#" }
        html = EMBED.replace(html) { m -> base32(m.groupValues[1])?.let { "img$it" } ?: "" }
        return Result(html, toc)
    }

    /** The flows as strings; without a usable FDST record the whole text is the one flow. */
    private fun flows(db: PalmDb, header: MobiHeader, base: Int, latin: String): List<String> {
        val at = if (header.fdstIndex == Bytes.NONE) Bytes.NONE else base + header.fdstIndex
        if (at == Bytes.NONE || !db.has(at) || db.tag(at) != "FDST") return listOf(latin)
        val rec = db.record(at)
        val count = Bytes.index(rec, 8)
        if (count <= 0 || 12 + 8 * count > rec.size) return listOf(latin)
        val out = ArrayList<String>(count)
        for (i in 0 until count) {
            val start = Bytes.index(rec, 12 + 8 * i).coerceIn(0, latin.length)
            val end = Bytes.index(rec, 16 + 8 * i).coerceIn(start, latin.length)
            out.add(latin.substring(start, end))
        }
        return out
    }

    private fun skeletons(index: MobiIndex, textLength: Int): List<Skeleton> {
        val out = ArrayList<Skeleton>()
        for (e in index.entries) {
            val start = e.value(6, 0)?.toInt() ?: continue
            val length = e.value(6, 1)?.toInt() ?: continue
            if (start < 0 || length < 0 || start > textLength) continue
            out.add(Skeleton(start, minOf(length, textLength - start)))
        }
        // No skeleton index: the flow is one plain document (a KF8 file made without fragmenting).
        if (out.isEmpty()) out.add(Skeleton(0, textLength))
        return out
    }

    private fun fragments(index: MobiIndex, skeletons: List<Skeleton>): List<Fragment> {
        val out = ArrayList<Fragment>()
        for (e in index.entries) {
            val insert = e.label.trim().toIntOrNull() ?: continue
            val relStart = e.value(6, 0)?.toInt() ?: continue
            val length = e.value(6, 1)?.toInt() ?: continue
            // The skeleton number is tag 3; when it is missing, the fragment belongs to the last skeleton starting at or before it.
            val skel = e.value(3)?.toInt() ?: skeletons.indexOfLast { it.start <= insert }.coerceAtLeast(0)
            if (skel !in skeletons.indices || length < 0 || relStart < 0) continue
            out.add(Fragment(insert, skel, relStart, length))
        }
        return out
    }

    private fun rebuild(text: String, skeletons: List<Skeleton>, fragments: List<Fragment>) {
        for ((i, s) in skeletons.withIndex()) {
            val built = StringBuilder(s.length + 1024).append(text, s.start, s.start + s.length)
            val block = s.start + s.length
            for (f in fragments) {
                if (f.skeleton != i) continue
                val from = (block + f.relStart).coerceIn(0, text.length)
                val to = (from + f.length).coerceIn(from, text.length)
                built.insert((f.insertPos - s.start).coerceIn(0, built.length), text, from, to)
            }
            s.built = built.toString()
            s.rebuiltLength = s.built.length
        }
    }

    /** A link's position in the reassembled stream, or null when it names a fragment the file does not have. */
    private fun resolve(m: MatchResult, fragments: List<Fragment>): Int? {
        val fid = base32(m.groupValues[1]) ?: return null
        val off = base32(m.groupValues[2]) ?: return null
        if (fragments.isEmpty()) return off
        val f = fragments.getOrNull(fid) ?: return null
        return f.insertPos + off
    }

    /** The KF8 contents index: tag 3 the label, tag 6 the (fragment, offset) pair, tag 1 a plain position. */
    private fun contents(index: MobiIndex, fragments: List<Fragment>): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for (e in index.entries) {
            val label = index.string(e.value(3))
            if (label.isBlank()) continue
            val fid = e.value(6, 0)?.toInt()
            val off = e.value(6, 1)?.toInt()
            val pos = when {
                fid != null && off != null && fragments.getOrNull(fid) != null -> fragments[fid].insertPos + off
                fid != null && off != null && fragments.isEmpty() -> off
                else -> e.value(1)?.toInt()
            } ?: continue
            out.add(label to Anchors.id(pos))
        }
        return out
    }

    /** One skeleton's body as a div, its anchors placed, its stylesheets collected into [styles] by flow. */
    private fun body(s: Skeleton, marks: List<Anchors.Mark>, flows: List<String>, styles: MutableMap<String, String>): String {
        val doc = s.built
        HEAD.find(doc)?.groupValues?.get(1)?.let { head ->
            for (m in FLOW_LINK.findAll(head)) {
                val n = base32(m.groupValues[1]) ?: continue
                val css = flows.getOrNull(n) ?: continue
                styles.getOrPut("flow$n") { inlineImports(css, flows) }
            }
            for (m in STYLE.findAll(head)) styles.getOrPut("inline${m.value.hashCode()}") { m.value.substringAfter('>').substringBeforeLast('<') }
        }
        val open = BODY_OPEN.find(doc)
        val innerStart = open?.range?.let { it.last + 1 } ?: 0
        val innerEnd = BODY_CLOSE.findAll(doc).lastOrNull()?.range?.first?.takeIf { it >= innerStart } ?: doc.length
        // A position in the head (a link to the file itself) is moved to where the body's content begins.
        val placed = marks.map { Anchors.Mark(it.id, it.at.coerceIn(innerStart, innerEnd)) }
        val inner = Anchors.insert(doc.substring(innerStart, innerEnd), placed.map { Anchors.Mark(it.id, it.at - innerStart) })
        val attrs = open?.groupValues?.get(1)?.trim().orEmpty()
        return "<div" + (if (attrs.isEmpty()) "" else " $attrs") + ">" + inner + "</div>"
    }

    /** An @import of another flow is replaced by that flow's text, one level deep (imports rarely nest). */
    private fun inlineImports(css: String, flows: List<String>): String =
        FLOW_IMPORT.replace(css) { m -> base32(m.groupValues[1])?.let { flows.getOrNull(it) } ?: "" }

    /** Amazon's base 32: digits 0 to 9 then letters A to V, most significant first. */
    fun base32(s: String): Int? {
        var v = 0L
        for (c in s) {
            val d = when (c) {
                in '0'..'9' -> c - '0'
                in 'A'..'V' -> c - 'A' + 10
                in 'a'..'v' -> c - 'a' + 10
                else -> return null
            }
            v = v * 32 + d
            if (v > Int.MAX_VALUE) return null
        }
        return v.toInt()
    }
}
