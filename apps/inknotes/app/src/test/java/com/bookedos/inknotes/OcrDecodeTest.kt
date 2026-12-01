// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.recognize.OcrEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The open-source recogniser's output decoding (2026-11-14), checked without the model. */
class OcrDecodeTest {

    // 0 blank, then a small character list, then the space the model adds at the end
    private val symbols = listOf("", "a", "b", "中", "Ａ", "é", " ")
    private val allowed = BooleanArray(symbols.size) { i -> i == 0 || OcrEngine.isLatinText(symbols[i]) }

    private fun row(best: Int, second: Int = -1) = FloatArray(symbols.size) { k ->
        when (k) { best -> 0.9f; second -> 0.5f; else -> 0.01f }
    }

    @Test fun `repeats collapse and blanks split them`() {
        val probs = arrayOf(row(1), row(1), row(0), row(1), row(2), row(2))
        assertEquals("aab", OcrEngine.decode(probs, allowed, symbols))
    }

    @Test fun `a masked symbol gives way to the best Latin one`() {
        // the model's first choice is a Chinese character, then a full-width A; the Latin runner-up wins
        val probs = arrayOf(row(3, 1), row(0), row(4, 2))
        assertEquals("ab", OcrEngine.decode(probs, allowed, symbols))
    }

    @Test fun `spaces are kept once and trimmed at the ends`() {
        val probs = arrayOf(row(6), row(1), row(6), row(0), row(6), row(5), row(6))
        assertEquals("a é", OcrEngine.decode(probs, allowed, symbols))
    }

    @Test fun `all blank reads as nothing`() {
        assertEquals("", OcrEngine.decode(arrayOf(row(0), row(0)), allowed, symbols))
    }

    @Test fun `Latin text is ASCII, accents and typographic marks, nothing else`() {
        for (s in listOf("a", "Z", "7", "?", " ", "é", "ß", "ñ", "œ", "’", "“", "–", "…", "€")) assertTrue(s, OcrEngine.isLatinText(s))
        for (s in listOf("", "中", "Ａ", "×", "÷", "Ω", "あ", "\t")) assertFalse(s, OcrEngine.isLatinText(s))
    }
}
