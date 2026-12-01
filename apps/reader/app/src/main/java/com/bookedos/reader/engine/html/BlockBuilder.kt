// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.html

import com.bookedos.reader.engine.css.ElementRef
import com.bookedos.reader.engine.css.Stylesheet
import com.bookedos.reader.engine.css.Values
import com.bookedos.reader.engine.model.Align
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.BlockStyle
import com.bookedos.reader.engine.model.Run
import com.bookedos.reader.engine.model.RunStyle
import com.bookedos.reader.engine.model.Target
import kotlin.math.max

/**
 * Walks an element tree and emits the model's blocks. Block-level elements (the HTML standard's flow content that
 * renders as blocks: paragraphs, headings, lists, quotes, tables, `pre`, `hr`, `img`) become paragraphs, rules,
 * images and page breaks; inline elements become styled runs inside the paragraph that is open, and text that sits
 * directly in a block container opens an anonymous paragraph, as CSS 2.1 section 9.2.1.1 describes.
 *
 * Element ids are never lost: a block element's id goes on the first block it produces, an inline element's id on
 * an empty run where its text begins, and an id whose element produced nothing waits for the next block.
 */
internal class BlockBuilder(
    sheet: Stylesheet?, private val publisherStyles: Boolean,
    private val hrefResolver: (String) -> Target?, private val srcResolver: (String) -> String,
) {
    private val sheet = sheet ?: Stylesheet.EMPTY
    private val out = ArrayList<Block>()
    private var sink: ParagraphSink? = null
    private val pendingIds = ArrayList<String>()
    private var pendingTop = 0f      // a container's top margin, collapsed into the first block inside it
    private var pendingBullet: String? = null   // a list item's marker, waiting for the first paragraph inside the item

    private class ListState(val ordered: Boolean, var next: Int, val kind: Char)

    /** [pre] is the `pre` element's look (monospace, not justified), [ws] how text keeps its white space, [markers] false under `list-style-type: none`. */
    private class Frame(
        val run: RunStyle, val link: Target?, val align: Align?, val indent: Float, val quote: Boolean, val pre: Boolean, val ws: WhiteSpace,
        val markers: Boolean, val anonymous: BlockStyle, val chain: List<ElementRef>, val list: ListState?, val inParagraph: Boolean,
    )

    private enum class Kind { CONTAINER, PARAGRAPH, CELL, RULE, IMAGE, BREAK, INLINE }

    fun build(root: Element): List<Block> {
        walkChildren(root, Frame(RunStyle.PLAIN, null, null, 0f, false, false, WhiteSpace.NORMAL, true, BlockStyle.BODY, emptyList(), null, false))
        flush()
        if (pendingIds.isNotEmpty()) placeholder(pendingIds.toList())
        return out
    }

    private fun walkChildren(e: Element, frame: Frame) {
        for (child in e.children) when (child) {
            is Text -> text(child.text, frame)
            is Element -> element(child, frame)
        }
    }

    private fun text(s: String, frame: Frame) {
        if (sink == null) {
            // the newline between two paragraphs is not content, unless white space is kept; a no-break space is content
            if (frame.ws == WhiteSpace.NORMAL && s.all { it in TreeBuilder.SPACES }) return
            openSink(frame.anonymous, null, false)
        }
        sink!!.text(s, frame.run, frame.link, frame.ws)
    }

    private fun element(el: Element, parent: Frame) {
        val name = el.name
        if (name in SKIPPED) return
        if (name == "svg") { svgImage(el, parent); return }
        // the MOBI page mark is the book's structure, not the publisher's styling: it breaks the page with those styles off too
        if (name == PAGE_MARK) { pageBreak(); el.anchor?.let { pendingIds.add(it) }; return }

        val ref = ElementRef(name, el.id, el.classes)
        val decl: Map<String, String> = if (publisherStyles) sheet.resolve(ref, parent.chain, el.attr("style")) else emptyMap()
        val id = el.anchor
        val display = decl["display"]?.trim()?.lowercase()
        if (display == "none") { hidden(id, parent); return }

        val run = ElementStyles.run(name, decl, parent.run, publisherStyles)
        val align = decl["text-align"]?.let(Values::align)
            ?: (if (publisherStyles) el.attr("align")?.let(Values::align) else null)
            ?: (if (name == "center") Align.CENTER else null)
            ?: parent.align
        val indent = decl["text-indent"]?.let { Values.length(it, run.size, Values.WIDTH_EM) } ?: parent.indent
        val marginTop = margin(decl["margin-top"], run.size)
        val marginBottom = margin(decl["margin-bottom"], run.size)
        val breakBefore = decl["page-break-before"]?.trim().equals("always", ignoreCase = true)
        val breakAfter = decl["page-break-after"]?.trim().equals("always", ignoreCase = true)
        val link = if (name == "a") el.attr("href")?.let { hrefResolver(it) } ?: parent.link else parent.link
        val quote = parent.quote || name == "blockquote"
        val pre = parent.pre || name == "pre"
        // white-space is inherited; the `pre` element's own value is `pre` (the standard's rendering section) unless the book says otherwise
        val ws = when (decl["white-space"]?.trim()?.lowercase()) {
            "normal", "nowrap" -> WhiteSpace.NORMAL
            "pre", "pre-wrap", "break-spaces" -> WhiteSpace.PRE
            "pre-line" -> WhiteSpace.PRE_LINE
            "inherit" -> parent.ws
            else -> if (name == "pre") WhiteSpace.PRE else parent.ws
        }
        // list-style-type is inherited too, but the standard's own sheet gives every list a type of its own; "none" takes
        // the marker away while the numbering still counts the item
        val markers = when (val type = decl["list-style-type"]?.trim()?.lowercase()) {
            "inherit" -> parent.markers
            null -> name in LISTS || parent.markers
            else -> type != "none"
        }
        val chain = ArrayList<ElementRef>(parent.chain.size + 1).also { it.add(ref); it.addAll(parent.chain) }

        var kind = kindOf(name)
        if (display == "block" && kind == Kind.INLINE) kind = Kind.PARAGRAPH
        if (display == "inline" && (kind == Kind.PARAGRAPH || kind == Kind.CONTAINER)) kind = Kind.INLINE

        when (kind) {
            Kind.CONTAINER -> {
                endBeforeBlock()
                if (breakBefore) pageBreak()
                id?.let { pendingIds.add(it) }
                pendingTop = max(pendingTop, marginTop)
                val list = when (name) {
                    "ol" -> ListState(true, el.attr("start")?.trim()?.toIntOrNull() ?: 1, el.attr("type")?.trim()?.firstOrNull() ?: '1')
                    "ul", "menu", "dir" -> ListState(false, 1, '.')
                    else -> parent.list
                }
                val anonymous = BlockStyle(align = align, indent = indent, quote = quote, pre = pre)
                val mark = out.size
                walkChildren(el, Frame(run, link, align, indent, quote, pre, ws, markers, anonymous, chain, list, false))
                flush()
                if (marginBottom > 0f && out.size > mark) bumpBottom(marginBottom)
                if (breakAfter) pageBreak()
            }
            Kind.PARAGRAPH -> {
                endBeforeBlock()
                if (breakBefore) pageBreak()
                val bullet = if (name == "li") bullet(parent.list, el).takeIf { markers } else null
                val style = BlockStyle(align, indent, max(marginTop, pendingTop), marginBottom, ElementStyles.headingLevel(name), pre, bullet, quote)
                pendingTop = 0f
                openSink(style, id, name == "pre")
                val anonymous = style.copy(marginTop = 0f, marginBottom = 0f, bullet = null)
                walkChildren(el, Frame(run, link, align, indent, quote, pre, ws, markers, anonymous, chain, parent.list, true))
                flush()
                pendingBullet = null   // a marker no paragraph inside took (an item holding only a picture) ends with its item
                if (breakAfter) pageBreak()
            }
            Kind.CELL -> {
                val open = sink
                if (open == null) openSink(parent.anonymous, id, false) else {
                    open.separator()
                    id?.let { open.anchor(it, run, link) }
                }
                walkChildren(el, Frame(run, link, align, indent, quote, pre, ws, markers, parent.anonymous, chain, parent.list, true))
            }
            Kind.RULE -> {
                flush()
                if (breakBefore) pageBreak()
                out.add(Block.Rule(blockId(id)))
                if (breakAfter) pageBreak()
            }
            Kind.IMAGE -> image(el, parent, run, link, align, marginTop, marginBottom, breakBefore, breakAfter)
            Kind.BREAK -> sink?.newline(run, link)
            Kind.INLINE -> {
                if (id != null) { val open = sink; if (open != null) open.anchor(id, run, link) else pendingIds.add(id) }
                walkChildren(el, Frame(run, link, align, indent, quote, pre, ws, markers, parent.anonymous, chain, parent.list, parent.inParagraph))
            }
        }
    }

    /**
     * An image is its own block. The one exception is a decorated initial (an `img` with a one- or two-letter alt inside a
     * paragraph, as illustrated editions set their drop caps): that becomes its letters, so the word stays whole.
     */
    private fun image(el: Element, parent: Frame, run: RunStyle, link: Target?, align: Align?, marginTop: Float, marginBottom: Float, breakBefore: Boolean, breakAfter: Boolean) {
        val src = (el.attr("src") ?: el.attr("xlink:href") ?: el.attr("href"))?.trim()
        val alt = el.attr("alt")?.trim() ?: ""
        if (parent.inParagraph && alt.length in 1..2 && alt.all { it.isLetterOrDigit() }) {
            if (sink == null) openSink(parent.anonymous, null, false)
            el.id?.let { sink!!.anchor(it, run, link) }
            sink!!.text(alt, run, link, WhiteSpace.NORMAL)
            return
        }
        if (src.isNullOrEmpty()) return
        flush()
        if (breakBefore) pageBreak()
        val style = BlockStyle(align = align, marginTop = max(marginTop, pendingTop), marginBottom = marginBottom, quote = parent.quote)
        pendingTop = 0f
        out.add(Block.Image(srcResolver(src), alt, px(el.attr("width")), px(el.attr("height")), blockId(el.id), style))
        if (breakAfter) pageBreak()
    }

    /** An `svg` wrapper around one `image` (how covers are often placed) shows that picture; other vector art is skipped. */
    private fun svgImage(el: Element, parent: Frame) {
        val picture = el.first("image") ?: return
        val src = (picture.attr("xlink:href") ?: picture.attr("href"))?.trim()
        if (src.isNullOrEmpty()) return
        flush()
        out.add(Block.Image(srcResolver(src), "", px(picture.attr("width")), px(picture.attr("height")), blockId(el.id ?: picture.id), BlockStyle(align = parent.align)))
    }

    /** A new paragraph takes the ids waiting for a block, and a list item's marker waiting for its first paragraph. */
    private fun openSink(style: BlockStyle, ownId: String?, pre: Boolean) {
        val ids = ArrayList(pendingIds)
        ownId?.let { ids.add(it) }
        pendingIds.clear()
        val waiting = pendingBullet
        pendingBullet = null
        val s = ParagraphSink(if (waiting != null && style.bullet == null) style.copy(bullet = waiting) else style, ids.firstOrNull(), pre)
        for (extra in ids.drop(1)) s.anchor(extra, RunStyle.PLAIN, null)
        sink = s
    }

    private fun flush() {
        sink?.build()?.let { out.add(it) }
        sink = null
    }

    /**
     * Ends the open paragraph because a paragraph, a container or a page mark starts inside it. A paragraph with no
     * text yet (an `li` or `dd` whose content is a `p` or a `div`) is not a block of its own: its ids, its list marker
     * and its top margin go to what comes next inside it, so the number stands before the note it numbers instead of
     * alone on a line above it. A picture or a rule starting inside ends it with [flush] instead: the empty paragraph
     * keeps the ids above the picture (a heading that is an illustration), where a contents link to them must land.
     */
    private fun endBeforeBlock() {
        val open = sink ?: return
        if (open.hasText) { flush(); return }
        sink = null
        pendingIds.addAll(open.ids)
        open.style.bullet?.let { pendingBullet = it }
        pendingTop = max(pendingTop, open.style.marginTop)
    }

    private fun pageBreak() {
        endBeforeBlock()
        if (out.isEmpty() || out.last() is Block.PageBreak) return   // a chapter starts on a fresh page anyway; two breaks are one
        out.add(Block.PageBreak())
    }

    /** The id for a block that is not a paragraph: its own, else the oldest one waiting. */
    private fun blockId(own: String?): String? {
        if (own != null) return own
        return if (pendingIds.isEmpty()) null else pendingIds.removeAt(0)
    }

    /**
     * A `display: none` element shows nothing, but a link to its id must still land somewhere. Inside an open paragraph
     * that is an anchor where the element stood (it makes no box, so the paragraph goes on unbroken, as a page number
     * hidden mid-sentence must); between blocks it is an empty hidden paragraph.
     */
    private fun hidden(id: String?, parent: Frame) {
        val open = sink
        if (open != null) { id?.let { open.anchor(it, parent.run, parent.link) }; return }
        val ids = ArrayList(pendingIds)
        id?.let { ids.add(it) }
        if (ids.isEmpty()) return
        pendingIds.clear()
        placeholder(ids)
    }

    private fun placeholder(ids: List<String>) {
        out.add(Block.Paragraph(ids.drop(1).map { Run("", RunStyle.PLAIN, null, it) }, BlockStyle(hidden = true), ids[0]))
        pendingIds.clear()
    }

    /** A container's bottom margin collapses into the last block it produced. */
    private fun bumpBottom(margin: Float) {
        when (val last = out.last()) {
            is Block.Paragraph -> if (last.style.marginBottom < margin) out[out.size - 1] = Block.Paragraph(last.runs, last.style.copy(marginBottom = margin), last.id)
            is Block.Image -> if (last.style.marginBottom < margin) out[out.size - 1] = Block.Image(last.href, last.alt, last.width, last.height, last.id, last.style.copy(marginBottom = margin))
            else -> {}
        }
    }

    private fun margin(value: String?, em: Float): Float {
        if (value == null) return 0f
        val v = Values.length(value, em, Values.WIDTH_EM) ?: return 0f
        return v.coerceIn(0f, 8f)   // negative margins pull blocks over each other; the layout cannot, so they are treated as none
    }

    private fun bullet(list: ListState?, el: Element): String {
        if (list == null || !list.ordered) return "•"
        val n = el.attr("value")?.trim()?.toIntOrNull() ?: list.next
        list.next = n + 1
        return when (list.kind) {
            'a' -> letter(n).lowercase() + "."
            'A' -> letter(n) + "."
            'i' -> roman(n).lowercase() + "."
            'I' -> roman(n) + "."
            else -> "$n."
        }
    }

    private fun letter(n: Int): String = if (n in 1..26) ('A' + n - 1).toString() else n.toString()

    private fun roman(n: Int): String {
        if (n !in 1..3999) return n.toString()
        val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val marks = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        val sb = StringBuilder()
        var left = n
        for (i in values.indices) while (left >= values[i]) { sb.append(marks[i]); left -= values[i] }
        return sb.toString()
    }

    private fun px(value: String?): Int {
        val v = value?.trim()?.lowercase() ?: return 0
        if (v.endsWith("%")) return 0
        return v.removeSuffix("px").trim().toFloatOrNull()?.toInt()?.coerceAtLeast(0) ?: 0
    }

    private fun kindOf(name: String): Kind = when (name) {
        in CONTAINERS -> Kind.CONTAINER
        in PARAGRAPHS -> Kind.PARAGRAPH
        "td", "th" -> Kind.CELL
        "hr" -> Kind.RULE
        "img" -> Kind.IMAGE
        "br" -> Kind.BREAK
        else -> Kind.INLINE
    }

    companion object {
        /** The page mark of MOBI text and of HTML written for Kindle conversion. */
        const val PAGE_MARK = "mbp:pagebreak"
        val LISTS = setOf("ul", "ol", "menu", "dir")
        val SKIPPED = setOf("script", "style", "head", "title", "meta", "link", "base", "template", "noscript", "iframe", "object", "audio", "video")
        val CONTAINERS = setOf("html", "body", "div", "section", "article", "aside", "header", "footer", "main", "nav", "figure", "center",
            "dl", "details", "dialog", "form", "fieldset", "table", "thead", "tbody", "tfoot", "colgroup", "ul", "ol", "menu", "dir", "blockquote", "hgroup")
        val PARAGRAPHS = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "dd", "dt", "figcaption", "caption", "pre", "address", "summary", "tr", "legend")
    }
}
