// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.view.View
import com.bookedos.ui.Palette
import com.bookedos.weather.core.Forecast
import com.bookedos.weather.core.Hour
import com.bookedos.weather.core.Outlook
import com.bookedos.weather.core.Times
import com.bookedos.weather.core.Units
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * The hour chart, in ink only (agreed plan 2026-11-30, Hours): a temperature plot with a scale of three to five round
 * values and its unit, a 2 dp line broken at missing hours, the first high and low labelled; the chance of rain or snow
 * on its own 0 to 100% plot under it, only when some hour reaches 10% (else the words say it); the time axis with
 * night as a bracket along it, never a fill over the plot. Times are placed by elapsed time, so a missing hour stays a
 * gap. The same drawing goes into the day sheet and the Full widget's bitmap.
 */
object Chart {
    /**
     * Draw [hours] into [w] x [h] px of [c]. [paper] null draws for a widget bitmap: what would be paper is left clear
     * (the widget's own background shows), so the launcher can tint the drawing.
     */
    fun draw(c: Canvas, w: Int, h: Int, hours: List<Hour>, units: Units, zone: ZoneId, ink: Int, paper: Int?, density: Float, textPx: Float) {
        if (hours.isEmpty() || w <= 0 || h <= 0) return
        val dp = density
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = textPx; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val small = Paint(text).apply { typeface = android.graphics.Typeface.DEFAULT; textAlign = Paint.Align.RIGHT }
        val halo = Paint(text).apply {
            style = Paint.Style.STROKE; strokeWidth = 4 * dp; strokeJoin = Paint.Join.ROUND
            if (paper != null) color = paper else xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.STROKE; strokeWidth = 2 * dp; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
        val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.STROKE; strokeWidth = 1.2f * dp }
        val guide = Paint(thin).apply { strokeWidth = 1f * dp; pathEffect = DashPathEffect(floatArrayOf(2 * dp, 5 * dp), 0f) }
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.FILL }

        // the scale's values, and the gutter they need on the left
        val deg = hours.map { units.degrees(it.temp) }
        val known = deg.filterNotNull()
        val ticks = if (known.isEmpty()) emptyList() else Outlook.ticks(known.min(), known.max())
        val chance = Outlook.chance(hours)
        val plotChance = chance is Outlook.Chance.Plot
        val labels = ticks.map { "$it°" } + (if (plotChance) listOf("100%") else emptyList())
        val gutter = (labels.maxOfOrNull { small.measureText(it) } ?: 0f) + 8 * dp

        // bands, top to bottom: unit, temperature plot, chance plot, the time axis and its hours, the night brackets
        val nightBand = textPx * 1.6f
        val hourBand = textPx * 1.5f
        val axisY = h - nightBand - hourBand
        val chanceH = if (plotChance) maxOf(textPx * 3.2f, (axisY - textPx * 1.4f) * 0.28f) else 0f
        val chanceTop = axisY - chanceH
        val tempTop = textPx * 1.5f + 2 * dp
        val tempBottom = (if (plotChance) chanceTop - textPx * 1.2f else axisY) - textPx * 1.2f
        if (tempBottom <= tempTop) return

        val t0 = hours.first().time
        val span = (hours.last().time + Forecast.HOUR_MS - t0).toFloat()
        val plotW = w - gutter
        fun x(t: Long) = gutter + plotW * ((t - t0 + Forecast.HOUR_MS / 2).toFloat() / span)

        // the temperature scale: round values on dashed guides, the unit once above them
        val placed = ArrayList<RectF>()
        if (ticks.isNotEmpty()) {
            val lo = ticks.first(); val hi = ticks.last()
            fun y(v: Int) = tempBottom - (tempBottom - tempTop) * (v - lo) / (hi - lo).toFloat()
            for (v in ticks) {
                val yy = y(v)
                c.drawLine(gutter, yy, w.toFloat(), yy, guide)
                c.drawText("$v°", gutter - 6 * dp, yy + textPx * 0.35f, small)
            }
            c.drawText(units.temp.label, gutter - 6 * dp, textPx * 1.1f, small)

            // the line, broken where a value is missing or an hour is absent
            val path = Path(); var pen = false; var last = Long.MIN_VALUE
            for (i in hours.indices) {
                val v = deg[i]
                val t = hours[i].time
                if (v == null || (pen && t - last > Forecast.HOUR_MS)) { pen = false; if (v == null) continue }
                if (!pen) path.moveTo(x(t), y(v!!)) else path.lineTo(x(t), y(v!!))
                pen = true; last = t
            }
            c.drawPath(path, line)

            // the first high and the first low, labelled once; a label that would collide is left to the summary
            Outlook.extremes(hours, units)?.let { (hiP, loP) ->
                for ((pt, above) in listOf(hiP to true, loP to false)) {
                    if (pt === loP && loP.second == hiP.second) continue
                    val px = x(pt.first.time); val py = y(pt.second)
                    c.drawCircle(px, py, 3 * dp, dot)
                    val s = "${pt.second}°"
                    val base = if (above) py - textPx * 0.6f else py + textPx * 1.25f
                    val r = box(text, s, px, base, gutter, w)
                    if (r.top < 0 || r.bottom > (if (plotChance) chanceTop else axisY) || placed.any { RectF.intersects(it, r) }) continue
                    placed += r
                    label(c, s, r.centerX(), base, text, halo)
                }
            }
        }

        // the chance of rain or snow, on its own 0 to 100% scale: outlined bars, the peak printed once, gaps kept
        if (chance is Outlook.Chance.Plot) {
            c.drawText("100%", gutter - 6 * dp, chanceTop + textPx * 0.35f, small)
            c.drawText("0%", gutter - 6 * dp, axisY, small)
            c.drawLine(gutter, chanceTop, w.toFloat(), chanceTop, guide)
            val slot = plotW * (Forecast.HOUR_MS / span)
            for (hr in hours) {
                val p = hr.chance ?: continue
                if (p < 1) continue
                val bw = slot * 0.62f
                val r = RectF(x(hr.time) - bw / 2, axisY - chanceH * (p / 100.0).toFloat(), x(hr.time) + bw / 2, axisY)
                c.drawRect(r, thin)
            }
            val peak = hours.first { it.time == chance.maxAt }
            val base = axisY - chanceH * (chance.max / 100f) - textPx * 0.35f
            val s = "${chance.max}%"
            val r = box(text, s, x(peak.time), base, gutter, w)
            if (r.top >= tempBottom && placed.none { RectF.intersects(it, r) }) { placed += r; label(c, s, r.centerX(), base, text, halo) }
        }

        // the time axis: ticks every 3 hours (6 when the labels would touch), the hours under it
        c.drawLine(gutter, axisY, w.toFloat(), axisY, thin)
        val every = run {
            val widest = hours.maxOf { text.measureText(Times.hour(it.time, zone)) } + 10 * dp
            val per3 = plotW * (3 * Forecast.HOUR_MS / span)
            if (widest <= per3) 3 else 6
        }
        var lastRight = -1e9f
        for (hr in hours) {
            val local = java.time.Instant.ofEpochMilli(hr.time).atZone(zone)
            if (local.minute != 0 || local.hour % every != 0) continue
            val px = x(hr.time)
            c.drawLine(px, axisY, px, axisY + 4 * dp, thin)
            val s = Times.hour(hr.time, zone)
            val r = box(text, s, px, axisY + hourBand - textPx * 0.3f, gutter, w)
            if (r.left < lastRight + 6 * dp) continue
            c.drawText(s, r.centerX(), axisY + hourBand - textPx * 0.3f, text)
            lastRight = r.right
        }

        // night: a bracket along the axis under each run of dark hours, "Night" in it where it fits
        val by = axisY + hourBand + textPx * 0.35f
        val night = Paint(text).apply { typeface = android.graphics.Typeface.DEFAULT; textSize = textPx * 0.9f }
        for ((a, b) in Outlook.nights(hours)) {
            val x0 = x(a) - plotW * (Forecast.HOUR_MS / 2 / span); val x1 = x(b - Forecast.HOUR_MS) + plotW * (Forecast.HOUR_MS / 2 / span)
            val l = maxOf(gutter, x0 + 2 * dp); val r = minOf(w.toFloat(), x1 - 2 * dp)
            if (r - l < 4 * dp) continue
            c.drawLine(l, by, r, by, line)
            c.drawLine(l, by - 5 * dp, l, by + 1 * dp, thin); c.drawLine(r, by - 5 * dp, r, by + 1 * dp, thin)
            val tw = night.measureText("Night")
            if (r - l > tw + 16 * dp) {
                val cx = (l + r) / 2; val base = by + textPx * 1.05f
                if (base <= h) c.drawText("Night", cx, base, night)
            }
        }
    }

    /** The box of [s] centred on [x] at [baseline], kept inside the plot. */
    private fun box(p: Paint, s: String, x: Float, baseline: Float, left: Float, w: Int): RectF {
        val half = p.measureText(s) / 2 + 2
        val cx = x.coerceIn(left + half, w - half)
        return RectF(cx - half, baseline - p.textSize, cx + half, baseline + p.textSize * 0.25f)
    }

    private fun label(c: Canvas, s: String, cx: Float, baseline: Float, text: Paint, halo: Paint) {
        c.drawText(s, cx, baseline, halo)
        c.drawText(s, cx, baseline, text)
    }

    /** What the chart shows, in words: the high and low with their times, the chance, and any gaps. */
    fun describe(hours: List<Hour>, units: Units, zone: ZoneId): String {
        val parts = ArrayList<String>()
        Outlook.extremes(hours, units)?.let { (hi, lo) ->
            parts += "High ${hi.second}° at ${Times.hour(hi.first.time, zone)}"
            parts += "Low ${lo.second}° at ${Times.hour(lo.first.time, zone)}"
        } ?: run { parts += "Temperature not available" }
        parts += Outlook.chanceWords(Outlook.chance(hours), zone)
        if (hours.any { it.temp == null } || hours.zipWithNext().any { (a, b) -> b.time - a.time > Forecast.HOUR_MS }) parts += "Some hours missing"
        return parts.joinToString(". ") + "."
    }
}

/** The chart as a view, in the palette's ink on its paper. */
class ChartView(ctx: Context, private val hours: List<Hour>, private val units: Units, private val zone: ZoneId) : View(ctx) {
    init { contentDescription = Chart.describe(hours, units, zone) }
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics
        val save = c.save()
        c.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        Chart.draw(c, width - paddingLeft - paddingRight, height - paddingTop - paddingBottom, hours, units, zone, Palette.INK, Palette.PAPER,
            d.density, 15f * d.density * maxOf(1f, resources.configuration.fontScale))
        c.restoreToCount(save)
    }
}

/** A day's low-to-high bar on the scale [min]..[max] shared by every row (Days). A missing end draws nothing. */
class RangeBar(ctx: Context, private val lo: Int?, private val hi: Int?, private val min: Int, private val max: Int) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.INK; style = Paint.Style.FILL }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.INK; style = Paint.Style.STROKE; strokeWidth = resources.displayMetrics.density }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val l = paddingLeft.toFloat(); val r = (width - paddingRight).toFloat(); val cy = height / 2f
        c.drawLine(l, cy, r, cy, track)
        val a = lo ?: return; val b = hi ?: return
        val span = maxOf(1, max - min).toFloat()
        fun x(v: Int) = l + (r - l) * ((v - min) / span)
        val x0 = x(minOf(a, b)); val x1 = x(maxOf(a, b))
        val half = 3.5f * d
        if (x1 - x0 < 2 * half) c.drawCircle((x0 + x1) / 2, cy, half + d, paint)
        else c.drawRoundRect(RectF(x0, cy - half, x1, cy + half), half, half, paint)
    }

}
