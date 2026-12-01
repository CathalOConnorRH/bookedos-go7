// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.Tool
import com.bookedos.inknotes.recognize.LineSegmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Line finding, which the recogniser does not do and which therefore decides whether a page comes
 * back as prose or as one run-on sentence.
 */
@RunWith(RobolectricTestRunner::class)
class LineSegmenterTest {

    private var id = 1L

    /** A mark roughly the size of a written letter, at a given place. */
    private fun mark(x: Float, y: Float, w: Float = 20f, h: Float = 24f): Stroke {
        val n = 6
        return Stroke.of(id++, Tool.PEN, 3f, FloatArray(n * Stroke.STRIDE) { i ->
            val k = (i / Stroke.STRIDE).toFloat() / (n - 1)
            when (i % Stroke.STRIDE) {
                0 -> x + k * w
                1 -> y + k * h
                2 -> 0.5f
                else -> k * 10f
            }
        })
    }

    @Test fun `words on the same line become one line`() {
        val strokes = (0 until 5).map { mark(100f + it * 40f, 200f) }
        val lines = LineSegmenter.segment(strokes)
        assertEquals(1, lines.size)
        assertEquals(5, lines[0].strokes.size)
    }

    @Test fun `two rows of writing become two lines, top first`() {
        val top = (0 until 4).map { mark(100f + it * 40f, 200f) }
        val bottom = (0 until 3).map { mark(100f + it * 40f, 300f) }
        val lines = LineSegmenter.segment(bottom + top)      // deliberately out of order
        assertEquals(2, lines.size)
        assertTrue("the top line must come first", lines[0].bounds.top < lines[1].bounds.top)
        assertEquals(4, lines[0].strokes.size)
        assertEquals(3, lines[1].strokes.size)
    }

    @Test fun `a line reads left to right whatever order it was written in`() {
        val written = listOf(mark(300f, 200f), mark(100f, 200f), mark(200f, 200f))
        val line = LineSegmenter.segment(written).single()
        val xs = line.strokes.map { it.bounds.left }
        assertEquals(xs.sorted(), xs)
    }

    /**
     * The dot of an i and the cross of a t sit well off the centre of the line they belong to.
     * Grouping by centre alone puts them on their own line and the text comes out shredded.
     */
    @Test fun `a small high mark joins the line beneath it rather than starting its own`() {
        val body = (0 until 4).map { mark(100f + it * 40f, 200f) }
        val tittle = mark(150f, 194f, w = 3f, h = 3f)
        val lines = LineSegmenter.segment(body + tittle)
        assertEquals("the dot must not become a line of its own", 1, lines.size)
    }

    @Test fun `a wide gap between rows reads as a paragraph break`() {
        val a = (0 until 3).map { mark(100f + it * 40f, 200f) }
        val b = (0 until 3).map { mark(100f + it * 40f, 240f) }
        val far = (0 until 3).map { mark(100f + it * 40f, 400f) }
        val lines = LineSegmenter.segment(a + b + far)
        assertEquals(3, lines.size)
        val gap = LineSegmenter.typicalGap(lines)
        assertTrue("consecutive lines are not a paragraph break",
            !LineSegmenter.isParagraphBreak(lines[0], lines[1], gap))
        assertTrue("a much larger gap is",
            LineSegmenter.isParagraphBreak(lines[1], lines[2], gap))
    }

    @Test fun `nothing written gives no lines`() {
        assertEquals(0, LineSegmenter.segment(emptyList()).size)
    }
}
