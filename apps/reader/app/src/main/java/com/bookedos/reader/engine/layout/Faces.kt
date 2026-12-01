// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.layout

import android.graphics.Typeface
import com.bookedos.reader.data.Typography
import java.io.File

/**
 * The typefaces the layout draws with: the reader's own choice (Typography.font) when one is set, else what a run
 * asks for, mapped onto what this device has. Our own: the platform's serif, sans and mono faces, and the reading
 * fonts the app bundles (BookedFonts.install puts them in the files dir, Typography.bundledDir), by family name.
 * Faces are cached; a face that cannot be loaded falls back to the platform serif so a book always draws.
 */
class Faces(private val t: Typography) {
    private val cache = HashMap<String, Typeface>()

    /** The face for a run: [family] as the book names it (null: none named), [bold], [italic], [mono]. */
    fun of(family: String?, bold: Boolean, italic: Boolean, mono: Boolean): Typeface {
        val b = bold || t.bold
        val chosen = when {
            mono -> "monospace"
            t.font.isNotEmpty() -> t.font                     // the reader's choice wins over the book's
            family == null -> ""
            else -> nearest(family)
        }
        val key = "$chosen|$b|$italic"
        cache[key]?.let { return it }
        val face = load(chosen, b, italic)
        cache[key] = face
        return face
    }

    /** A book's family name onto one of ours: a generic keyword, a bundled name, or the book's serif. */
    private fun nearest(family: String): String {
        val f = family.trim().trim('"', '\'').lowercase()
        Typography.BUNDLED.keys.firstOrNull { it.lowercase() == f }?.let { return it }
        return when {
            "mono" in f || "courier" in f || "consol" in f -> "monospace"
            "sans" in f || "arial" in f || "helvetica" in f || "verdana" in f || "roboto" in f || "calibri" in f -> "sans-serif"
            else -> ""
        }
    }

    private fun load(family: String, bold: Boolean, italic: Boolean): Typeface {
        val style = when { bold && italic -> Typeface.BOLD_ITALIC; bold -> Typeface.BOLD; italic -> Typeface.ITALIC; else -> Typeface.NORMAL }
        val stem = Typography.BUNDLED[family]
        val dir = Typography.bundledDir
        if (stem != null && dir != null) {
            val suffix = when { bold && italic -> "BoldItalic"; bold -> "Bold"; italic -> "Italic"; else -> "Regular" }
            val f = File(dir, "$stem-$suffix.ttf")
            if (f.exists()) try { return Typeface.createFromFile(f) } catch (_: Exception) {}
        }
        val base = when (family) { "sans-serif" -> Typeface.SANS_SERIF; "monospace" -> Typeface.MONOSPACE; else -> Typeface.SERIF }
        return Typeface.create(base, style)
    }
}
