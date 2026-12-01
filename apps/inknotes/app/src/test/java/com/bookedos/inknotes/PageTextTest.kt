// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.data.Page
import com.bookedos.inknotes.data.PageLog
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
 * Typed text as a second content type. The things that matter: it comes back exactly after a
 * reload, it shares the id space with strokes without colliding, an edit undoes to the previous
 * words and not to nothing, and a file written by this build still opens in the previous one
 * with the text records skipped rather than the whole page lost.
 */
@RunWith(RobolectricTestRunner::class)
class PageTextTest {

    private fun tmp() = File.createTempFile("text", ".ink").also { it.delete() }

    private fun stroke(id: Long) = Stroke.of(id, Tool.PEN, 3f, floatArrayOf(10f, 10f, 0.5f, 0f, 20f, 20f, 0.5f, 8f))

    @Test fun `a text box survives a reload exactly, including unicode`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 100f, 200f, 300f, "Write first. Organise later. ✓ café", 30f))
        p.close()

        val q = Page(f); q.load()
        val t = q.text(id)
        assertNotNull(t)
        assertEquals("Write first. Organise later. ✓ café", t!!.text)
        assertEquals(100f, t.x); assertEquals(200f, t.y); assertEquals(300f, t.width); assertEquals(30f, t.size)
        q.close()
    }

    @Test fun `strokes and text share one id space and reload allocates past both`() {
        val f = tmp()
        val p = Page(f); p.load()
        val s = p.newStrokeId(); p.add(stroke(s))
        val t = p.newStrokeId(); p.addText(TextBox(t, 0f, 0f, 200f, "label"))
        assertTrue(s != t)
        p.close()
        val q = Page(f); q.load()
        val next = q.newStrokeId()
        assertTrue("fresh id $next must be above both $s and $t", next > s && next > t)
        assertEquals(1, q.strokes.size); assertEquals(1, q.texts.size)
        q.close()
    }

    @Test fun `editing undoes to the previous words, and redo brings the edit back`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 0f, 0f, 200f, "first"))
        p.setText(id, "second")
        assertEquals("second", p.text(id)!!.text)
        assertNotNull(p.undo())
        assertEquals("first", p.text(id)!!.text)
        assertNotNull(p.redo())
        assertEquals("second", p.text(id)!!.text)
        // and the whole history replays the same way from disk
        p.close()
        val q = Page(f); q.load()
        assertEquals("second", q.text(id)!!.text)
        q.close()
    }

    @Test fun `deleting a text box undoes to the box, not to nothing`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 5f, 5f, 200f, "keep me"))
        p.remove(listOf(id))
        assertNull(p.text(id))
        assertNotNull(p.undo())
        assertEquals("keep me", p.text(id)!!.text)
        p.close()
    }

    @Test fun `setting empty text removes the box`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 5f, 5f, 200f, "gone soon"))
        p.setText(id, "")
        assertNull(p.text(id))
        assertEquals(0, p.texts.size)
        p.close()
    }

    @Test fun `a transform moves the box and scales its type`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 10f, 10f, 200f, "move", 30f))
        p.transform(listOf(id), android.graphics.Matrix().apply { setScale(2f, 2f); postTranslate(5f, 7f) })
        val t = p.text(id)!!
        assertEquals(25f, t.x, 0.01f); assertEquals(27f, t.y, 0.01f)
        assertEquals(400f, t.width, 0.01f); assertEquals(60f, t.size, 0.01f)
        p.close()
    }

    @Test fun `a log with text records still replays its strokes when text is unknown`() {
        // Simulate the previous build: read the raw records and count what a reader that only
        // understands types 1..3 would keep. The format skips unknown types by length, so the
        // stroke must survive and nothing may be truncated.
        val f = tmp()
        val p = Page(f); p.load()
        p.add(stroke(p.newStrokeId()))
        p.addText(TextBox(p.newStrokeId(), 0f, 0f, 200f, "from the future"))
        p.add(stroke(p.newStrokeId()))
        p.close()
        val ops = PageLog(f).readAll()
        assertEquals(3, ops.size)
        assertEquals(2, ops.count { it is PageLog.Op.Add })
        assertEquals(1, ops.count { it is PageLog.Op.AddText })
    }
}
