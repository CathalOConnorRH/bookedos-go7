// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fb2

import com.bookedos.reader.engine.model.Align
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.BlockStyle
import com.bookedos.reader.engine.model.Run
import com.bookedos.reader.engine.model.RunStyle
import com.bookedos.reader.engine.model.Target
import com.bookedos.reader.engine.model.TocEntry

/**
 * The <body> elements of an FB2 file as Blocks, fed by the SAX events in document order. Sections nest, and their
 * titles become headings by depth (and the contents); p, subtitle, v, text-author, table rows and title lines become
 * paragraphs; epigraph, cite and annotation make quotes; empty-line adds a line of space before the next block; and
 * the inline elements push run styles. The whole book is one chapter, so every internal link is Target.Internal(0, id).
 */
internal class BodyBuilder {
    val blocks = ArrayList<Block>()
    val toc = ArrayList<TocEntry>()

    private val stack = ArrayList<String>()
    private var depth = 0                       // nested sections
    private var sections = 0                    // for the ids of sections without one
    private val sectionIds = ArrayList<String>()
    private var pendingId: String? = null       // a section's id, held until its first block
    private var pendingGap = 0f                 // empty-lines, in em, held for the block that follows
    private var quote = 0                       // inside epigraph, cite or annotation
    private var epigraph = 0
    private var poem = 0
    private var stanzas = 0                     // in the current poem
    private var titleFor: String? = null        // what the open <title> belongs to: section, body, poem, stanza
    private val titleText = StringBuilder()
    private var para: Para? = null
    private val styles = ArrayList<RunStyle>().apply { add(RunStyle.PLAIN) }
    private val links = ArrayList<Target?>().apply { add(null) }
    private var afterPara: Block.Image? = null  // an inline picture, shown after its paragraph

    private fun parent() = stack.getOrNull(stack.size - 2)
    private fun heading(level: Int) = level.coerceIn(1, 6)
    private val WS = Regex("\\s+")

    fun start(name: String, id: String?, href: String?, alt: String?) {
        stack.add(name)
        when (name) {
            "section" -> {
                depth++; sections++
                val own = id?.takeIf { it.isNotBlank() } ?: "fb2-section-$sections"
                sectionIds.add(own); pendingId = own
            }
            "title" -> { titleFor = parent(); titleText.setLength(0) }
            "epigraph" -> { quote++; epigraph++ }
            "cite", "annotation" -> quote++
            "poem" -> { poem++; stanzas = 0 }
            "stanza" -> { stanzas++; if (stanzas > 1) pendingGap += 1f }
            "empty-line" -> if (para == null) pendingGap += 1f
            "p", "v", "subtitle", "text-author", "date", "tr" -> { close(); para = Para(blockStyle(name), id) }
            "td", "th" -> para?.let { if (!it.empty) it.append("  ", RunStyle.PLAIN, null) }
            "image" -> image(href, alt, id)
            "strong", "emphasis", "strikethrough", "sup", "sub", "code", "a", "style" -> push(name, href)
        }
        if (name == "th") push(name, null)      // a header cell: its text bold, after the cell separator above
    }

    fun end(name: String) {
        when (name) {
            "section" -> {
                // an empty section keeps its id on an empty block, so a link or contents entry to it still lands
                pendingId?.let { blocks.add(Block.Paragraph(emptyList(), BlockStyle.BODY, it)); pendingId = null }
                depth--
                if (sectionIds.isNotEmpty()) sectionIds.removeAt(sectionIds.size - 1)
            }
            "title" -> {
                close()
                // the title's lines joined by one space, as the contents list shows them
                val text = titleText.toString().split(WS).filter { it.isNotEmpty() }.joinToString(" ")
                if (titleFor == "section" && text.isNotEmpty()) toc.add(TocEntry(text, Target.Internal(0, sectionIds.lastOrNull()), (depth - 1).coerceAtLeast(0)))
                titleFor = null
            }
            "epigraph" -> { quote--; epigraph-- }
            "cite", "annotation" -> quote--
            "poem" -> poem--
            "p", "v", "subtitle", "text-author", "date", "tr" -> close()
            "strong", "emphasis", "strikethrough", "sup", "sub", "code", "a", "style", "th" -> pop()
        }
        if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
    }

    fun text(ch: CharArray, start: Int, length: Int) {
        val s = String(ch, start, length)
        if (para == null) {
            // text where the schema wants a p (a careless writer) is shown all the same, as its own paragraph
            if (s.isBlank()) return
            para = Para(blockStyle(if (titleFor != null) "p" else "loose"), null)
        }
        para!!.append(s, styles.last(), links.last())
        if (titleFor != null) titleText.append(s)
    }

    fun finish() {
        close()
        pendingId?.let { blocks.add(Block.Paragraph(emptyList(), BlockStyle.BODY, it)); pendingId = null }
    }

    // ------------------------------------------------------------------ styles

    private fun push(name: String, href: String?) {
        val s = styles.last()
        styles.add(when (name) {
            "strong", "th" -> s.copy(bold = true)
            "emphasis" -> s.copy(italic = true)
            "strikethrough" -> s.copy(strike = true)
            "sup" -> s.copy(superscript = true)
            "sub" -> s.copy(subscript = true)
            "code" -> s.copy(mono = true)
            else -> s
        })
        links.add(if (name == "a") target(href) ?: links.last() else links.last())
    }

    private fun pop() { if (styles.size > 1) styles.removeAt(styles.size - 1); if (links.size > 1) links.removeAt(links.size - 1) }

    private fun target(href: String?): Target? {
        val h = href?.trim().orEmpty()
        return when {
            h.isEmpty() -> null
            h.startsWith("#") -> Target.Internal(0, h.substring(1).ifEmpty { null })
            else -> Target.External(h)
        }
    }

    /** The block a [name] element opens, in its surroundings: a heading in a title, centered in a poem, a quote in a cite. */
    private fun blockStyle(name: String): BlockStyle {
        val inTitle = titleFor != null
        var b = BlockStyle(quote = quote > 0)
        when {
            inTitle && (titleFor == "section" || titleFor == "body") -> b = b.copy(heading = heading(if (titleFor == "body") 1 else depth))
            inTitle -> b = b.copy(align = Align.CENTER)                                  // a poem's or stanza's title
            name == "subtitle" -> b = b.copy(heading = heading(depth + 1), align = Align.CENTER)
            name == "v" -> b = b.copy(align = Align.CENTER)
            name == "text-author" || name == "date" -> b = b.copy(align = Align.END)
        }
        return b
    }

    /** The run style a paragraph's text starts from: italic in an epigraph, bold in a poem's title, right-aligned author lines italic. */
    private fun baseStyle(name: String): RunStyle {
        var s = RunStyle.PLAIN
        if (epigraph > 0 || name == "text-author") s = s.copy(italic = true)
        if (titleFor != null && titleFor != "section" && titleFor != "body") s = s.copy(bold = true)
        return s
    }

    // ------------------------------------------------------------------ blocks

    private fun image(href: String?, alt: String?, id: String?) {
        val h = href?.trim()?.removePrefix("#").orEmpty()
        if (h.isEmpty()) return
        val img = Block.Image(h, alt.orEmpty(), id = pendingId ?: id, style = BlockStyle(marginTop = pendingGap, align = Align.CENTER))
        if (para != null) { afterPara = img; return }           // inline: shown after its paragraph
        pendingId = null; pendingGap = 0f
        blocks.add(img)
    }

    /** The open paragraph, if any, becomes a block; the section id and any empty-line gap waiting go on it. */
    private fun close() {
        val p = para ?: return
        para = null
        if (titleFor != null) titleText.append(' ')  // a title of several lines reads as one line in the contents
        val runs = p.build()
        val id = pendingId ?: p.id
        if (runs.isEmpty() && id == null) { afterPara?.let { blocks.add(it) }; afterPara = null; return }
        val style = if (pendingGap > 0f) p.style.copy(marginTop = p.style.marginTop + pendingGap) else p.style
        pendingGap = 0f
        // the block carries the section's id; the paragraph's own id, if both, sits on its first run
        val withRunId = if (pendingId != null && p.id != null && runs.isNotEmpty() && runs[0].id == null)
            listOf(Run(runs[0].text, runs[0].style, runs[0].link, p.id)) + runs.drop(1) else runs
        pendingId = null
        blocks.add(Block.Paragraph(withRunId, style, id))
        afterPara?.let { blocks.add(it) }; afterPara = null
    }

    /** One paragraph being filled: whitespace collapses to single spaces, and a style change starts a new run. */
    private inner class Para(val style: BlockStyle, val id: String?) {
        private val runs = ArrayList<Run>()
        private val sb = StringBuilder()
        private var cur: RunStyle = RunStyle.PLAIN
        private var link: Target? = null
        private var endsInSpace = true          // the start of a paragraph swallows leading whitespace
        private val base = baseStyle(stack.lastOrNull().orEmpty())
        val empty: Boolean get() = runs.isEmpty() && sb.isEmpty()

        fun append(chars: String, style: RunStyle, target: Target?) {
            val merged = merge(style)
            if (merged != cur || target !== link) { flush(); cur = merged; link = target }
            chars.forEach { c ->
                // only XML's white space folds: a no-break space (a spacer paragraph, a gap before French punctuation) is text
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') { if (!endsInSpace) { sb.append(' '); endsInSpace = true } }
                else { sb.append(c); endsInSpace = false }
            }
        }

        private fun merge(s: RunStyle) = if (base == RunStyle.PLAIN) s else s.copy(italic = s.italic || base.italic, bold = s.bold || base.bold)

        private fun flush() { if (sb.isNotEmpty()) { runs.add(Run(sb.toString(), cur, link)); sb.setLength(0) } }

        fun build(): List<Run> {
            flush()
            val last = runs.lastOrNull() ?: return emptyList()
            if (!last.text.endsWith(' ')) return runs
            val trimmed = last.text.removeSuffix(" ")   // the one folded space; a no-break space before it stays
            runs.removeAt(runs.size - 1)
            if (trimmed.isNotEmpty()) runs.add(Run(trimmed, last.style, last.link, last.id))
            return runs
        }
    }
}
