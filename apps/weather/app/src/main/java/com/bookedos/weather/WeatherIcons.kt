// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import com.bookedos.weather.core.Wmo
import kotlin.math.cos
import kotlin.math.sin

/**
 * The weather drawings, on booked-ui's 24 unit grid (Icons.kt) in our own construction: line drawings in ink, with a
 * solid part only where it must read at a glance (the bolt, the drops of drizzle). No grey, no fills behind them.
 */
object WeatherIcons {
    /** The stroke path and the solid path of [icon], in 24 units. */
    fun paths(icon: Wmo.Icon): Pair<Path, Path?> {
        val s = Path(); var f: Path? = null
        when (icon) {
            Wmo.Icon.CLEAR_DAY -> sun(s, 12f, 12f, 4.2f, 6.8f, 9.6f)
            Wmo.Icon.CLEAR_NIGHT -> moon(s, 12f, 12f, 8f)
            Wmo.Icon.PARTLY_DAY -> { sun(s, 8.5f, 8.5f, 2.9f, 4.7f, 6.6f); s.addPath(cloud(), shift(2.5f, 2.6f, 0.82f)) }
            Wmo.Icon.PARTLY_NIGHT -> { moon(s, 8.5f, 8.5f, 5.6f); s.addPath(cloud(), shift(2.5f, 2.6f, 0.82f)) }
            // overcast: a full cloud with a second one behind it, the hidden part of the one behind cut away
            Wmo.Icon.OVERCAST -> {
                val front = Path(cloud()).apply { transform(shift(-1.6f, 2.2f, 0.92f)) }
                val back = Path(cloud()).apply { transform(shift(3.2f, -3.4f, 0.72f)) }
                val outline = Path()
                Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1.7f; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }.getFillPath(back, outline)
                outline.op(front, Path.Op.DIFFERENCE)
                s.addPath(front); f = outline
            }
            // an unknown weather code: no drawing (the words say "Not available"), never a cloud that was not forecast
            Wmo.Icon.NONE -> {}
            Wmo.Icon.FOG -> {
                s.addPath(cloud(), shift(0f, -4.5f, 1f))
                s.moveTo(4f, 17f); s.lineTo(20f, 17f)
                s.moveTo(6f, 20.5f); s.lineTo(18f, 20.5f)
            }
            Wmo.Icon.DRIZZLE -> {
                s.addPath(cloud(), shift(0f, -4f, 1f))
                f = Path().apply { for ((x, y) in listOf(8f to 18f, 12f to 20.5f, 16f to 18f)) addCircle(x, y, 1.1f, Path.Direction.CW) }
            }
            Wmo.Icon.RAIN -> { s.addPath(cloud(), shift(0f, -4f, 1f)); drops(s, listOf(8f, 12f, 16f), 3.5f) }
            Wmo.Icon.HEAVY_RAIN -> { s.addPath(cloud(), shift(0f, -4.5f, 1f)); drops(s, listOf(6.5f, 10f, 13.5f, 17f), 5.5f) }
            Wmo.Icon.SNOW -> { s.addPath(cloud(), shift(0f, -4.5f, 1f)); flake(s, 8f, 18f); flake(s, 16f, 18f); flake(s, 12f, 21.2f) }
            Wmo.Icon.SLEET -> { s.addPath(cloud(), shift(0f, -4.5f, 1f)); drops(s, listOf(8.5f), 4.5f); flake(s, 15.5f, 19f) }
            Wmo.Icon.THUNDER -> {
                s.addPath(cloud(), shift(0f, -4.5f, 1f))
                f = Path().apply { moveTo(12.6f, 14f); lineTo(9.2f, 19f); lineTo(11.8f, 19f); lineTo(10.6f, 23f); lineTo(15f, 17.4f); lineTo(12.3f, 17.4f); lineTo(13.8f, 14f); close() }
            }
            Wmo.Icon.WIND -> {
                s.moveTo(3f, 9f); s.lineTo(14f, 9f); s.arcTo(RectF(12f, 4.5f, 17f, 9.5f), 90f, -270f)
                s.moveTo(3f, 13f); s.lineTo(18.5f, 13f); s.arcTo(RectF(16f, 13f, 21f, 18f), -90f, 270f)
                s.moveTo(3f, 17f); s.lineTo(10f, 17f)
            }
            Wmo.Icon.LOCATION -> {
                s.moveTo(12f, 21.5f)
                s.cubicTo(12f, 21.5f, 5f, 14.5f, 5f, 9.5f)
                s.arcTo(RectF(5f, 2.5f, 19f, 16.5f), 180f, 180f)
                s.cubicTo(19f, 14.5f, 12f, 21.5f, 12f, 21.5f); s.close()
                s.addCircle(12f, 9.5f, 2.6f, Path.Direction.CW)
            }
        }
        return s to f
    }

    /** The tab bar's glyphs: Now (sun and cloud), Hours (a clock face), Days (a calendar), Places (a pin). */
    enum class Tab { NOW, HOURS, DAYS, PLACES }

    fun tab(t: Tab): Pair<Path, Path?> = when (t) {
        Tab.NOW -> paths(Wmo.Icon.PARTLY_DAY)
        Tab.HOURS -> Path().apply {
            addCircle(12f, 12f, 8.5f, Path.Direction.CW)
            moveTo(12f, 7f); lineTo(12f, 12f); lineTo(15.5f, 14.5f)
        } to null
        Tab.DAYS -> Path().apply {
            addRoundRect(RectF(3.5f, 5f, 20.5f, 20.5f), 2f, 2f, Path.Direction.CW)
            moveTo(3.5f, 10f); lineTo(20.5f, 10f)
            moveTo(8f, 3f); lineTo(8f, 7f); moveTo(16f, 3f); lineTo(16f, 7f)
        } to Path().apply {
            for (y in listOf(13.5f, 17f)) for (x in listOf(8f, 12f, 16f)) addCircle(x, y, 1.1f, Path.Direction.CW)
        }
        Tab.PLACES -> paths(Wmo.Icon.LOCATION)
    }

    /** A cloud: three bumps on a flat base, 4.5..19.5 wide, its base at y 18. */
    private fun cloud(): Path = Path().apply {
        moveTo(16f, 18f); lineTo(8f, 18f)
        arcTo(RectF(4.5f, 11f, 11.5f, 18f), 90f, 180f)
        arcTo(RectF(7.5f, 6.5f, 16.5f, 15.5f), 192f, 146f)
        arcTo(RectF(12f, 10f, 20f, 18f), 290f, 160f)
        close()
    }

    private fun shift(dx: Float, dy: Float, scale: Float) = Matrix().apply { setScale(scale, scale, 12f, 12f); postTranslate(dx, dy) }

    private fun sun(p: Path, cx: Float, cy: Float, r: Float, r1: Float, r2: Float) {
        p.addCircle(cx, cy, r, Path.Direction.CW)
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            p.moveTo(cx + r1 * cos(a).toFloat(), cy + r1 * sin(a).toFloat()); p.lineTo(cx + r2 * cos(a).toFloat(), cy + r2 * sin(a).toFloat())
        }
    }

    /** A crescent: an outer arc and an inner arc meeting at two horns. */
    private fun moon(p: Path, cx: Float, cy: Float, r: Float) {
        val hornTop = Math.toRadians(-60.0); val hornBottom = Math.toRadians(60.0)
        p.moveTo(cx + r * cos(hornTop).toFloat(), cy + r * sin(hornTop).toFloat())
        p.arcTo(RectF(cx - r, cy - r, cx + r, cy + r), -60f, -240f)
        // the inner curve back to the top horn, bowed toward the outer edge
        p.quadTo(cx - r * 0.9f, cy, cx + r * cos(hornTop).toFloat(), cy + r * sin(hornTop).toFloat())
        p.close()
    }

    private fun drops(p: Path, xs: List<Float>, len: Float) {
        for (x in xs) { p.moveTo(x + 0.9f, 15.5f); p.lineTo(x - 0.9f, 15.5f + len) }
    }

    private fun flake(p: Path, cx: Float, cy: Float) {
        val r = 1.7f
        for (i in 0 until 3) {
            val a = Math.toRadians(90.0 + i * 60.0)
            p.moveTo(cx - r * cos(a).toFloat(), cy - r * sin(a).toFloat()); p.lineTo(cx + r * cos(a).toFloat(), cy + r * sin(a).toFloat())
        }
    }

    /** [icon] drawn into a new bitmap of [sizePx], in [tint] on clear (for the widgets). */
    fun bitmap(icon: Wmo.Icon, sizePx: Int, tint: Int, strokePx: Float): Bitmap {
        val b = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        WeatherIconDrawable(paths(icon), sizePx, tint, strokePx).apply { setBounds(0, 0, sizePx, sizePx) }.draw(Canvas(b))
        return b
    }
}

/**
 * [icon] at [sizePx] in [tint], its lines [strokePx] wide on the screen whatever its size (2 dp for small ones;
 * a large drawing gets a heavier line so it reads at arm's length).
 */
class WeatherIconDrawable(private val paths: Pair<Path, Path?>, private val sizePx: Int, private val tint: Int, private val strokePx: Float) : Drawable() {
    constructor(icon: Wmo.Icon, sizePx: Int, tint: Int, strokePx: Float) : this(WeatherIcons.paths(icon), sizePx, tint, strokePx)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx
    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        if (s <= 0f) return
        stroke.color = tint; fill.color = tint; stroke.strokeWidth = strokePx / s
        val save = canvas.save()
        canvas.translate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f)
        canvas.scale(s, s)
        canvas.drawPath(paths.first, stroke)
        paths.second?.let { canvas.drawPath(it, fill) }
        canvas.restoreToCount(save)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("deprecated in Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
