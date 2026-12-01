// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.bookedos.ui.Palette
import com.bookedos.ui.Ui
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The rate over time, in ink only (no colour, no fill that bands on e-ink): a 2 dp line, a dot on the newest day, three
 * dotted level lines with their values at the right, and dates under it. It is drawn once per change; nothing moves.
 *
 * Touch or drag on it for a day (2026-11-18, with a picture of a web chart's hover): a dotted line down that
 * day, a ring on the line, and a box above the chart with the rate and the day, "0.8932  Fri 30 Oct", in large ink.
 * It is redrawn only when the finger reaches another day, and stays until another touch or another span.
 */
class RateChart(ctx: Context) : View(ctx) {
    var points: List<Pair<LocalDate, Double>> = emptyList(); private set
    /** Shown in place of the line ("Getting rates back to 1999", a failure); empty when there is a line. */
    var message: String = ""; private set
    private var longSpan = false

    /** The day touched, as an index into [points], or -1. */
    var picked = -1; private set

    fun show(p: List<Pair<LocalDate, Double>>, msg: String = "") {
        points = p; message = msg; picked = -1
        longSpan = p.size > 1 && p.last().first.toEpochDay() - p.first().first.toEpochDay() > 300
        contentDescription = if (msg.isNotEmpty()) msg else if (p.size > 1) "Chart from ${p.first().first} to ${p.last().first}, ${label(p.minOf { it.second })} to ${label(p.maxOf { it.second })}" else ""
        invalidate()
    }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.REGULAR }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun label(v: Double): String {
        val digits = if (v >= 100) 1 else if (v >= 10) 2 else if (v >= 1) 3 else 4
        return String.format(Locale.getDefault(), "%.${digits}f", v)
    }

    private var plotLeft = 0f; private var plotRight = 0f

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (points.size < 2 || message.isNotEmpty() || plotRight <= plotLeft) return false
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val t0 = points.first().first.toEpochDay(); val t1 = points.last().first.toEpochDay()
                val day = t0 + ((e.x - plotLeft) / (plotRight - plotLeft)).coerceIn(0f, 1f) * (t1 - t0)
                val i = points.indices.minByOrNull { kotlin.math.abs(points[it].first.toEpochDay() - day) } ?: -1
                if (i != picked) {
                    picked = i
                    contentDescription = "${label(points[i].second)} on ${pickFormat.format(points[i].first)}"
                    invalidate()
                }
                return true
            }
        }
        return true
    }

    private val pickFormat = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault())
    private val box = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        text.textSize = 14f * resources.displayMetrics.scaledDensity; text.color = Palette.INK
        if (message.isNotEmpty() || points.size < 2) {
            text.textAlign = Paint.Align.CENTER
            c.drawText(message.ifEmpty { "Not enough days for a chart yet" }, width / 2f, height / 2f, text)
            return
        }
        val left = 20 * d; val right = width - 76 * d; val top = 52 * d; val bottom = height - 30 * d
        plotLeft = left; plotRight = right
        if (right <= left || bottom <= top) return
        val lo0 = points.minOf { it.second }; val hi0 = points.maxOf { it.second }
        val pad = maxOf((hi0 - lo0) * 0.08, hi0 * 0.0005)
        val lo = lo0 - pad; val hi = hi0 + pad
        val t0 = points.first().first.toEpochDay().toDouble(); val t1 = points.last().first.toEpochDay().toDouble()
        fun x(day: LocalDate) = (left + (day.toEpochDay() - t0) / maxOf(1.0, t1 - t0) * (right - left)).toFloat()
        fun y(v: Double) = (bottom - (v - lo) / (hi - lo) * (bottom - top)).toFloat()

        // three dotted levels, their values at the right
        grid.color = Palette.INK; grid.strokeWidth = 1 * d; grid.pathEffect = DashPathEffect(floatArrayOf(2 * d, 5 * d), 0f)
        text.textAlign = Paint.Align.LEFT
        for (v in listOf(lo0, (lo0 + hi0) / 2, hi0)) {
            val yy = y(v)
            c.drawLine(left, yy, right, yy, grid)
            c.drawText(label(v), right + 10 * d, yy + text.textSize * 0.35f, text)
        }
        // the line and the newest day's dot
        line.color = Palette.INK; line.strokeWidth = 2 * d
        val path = Path()
        points.forEachIndexed { i, (day, v) -> if (i == 0) path.moveTo(x(day), y(v)) else path.lineTo(x(day), y(v)) }
        c.drawPath(path, line)
        dot.color = Palette.INK
        val last = points.last()
        c.drawCircle(x(last.first), y(last.second), 4.5f * d, dot)
        // dates: first, middle, last
        val f = DateTimeFormatter.ofPattern(if (longSpan) "MMM yyyy" else "d MMM", Locale.getDefault())
        val mid = points[points.size / 2].first
        text.textAlign = Paint.Align.LEFT; c.drawText(f.format(points.first().first), left, height - 8 * d, text)
        text.textAlign = Paint.Align.CENTER; c.drawText(f.format(mid), x(mid), height - 8 * d, text)
        text.textAlign = Paint.Align.RIGHT; c.drawText(f.format(last.first), right, height - 8 * d, text)

        // the day touched: a dotted line down it, a ring on the line, the rate and day in a box above the chart
        val p = points.getOrNull(picked) ?: return
        val px = x(p.first); val py = y(p.second)
        grid.strokeWidth = 1.5f * d; grid.pathEffect = DashPathEffect(floatArrayOf(3 * d, 4 * d), 0f)
        c.drawLine(px, top - 6 * d, px, bottom, grid)
        dot.color = Palette.PAPER; c.drawCircle(px, py, 7 * d, dot)
        line.strokeWidth = 2.5f * d; c.drawCircle(px, py, 7 * d, line)
        val value = label(p.second); val date = "  " + pickFormat.format(p.first).let { if (longSpan) it else it.substringBeforeLast(' ') }
        val big = Paint(text).apply { textSize = 20f * resources.displayMetrics.scaledDensity; typeface = Ui.BOLD; textAlign = Paint.Align.LEFT }
        val small = Paint(text).apply { textSize = 17f * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.LEFT }
        val w = big.measureText(value) + small.measureText(date) + 28 * d
        val h = 40 * d
        val bx = (px - w / 2).coerceIn(0f, width - w)
        val by = 4 * d
        box.style = Paint.Style.FILL; box.color = Palette.PAPER
        c.drawRoundRect(bx, by, bx + w, by + h, 10 * d, 10 * d, box)
        box.style = Paint.Style.STROKE; box.strokeWidth = 1.5f * d; box.color = Palette.INK
        c.drawRoundRect(bx, by, bx + w, by + h, 10 * d, 10 * d, box)
        val base = by + h / 2 - (big.descent() + big.ascent()) / 2
        c.drawText(value, bx + 14 * d, base, big)
        c.drawText(date, bx + 14 * d + big.measureText(value), base, small)
    }
}
