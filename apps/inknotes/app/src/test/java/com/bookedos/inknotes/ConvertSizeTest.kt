// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.ink.TextBox
import com.bookedos.inknotes.ink.TextRenderer
import com.bookedos.inknotes.ui.ConvertSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Convert to text, sized so the typed words are as wide as the handwriting's bounding box
 * (2026-09-23).
 *
 * The arithmetic is checked on its own, then against real font metrics, because the feature is only
 * worth anything if the measurement is real. Robolectric's default Paint measures one unit per
 * character, which would size every conversion off the letter count and pass any test that did not
 * check; theMeasurementIsReal is the guard.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)   // real Skia text metrics; the shadow Paint measures one unit per character
class ConvertSizeTest {

    /** Advance width: what the box wraps on. */
    private fun width(text: String, size: Float) = TextRenderer.widestLine(text, size, 0, false)
    /** Ink width: what a reader sees, and what the handwriting is measured by. */
    private fun ink(text: String, size: Float) = TextRenderer.inkSpan(text, size, 0, false)!!.let { it.second - it.first }

    // ---------------------------------------------------------------- the arithmetic

    @Test fun scalesLinearly() {
        assertEquals(ConvertSheet.SIZE_PROBE / 2f, ConvertSheet.sizeForWidth(100f, 200f)!!, 0.01f)
        assertEquals(ConvertSheet.SIZE_PROBE / 4f, ConvertSheet.sizeForWidth(50f, 200f)!!, 0.01f)
    }

    @Test fun nothingToMeasureIsNull() {
        assertNull(ConvertSheet.sizeForWidth(0f, 200f))
        assertNull(ConvertSheet.sizeForWidth(-3f, 200f))
        assertNull(ConvertSheet.sizeForWidth(400f, 0f))
        assertNull(ConvertSheet.sizeToFit("   ", 400f))
        assertNull(ConvertSheet.sizeToFit("", 400f))
    }

    @Test fun absurdMeasurementsAreClamped() {
        assertEquals(ConvertSheet.MAX_MATCHED, ConvertSheet.sizeForWidth(100_000f, 10f)!!, 0.01f)
        assertEquals(ConvertSheet.MIN_MATCHED, ConvertSheet.sizeForWidth(0.01f, 500f)!!, 0.01f)
    }

    // ---------------------------------------------------------------- against real metrics

    @Test fun theMeasurementIsReal() {
        val w = width("Handwriting", 100f)
        assertTrue("a fake Paint (one unit per character under LEGACY) would size every conversion wrong: got $w", w > 100f)
        assertEquals(2f, width("Handwriting", 200f) / w, 0.03f)   // twice the size, twice the width
        val i = ink("Handwriting", 100f)
        assertTrue("glyph bounds must be real too: got $i", i > 100f && i < w + 1f)
        assertEquals(2f, ink("Handwriting", 200f) / i, 0.03f)
    }

    @Test fun theTypedInkSpansTheHandwriting() {
        for ((text, span) in listOf("no" to 150f, "Thursday" to 400f, "This is a test" to 647f, "Chapter one" to 1000f)) {
            val size = ConvertSheet.sizeToFit(text, span)!!
            assertEquals("\"$text\" at $size should ink $span", span, ink(text, size), span * 0.01f)
        }
    }

    @Test fun thePanelCase() {
        // "no" written 150 wide came back inking 138 when it was sized by advance width: the side
        // bearings of the n and the o were counted as if they were ink
        val size = ConvertSheet.sizeToFit("no", 150f)!!
        assertEquals(150f, ink("no", size), 1.5f)
        assertTrue("the advance is wider than the ink, which is why it cannot be the measure", width("no", size) > ink("no", size) + 4f)
    }

    @Test fun theLeadIsTheFirstLettersBearing() {
        val size = 200f
        val lead = ConvertSheet.inkLead("no", size)
        val span = TextRenderer.inkSpan("no", size, 0, false)!!
        assertEquals(span.first, lead, 0.01f)
        assertTrue("an n has a left bearing at 200: got $lead", lead > 0f)
        assertTrue("leading spaces push the ink right, and the box moves left to meet it", ConvertSheet.inkLead("  no", size) > lead + 20f)
    }

    @Test fun twoWrittenLinesReadAsOneStillFit() {
        // The owner's own note: "This is a test" over two lines, a block 647 wide and 333 tall, read back
        // as one line. Matched by height that one line would have stood 333 tall, nearly double the
        // writing. Matched by width it spans the 647 the writing did, whatever its line breaks.
        val size = ConvertSheet.sizeToFit("This is atest", 647f)!!
        assertEquals(647f, ink("This is atest", size), 647f * 0.01f)
        assertTrue("size $size is far below what height matching gave (~460)", size < 200f)
    }

    @Test fun theWidestLineSetsTheWidth() {
        val text = "a short one\nthis line is the longest of the three\nmid length"
        val size = ConvertSheet.sizeToFit(text, 900f)!!
        // the block's box, as the handwriting's is: leftmost ink of any line to rightmost of any
        assertEquals(900f, ink(text, size), 900f * 0.01f)
        // the longest line comes close on its own; the rest is another line's first letter
        // sitting a little further left than this one's
        assertEquals(900f, ink("this line is the longest of the three", size), 900f * 0.03f)
    }

    // ---------------------------------------------------------------- the box around the words

    @Test fun theBoxGrowsToHoldTheWords() = assertEquals(304f, ConvertSheet.boxWidth(150f, 300f, 1000f), 0.01f)

    @Test fun theBoxKeepsTheHandwritingsWidthWhenThatIsWider() = assertEquals(440f, ConvertSheet.boxWidth(400f, 120f, 1000f), 0.01f)

    @Test fun theBoxStopsAtThePageMargin() = assertEquals(500f, ConvertSheet.boxWidth(150f, 900f, 500f), 0.01f)

    @Test fun aMatchedConversionNeverWraps() {
        for ((text, span) in listOf("no" to 150f, "This is atest" to 647f, "Thursday" to 212f)) {
            val size = ConvertSheet.sizeToFit(text, span)!!
            val box = TextBox(1L, 100f, 100f, ConvertSheet.boxWidth(span, width(text, size), 1100f), text, size)
            assertEquals("\"$text\" at $size wrapped in a box ${box.width} wide", 1, box.layout.lineCount)
        }
    }

    @Test fun aFixedSizeOverANarrowWordDoesNotWrapMidWord() {
        val xl = TextBox.SIZES.last()
        val box = TextBox(1L, 100f, 100f, ConvertSheet.boxWidth(40f, width("Thursday", xl), 1100f), "Thursday", xl)
        assertEquals(1, box.layout.lineCount)
    }
}
