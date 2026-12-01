// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.graphics.Matrix
import com.bookedos.inknotes.data.Page
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Undo, which is the feature people trust without thinking about it and therefore the one that
 * must not be approximately right.
 *
 * The case that matters most is undoing an erase: the ids alone would restore nothing, so the
 * strokes themselves have to be held. If this test ever passes by restoring a stroke with the
 * right id but different points, the work is gone and the app will look like it worked.
 */
@RunWith(RobolectricTestRunner::class)
class PageUndoTest {

    private fun newPage(): Page {
        val f = File.createTempFile("undo", ".ink").also { it.delete() }
        return Page(f).also { it.load() }
    }

    private fun stroke(p: Page, x: Float, y: Float, n: Int = 10) = Stroke.of(
        p.newStrokeId(), Tool.PEN, 3f,
        FloatArray(n * Stroke.STRIDE) { i ->
            when (i % Stroke.STRIDE) {
                0 -> x + (i / Stroke.STRIDE) * 2f
                1 -> y + (i / Stroke.STRIDE) * 0.5f
                2 -> 0.5f
                else -> (i / Stroke.STRIDE).toFloat()
            }
        },
    )

    @Test fun `undo removes the stroke that was just drawn`() {
        val p = newPage()
        p.add(stroke(p, 10f, 10f))
        assertEquals(1, p.strokeCount)
        assertTrue(p.canUndo)
        assertNotNull(p.undo())
        assertEquals(0, p.strokeCount)
    }

    @Test fun `undoing an erase puts the exact strokes back`() {
        val p = newPage()
        val a = stroke(p, 10f, 10f); val b = stroke(p, 200f, 300f)
        p.add(a); p.add(b)
        p.remove(listOf(a.id, b.id))
        assertEquals("both are gone", 0, p.strokeCount)

        assertNotNull(p.undo())
        assertEquals("both come back", 2, p.strokeCount)

        val backA = p.strokes.first { it.id == a.id }
        assertEquals(a.pointCount, backA.pointCount)
        for (i in 0 until a.pointCount) {
            // the geometry, not just the id: restoring a stroke in the wrong place is the same as
            // losing it, only harder to notice
            assertEquals(a.x(i), backA.x(i), 0.0001f)
            assertEquals(a.y(i), backA.y(i), 0.0001f)
        }
    }

    @Test fun `redo puts back what undo took away`() {
        val p = newPage()
        p.add(stroke(p, 10f, 10f))
        p.undo()
        assertTrue(p.canRedo)
        assertNotNull(p.redo())
        assertEquals(1, p.strokeCount)
    }

    @Test fun `a new edit clears the redo history`() {
        val p = newPage()
        p.add(stroke(p, 10f, 10f))
        p.undo()
        assertTrue(p.canRedo)
        p.add(stroke(p, 50f, 50f))
        assertFalse("drawing after an undo must not leave a stale redo", p.canRedo)
    }

    @Test fun `undo of a move returns the strokes to where they were`() {
        val p = newPage()
        val s = stroke(p, 100f, 100f)
        p.add(s)
        val x0 = p.strokes.first().x(0)
        p.transform(listOf(s.id), Matrix().apply { setTranslate(40f, 0f) })
        assertEquals(x0 + 40f, p.strokes.first().x(0), 0.001f)
        p.undo()
        assertEquals(x0, p.strokes.first().x(0), 0.001f)
    }

    @Test fun `undo repeated past the start is harmless`() {
        val p = newPage()
        p.add(stroke(p, 10f, 10f))
        repeat(5) { p.undo() }
        assertEquals(0, p.strokeCount)
        assertFalse(p.canUndo)
    }

    /** Reopening is the real test of the log: the page has to come back as it was left. */
    @Test fun `a page reopens with everything that was on it`() {
        val f = File.createTempFile("reopen", ".ink").also { it.delete() }
        val first = Page(f).also { it.load() }
        val a = stroke(first, 10f, 10f); val b = stroke(first, 400f, 900f)
        first.add(a); first.add(b)
        first.remove(listOf(a.id))
        first.close()

        val second = Page(f).also { it.load() }
        assertEquals("the erased one must stay erased", 1, second.strokeCount)
        assertEquals(b.id, second.strokes.first().id)
        assertEquals(b.pointCount, second.strokes.first().pointCount)
        // and a new stroke must not reuse an id that is already in the file
        assertTrue(second.newStrokeId() > b.id)
    }
}
