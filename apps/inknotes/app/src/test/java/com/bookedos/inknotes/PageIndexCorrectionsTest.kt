// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.graphics.RectF
import com.bookedos.inknotes.data.PageIndex
import com.bookedos.inknotes.recognize.RecognizedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Words fixed in the Convert card (sweep of 2026-10-01). The card's promise, and the Recognition screen's, is that a
 * person's edits are kept and never overwritten by a later pass. They were kept only until the page was next read:
 * the words were saved against no ink at all, so the next pass matched them to nothing and put its own reading back.
 * And saving a selection's words replaced the whole page's index with them.
 */
@RunWith(RobolectricTestRunner::class)
class PageIndexCorrectionsTest {

    private fun tmp() = File.createTempFile("idx", ".json").also { it.delete() }
    private fun bounds(@Suppress("UNUSED_PARAMETER") ids: List<Long>) = RectF(0f, 0f, 100f, 20f)
    private val box = RectF(10f, 10f, 300f, 90f)

    private fun line(text: String, vararg ids: Long, pre: String = "", sig: String = "") =
        RecognizedLine(text, ids.toList(), false, pre, sig.ifEmpty { "sig-" + ids.joinToString("-") })

    private fun read(f: File, vararg lines: RecognizedLine, revision: Int, strokes: Int) =
        PageIndex(f).load().apply { merge(lines.toList(), ::bounds, revision, strokes, "en-US", 1264f, 1680f) }

    @Test fun `words fixed in the convert card are still there after the page is read again`() {
        val f = tmp()
        read(f, line("This is", 1, 2), line("atest", 3, 4), revision = 1, strokes = 4)
        PageIndex(f).load().setUserText("This is a test", box, listOf(1L, 2L, 3L, 4L))
        assertEquals(listOf("This is a test"), PageIndex(f).load().lines.map { it.text })
        // a stroke is added lower down and the page is read again on the way out
        read(f, line("This is", 1, 2), line("atest", 3, 4), line("more", 9), revision = 2, strokes = 5)
        val back = PageIndex(f).load()
        assertEquals("the person's words, then the new line", listOf("This is a test", "more"), back.lines.map { it.text })
        assertTrue(back.lines[0].edited)
        assertEquals("This is a test\nmore", back.text)
    }

    @Test fun `the lines under a correction are not read again`() {
        val f = tmp()
        read(f, line("This is", 1, 2), line("atest", 3, 4, pre = "This is"), revision = 1, strokes = 4)
        PageIndex(f).load().setUserText("This is a test", box, listOf(1L, 2L, 3L, 4L))
        val known = PageIndex(f).load().known("en-US", 1264f, 1680f)
        assertNotNull("the readings are kept for the next pass", known)
        assertEquals("This is", known!!.textFor("sig-1-2", ""))
        assertEquals("atest", known.textFor("sig-3-4", "This is"))
        // and still after that pass has run
        read(f, line("This is", 1, 2), line("atest", 3, 4, pre = "This is"), revision = 2, strokes = 4)
        assertEquals("atest", PageIndex(f).load().known("en-US", 1264f, 1680f)!!.textFor("sig-3-4", "This is"))
    }

    @Test fun `a selection's words leave the rest of the page in the index`() {
        val f = tmp()
        read(f, line("first line", 1, 2), line("secnd line", 3, 4), line("third line", 5), revision = 1, strokes = 5)
        PageIndex(f).load().setUserText("second line", box, listOf(3L, 4L))
        assertEquals(listOf("first line", "second line", "third line"), PageIndex(f).load().lines.map { it.text })
    }

    @Test fun `a correction for part of a line is kept beside that line`() {
        val f = tmp()
        read(f, line("meet at nocn", 1, 2, 3), revision = 1, strokes = 3)
        PageIndex(f).load().setUserText("noon", box, listOf(3L))
        read(f, line("meet at nocn", 1, 2, 3), revision = 2, strokes = 3)
        val texts = PageIndex(f).load().lines.map { it.text }
        assertTrue("the word as the person typed it: $texts", "noon" in texts)
        assertTrue("and the line it is part of: $texts", "meet at nocn" in texts)
    }

    @Test fun `a correction goes when its ink is erased`() {
        val f = tmp()
        read(f, line("helio", 1, 2), line("wcrld", 3), revision = 1, strokes = 3)
        PageIndex(f).load().setUserText("hello", box, listOf(1L, 2L))
        read(f, line("wcrld", 3), revision = 2, strokes = 1)   // strokes 1 and 2 were erased
        assertEquals(listOf("wcrld"), PageIndex(f).load().lines.map { it.text })
        assertNull("nothing kept for ink that is gone", PageIndex(f).load().known("en-US", 1264f, 1680f)?.textFor("sig-1-2", ""))
    }

    @Test fun `several typed lines for one piece of ink are all kept`() {
        val f = tmp()
        read(f, line("milk eggs", 1, 2), revision = 1, strokes = 2)
        PageIndex(f).load().setUserText("milk\neggs", box, listOf(1L, 2L))
        read(f, line("milk eggs", 1, 2), revision = 2, strokes = 2)
        assertEquals(listOf("milk", "eggs"), PageIndex(f).load().lines.map { it.text })
    }
}
