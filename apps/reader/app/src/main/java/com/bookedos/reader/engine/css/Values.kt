// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.css

import com.bookedos.reader.engine.model.Align

/**
 * Turns declared values into what the layout needs, in em multiples of the reader's type size. Written from the
 * value definitions of CSS 2.1 (section 15.7 font-size and its absolute-size table, 4.3.2 lengths, 15.6 font-weight,
 * 16.2 text-align, 16.1 text-indent). Absolute lengths take the CSS reference of 16px = 12pt = 1em, since the
 * reader, not the file, decides how big an em is on the screen.
 */
object Values {

    /** Em multiple for a font-size value given the parent's multiple; null when unreadable. */
    fun fontSize(value: String, parentEm: Float): Float? {
        val v = value.trim().lowercase()
        when (v) {
            "xx-small" -> return 0.5625f
            "x-small" -> return 0.625f
            "small" -> return 0.8125f
            "medium" -> return 1f
            "large" -> return 1.125f
            "x-large" -> return 1.5f
            "xx-large" -> return 2f
            "xxx-large" -> return 3f
            "smaller" -> return parentEm / 1.2f
            "larger" -> return parentEm * 1.2f
            "inherit" -> return parentEm
        }
        val size = length(v, parentEm, percentOf = parentEm) ?: return null
        return if (size > 0f) size.coerceIn(0.25f, 8f) else null
    }

    /**
     * A length in em. Relative units scale [parentEm] (the current font size); percentages take [percentOf], since
     * text-indent and margins measure against the containing block while font-size measures against the parent.
     */
    fun length(value: String, parentEm: Float, percentOf: Float): Float? {
        val v = value.trim().lowercase()
        if (v == "0" || v == "auto" || v == "none") return 0f
        var end = v.length
        while (end > 0 && (v[end - 1].isLetter() || v[end - 1] == '%')) end--
        val number = v.substring(0, end).toFloatOrNull() ?: return null
        return when (v.substring(end)) {
            "em", "" -> number * parentEm
            "rem" -> number
            "ex" -> number * parentEm * 0.5f
            "%" -> number / 100f * percentOf
            "px" -> number / 16f
            "pt" -> number / 12f
            "pc" -> number
            "in" -> number * 6f
            "cm" -> number * 6f / 2.54f
            "mm" -> number * 6f / 25.4f
            "vw", "vh" -> number / 100f * WIDTH_EM
            else -> null
        }
    }

    /** Bold or not for font-weight, given the parent's weight for `bolder` and `lighter`. */
    fun bold(value: String, parentBold: Boolean): Boolean? = when (val v = value.trim().lowercase()) {
        "bold" -> true
        "normal" -> false
        "bolder" -> true
        "lighter" -> false
        "inherit" -> parentBold
        else -> v.toIntOrNull()?.let { it >= 600 }
    }

    fun italic(value: String): Boolean? = when (value.trim().lowercase()) {
        "italic", "oblique" -> true
        "normal" -> false
        else -> null
    }

    fun align(value: String): Align? = when (value.trim().lowercase()) {
        "left", "start" -> Align.START
        "right", "end" -> Align.END
        "center" -> Align.CENTER
        "justify" -> Align.JUSTIFY
        else -> null
    }

    /** The first family of a font-family list, unquoted; null when there is none. */
    fun family(value: String): String? {
        val first = value.split(',').firstOrNull()?.trim() ?: return null
        val bare = first.trim('"', '\'').trim()
        return if (bare.isEmpty() || bare.equals("inherit", ignoreCase = true)) null else bare
    }

    /** The width a percentage of the containing block is taken against, in em: a book column at reading size. */
    const val WIDTH_EM = 30f
}
