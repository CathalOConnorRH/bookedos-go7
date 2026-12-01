// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import com.bookedos.reader.data.PdfView
import com.bookedos.reader.data.Typography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Typography survives JSON, and the stylesheet says what the settings say. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TypographyTest {

    @Test fun `round-trips through json`() {
        val t = Typography(fontSize = 14f, font = "serif", bold = true, lineHeight = 1.6f, marginH = 56f, align = "justify", publisherStyles = false)
        val back = Typography.fromJson(t.toJson())!!
        assertEquals(t, back)
        assertNull(Typography.fromJson("")); assertNull(Typography.fromJson("not json"))
    }

    @Test fun `stylesheet carries the margins, family, alignment and forces ink black`() {
        val css = Typography(font = "sans-serif", align = "left", marginH = 34f, marginV = 30f, lineHeight = 1.35f).css()
        assertTrue(css.contains("@page { margin: 30.0pt 34.0pt; }"))
        assertTrue(css.contains("font-family: \"sans-serif\""))
        assertTrue(css.contains("text-align: left"))
        assertTrue(css.contains("line-height: 1.35"))
        assertTrue(css.contains("color: #000 !important"))
        assertFalse(Typography(font = "").css().contains("font-family"))
    }

    /** The bundled reading fonts reach the engine as @font-face rules by absolute path, only once the files are in place. */
    @Test fun `a bundled font is four font-face rules by absolute path, the engine's own families none`() {
        assertEquals(8, Typography.FONTS.size)
        assertEquals(listOf("", "serif", "sans-serif", "monospace", "Literata", "Source Serif 4", "Merriweather", "Atkinson Hyperlegible"), Typography.FONTS.map { it.first })
        Typography.bundledDir = null
        assertEquals("", Typography.fontFaces("Literata"))
        assertTrue(!Typography(font = "Literata").css().contains("@font-face"))
        Typography.bundledDir = "/data/user/0/com.bookedos.reader/files/fonts"
        try {
            val rules = Typography.fontFaces("Source Serif 4")
            assertEquals(4, rules.split("@font-face").size - 1)
            assertTrue(rules.contains("@font-face { font-family: \"Source Serif 4\"; src: url(\"/data/user/0/com.bookedos.reader/files/fonts/SourceSerif4-Regular.ttf\"); }"))
            assertTrue(rules.contains("font-weight: bold; src: url(\"/data/user/0/com.bookedos.reader/files/fonts/SourceSerif4-Bold.ttf\")"))
            assertTrue(rules.contains("font-style: italic; src: url(\"/data/user/0/com.bookedos.reader/files/fonts/SourceSerif4-Italic.ttf\")"))
            assertTrue(rules.contains("font-weight: bold; font-style: italic; src: url(\"/data/user/0/com.bookedos.reader/files/fonts/SourceSerif4-BoldItalic.ttf\")"))
            val css = Typography(font = "Source Serif 4").css()
            assertTrue("the rules come first, then the family", css.startsWith("@font-face") && css.contains("font-family: \"Source Serif 4\", serif !important"))
            assertEquals("", Typography.fontFaces("serif")); assertEquals("", Typography.fontFaces(""))
            assertTrue(!Typography(font = "serif").css().contains("@font-face"))
            for (f in Typography.FONTS) assertTrue("a hint for ${f.first}", Typography.hint(f.first).isNotEmpty())
        } finally { Typography.bundledDir = null }
    }

    @Test fun `pdf view defaults and round-trips`() {
        assertEquals("fit-page", PdfView.fromJson("").mode)
        val v = PdfView("zoom", 1.5f, true)
        val back = PdfView.fromJson(v.toJson())
        assertEquals("zoom", back.mode); assertEquals(1.5f, back.zoom, 0.001f); assertTrue(back.crop)
    }
}
