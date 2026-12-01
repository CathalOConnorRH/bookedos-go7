// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.graphics.RectF
import com.bookedos.inknotes.data.PageIndex
import com.bookedos.inknotes.recognize.RecognizedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The index, and the one rule that makes it trustworthy: a correction survives the next pass of
 * the recogniser. Without that, fixing a misread word is pointless because the background job
 * puts the misreading back.
 */
@RunWith(RobolectricTestRunner::class)
class PageIndexTest {

    private fun tmp() = File.createTempFile("idx", ".json").also { it.delete() }
    private fun bounds(@Suppress("UNUSED_PARAMETER") ids: List<Long>) = RectF(0f, 0f, 100f, 20f)

    @Test fun `recognised lines round trip through the file`() {
        val f = tmp()
        PageIndex(f).apply {
            merge(listOf(
                RecognizedLine("hello there", listOf(1L, 2L), false),
                RecognizedLine("second line", listOf(3L), true),
            ), ::bounds, revision = 5, strokes = 3)
        }
        val back = PageIndex(f).load()
        assertEquals(2, back.lines.size)
        assertEquals("hello there", back.lines[0].text)
        assertEquals(listOf(1L, 2L), back.lines[0].strokeIds.toList())
        assertEquals("hello there\nsecond line", back.text)
        assertFalse(back.needsRebuild(5, 3))
        assertTrue(back.needsRebuild(6, 3))
    }

    @Test fun `a correction is not overwritten by the next recognition`() {
        val f = tmp()
        val idx = PageIndex(f)
        idx.merge(listOf(RecognizedLine("helio wcrld", listOf(1L, 2L), false)), ::bounds, 1, 2)
        idx.correct(0, "hello world")

        // the same strokes are read again and guessed wrongly again
        val reloaded = PageIndex(f).load()
        reloaded.merge(listOf(RecognizedLine("helio wcrld", listOf(1L, 2L), false)), ::bounds, 2, 2)

        assertEquals("the correction must win", "hello world", PageIndex(f).load().lines[0].text)
        assertTrue(PageIndex(f).load().lines[0].edited)
    }

    /**
     * A correction is tied to the strokes it was made about. Writing another line should not slide
     * someone's correction onto a different piece of handwriting.
     */
    @Test fun `a correction follows its strokes, not its position`() {
        val f = tmp()
        val idx = PageIndex(f)
        idx.merge(listOf(RecognizedLine("wcrld", listOf(5L), false)), ::bounds, 1, 1)
        idx.correct(0, "world")

        // a new line is written ABOVE it, so the corrected line is now second
        val reloaded = PageIndex(f).load()
        reloaded.merge(listOf(
            RecognizedLine("hello", listOf(9L), false),
            RecognizedLine("wcrld", listOf(5L), false),
        ), ::bounds, 2, 2)

        val after = PageIndex(f).load()
        assertEquals(2, after.lines.size)
        assertEquals("hello", after.lines[0].text)
        assertEquals("the correction stayed with its own strokes", "world", after.lines[1].text)
        assertFalse(after.lines[0].edited)
        assertTrue(after.lines[1].edited)
    }

    @Test fun `text typed by a person replaces everything and is all marked as theirs`() {
        val f = tmp()
        val idx = PageIndex(f)
        idx.merge(listOf(RecognizedLine("guess", listOf(1L), false)), ::bounds, 1, 1)
        idx.setUserText("line one\nline two", RectF(0f, 0f, 10f, 10f))
        val back = PageIndex(f).load()
        assertEquals(2, back.lines.size)
        assertTrue(back.lines.all { it.edited })
        assertEquals("line one\nline two", back.text)
    }

    @Test fun `a missing index reads as nothing rather than throwing`() {
        val idx = PageIndex(File("/nonexistent/none.json")).load()
        assertEquals(0, idx.lines.size)
        assertTrue(idx.needsRebuild(1, 1))
    }
}
