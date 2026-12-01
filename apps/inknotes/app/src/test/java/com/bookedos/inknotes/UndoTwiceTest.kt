// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.data.Page
import com.bookedos.inknotes.ink.TextBox
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Two edits to the same box, undone twice, must land on the original words. The inverse of an
 * edit used to be worked out at undo time from a single "previous text" slot per box, so the
 * second undo restored the text the first undo had just put back.
 */
@RunWith(RobolectricTestRunner::class)
class UndoTwiceTest {

    private fun tmp() = File.createTempFile("undo2", ".ink").also { it.delete() }

    @Test fun `two text edits undo back to the original, and redo forward again`() {
        val p = Page(tmp()); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 10f, 10f, 200f, "A"))
        p.updateText(id, "B", 30f, 0, false)
        p.updateText(id, "C", 30f, 0, false)
        assertEquals("C", p.text(id)!!.text)
        p.undo(); assertEquals("B", p.text(id)!!.text)
        p.undo(); assertEquals("A", p.text(id)!!.text)
        p.redo(); assertEquals("B", p.text(id)!!.text)
        p.redo(); assertEquals("C", p.text(id)!!.text)
        p.undo(); p.undo(); assertEquals("A", p.text(id)!!.text)
        p.close()
    }

    @Test fun `two style changes undo back to the original size`() {
        val p = Page(tmp()); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 10f, 10f, 200f, "words", 24f))
        p.setStyle(id, 40f, 0, false)
        p.setStyle(id, 54f, 1, true)
        assertEquals(54f, p.text(id)!!.size)
        p.undo(); assertEquals(40f, p.text(id)!!.size)
        p.undo(); assertEquals(24f, p.text(id)!!.size); assertEquals(0, p.text(id)!!.font)
        p.close()
    }
}
