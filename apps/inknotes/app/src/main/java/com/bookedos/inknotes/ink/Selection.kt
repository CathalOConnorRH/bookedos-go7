// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ink

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF

/**
 * A lasso and the strokes it caught.
 *
 * Everything here is in DOCUMENT coordinates, so a selection survives scrolling and zooming: what
 * was picked stays picked, and a handle dragged at one zoom moves the ink by the same amount in
 * the page as it would at another.
 *
 * Membership is decided per stroke, not per point, because half a letter is never what anyone
 * meant to select. A stroke joins the selection when most of it is inside the loop.
 */
class Selection {

    /** The lasso outline being drawn, or the last one drawn, in document coordinates. */
    private val lassoX = ArrayList<Float>()
    private val lassoY = ArrayList<Float>()

    var ids: Set<Long> = emptySet(); private set
    /** The union of the selected strokes' inked bounds, in document coordinates. */
    val bounds = RectF()

    val isEmpty: Boolean get() = ids.isEmpty()

    /** Accumulated while a move or resize is in progress, applied to the page when it ends. */
    val pending = Matrix()
    var dragging = false; private set

    // ------------------------------------------------------------------ drawing the lasso

    fun beginLasso(x: Float, y: Float) {
        lassoX.clear(); lassoY.clear()
        lassoX.add(x); lassoY.add(y)
    }

    fun extendLasso(x: Float, y: Float) {
        // skip samples that add nothing: a lasso is a shape, not a recording
        val n = lassoX.size
        if (n > 0) {
            val dx = x - lassoX[n - 1]; val dy = y - lassoY[n - 1]
            if (dx * dx + dy * dy < 4f) return
        }
        lassoX.add(x); lassoY.add(y)
    }

    /** How many of the caught things are text boxes, so the rail can say "items" not "lines". */
    var textCount = 0; private set

    /**
     * Close the loop and work out what is inside it. Returns the number of things caught.
     *
     * A stroke joins when most of its points are inside. A text box joins when its center is:
     * a box is one thing, and a loop drawn around the middle of a paragraph meant the paragraph.
     */
    fun endLasso(strokes: Collection<Stroke>, texts: Collection<TextBox> = emptyList()): Int {
        if (lassoX.size < 3) { clear(); return 0 }
        val lassoBounds = RectF(lassoX[0], lassoY[0], lassoX[0], lassoY[0])
        for (i in lassoX.indices) {
            if (lassoX[i] < lassoBounds.left) lassoBounds.left = lassoX[i]
            if (lassoX[i] > lassoBounds.right) lassoBounds.right = lassoX[i]
            if (lassoY[i] < lassoBounds.top) lassoBounds.top = lassoY[i]
            if (lassoY[i] > lassoBounds.bottom) lassoBounds.bottom = lassoY[i]
        }

        val caught = HashSet<Long>()
        val area = RectF()
        for (s in strokes) {
            val b = s.bounds
            if (!RectF.intersects(b, lassoBounds)) continue     // cheap rejection first
            var inside = 0
            for (i in 0 until s.pointCount) if (contains(s.x(i), s.y(i))) inside++
            if (inside >= s.pointCount * INSIDE_FRACTION) {
                caught.add(s.id)
                val ib = s.inkedBounds()
                if (area.isEmpty) area.set(ib) else area.union(ib)
            }
        }
        textCount = 0
        for (t in texts) {
            val b = t.bounds()
            if (!RectF.intersects(b, lassoBounds)) continue
            if (contains(b.centerX(), b.centerY())) {
                caught.add(t.id); textCount++
                if (area.isEmpty) area.set(b) else area.union(b)
            }
        }
        ids = caught
        bounds.set(area)
        pending.reset()
        return caught.size
    }

    /**
     * Is (x, y) inside the loop? Picture a ray leaving the point and heading for the page's far
     * side, and count how many sides of the loop it passes through: an odd count means the point
     * is enclosed, an even one that it is outside, however bent the loop is. The last point joins
     * back to the first, so the loop counts as closed whether or not the pen returned.
     *
     * Rewritten in this form on 2026-09-26: the provenance sweep found the earlier version
     * followed a published point-in-polygon routine line for line. This one walks each side
     * forward and finds where it meets the point's height; SelectionTest pins that every answer
     * on a grid of 1,728 points is the same as before.
     */
    private fun contains(x: Float, y: Float): Boolean {
        var crossings = 0
        val n = lassoX.size
        for (k in 0 until n) {
            val next = if (k + 1 == n) 0 else k + 1
            val ay = lassoY[k]; val by = lassoY[next]
            // a side lying wholly above the point's height, or wholly below it, never meets the ray
            if ((ay > y) == (by > y)) continue
            val ax = lassoX[k]; val bx = lassoX[next]
            val t = (y - ay) / (by - ay)          // how far along the side that height comes
            val cx = ax + t * (bx - ax)
            if (cx > x) crossings++               // met beyond the point, so on the ray
        }
        return crossings % 2 == 1
    }

    /** The lasso as a path for drawing, in whatever space [transform] maps document space into. */
    fun lassoPath(transform: Matrix?, out: Path): Path {
        out.rewind()
        if (lassoX.size < 2) return out
        out.moveTo(lassoX[0], lassoY[0])
        for (i in 1 until lassoX.size) out.lineTo(lassoX[i], lassoY[i])
        out.close()
        if (transform != null) out.transform(transform)
        return out
    }

    fun hasLasso() = lassoX.size >= 2

    /** The whole loop so far, in document coordinates, or null before it has two points. */
    fun lassoBounds(): RectF {
        val r = RectF()
        for (i in lassoX.indices) { if (i == 0) r.set(lassoX[0], lassoY[0], lassoX[0], lassoY[0]) else r.union(lassoX[i], lassoY[i]) }
        return r
    }

    /** The last few points of the loop: what a fast update has to cover after one more sample. */
    fun lassoTailBounds(): RectF? {
        val n = lassoX.size
        if (n == 0) return null
        val from = maxOf(0, n - 3)
        val r = RectF(lassoX[from], lassoY[from], lassoX[from], lassoY[from])
        for (i in from until n) r.union(lassoX[i], lassoY[i])
        return r
    }

    fun clearLasso() { lassoX.clear(); lassoY.clear() }

    fun clear() { ids = emptySet(); textCount = 0; bounds.setEmpty(); pending.reset(); lassoX.clear(); lassoY.clear(); dragging = false }

    // ------------------------------------------------------------------ moving and resizing

    /** Which part of the selection a touch at this document point has hold of. */
    enum class Grip { NONE, MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    /** @param reach the handle's catch radius in document units, so it scales with zoom */
    fun gripAt(x: Float, y: Float, reach: Float): Grip {
        if (isEmpty) return Grip.NONE
        val b = displayBounds()
        // On a small selection a fixed catch radius covers the whole box, every touch lands on a
        // corner, and the thing can be resized but never moved. Capping the reach at a third of
        // the box keeps a middle to grab however little was selected, which for one short word is
        // exactly the case that matters.
        val r = minOf(reach, b.width() / 3f, b.height() / 3f).coerceAtLeast(1f)
        fun near(hx: Float, hy: Float) =
            Math.abs(x - hx) <= r && Math.abs(y - hy) <= r
        return when {
            near(b.left, b.top) -> Grip.TOP_LEFT
            near(b.right, b.top) -> Grip.TOP_RIGHT
            near(b.left, b.bottom) -> Grip.BOTTOM_LEFT
            near(b.right, b.bottom) -> Grip.BOTTOM_RIGHT
            b.contains(x, y) -> Grip.MOVE
            else -> Grip.NONE
        }
    }

    /** The bounds as they appear right now, including a move or resize still under the finger. */
    fun displayBounds(): RectF = RectF(bounds).also { pending.mapRect(it) }

    private var grip = Grip.NONE
    private var startX = 0f
    private var startY = 0f
    private val startBounds = RectF()

    fun beginDrag(g: Grip, x: Float, y: Float) {
        grip = g; startX = x; startY = y
        startBounds.set(displayBounds())
        dragging = g != Grip.NONE
    }

    fun dragTo(x: Float, y: Float) {
        if (!dragging) return
        val dx = x - startX; val dy = y - startY
        val m = Matrix()
        if (grip == Grip.MOVE) {
            m.setTranslate(dx, dy)
        } else {
            // the opposite corner stays put, which is the only resize that does not also move the
            // thing being resized
            val anchorX = if (grip == Grip.TOP_LEFT || grip == Grip.BOTTOM_LEFT) startBounds.right else startBounds.left
            val anchorY = if (grip == Grip.TOP_LEFT || grip == Grip.TOP_RIGHT) startBounds.bottom else startBounds.top
            val w = startBounds.width(); val h = startBounds.height()
            if (w < 1f || h < 1f) return
            val movingX = if (grip == Grip.TOP_LEFT || grip == Grip.BOTTOM_LEFT) startBounds.left else startBounds.right
            val movingY = if (grip == Grip.TOP_LEFT || grip == Grip.TOP_RIGHT) startBounds.top else startBounds.bottom
            // One scale for both axes, so a corner drag makes the selection larger or smaller and
            // never squashes it: the ratio of what was selected is kept. The scale is how far the
            // corner is from the anchor now against how far it was.
            val d0 = kotlin.math.hypot(movingX - anchorX, movingY - anchorY)
            val d1 = kotlin.math.hypot(movingX + dx - anchorX, movingY + dy - anchorY)
            if (d0 < 1f) return
            // never let a drag through the anchor turn the ink inside out or to nothing
            val sc = (d1 / d0).coerceIn(MIN_SCALE, MAX_SCALE)
            m.setScale(sc, sc, anchorX, anchorY)
        }
        pending.set(m)
    }

    /** The drag was taken away (a cancel): nothing moves and nothing is committed. */
    fun cancelDrag() { dragging = false; grip = Grip.NONE; pending.reset() }

    /** Finish the drag and return the transform to commit, or null if it changed nothing. */
    fun endDrag(): Matrix? {
        dragging = false; grip = Grip.NONE
        if (pending.isIdentity) return null
        val m = Matrix(pending)
        // bounds move with the ink, so the selection stays selected where it now is
        pending.mapRect(bounds)
        pending.reset()
        return m
    }

    companion object {
        /** How much of a stroke must be inside the loop for the whole stroke to come with it. */
        private const val INSIDE_FRACTION = 0.6f
        private const val MIN_SCALE = 0.1f
        private const val MAX_SCALE = 10f
    }
}
