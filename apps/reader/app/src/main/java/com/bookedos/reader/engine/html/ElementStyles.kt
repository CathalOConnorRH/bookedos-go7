// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.html

import com.bookedos.reader.engine.css.Values
import com.bookedos.reader.engine.model.RunStyle

/**
 * The run style an element gives its text: what the element means on its own (the HTML standard's rendering
 * section, 15.3 and 15.4: `b` and `strong` are bold, `i` and `em` italic, `code` monospace, headings bold and
 * larger, `small` smaller) and then what the cascade declares for it. Sizes compound down the tree, as CSS
 * computes `em` and `%` against the parent's font size.
 */
internal object ElementStyles {

    /** The standard's heading sizes, h1 to h6, as em multiples of the parent's size. */
    private val HEADING_SIZES = floatArrayOf(2f, 1.5f, 1.17f, 1f, 0.83f, 0.67f)

    fun headingLevel(tag: String): Int =
        if (tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6') tag[1] - '0' else 0

    /**
     * With [publisherStyles] on, headings carry the standard's size and weight (so the layout sees a size on the runs,
     * as the model asks); off, headings stay plain and the layout picks their look from [com.bookedos.reader.engine.model.BlockStyle.heading].
     */
    fun run(tag: String, decl: Map<String, String>, parent: RunStyle, publisherStyles: Boolean): RunStyle {
        var bold = parent.bold
        var italic = parent.italic
        var underline = parent.underline
        var strike = parent.strike
        var mono = parent.mono
        var size = parent.size
        var superscript = parent.superscript
        var subscript = parent.subscript
        var smallCaps = parent.smallCaps
        var family = parent.family

        when (tag) {
            "b", "strong", "th" -> bold = true
            "i", "em", "cite", "dfn", "var", "address" -> italic = true
            "u", "ins" -> underline = true
            "s", "strike", "del" -> strike = true
            "code", "tt", "kbd", "samp", "pre" -> mono = true
            "sup" -> superscript = true
            "sub" -> subscript = true
            "small" -> size *= 0.83f
            "big" -> size *= 1.2f
            else -> {
                val level = headingLevel(tag)
                if (level > 0 && publisherStyles) { bold = true; size = parent.size * HEADING_SIZES[level - 1] }
            }
        }

        decl["font-weight"]?.let { v -> Values.bold(v, parent.bold)?.let { bold = it } }
        decl["font-style"]?.let { v -> Values.italic(v)?.let { italic = it } }
        decl["font-size"]?.let { v -> Values.fontSize(v, parent.size)?.let { size = it } }
        decl["font-family"]?.let { v ->
            Values.family(v)?.let { f ->
                family = f
                val generic = f.lowercase()
                if (generic == "monospace" || generic == "courier" || generic == "courier new") mono = true
            }
        }
        (decl["text-decoration"] ?: decl["text-decoration-line"])?.let { v ->
            val words = v.lowercase().split(' ', '\t').filter { it.isNotEmpty() }
            if ("none" in words) { underline = false; strike = false }
            if ("underline" in words) underline = true
            if ("line-through" in words) strike = true
        }
        (decl["font-variant"] ?: decl["font-variant-caps"])?.let { v ->
            when (v.trim().lowercase()) { "small-caps", "all-small-caps" -> smallCaps = true; "normal", "none" -> smallCaps = false }
        }
        decl["vertical-align"]?.let { v ->
            when (v.trim().lowercase()) {
                "super" -> { superscript = true; subscript = false }
                "sub" -> { subscript = true; superscript = false }
                "baseline" -> { superscript = false; subscript = false }
            }
        }

        val style = RunStyle(bold, italic, underline, strike, mono, size, superscript, subscript, smallCaps, family)
        return if (style == RunStyle.PLAIN) RunStyle.PLAIN else style
    }
}
