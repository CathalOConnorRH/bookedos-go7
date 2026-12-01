// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.data.Page
import com.bookedos.inknotes.data.PageLog
import com.bookedos.inknotes.ink.Selection
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.TextBox
import com.bookedos.inknotes.ink.TextRenderer
import com.bookedos.inknotes.ink.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Fails unless a [TextBox] is laid out with real font metrics (2026-09-23).
 *
 * Both classes in this file ran for weeks under Robolectric's default legacy graphics, where the
 * shadow Paint measures every string as one unit per character. Nothing failed, because nothing
 * checked: "caught" at size 30 came out 6 wide instead of 93, "Hi" 2 wide instead of 28, and
 * "under the ink" in a 150 box stayed on one line 13 wide when it really wraps to two. Every
 * bounds assertion was passing on those. The classes now run under NATIVE graphics, and this is
 * what keeps them honest if the annotation is ever dropped: the legacy measure is too small here
 * and does not change with the size, so it fails both halves.
 */
private fun assertTextIsMeasured() {
    val w = TextBox(1L, 0f, 0f, 1000f, "Handwriting", 100f).bounds().width()
    assertTrue("the legacy shadow Paint measures one unit per character, 11 here: got $w", w > 100f)
    // twice the size, twice the width
    val w2 = TextBox(1L, 0f, 0f, 2000f, "Handwriting", 200f).bounds().width()
    assertEquals(2f, w2 / w, 0.05f)
}

/**
 * Type on a text box: family, size and weight. It must survive a reload, undo as one step with
 * the words it was committed with, and a lasso and an eraser must treat the box as one thing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)   // real Skia text metrics; the shadow Paint measures one unit per character
class TextStyleTest {

    private fun tmp() = File.createTempFile("style", ".ink").also { it.delete() }

    @Test fun theMeasurementIsReal() = assertTextIsMeasured()

    @Test fun `font, size and weight survive a reload`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 10f, 20f, 300f, "heading", 54f, font = 1, bold = true))
        p.close()
        val q = Page(f); q.load()
        val t = q.text(id)!!
        assertEquals(54f, t.size); assertEquals(1, t.font); assertTrue(t.bold)
        q.close()
    }

    @Test fun `a style change is logged, undone to the previous style, and replays`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 0f, 0f, 200f, "words"))
        p.setStyle(id, 40f, 2, false)
        assertEquals(40f, p.text(id)!!.size); assertEquals(2, p.text(id)!!.font)
        assertNotNull(p.undo())
        assertEquals(30f, p.text(id)!!.size); assertEquals(0, p.text(id)!!.font)
        assertNotNull(p.redo())
        assertEquals(40f, p.text(id)!!.size)
        p.close()
        val q = Page(f); q.load()
        assertEquals(40f, q.text(id)!!.size); assertEquals(2, q.text(id)!!.font)
        q.close()
    }

    @Test fun `words and style committed together undo together`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 0f, 0f, 200f, "before"))
        p.updateText(id, "after", 24f, 3, true)
        assertEquals("after", p.text(id)!!.text); assertEquals(24f, p.text(id)!!.size); assertEquals(3, p.text(id)!!.font)
        assertNotNull(p.undo())
        val t = p.text(id)!!
        assertEquals("before", t.text); assertEquals(30f, t.size); assertEquals(0, t.font); assertFalse(t.bold)
        p.close()
    }

    @Test fun `an unchanged commit appends nothing`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 0f, 0f, 200f, "same", 30f, 1, false))
        val len = f.length()
        p.updateText(id, "same", 30f, 1, false)
        assertEquals(len, f.length())
        // the only thing to undo is the add itself
        assertNotNull(p.undo()); assertNull(p.text(id)); assertFalse(p.canUndo)
        p.close()
    }

    @Test fun `updateText with empty words removes the box`() {
        val f = tmp()
        val p = Page(f); p.load()
        val id = p.newStrokeId()
        p.addText(TextBox(id, 0f, 0f, 200f, "bye"))
        p.updateText(id, "", 30f, 0, false)
        assertNull(p.text(id))
        p.close()
    }

    @Test fun `a record written without style fields still reads as sans regular`() {
        // The previous build wrote id, x, y, w, size, text and nothing after. Build that record by
        // hand and make sure the reader fills in the defaults rather than failing the record.
        val f = tmp()
        val p = Page(f); p.load()
        p.add(Stroke.of(p.newStrokeId(), Tool.PEN, 3f, floatArrayOf(1f, 1f, 0.5f, 0f, 2f, 2f, 0.5f, 8f)))
        p.close()
        val text = "old".toByteArray()
        val body = java.nio.ByteBuffer.allocate(8 + 16 + 4 + text.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        body.putLong(7L).putFloat(1f).putFloat(2f).putFloat(200f).putFloat(30f).putInt(text.size).put(text)
        val rec = java.nio.ByteBuffer.allocate(8 + body.capacity()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        rec.put(4.toByte()).put(0.toByte()).putShort(0).putInt(body.capacity()).put(body.array())
        java.io.FileOutputStream(f, true).use { it.write(rec.array()) }
        val ops = PageLog(f).readAll()
        assertEquals(2, ops.size)
        val b = (ops[1] as PageLog.Op.AddText).box
        assertEquals("old", b.text); assertEquals(0, b.font); assertFalse(b.bold); assertEquals(30f, b.size)
    }

    private fun lassoRect(sel: Selection, l: Float, t: Float, r: Float, b: Float) {
        sel.beginLasso(l, t)
        var x = l; while (x < r) { sel.extendLasso(x, t); x += 10f }
        var y = t; while (y < b) { sel.extendLasso(r, y); y += 10f }
        x = r; while (x > l) { sel.extendLasso(x, b); x -= 10f }
        y = b; while (y > t) { sel.extendLasso(l, y); y -= 10f }
    }

    @Test fun `a lasso around a text box catches it, and one beside it does not`() {
        val box = TextBox(9L, 100f, 100f, 200f, "caught")
        val sel = Selection()
        lassoRect(sel, 80f, 80f, 320f, 200f)
        assertEquals(1, sel.endLasso(emptyList(), listOf(box)))
        assertTrue(9L in sel.ids); assertEquals(1, sel.textCount)
        // True by construction whatever the metrics: with one thing caught, endLasso sets the
        // selection's bounds to that thing's bounds. The union is checked in the next test, where
        // a stroke and a box have to share one frame (2026-09-23).
        assertTrue(sel.bounds.contains(box.bounds()))
        val sel2 = Selection()
        lassoRect(sel2, 400f, 80f, 600f, 200f)
        assertEquals(0, sel2.endLasso(emptyList(), listOf(box)))
    }

    @Test fun `strokes and a box in one loop come out as one selection with the box counted`() {
        val s = Stroke.of(1L, Tool.PEN, 3f, floatArrayOf(110f, 110f, 0.5f, 0f, 130f, 110f, 0.5f, 8f))
        val box = TextBox(2L, 100f, 140f, 150f, "under the ink")
        val sel = Selection()
        lassoRect(sel, 80f, 80f, 320f, 260f)
        assertEquals(2, sel.endLasso(listOf(s), listOf(box)))
        assertEquals(1, sel.textCount)
        // The handles go around everything that was caught. Measured for real, "under the ink"
        // wraps in its 150 box to two lines, 134 wide and 75 tall, so the frame has to reach well
        // below the stroke; under the legacy shadow it was one line 13 wide (2026-09-23).
        assertEquals(2, box.layout.lineCount)
        assertTrue("${sel.bounds} should hold the box ${box.bounds()}", sel.bounds.contains(box.bounds()))
        assertTrue("${sel.bounds} should hold the stroke ${s.inkedBounds()}", sel.bounds.contains(s.inkedBounds()))
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)   // the text-bounds case needs real metrics; see assertTextIsMeasured
class ProportionalResizeTest {
    @Test fun theMeasurementIsReal() = assertTextIsMeasured()

    private fun lassoRect(sel: Selection, l: Float, t: Float, r: Float, b: Float) {
        sel.beginLasso(l, t)
        var x = l; while (x < r) { sel.extendLasso(x, t); x += 10f }
        var y = t; while (y < b) { sel.extendLasso(r, y); y += 10f }
        x = r; while (x > l) { sel.extendLasso(x, b); x -= 10f }
        y = b; while (y > t) { sel.extendLasso(l, y); y -= 10f }
    }

    @Test fun `a corner drag keeps the selection's ratio`() {
        val s = Stroke.of(1L, Tool.PEN, 3f, floatArrayOf(100f, 100f, 0.5f, 0f, 300f, 200f, 0.5f, 8f))
        val sel = Selection()
        lassoRect(sel, 80f, 80f, 320f, 220f)
        sel.endLasso(listOf(s))
        val b = sel.displayBounds()
        val ratio = b.width() / b.height()
        // pull the bottom right corner mostly sideways: the box must still grow in both axes
        sel.beginDrag(Selection.Grip.BOTTOM_RIGHT, b.right, b.bottom)
        sel.dragTo(b.right + 200f, b.bottom + 5f)
        val a = sel.displayBounds()
        assertEquals(ratio, a.width() / a.height(), 0.01f)
        assertTrue(a.width() > b.width() && a.height() > b.height())
        assertEquals(b.left, a.left, 0.01f); assertEquals(b.top, a.top, 0.01f)
    }

    @Test fun `text bounds hug the widest line, not the wrap width`() {
        val box = TextBox(1L, 0f, 0f, 1000f, "Hi", 30f)
        assertTrue("bounds ${box.bounds()} should be far narrower than the wrap width", box.bounds().width() < 200f)
        // Narrower than 200 alone was also true of the legacy shadow's 2-wide "Hi", and of a box
        // collapsed to nothing. Hugging the line means being as wide as the words themselves. This
        // compares the layout against the same Paint's own measure, so it still passed when both
        // were fake (2 and 2); that the measure is real is theMeasurementIsReal's job, above
        // (2026-09-23).
        assertEquals(TextRenderer.widestLine("Hi", 30f, 0, false), box.bounds().width(), 1f)
    }
}
