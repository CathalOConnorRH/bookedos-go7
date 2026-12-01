// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ink

import android.graphics.RectF

/** What drew a stroke. The eraser removes strokes rather than making them, so it is not here. */
enum class Tool {
    PEN, PENCIL, HIGHLIGHTER, FINELINER, FOUNTAIN, BRUSH, CALLIGRAPHY, MARKER,
    SOFT, OPACITY, CHARCOAL, PASTEL, INKING, CARTOONIST, OILS
}

/** What to call a brush, for accessibility and the export sheet. The picker shows the stroke, not the word. */
fun Tool.label(): String = when (this) {
    Tool.PEN -> "Pen"; Tool.FINELINER -> "Hard round"; Tool.FOUNTAIN -> "Pressure size"
    Tool.BRUSH -> "Brush"; Tool.PENCIL -> "Pencil"; Tool.HIGHLIGHTER -> "Highlighter"
    Tool.CALLIGRAPHY -> "Calligraphy"; Tool.MARKER -> "Marker"
    Tool.SOFT -> "Soft round"; Tool.OPACITY -> "Pressure opacity"; Tool.CHARCOAL -> "Charcoal"
    Tool.PASTEL -> "Pastel"; Tool.INKING -> "Inking, thick and thin"; Tool.CARTOONIST -> "Cartoonist ink"
    Tool.OILS -> "Oils"
}
/** The brushes the picker offers, in grid order. Ordinals are the file format: append only. */
val BRUSHES = listOf(
    Tool.PEN, Tool.FINELINER,
    Tool.SOFT, Tool.FOUNTAIN,
    Tool.OPACITY, Tool.BRUSH,
    Tool.INKING, Tool.CARTOONIST,
    Tool.CALLIGRAPHY, Tool.PENCIL,
    Tool.CHARCOAL, Tool.PASTEL,
    Tool.OILS, Tool.MARKER,
)

/**
 * One stroke, as the digitizer reported it.
 *
 * Points are packed four floats at a time rather than kept as objects: a written page runs to
 * tens of thousands of points and an object each would cost more in allocation and cache misses
 * than the drawing itself.
 *
 *     [x, y, pressure, tMs, x, y, pressure, tMs, ...]
 *
 * x and y are DOCUMENT coordinates, independent of zoom and scroll. pressure is 0..1 as reported,
 * not rescaled. tMs is milliseconds since the stroke began, which is what handwriting recognition
 * wants and what any later velocity work would need.
 *
 * These are the original samples. Nothing here is smoothed, resampled or predicted: those are
 * rendering choices and they are made on the way to the screen, so that turning one off later
 * cannot have destroyed anything.
 */
class Stroke(
    val id: Long,
    val tool: Tool,
    /** Nominal width in document units at pressure 0.5. Pressure varies it around this. */
    val width: Float,
    private var pts: FloatArray,
    private var count: Int,
) {
    val pointCount: Int get() = count

    fun x(i: Int) = pts[i * STRIDE]
    fun y(i: Int) = pts[i * STRIDE + 1]
    fun pressure(i: Int) = pts[i * STRIDE + 2]
    fun timeMs(i: Int) = pts[i * STRIDE + 3]

    private var boundsCache: RectF? = null

    /** Geometry only. Callers that need the inked area must grow this by the stroke width. */
    val bounds: RectF
        get() = boundsCache ?: computeBounds().also { boundsCache = it }

    private fun computeBounds(): RectF {
        if (count == 0) return RectF()
        var l = pts[0]; var t = pts[1]; var r = l; var b = t
        for (i in 1 until count) {
            val x = pts[i * STRIDE]; val y = pts[i * STRIDE + 1]
            if (x < l) l = x; if (x > r) r = x
            if (y < t) t = y; if (y > b) b = y
        }
        return RectF(l, t, r, b)
    }

    /**
     * The area this stroke actually inks: its geometry grown by how far its brush can put ink from a point
     * ([StrokeRenderer.reach]). It used to be grown by the pen's widest line for every brush, and the highlighter's
     * band, a pressed brush and the soft round's edge lay outside it: an erase or an undo asked the panel to clean a box
     * smaller than the stroke (2026-10-01, found in the sweep).
     */
    fun inkedBounds(): RectF {
        val r = RectF(bounds)
        val grow = inkReach()
        r.inset(-grow, -grow)
        return r
    }

    private fun inkReach(): Float = maxOf(width * MAX_PRESSURE_GAIN / 2f, StrokeRenderer.reach(tool, width)) + 1f

    /** [inkedBounds] meets [r], without making a rectangle to ask: the eraser asks this of every stroke at every sample. */
    fun inkedIntersects(r: RectF): Boolean {
        val b = bounds; val g = inkReach()
        return b.left - g < r.right && r.left < b.right + g && b.top - g < r.bottom && r.top < b.bottom + g
    }

    fun forEachPoint(action: (x: Float, y: Float, p: Float) -> Unit) {
        for (i in 0 until count) action(pts[i * STRIDE], pts[i * STRIDE + 1], pts[i * STRIDE + 2])
    }

    /** The packed array, exactly [pointCount] * [STRIDE] long. For serialising and recognition. */
    fun packed(): FloatArray = if (pts.size == count * STRIDE) pts else pts.copyOf(count * STRIDE)

    companion object {
        const val STRIDE = 4
        /** The least the inked bounds are grown by, in nib widths across: the pen's own line at full pressure, with room. */
        const val MAX_PRESSURE_GAIN = 1.8f

        fun of(id: Long, tool: Tool, width: Float, packed: FloatArray) =
            Stroke(id, tool, width, packed, packed.size / STRIDE)
    }
}

/**
 * Collects samples during a stroke and hands back a [Stroke] when the pen lifts.
 *
 * Grows geometrically and is reused between strokes, so writing a page allocates a handful of
 * arrays rather than one per stroke. Nothing in here touches the screen.
 */
class StrokeBuilder {
    private var pts = FloatArray(256 * Stroke.STRIDE)
    private var count = 0
    private var startMs = 0L
    var tool: Tool = Tool.PEN; private set
    var width: Float = 3f; private set

    val pointCount: Int get() = count
    val isEmpty: Boolean get() = count == 0

    var minX = 0f; private set
    var minY = 0f; private set
    var maxX = 0f; private set
    var maxY = 0f; private set

    fun begin(tool: Tool, width: Float, timeMs: Long) {
        this.tool = tool; this.width = width
        count = 0; startMs = timeMs
    }

    fun add(x: Float, y: Float, pressure: Float, timeMs: Long) {
        if ((count + 1) * Stroke.STRIDE > pts.size) pts = pts.copyOf(pts.size * 2)
        val o = count * Stroke.STRIDE
        pts[o] = x; pts[o + 1] = y
        pts[o + 2] = pressure.coerceIn(0f, 1f)
        pts[o + 3] = (timeMs - startMs).toFloat()
        if (count == 0) { minX = x; maxX = x; minY = y; maxY = y }
        else {
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        count++
    }

    /** The most recent samples, for drawing the live tail without copying the array out. */
    fun lastX() = if (count > 0) pts[(count - 1) * Stroke.STRIDE] else 0f
    fun lastY() = if (count > 0) pts[(count - 1) * Stroke.STRIDE + 1] else 0f
    fun lastPressure() = if (count > 0) pts[(count - 1) * Stroke.STRIDE + 2] else 0.5f
    fun prevX() = if (count > 1) pts[(count - 2) * Stroke.STRIDE] else lastX()
    fun prevY() = if (count > 1) pts[(count - 2) * Stroke.STRIDE + 1] else lastY()

    fun build(id: Long): Stroke? {
        if (count == 0) return null
        return Stroke(id, tool, width, pts.copyOf(count * Stroke.STRIDE), count)
    }
}
