// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.data.Page
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.TextBox
import com.bookedos.inknotes.ink.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * "Replace" in the convert sheet promises that undo brings the handwriting back. On the device
 * it did not: the remove and the add were two undo steps, and one tap of undo took the box away
 * and left the ink gone. This pins the fix: a compound operation is one step each way.
 */
@RunWith(RobolectricTestRunner::class)
class PageReplaceTest {
    private fun tmp() = File.createTempFile("replace", ".ink").also { it.delete() }
    private fun stroke(id: Long) = Stroke.of(id, Tool.PEN, 3f, floatArrayOf(10f, 10f, 0.5f, 0f, 20f, 20f, 0.5f, 8f))

    @Test fun `replace is one undo step and one redo step`() {
        val f = tmp()
        val p = Page(f); p.load()
        val a = p.newStrokeId(); p.add(stroke(a))
        val b = p.newStrokeId(); p.add(stroke(b))
        val t = p.newStrokeId()
        p.replaceWithText(listOf(a, b), TextBox(t, 0f, 0f, 200f, "words"))
        assertEquals(0, p.strokes.size); assertEquals("words", p.text(t)!!.text)

        assertNotNull(p.undo())                       // ONE undo
        assertEquals(2, p.strokes.size)               // both strokes are back
        assertNull(p.text(t))                         // and the box is gone
        assertTrue(p.canRedo)

        assertNotNull(p.redo())                       // ONE redo
        assertEquals(0, p.strokes.size); assertEquals("words", p.text(t)!!.text)
        p.close()

        // and the log replays to the redone state
        val q = Page(f); q.load()
        assertEquals(0, q.strokes.size); assertEquals("words", q.text(t)!!.text)
        q.close()
    }

    @Test fun `an ordinary stroke is still one undo step each`() {
        val f = tmp()
        val p = Page(f); p.load()
        p.add(stroke(p.newStrokeId())); p.add(stroke(p.newStrokeId()))
        assertNotNull(p.undo()); assertEquals(1, p.strokes.size)
        assertNotNull(p.undo()); assertEquals(0, p.strokes.size)
        assertNull(p.undo())
        p.close()
    }
}
