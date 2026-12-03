// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.data

import org.json.JSONObject

/**
 * Typography for reflowable books. Global defaults live in preferences; a book may carry its own copy
 * (books.typography, JSON). Values are what the engine's layout honours.
 */
data class Typography(
    /** em size in points, the layout's unit */
    var fontSize: Float = 11f,
    /** "" keeps the book's fonts; otherwise a family name the engine resolves to a face it has */
    var font: String = "",
    var bold: Boolean = false,
    var lineHeight: Float = 1.35f,
    var paragraphSpacing: Float = 0.6f,
    /** page margins, points */
    var marginH: Float = 34f,
    var marginV: Float = 30f,
    /** "" leaves the book's alignment; "left" or "justify" force it */
    var align: String = "",
    var hyphenate: Boolean = true,
    /** false ignores the publisher's stylesheet entirely */
    var publisherStyles: Boolean = true,
) {
    fun toJson(): String = JSONObject().put("fontSize", fontSize).put("font", font).put("bold", bold)
        .put("lineHeight", lineHeight).put("paragraphSpacing", paragraphSpacing).put("marginH", marginH)
        .put("marginV", marginV).put("align", align).put("hyphenate", hyphenate).put("publisherStyles", publisherStyles).toString()

    /** The reader's stylesheet, as a text: part of the layout key, and what the previous engine applied on top of the book's own. */
    fun css(): String {
        val sb = StringBuilder()
        sb.append(fontFaces(font))
        sb.append("@page { margin: ${marginV}pt ${marginH}pt; }\n")
        sb.append("body, p, div, li, td, th, blockquote { ")
        if (font.isNotEmpty()) sb.append("font-family: \"$font\", serif !important; ")
        sb.append("line-height: $lineHeight !important; ")
        if (align.isNotEmpty()) sb.append("text-align: $align !important; ")
        if (bold) sb.append("font-weight: bold !important; ")
        sb.append("}\n")
        sb.append("p { margin-top: 0; margin-bottom: ${paragraphSpacing}em; }\n")
        // the panel is monochrome: nothing in a book may be lighter than the ink
        sb.append("body, p, span, div, a, li, h1, h2, h3, h4, h5, h6 { color: #000 !important; background: transparent !important; }\n")
        sb.append("a { text-decoration: underline; }\n")
        return sb.toString()
    }

    companion object {
        /**
         * The reading fonts, as the family name the engine is given and the name shown. The first four are the
         * device's own (the generic families); the rest are bundled with
         * the app (assets/fonts/reading, SIL Open Font License) and reach the engine through @font-face rules in the
         * stylesheet, by absolute path (the engine reads a font-face source from the file system when the path is
         * absolute; a file:// URL it does not; measured with the same engine on the Mac, 2026-09-26).
         */
        val FONTS = listOf("" to "Book's own", "serif" to "Serif", "sans-serif" to "Sans", "monospace" to "Mono",
            "Literata" to "Literata", "Source Serif 4" to "Source Serif", "Merriweather" to "Merriweather", "Atkinson Hyperlegible" to "Atkinson")

        /** A line under a font's name in the picker: what it is on this reader. */
        fun hint(family: String): String = when (family) {
            "" -> "What the book asks for; a book that names no font gets Serif"
            "serif" -> "The device's serif face"
            "sans-serif" -> "The device's sans face"
            "monospace" -> "The device's monospace face"
            "Literata" -> "Made for reading on screens; the Play Books face"
            "Source Serif 4" -> "Adobe's text serif, even and quiet"
            "Merriweather" -> "A sturdy serif with a large x-height"
            "Atkinson Hyperlegible" -> "A sans made for legibility, letters that cannot be confused"
            else -> ""
        }

        /** The bundled families: CSS family name to the file stem under assets/fonts/reading and the files dir. */
        val BUNDLED = mapOf("Literata" to "Literata", "Source Serif 4" to "SourceSerif4", "Merriweather" to "Merriweather", "Atkinson Hyperlegible" to "AtkinsonHyperlegible")
        /** The four faces of a bundled family: file suffix, bold, italic. */
        val FACES = listOf(Triple("Regular", false, false), Triple("Bold", true, false), Triple("Italic", false, true), Triple("BoldItalic", true, true))
        /** Where the bundled font files are on this device (BookedFonts.install sets it); null until then, and the rules stay out. */
        @Volatile @JvmStatic var bundledDir: String? = null

        /** The @font-face rules for [family], or "" for a family the engine has by itself. */
        fun fontFaces(family: String): String {
            val stem = BUNDLED[family] ?: return ""
            val dir = bundledDir ?: return ""
            val sb = StringBuilder()
            for ((suffix, bold, italic) in FACES) {
                sb.append("@font-face { font-family: \"").append(family).append("\";")
                if (bold) sb.append(" font-weight: bold;")
                if (italic) sb.append(" font-style: italic;")
                sb.append(" src: url(\"").append(dir).append('/').append(stem).append('-').append(suffix).append(".ttf\"); }\n")
            }
            return sb.toString()
        }
        val SIZES = floatArrayOf(8f, 9f, 10f, 11f, 12f, 13f, 14f, 16f, 18f, 20f, 24f)

        fun fromJson(s: String): Typography? = try {
            if (s.isBlank()) null else JSONObject(s).let { o ->
                Typography(o.optDouble("fontSize", 11.0).toFloat(), o.optString("font", ""), o.optBoolean("bold", false),
                    o.optDouble("lineHeight", 1.35).toFloat(), o.optDouble("paragraphSpacing", 0.6).toFloat(),
                    o.optDouble("marginH", 34.0).toFloat(), o.optDouble("marginV", 30.0).toFloat(), o.optString("align", ""),
                    o.optBoolean("hyphenate", true), o.optBoolean("publisherStyles", true))
            }
        } catch (_: Exception) { null }
    }
}
