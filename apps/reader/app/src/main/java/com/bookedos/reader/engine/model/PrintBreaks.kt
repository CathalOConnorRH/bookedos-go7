// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.model

/**
 * Paragraphs a converter cut where the printed book turned a page, joined again (2026-10-16: "strange breaks" in
 * his Life of Pi, made from a print edition: "... Suddenly I was hit hard" ended one paragraph and "across the face."
 * opened the next, with the print page's anchor, about 150 times in the book).
 *
 * A paragraph is joined to the one before when that one is prose (at least [MIN_PROSE] characters, so the lines of a poem
 * stay apart) and ends inside a sentence (a letter, a digit or a comma), and the next opens with a small letter. Both are
 * plain body paragraphs of the same look: no heading, list marker, preformatted text or hidden one. The paragraph break
 * becomes a space, one character for one in the running text the layout counts, so every place in it (a page's token, a
 * highlight's, the reading place, a contents mark) stays where it was. Ids move with their text. A paragraph the contents
 * point at (its id, an id before its text, or a mark at its start) is never joined: it starts a chapter. Run after
 * [Contents.completed], so the chapters the reader finds in the text are known first.
 */
object PrintBreaks {
    const val MIN_PROSE = 120

    /** [doc] with the cut paragraphs joined; [doc] itself when there are none, or when anything goes wrong. */
    fun joined(doc: Doc): Doc = try { join(doc) } catch (_: Exception) { doc }

    private fun join(doc: Doc): Doc {
        var any = false
        // per chapter: the new blocks and, for each old block index, (new index, characters before it in that new block)
        val chapters = ArrayList<Chapter>(doc.chapters.size)
        val moved = HashMap<Int, Array<IntArray>>()
        val targets = HashSet<String>()
        for (e in doc.toc) e.target?.let { t -> t.fragment?.let { targets.add("${t.chapter}#$it") } }
        val starts = doc.marks.filter { it.char == 0 }.mapTo(HashSet()) { it.chapter to it.block }
        for ((ci, ch) in doc.chapters.withIndex()) {
            val out = ArrayList<Block>(ch.blocks.size)
            val where = Array(ch.blocks.size) { IntArray(2) }
            var changed = false
            for ((bi, b) in ch.blocks.withIndex()) {
                val prev = out.lastOrNull()
                if (b is Block.Paragraph && prev is Block.Paragraph && continues(prev, b) && !starts(ci, bi, b, targets, starts)) {
                    val at = prev.text.length + 1
                    val runs = ArrayList<Run>(prev.runs.size + b.runs.size + 2)
                    runs.addAll(prev.runs)
                    runs.add(Run(" ", b.runs.firstOrNull()?.style ?: RunStyle.PLAIN))
                    b.id?.let { runs.add(Run("", RunStyle.PLAIN, null, it)) }
                    runs.addAll(b.runs)
                    out[out.size - 1] = Block.Paragraph(runs, prev.style.copy(marginBottom = b.style.marginBottom), prev.id)
                    where[bi][0] = out.size - 1; where[bi][1] = at
                    changed = true
                } else {
                    out.add(b); where[bi][0] = out.size - 1; where[bi][1] = 0
                }
            }
            if (changed) { any = true; moved[ci] = where; chapters.add(Chapter(ch.href, out)) } else chapters.add(ch)
        }
        if (!any) return doc
        val marks = doc.marks.map { m -> moved[m.chapter]?.getOrNull(m.block)?.let { Mark(m.id, m.chapter, it[0], it[1] + m.char) } ?: m }
        return Doc(chapters, doc.meta, doc.toc, doc.resources, marks)
    }

    /** Whether a contents entry points at the start of [b], block [bi] of chapter [ci]. */
    private fun starts(ci: Int, bi: Int, b: Block.Paragraph, targets: Set<String>, marks: Set<Pair<Int, Int>>): Boolean {
        if (ci to bi in marks) return true
        if (b.id != null && "$ci#${b.id}" in targets) return true
        for (r in b.runs) { r.id?.let { if ("$ci#$it" in targets) return true }; if (r.text.isNotBlank()) break }
        return false
    }

    private fun continues(a: Block.Paragraph, b: Block.Paragraph): Boolean {
        if (!plain(a) || !plain(b) || a.style.align != b.style.align || a.style.quote != b.style.quote) return false
        val at = a.text.trimEnd()
        if (at.length < MIN_PROSE) return false
        val end = at.last()
        if (!(end.isLetterOrDigit() || end == ',')) return false
        val first = b.text.firstOrNull { !it.isWhitespace() } ?: return false
        return first.isLowerCase()
    }

    private fun plain(p: Block.Paragraph) = p.style.heading == 0 && p.style.bullet == null && !p.style.pre && !p.style.hidden
}
