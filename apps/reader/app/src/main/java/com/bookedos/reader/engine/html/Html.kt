// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.html

import com.bookedos.reader.engine.css.Css
import com.bookedos.reader.engine.css.Stylesheet
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.Chapter
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Target
import com.bookedos.reader.engine.model.TocEntry

/**
 * The HTML side of the engine: a tolerant parser (HTML Living Standard, tokenization and tree construction, cut
 * down to what books need) and the conversion of a tree plus a stylesheet into the document model's blocks.
 * Format readers (EPUB, MOBI, FB2 wrappers, plain HTML files) all come through here.
 */
object Html {

    /** The tree for [text]. Never throws: broken markup yields the best tree the recovery rules can make. The root is named `#root`. */
    fun parse(text: String): Element = TreeBuilder().build(text)

    /**
     * Blocks for [text] under the cascade of [css] (null: no publisher sheet). With [publisherStyles] false the document's
     * own CSS and `style` attributes are ignored and only the structure (headings, emphasis, lists, quotes, pre) shows.
     * [hrefResolver] turns an `a href` value into a target (null: the link is dropped); [srcResolver] turns an `img src`
     * into the path [com.bookedos.reader.engine.model.Resources] will be asked for.
     */
    fun blocks(
        text: String, css: Stylesheet?, publisherStyles: Boolean,
        hrefResolver: (String) -> Target?, srcResolver: (String) -> String = { it },
    ): List<Block> = blocks(parse(text), css, publisherStyles, hrefResolver, srcResolver)

    /** As [blocks], from a tree already parsed (a format reader reads the head first, then converts the body). */
    fun blocks(
        root: Element, css: Stylesheet?, publisherStyles: Boolean,
        hrefResolver: (String) -> Target?, srcResolver: (String) -> String = { it },
    ): List<Block> = BlockBuilder(css, publisherStyles, hrefResolver, srcResolver).build(root)

    /** The document's `title` element text, or null. */
    fun title(root: Element): String? = root.first("title")?.text()?.takeIf { it.isNotEmpty() }

    /** A stylesheet the document brings along: text of a `style` element, or the href of a `link rel="stylesheet"`. */
    sealed class HeadStyle {
        class Inline(val css: String) : HeadStyle()
        class Linked(val href: String) : HeadStyle()
    }

    /** The document's own stylesheets in source order, wherever they sit (books put `style` in the body too). */
    fun headStyles(root: Element): List<HeadStyle> {
        val out = ArrayList<HeadStyle>()
        fun walk(e: Element) {
            for (child in e.children) if (child is Element) {
                when (child.name) {
                    "style" -> child.children.filterIsInstance<Text>().joinToString("") { it.text }.takeIf { it.isNotBlank() }?.let { out.add(HeadStyle.Inline(it)) }
                    "link" -> {
                        val rel = child.attr("rel")?.lowercase()?.split(' ') ?: emptyList()
                        val href = child.attr("href")?.trim()
                        if ("stylesheet" in rel && !href.isNullOrEmpty()) out.add(HeadStyle.Linked(href))
                    }
                    else -> walk(child)
                }
            }
        }
        walk(root)
        return out
    }

    /**
     * A one-chapter document for a stand-alone HTML file: its `title`, its inline `style` sheets when [publisherStyles],
     * `#fragment` links to itself, other links to the outside world, and a contents list from headings that carry an id.
     */
    fun document(text: String, publisherStyles: Boolean): Doc {
        val root = parse(text)
        var sheet = Stylesheet.EMPTY
        if (publisherStyles) for (s in headStyles(root)) if (s is HeadStyle.Inline) sheet += Css.parse(s.css)
        val blocks = blocks(root, sheet, publisherStyles, hrefResolver = { href ->
            val h = href.trim()
            when {
                h.startsWith("#") -> Target.Internal(0, h.substring(1).takeIf { it.isNotEmpty() })
                hasScheme(h) -> Target.External(h)
                else -> null
            }
        })
        val toc = ArrayList<TocEntry>()
        for (b in blocks) if (b is Block.Paragraph && b.style.heading in 1..3) {
            val id = b.id ?: b.runs.firstOrNull { it.id != null }?.id ?: continue
            val title = b.text.trim()
            if (title.isNotEmpty()) toc.add(TocEntry(title, Target.Internal(0, id), b.style.heading - 1))
        }
        return Doc(listOf(Chapter("", blocks)), Meta(title = title(root) ?: ""), toc)
    }

    /** True for `http:`, `mailto:` and any other URL scheme (RFC 3986 section 3.1: a letter, then letters, digits, plus, dot or hyphen). */
    fun hasScheme(href: String): Boolean {
        val colon = href.indexOf(':')
        if (colon <= 0) return false
        if (!href[0].isLetter()) return false
        for (i in 1 until colon) { val c = href[i]; if (!(c.isLetterOrDigit() || c == '+' || c == '.' || c == '-')) return false }
        return true
    }
}
