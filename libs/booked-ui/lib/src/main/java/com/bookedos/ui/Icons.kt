// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * The shared icon set, drawn here on a 24 unit grid at one stroke weight, in our own construction (no icon font, no
 * copied paths). Icons that must read at a glance are solid or upright-lined: on the panel thin slanted outlines fade
 * (BookedClock's play icon, 2026-09-23).
 */
enum class Icon {
    TAPE, CURRENCY, UNITS, SETTINGS, BACKSPACE, SWAP, CLOSE, BACK, PREVIOUS, NEXT, PIN, PINNED, CHECK, DELETE, COPY,
    LABEL, EXPORT, REFRESH, INFO, ADD, CALCULATOR, SEARCH, CHEVRON_DOWN,
    /** The system pages' back arrow (Settings, setup): a head and a stem. [BACK] stays the chevron. */
    ARROW_BACK;

    internal fun paths(): Pair<Path, Path?> {
        val s = Path(); var f: Path? = null
        when (this) {
            TAPE -> {
                // a paper tape: a strip with a torn foot and three printed lines
                s.moveTo(6f, 3f); s.lineTo(18f, 3f); s.lineTo(18f, 20.5f); s.lineTo(16f, 19f); s.lineTo(14f, 20.5f)
                s.lineTo(12f, 19f); s.lineTo(10f, 20.5f); s.lineTo(8f, 19f); s.lineTo(6f, 20.5f); s.close()
                s.moveTo(9f, 7.5f); s.lineTo(15f, 7.5f)
                s.moveTo(9f, 11f); s.lineTo(15f, 11f)
                s.moveTo(9f, 14.5f); s.lineTo(13f, 14.5f)
            }
            CURRENCY -> {
                s.addCircle(12f, 12f, 9f, Path.Direction.CW)
                s.moveTo(15f, 9f); s.cubicTo(14.2f, 7.6f, 9f, 7.2f, 9f, 9.9f); s.cubicTo(9f, 12.4f, 15f, 11.6f, 15f, 14.2f)
                s.cubicTo(15f, 16.9f, 9.8f, 16.6f, 9f, 15.1f)
                s.moveTo(12f, 5.8f); s.lineTo(12f, 7.4f); s.moveTo(12f, 16.6f); s.lineTo(12f, 18.2f)
            }
            UNITS -> {
                // a ruler with its marks
                s.addRect(2.5f, 8f, 21.5f, 16f, Path.Direction.CW)
                s.moveTo(6f, 8f); s.lineTo(6f, 11f)
                s.moveTo(9f, 8f); s.lineTo(9f, 11f)
                s.moveTo(12f, 8f); s.lineTo(12f, 12.5f)
                s.moveTo(15f, 8f); s.lineTo(15f, 11f)
                s.moveTo(18f, 8f); s.lineTo(18f, 11f)
            }
            SETTINGS -> {
                // three sliders: settings are levels and choices
                s.moveTo(4f, 6.5f); s.lineTo(20f, 6.5f); s.moveTo(4f, 12f); s.lineTo(20f, 12f); s.moveTo(4f, 17.5f); s.lineTo(20f, 17.5f)
                f = Path().apply {
                    addCircle(9f, 6.5f, 2.2f, Path.Direction.CW); addCircle(15.5f, 12f, 2.2f, Path.Direction.CW)
                    addCircle(7.5f, 17.5f, 2.2f, Path.Direction.CW)
                }
            }
            BACKSPACE -> {
                s.moveTo(8.5f, 5.5f); s.lineTo(20.5f, 5.5f); s.lineTo(20.5f, 18.5f); s.lineTo(8.5f, 18.5f); s.lineTo(3f, 12f); s.close()
                s.moveTo(11.5f, 9f); s.lineTo(17.5f, 15f); s.moveTo(17.5f, 9f); s.lineTo(11.5f, 15f)
            }
            SWAP -> {
                s.moveTo(8f, 4f); s.lineTo(8f, 20f); s.moveTo(4.5f, 7.5f); s.lineTo(8f, 4f); s.lineTo(11.5f, 7.5f)
                s.moveTo(16f, 4f); s.lineTo(16f, 20f); s.moveTo(12.5f, 16.5f); s.lineTo(16f, 20f); s.lineTo(19.5f, 16.5f)
            }
            CLOSE -> { s.moveTo(5.5f, 5.5f); s.lineTo(18.5f, 18.5f); s.moveTo(18.5f, 5.5f); s.lineTo(5.5f, 18.5f) }
            BACK -> { s.moveTo(15f, 4.5f); s.lineTo(7.5f, 12f); s.lineTo(15f, 19.5f) }
            PREVIOUS -> { s.moveTo(14.5f, 6f); s.lineTo(8.5f, 12f); s.lineTo(14.5f, 18f) }
            NEXT -> { s.moveTo(9.5f, 6f); s.lineTo(15.5f, 12f); s.lineTo(9.5f, 18f) }
            PIN, PINNED -> {
                s.moveTo(8.5f, 3.5f); s.lineTo(15.5f, 3.5f)
                s.moveTo(10f, 3.5f); s.lineTo(10f, 9.5f); s.lineTo(6.5f, 14f); s.lineTo(17.5f, 14f); s.lineTo(14f, 9.5f); s.lineTo(14f, 3.5f)
                s.moveTo(12f, 14f); s.lineTo(12f, 21f)
                if (this == PINNED) f = Path().apply {
                    moveTo(10f, 3.5f); lineTo(10f, 9.5f); lineTo(6.5f, 14f); lineTo(17.5f, 14f); lineTo(14f, 9.5f); lineTo(14f, 3.5f); close()
                }
            }
            CHECK -> { s.moveTo(4.5f, 12.5f); s.lineTo(9.5f, 17.5f); s.lineTo(19.5f, 6.5f) }
            DELETE -> {
                s.moveTo(4.5f, 6.5f); s.lineTo(19.5f, 6.5f)
                s.moveTo(9.5f, 6.5f); s.lineTo(9.5f, 4f); s.lineTo(14.5f, 4f); s.lineTo(14.5f, 6.5f)
                s.moveTo(6.5f, 6.5f); s.lineTo(7.5f, 20.5f); s.lineTo(16.5f, 20.5f); s.lineTo(17.5f, 6.5f)
                s.moveTo(10.5f, 10f); s.lineTo(10.5f, 17f); s.moveTo(13.5f, 10f); s.lineTo(13.5f, 17f)
            }
            COPY -> {
                // two pages (2026-11-18, the owner's picture): the front one with its top right corner folded, the back one
                // showing only where it peeks out at the left and the foot
                s.moveTo(10.5f, 3f); s.lineTo(15.5f, 3f); s.lineTo(19.5f, 7f); s.lineTo(19.5f, 15.5f)
                s.quadTo(19.5f, 17.5f, 17.5f, 17.5f); s.lineTo(10.5f, 17.5f); s.quadTo(8.5f, 17.5f, 8.5f, 15.5f)
                s.lineTo(8.5f, 5f); s.quadTo(8.5f, 3f, 10.5f, 3f); s.close()
                s.moveTo(8.5f, 7f); s.lineTo(6.5f, 7f); s.quadTo(4.5f, 7f, 4.5f, 9f); s.lineTo(4.5f, 19f)
                s.quadTo(4.5f, 21f, 6.5f, 21f); s.lineTo(13.5f, 21f); s.quadTo(15.5f, 21f, 15.5f, 19f); s.lineTo(15.5f, 17.5f)
            }
            LABEL -> {
                s.moveTo(3.5f, 3.5f); s.lineTo(11.5f, 3.5f); s.lineTo(20.5f, 12.5f); s.lineTo(12.5f, 20.5f); s.lineTo(3.5f, 11.5f); s.close()
                f = Path().apply { addCircle(8f, 8f, 1.6f, Path.Direction.CW) }
            }
            EXPORT -> {
                s.moveTo(8f, 9f); s.lineTo(5f, 9f); s.lineTo(5f, 20.5f); s.lineTo(19f, 20.5f); s.lineTo(19f, 9f); s.lineTo(16f, 9f)
                s.moveTo(12f, 14.5f); s.lineTo(12f, 3f); s.moveTo(8.5f, 6.5f); s.lineTo(12f, 3f); s.lineTo(15.5f, 6.5f)
            }
            REFRESH -> {
                s.addArc(RectF(4.5f, 4.5f, 19.5f, 19.5f), -60f, 300f)
                s.moveTo(15.5f, 2.8f); s.lineTo(16.2f, 6.4f); s.lineTo(12.6f, 7.1f)
            }
            INFO -> {
                s.addCircle(12f, 12f, 8.8f, Path.Direction.CW)
                s.moveTo(12f, 10.8f); s.lineTo(12f, 16.6f)
                f = Path().apply { addCircle(12f, 7.7f, 1.2f, Path.Direction.CW) }
            }
            ADD -> { s.moveTo(12f, 4.5f); s.lineTo(12f, 19.5f); s.moveTo(4.5f, 12f); s.lineTo(19.5f, 12f) }
            CALCULATOR -> {
                // a calculator: its body, the display, and two rows of keys
                s.addRoundRect(5f, 2.5f, 19f, 21.5f, 2f, 2f, Path.Direction.CW)
                s.addRect(8f, 5.5f, 16f, 9f, Path.Direction.CW)
                f = Path().apply {
                    for (y in listOf(13f, 17.5f)) for (x in listOf(8.5f, 12f, 15.5f)) addCircle(x, y, 1.15f, Path.Direction.CW)
                }
            }
            SEARCH -> { s.addCircle(10.5f, 10.5f, 6f, Path.Direction.CW); s.moveTo(15f, 15f); s.lineTo(20f, 20f) }
            CHEVRON_DOWN -> { s.moveTo(6.5f, 9.5f); s.lineTo(12f, 15f); s.lineTo(17.5f, 9.5f) }
            ARROW_BACK -> { s.moveTo(11f, 5f); s.lineTo(4f, 12f); s.lineTo(11f, 19f); s.moveTo(4f, 12f); s.lineTo(20.5f, 12f) }
        }
        return s to f
    }
}

/** [icon] at [sizePx], stroked (and filled where it has a solid part) in [tint]. */
class IconDrawable(val icon: Icon, private val sizePx: Int, private var tint: Int, private val weight: Float = 1.7f) : Drawable() {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val paths = icon.paths()
    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx
    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        if (s <= 0f) return
        stroke.color = tint; fill.color = tint; stroke.strokeWidth = weight
        val save = canvas.save()
        canvas.translate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f)
        canvas.scale(s, s)
        if (isAutoMirrored && layoutDirection == android.util.LayoutDirection.RTL) { canvas.translate(24f, 0f); canvas.scale(-1f, 1f) }
        canvas.drawPath(paths.first, stroke)
        paths.second?.let { canvas.drawPath(it, fill) }
        canvas.restoreToCount(save)
    }
    fun recolor(c: Int) { if (c != tint) { tint = c; invalidateSelf() } }
    /** A direction (the back arrow) points the other way in a right-to-left language. */
    override fun isAutoMirrored(): Boolean = icon == Icon.ARROW_BACK
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("deprecated in Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
