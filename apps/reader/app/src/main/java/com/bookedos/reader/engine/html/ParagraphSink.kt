// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.html

import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.BlockStyle
import com.bookedos.reader.engine.model.Run
import com.bookedos.reader.engine.model.RunStyle
import com.bookedos.reader.engine.model.Target

/** What text does with its white space, after the CSS `white-space` values a book can ask for. */
internal enum class WhiteSpace {
    NORMAL,     // `normal` and `nowrap`: spaces, tabs and newlines fold to one space
    PRE,        // `pre`, `pre-wrap` and the `pre` element: kept as written
    PRE_LINE,   // `pre-line`: spaces and tabs fold, newlines stay line breaks
}

/**
 * Collects the runs of one paragraph as text arrives, folding whitespace the way CSS 2.1 section 16.6.1 describes
 * for `white-space: normal`: runs of spaces, tabs and newlines become one space, a space at the start of the
 * paragraph or right after a forced line break is dropped, and trailing spaces go at the end. In `pre` mode text
 * is kept as written, except that the first newline after the `pre` start tag is dropped (HTML's own rule); in
 * `pre-line` mode spaces fold but newlines stay. Every line break (a `br` or a kept newline) is a line of its own,
 * except one at the very end of the paragraph, which ends the last line and starts none, as in a browser.
 */
internal class ParagraphSink(val style: BlockStyle, private val id: String?, private var dropLeadingNewline: Boolean = false) {

    private class Draft(val style: RunStyle, val link: Target?, val id: String?) { val text = StringBuilder() }

    private val drafts = ArrayList<Draft>()
    private var afterSpace = true

    val hasText: Boolean get() = drafts.any { it.text.isNotEmpty() }
    private val hasIds: Boolean get() = id != null || drafts.any { it.id != null }

    /** The paragraph's own id, then the ids of the anchors in it, in order. */
    val ids: List<String> get() = listOfNotNull(id) + drafts.mapNotNull { it.id }

    fun text(s: String, style: RunStyle, link: Target?, ws: WhiteSpace) {
        if (s.isEmpty()) return
        var t = s
        if (ws != WhiteSpace.NORMAL) {
            t = t.replace("\r\n", "\n").replace('\r', '\n')
            if (dropLeadingNewline && t.startsWith("\n")) t = t.substring(1)
        }
        dropLeadingNewline = false
        var d = draft(style, link)
        if (ws == WhiteSpace.PRE) {
            d.text.append(t)
            afterSpace = false
            return
        }
        for (c in t) {
            if (c == '\n' && ws == WhiteSpace.PRE_LINE) {
                newline(style, link)
                d = drafts.last()
            } else if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C') {
                if (!afterSpace) { d.text.append(' '); afterSpace = true }
            } else { d.text.append(c); afterSpace = false }
        }
    }

    /** An empty run carrying an element id, so a link to that id lands here; text in the same style joins it. */
    fun anchor(id: String, style: RunStyle, link: Target?) { drafts.add(Draft(style, link, id)) }

    /** A `br`: spaces before it go, spaces after it will go. A line break before it stays, so two make an empty line. */
    fun newline(style: RunStyle, link: Target?) {
        trimTrailing()
        draft(style, link).text.append('\n')
        afterSpace = true
    }

    /** Between table cells flattened into one line: an em space, kept out of the whitespace folding. */
    fun separator() {
        if (!hasText) return
        trimTrailing()
        draft(RunStyle.PLAIN, null).text.append(' ')
        afterSpace = true
    }

    fun build(): Block.Paragraph? {
        val lines = hasText   // a paragraph holding only a br is still an empty line, as in a browser
        trimTrailing()
        val last = drafts.lastOrNull { it.text.isNotEmpty() }
        if (last != null && last.text.endsWith('\n')) last.text.setLength(last.text.length - 1)   // the final break starts no line
        trimTrailing()
        if (!lines && !hasIds) return null
        val runs = ArrayList<Run>(drafts.size)
        for (d in drafts) if (d.text.isNotEmpty() || d.id != null) runs.add(Run(d.text.toString(), d.style, d.link, d.id))
        return Block.Paragraph(runs, style, id)
    }

    /** The run to append to: the last one when the style and link match (so `a<b></b>b` stays one run). */
    private fun draft(style: RunStyle, link: Target?): Draft {
        val last = drafts.lastOrNull()
        if (last != null && last.style == style && sameTarget(last.link, link)) return last
        return Draft(style, link, null).also { drafts.add(it) }
    }

    /** Spaces at the end go; a newline is a line break the text asked for, and stays. */
    private fun trimTrailing() {
        while (drafts.isNotEmpty()) {
            val d = drafts.last()
            var end = d.text.length
            while (end > 0 && isSpace(d.text[end - 1])) end--
            d.text.setLength(end)
            if (end > 0) break
            if (d.id != null) break
            drafts.removeAt(drafts.size - 1)
        }
        afterSpace = true
    }

    private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\r' || c == '\u000C'

    companion object {
        fun sameTarget(a: Target?, b: Target?): Boolean = when {
            a == null || b == null -> a == null && b == null
            a is Target.Internal && b is Target.Internal -> a.chapter == b.chapter && a.fragment == b.fragment
            a is Target.External && b is Target.External -> a.url == b.url
            else -> false
        }
    }
}
