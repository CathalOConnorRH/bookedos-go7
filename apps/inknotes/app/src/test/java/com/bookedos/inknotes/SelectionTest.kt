// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.ink.Selection
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The lasso, and the two things it must never do: catch what it did not enclose, or lose what it did. */
@RunWith(RobolectricTestRunner::class)
class SelectionTest {

    private var id = 1L
    private fun strokeAt(x: Float, y: Float, len: Float = 30f): Stroke {
        val n = 8
        return Stroke.of(id++, Tool.PEN, 3f, FloatArray(n * Stroke.STRIDE) { i ->
            val k = (i / Stroke.STRIDE).toFloat() / (n - 1)
            when (i % Stroke.STRIDE) { 0 -> x + k * len; 1 -> y; 2 -> 0.5f; else -> k * 10f }
        })
    }

    private fun lassoRect(sel: Selection, l: Float, t: Float, r: Float, b: Float) {
        sel.beginLasso(l, t)
        // deliberately walked as a path, as a finger would, not handed a rectangle
        var x = l; while (x < r) { sel.extendLasso(x, t); x += 10f }
        var y = t; while (y < b) { sel.extendLasso(r, y); y += 10f }
        x = r; while (x > l) { sel.extendLasso(x, b); x -= 10f }
        y = b; while (y > t) { sel.extendLasso(l, y); y -= 10f }
    }

    @Test fun `a loop catches what is inside it and nothing else`() {
        val inside = strokeAt(120f, 150f)
        val outside = strokeAt(600f, 150f)
        val sel = Selection()
        lassoRect(sel, 100f, 100f, 300f, 200f)
        val n = sel.endLasso(listOf(inside, outside))
        assertEquals(1, n)
        assertEquals(setOf(inside.id), sel.ids)
    }

    @Test fun `a stroke mostly outside the loop is not caught`() {
        // starts inside, runs well out of the loop: taking it would drag half a word along
        val straddling = strokeAt(280f, 150f, len = 300f)
        val sel = Selection()
        lassoRect(sel, 100f, 100f, 300f, 200f)
        assertEquals(0, sel.endLasso(listOf(straddling)))
    }

    @Test fun `too few points is not a loop`() {
        val sel = Selection()
        sel.beginLasso(10f, 10f); sel.extendLasso(90f, 10f)
        assertEquals(0, sel.endLasso(listOf(strokeAt(20f, 10f))))
        assertTrue(sel.isEmpty)
    }

    @Test fun `moving reports a translation and takes the bounds with it`() {
        val s = strokeAt(120f, 150f)
        val sel = Selection()
        lassoRect(sel, 100f, 100f, 300f, 200f)
        sel.endLasso(listOf(s))
        val before = sel.displayBounds()

        sel.beginDrag(Selection.Grip.MOVE, 150f, 150f)
        sel.dragTo(190f, 170f)
        val m = sel.endDrag()
        assertNotNull(m)
        val v = FloatArray(9).also { m!!.getValues(it) }
        assertEquals(40f, v[2], 0.01f)      // translate x
        assertEquals(20f, v[5], 0.01f)      // translate y
        assertEquals("the selection follows the ink it moved",
            before.left + 40f, sel.displayBounds().left, 0.01f)
    }

    @Test fun `resizing holds the opposite corner still`() {
        val s = strokeAt(120f, 150f)
        val sel = Selection()
        lassoRect(sel, 100f, 100f, 300f, 200f)
        sel.endLasso(listOf(s))
        val b = sel.displayBounds()

        // drag the bottom right outward; the top left must not move
        sel.beginDrag(Selection.Grip.BOTTOM_RIGHT, b.right, b.bottom)
        sel.dragTo(b.right + 50f, b.bottom + 25f)
        val after = sel.displayBounds()
        assertEquals(b.left, after.left, 0.01f)
        assertEquals(b.top, after.top, 0.01f)
        assertTrue("it should have grown", after.width() > b.width())
        sel.endDrag()
    }

    @Test fun `a drag that changed nothing commits nothing`() {
        val s = strokeAt(120f, 150f)
        val sel = Selection()
        lassoRect(sel, 100f, 100f, 300f, 200f)
        sel.endLasso(listOf(s))
        sel.beginDrag(Selection.Grip.MOVE, 150f, 150f)
        assertNull("a tap is not a move and must not write an operation", sel.endDrag())
    }

    @Test fun `a grip is only found where the handles are`() {
        val s = strokeAt(120f, 150f)
        val sel = Selection()
        lassoRect(sel, 100f, 100f, 300f, 200f)
        sel.endLasso(listOf(s))
        val b = sel.displayBounds()
        assertEquals(Selection.Grip.TOP_LEFT, sel.gripAt(b.left, b.top, 20f))
        assertEquals(Selection.Grip.MOVE, sel.gripAt(b.centerX(), b.centerY(), 20f))
        assertEquals(Selection.Grip.NONE, sel.gripAt(b.right + 500f, b.bottom + 500f, 20f))
    }

    // ------------------------------------------------------------------ the inside test itself

    /** A loop through exactly these corners, in order, left open for endLasso to close. */
    private fun lassoThrough(sel: Selection, vararg xy: Float) {
        sel.beginLasso(xy[0], xy[1])
        var k = 2
        while (k < xy.size) { sel.extendLasso(xy[k], xy[k + 1]); k += 2 }
    }

    /**
     * Which of a grid of one-point strokes a loop catches, as rows of '#' (caught) and '.' (not).
     * The grid is offset by odd fractions so that no point sits exactly on an edge, where the
     * answer depends on rounding rather than on the shape.
     */
    private fun catchMap(vararg corners: Float): String {
        val sel = Selection()
        lassoThrough(sel, *corners)
        val grid = ArrayList<Stroke>()
        val names = HashMap<Long, Pair<Int, Int>>()
        // one stroke per grid cell, numbered along the rows
        for (cell in 0 until ROWS * COLS) {
            val across = cell % COLS; val down = cell / COLS
            val s = Stroke.of(id++, Tool.PEN, 3f, floatArrayOf(GRID_X0 + across * GRID_STEP, GRID_Y0 + down * GRID_STEP, 0.5f, 0f))
            grid.add(s); names[s.id] = down to across
        }
        sel.endLasso(grid)
        val cells = Array(ROWS) { CharArray(COLS) { '.' } }
        for (caught in sel.ids) names[caught]?.let { (r, c) -> cells[r][c] = '#' }
        return cells.joinToString("\n") { String(it) }
    }

    @Test fun `a C-shaped loop leaves its mouth empty and takes its body`() {
        // the lasso tests above draw rectangles only; a real loop is often bent around what it wants
        val inMouth = strokeAt(220f, 250f, len = 120f)
        val inTopArm = strokeAt(200f, 140f, len = 150f)
        val inSpine = strokeAt(120f, 200f, len = 40f)
        val sel = Selection()
        lassoThrough(sel, 100f, 100f, 400f, 100f, 400f, 180f, 180f, 180f, 180f, 320f, 400f, 320f, 400f, 400f, 100f, 400f)
        assertEquals(2, sel.endLasso(listOf(inMouth, inTopArm, inSpine)))
        assertEquals(setOf(inTopArm.id, inSpine.id), sel.ids)
    }

    /**
     * Pinned on 2026-09-26 from the inside test as it was before its rewrite (the provenance sweep
     * found it followed a published routine line for line). The rewrite counts the same crossings
     * its own way, so every one of these 1,728 points must land where it did before.
     */
    @Test fun `the inside test answers as it did before the rewrite`() {
        for ((name, corners) in SHAPES) assertEquals(name, BEFORE.getValue(name), catchMap(*corners))
    }

    private companion object {
        const val ROWS = 24
        const val COLS = 24
        const val GRID_X0 = 83.37f
        const val GRID_Y0 = 81.91f
        const val GRID_STEP = 14.13f
        /** A C with its mouth to the right, a five-pointed star drawn in one line, and a lopsided kite. */
        val SHAPES = linkedMapOf(
            "c" to floatArrayOf(100f, 100f, 400f, 100f, 400f, 180f, 180f, 180f, 180f, 320f, 400f, 320f, 400f, 400f, 100f, 400f),
            "one-line star" to floatArrayOf(250f, 90f, 340f, 400f, 95f, 205f, 405f, 205f, 160f, 400f),
            "kite" to floatArrayOf(130f, 240f, 260f, 95f, 395f, 170f, 330f, 390f, 210f, 330f),
        )
        /** What the old inside test caught on the grid, per shape. */
        val BEFORE = mapOf(
            "c" to """
                ........................
                ........................
                ..#####################.
                ..#####################.
                ..#####################.
                ..#####################.
                ..#####################.
                ..#####.................
                ..#####.................
                ..#####.................
                ..#####.................
                ..#####.................
                ..#####.................
                ..#####.................
                ..#####.................
                ..#####.................
                ..#####.................
                ..#####################.
                ..#####################.
                ..#####################.
                ..#####################.
                ..#####################.
                ..#####################.
                ........................
            """.trimIndent(),
            "one-line star" to """
                ........................
                ........................
                ............#...........
                ............#...........
                ...........##...........
                ...........###..........
                ...........###..........
                ..........####..........
                ..........####..........
                ..########.....########.
                ...#######.....#######..
                ....#####......#####....
                .....####.......###.....
                .......##.......##......
                ................#.......
                ........#......#........
                ........##....###.......
                ........####.####.......
                .......#####.####.......
                .......###....####......
                .......##.......##......
                ......##.........#......
                ......#...........#.....
                ........................
            """.trimIndent(),
            "kite" to """
                ........................
                ........................
                ............###.........
                ...........######.......
                ..........#########.....
                .........###########....
                ........##############..
                ........##############..
                .......###############..
                ......################..
                .....################...
                ....#################...
                .....################...
                .....################...
                ......##############....
                .......#############....
                ........############....
                .........##########.....
                ..........#########.....
                ............#######.....
                ..............####......
                ................##......
                ........................
                ........................
            """.trimIndent(),
        )
    }
}
