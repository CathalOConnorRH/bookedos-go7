// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.BatteryManager
import android.view.View
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.StatusTone
import com.bookedos.reader.data.StatusZone
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One page on the glass.
 *
 * Draws a bitmap that was rendered to exactly this view's size, then the overlays in view pixels:
 * highlights as a thick underline (a filled grey box would go patchy in the panel's fast
 * waveform), search hits as an outline, the live selection as a light fill, the progress line, and the
 * status line in its two bands (data/StatusLayout.kt: six zones, each item in its own tone and size).
 * Nothing here animates; every change is one invalidate.
 */
class PageView(ctx: Context) : View(ctx) {

    var bitmap: Bitmap? = null
        set(v) { if (field !== v) { field = v; invalidate() } }

    var highlights: List<RectF> = emptyList(); set(v) { field = v; invalidate() }
    var searchHits: List<RectF> = emptyList(); set(v) { field = v; invalidate() }
    var selection: List<RectF> = emptyList(); set(v) { field = v; invalidate() }
    /** 0..1, drawn as a hairline along the bottom; below 0 hides it */
    var progress: Float = -1f; set(v) { field = v; invalidate() }
    var pageLabel: String = ""; set(v) { field = v; invalidate() }
    /** What the status line shows and where (data/StatusLayout.kt), and what each item says on this page; set together. */
    var statusLayout: StatusLayout = StatusLayout.empty(); private set
    var statusTexts: Map<StatusItem, String> = emptyMap(); private set
    /** a ribbon in the top-right corner when this page is bookmarked */
    var bookmarked = false; set(v) { if (field != v) { field = v; invalidate() } }
    /** the page bitmap is drawn this far down, leaving the band above for the status line */
    var contentTop = 0f
    /** false: only the overlays are drawn, over a page something else shows (the Libby window's reader) */
    var paintsPaper = true
    /** The same layout and texts as drawn (the minute's tick with the battery unchanged, say) leave the page alone. */
    fun setStatus(layout: StatusLayout, texts: Map<StatusItem, String>) { if (statusLayout == layout && statusTexts == texts) return; statusLayout = layout; statusTexts = texts; invalidate() }

    /** Measures and cuts status text; its size and colour are set for each piece. */
    private val status = Paint(Paint.ANTI_ALIAS_FLAG)
    /** white ink on true black: a page bitmap not already inverted ([bitmapInverted]) is inverted at draw time, everything else swaps colour */
    var dark = false; set(v) { if (field != v) { field = v; paints = Paints(v); invalidate() } }
    /**
     * The page bitmap came inverted (rendered so for dark pages on the engine thread, ReaderActivity.renderPage): drawn as
     * it is on a dark page, and through the colour filter on a light one (the palette changed under a cached page).
     */
    var bitmapInverted = false; set(v) { if (field != v) { field = v; invalidate() } }
    private var paints = Paints(false)

    override fun onDraw(c: Canvas) { draw(c, picture(), paints) }

    /**
     * Everything [onDraw] draws, as values. The picture a panel request carries is drawn from one of these on another
     * thread (PagePictures), so the view itself is read on the main thread only, here.
     */
    class Picture(val width: Int, val height: Int, val dark: Boolean, val paintsPaper: Boolean, val bitmap: Bitmap?, val bitmapInverted: Boolean, val contentTop: Float,
                  val highlights: List<RectF>, val searchHits: List<RectF>, val selection: List<RectF>, val progress: Float, val pageLabel: String,
                  val runs: List<Run>, val bookmarked: Boolean)
    fun picture(): Picture = Picture(width, height, dark, paintsPaper, bitmap, bitmapInverted, contentTop, highlights, searchHits, selection, progress, pageLabel, statusRuns(), bookmarked)

    /** The paints [draw] uses, coloured for [dark]: one set a thread, a Paint being nothing to share between threads. */
    class Paints(dark: Boolean) {
        private val ink = if (dark) Color.WHITE else Color.BLACK
        private val status = Paint(Paint.ANTI_ALIAS_FLAG)
        val ribbon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.FILL }
        val underline = Paint().apply { color = ink; style = Paint.Style.STROKE; strokeWidth = 4f }
        val hitBox = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.STROKE; strokeWidth = 3f }
        val selFill = Paint().apply { color = if (dark) 0x60FFFFFF else 0x40000000; style = Paint.Style.FILL }
        val track = Paint().apply { color = if (dark) 0xFF444444.toInt() else 0xFFCCCCCC.toInt() }
        val bar = Paint().apply { color = ink }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 26f; textAlign = Paint.Align.CENTER }
        val invert = Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)) }
        fun status(size: Int, tone: StatusTone, dark: Boolean): Paint = status.apply { textSize = size.toFloat(); color = toneColour(tone, dark) }
    }

    // ------------------------------------------------------------------ the status line

    /** A piece of the status line as it is drawn: [text], cut to fit, from [x] to [x] + [width] on [baseline]. A separator has no [item]. */
    class Run(val item: StatusItem?, val zone: StatusZone, val text: String, val x: Float, val width: Float, val baseline: Float, val size: Int, val tone: StatusTone)

    /** An item with something to say, before it is placed. */
    private class Piece(val item: StatusItem, val text: String, val size: Int, val tone: StatusTone)

    private fun measure(s: String, size: Int): Float { status.textSize = size.toFloat(); return status.measureText(s) }

    /** [s] cut to [maxW] pixels at [size], with an ellipsis when it had to be cut; "" when not even that fits. */
    private fun fit(s: String, maxW: Float, size: Int): String {
        if (maxW <= 0f) return ""
        status.textSize = size.toFloat()
        if (status.measureText(s) <= maxW) return s
        val n = status.breakText(s, true, (maxW - status.measureText("…")).coerceAtLeast(0f), null)
        return if (n <= 0) "" else s.substring(0, n).trimEnd() + "…"
    }

    /**
     * Both bars laid out for this view's size, every piece placed. Each bar is pinned to its edge of the page (see
     * [topBaseline]): at the top every piece's capitals start at one height, at the foot every piece stands on one
     * baseline, so a size step moves nothing but the piece it was made on. The center goes first: on
     * the page's middle, whole, and the sides take what is left of their halves. It moves over, as little as it can, only
     * so a short side (up to 40% of the line: a clock, a battery, "Page 11 of 346") is not cut for a few letters; a long
     * side (a chapter's name) is cut instead, and the bookmark ribbon cuts the top right, so neither moves the center. A
     * center too wide for all that is cut, the sides keeping a fifth of the line each (or all they need, if less). With
     * nothing in the middle the two sides share the line (share). Whatever does not fit is cut with an ellipsis, so
     * nothing overlaps.
     */
    fun statusRuns(): List<Run> {
        val out = ArrayList<Run>()
        if (width <= 0 || height <= 0) return out
        for (top in listOf(true, false)) barRuns(top, out)
        return out
    }

    private fun barRuns(top: Boolean, out: MutableList<Run>) {
        val l = statusLayout
        val largest = l.maxSize(top)
        if (largest == 0) return
        val zones = StatusZone.bar(top)
        val pieces = zones.map { z -> l.items(z).mapNotNull { item -> statusTexts[item]?.trim()?.takeIf { it.isNotEmpty() }?.let { Piece(item, it, l.size(item), l.tone(item)) } } }
        val natural = pieces.map { zoneWidth(it) }
        val lineL = INSET; val lineR = width - INSET
        // only the right-hand zone gives way to the ribbon, so a bookmarked page draws the center where the next page does
        val edgeR = lineR - if (top && bookmarked) RIBBON_W + RIBBON_GAP else 0f
        val gap = largest * 1.5f   // between zones, wider than the space around a separator, so two zones never read as one
        // the center first, between what each side claims: a short side all of itself, a long one a fifth of the line
        var cx = 0f
        val center = if (pieces[1].isEmpty()) emptyList() else {
            val room = lineR - lineL
            val floor = { w: Float -> min(w, room / 5f) }
            val claim = { w: Float -> if (w <= room * SHORT) w else floor(w) }
            // the right side's claim is measured from the margin, not the ribbon: the ribbon only ever cuts that side
            fun between(of: (Float) -> Float) = (lineL + if (natural[0] > 0f) of(natural[0]) + gap else 0f) to
                min(edgeR, lineR - if (natural[2] > 0f) of(natural[2]) + gap else 0f)
            val (lo, hi) = between(claim).let { if (natural[1] <= it.second - it.first) it else between(floor) }
            place(pieces[1], min(natural[1], hi - lo)).also { cx = (width / 2f - span(it) / 2f).coerceIn(lo, max(lo, hi - span(it))) }
        }
        val cw = span(center)
        val sides = if (center.isEmpty()) share(natural[0], natural[2], edgeR - lineL, gap) else floatArrayOf(cx - gap - lineL, edgeR - cx - cw - gap)
        val left = place(pieces[0], sides[0]); val right = place(pieces[2], sides[1])
        emit(zones[0], pieces[0], left, lineL, out)
        emit(zones[1], pieces[1], center, cx, out)
        emit(zones[2], pieces[2], right, edgeR - span(right), out)
    }

    /** Where text of [size] is written on the top bar or the bottom one: pinned to that edge of the page. */
    private fun baseline(top: Boolean, size: Int): Float = if (top) topBaseline(size) else (height - BOTTOM_LIFT).toFloat()

    /** How wide a zone's placed pieces are, from its left edge to the end of the last. */
    private fun span(placed: List<Triple<Float, Float, String>>): Float = placed.lastOrNull()?.let { it.first + it.second } ?: 0f

    /** A separator takes the larger of its neighbours' sizes, so the space around it suits the larger, in the grey tone. */
    private fun sepSize(a: Piece, b: Piece) = max(a.size, b.size)
    private fun zoneWidth(ps: List<Piece>): Float = ps.withIndex().sumOf { (i, p) -> (measure(p.text, p.size) + if (i > 0) measure(StatusLayout.SEPARATOR, sepSize(ps[i - 1], p)) else 0f).toDouble() }.toFloat()

    /**
     * Where each of a zone's pieces goes within [maxW]: (start, width) from the zone's left edge, and its text, whole or
     * cut. A piece that does not fit is cut with an ellipsis and ends the zone; one that cannot show a letter is left
     * out with its separator.
     */
    private fun place(ps: List<Piece>, maxW: Float): List<Triple<Float, Float, String>> {
        val out = ArrayList<Triple<Float, Float, String>>()
        var x = 0f
        for ((i, p) in ps.withIndex()) {
            val sep = if (i > 0) measure(StatusLayout.SEPARATOR, sepSize(ps[i - 1], p)) else 0f
            val t = fit(p.text, maxW - x - sep, p.size)
            if (t.isEmpty()) break
            x += sep
            val tw = measure(t, p.size)
            out += Triple(x, tw, t); x += tw
            if (t != p.text) break
        }
        return out
    }

    private fun emit(zone: StatusZone, ps: List<Piece>, placed: List<Triple<Float, Float, String>>, x0: Float, out: MutableList<Run>) {
        for ((i, pl) in placed.withIndex()) {
            val p = ps[i]
            if (i > 0) {
                val s = sepSize(ps[i - 1], p); val sw = measure(StatusLayout.SEPARATOR, s)
                out += Run(null, zone, StatusLayout.SEPARATOR, x0 + pl.first - sw, sw, baseline(zone.top, s), s, StatusTone.GREY)
            }
            out += Run(p.item, zone, pl.third, x0 + pl.first, pl.second, baseline(zone.top, p.size), p.size, p.tone)
        }
    }

    /** The heights of the status bands; the readers lay the book out between them. */
    data class Bands(val top: Int, val bottom: Int)

    companion object {
        /** [p] onto [c] with [k]: the page as [onDraw] shows it, and as the picture a panel request carries is drawn (PagePictures). */
        fun draw(c: Canvas, p: Picture, k: Paints) {
            if (p.paintsPaper) c.drawColor(if (p.dark) Color.BLACK else Color.WHITE)
            p.bitmap?.let { if (!it.isRecycled) c.drawBitmap(it, 0f, p.contentTop, if (p.dark != p.bitmapInverted) k.invert else null) }
            for (r in p.highlights) c.drawLine(r.left, r.bottom - 1f, r.right, r.bottom - 1f, k.underline)
            for (r in p.searchHits) c.drawRect(r.left - 2f, r.top - 2f, r.right + 2f, r.bottom + 2f, k.hitBox)
            for (r in p.selection) c.drawRect(r, k.selFill)
            // handles at both ends of the selection: a bar along the edge and a knob under it, so it reads as draggable
            if (p.selection.isNotEmpty()) {
                val first = p.selection.minByOrNull { it.top }!!; val last = p.selection.maxByOrNull { it.bottom }!!
                val ink = k.ribbon
                c.drawRect(first.left - 3f, first.top, first.left + 1f, first.bottom, ink); c.drawCircle(first.left - 1f, first.bottom + 10f, 12f, ink)
                c.drawRect(last.right - 1f, last.top, last.right + 3f, last.bottom, ink); c.drawCircle(last.right + 1f, last.bottom + 10f, 12f, ink)
            }
            if (p.progress >= 0f) {
                val y = p.height - 6f
                c.drawRect(0f, y, p.width.toFloat(), y + 3f, k.track)
                c.drawRect(0f, y, p.width * p.progress, y + 3f, k.bar)
            }
            if (p.pageLabel.isNotEmpty()) c.drawText(p.pageLabel, p.width / 2f, p.height - 12f, k.label)
            for (r in p.runs) c.drawText(r.text, r.x, r.baseline, k.status(r.size, r.tone, p.dark))
            if (p.bookmarked) {
                val x = p.width - INSET - RIBBON_W; val w = RIBBON_W; val h = RIBBON_H
                val path = android.graphics.Path().apply { moveTo(x, 0f); lineTo(x + w, 0f); lineTo(x + w, h); lineTo(x + w / 2, h - 16f); lineTo(x, h); close() }
                c.drawPath(path, k.ribbon)
            }
        }

        /** The status text size the bands were first drawn for (84 px at the top with the baseline at 64, 60 at the foot with it 40 up). */
        const val BASE_SIZE = 28
        private const val TOP_BAND = 84; private const val TOP_BASELINE = 64
        private const val BOTTOM_BAND = 60; private const val BOTTOM_LIFT = 40
        /** a capital's height as a share of the text size (Roboto: 1456 of 2048 units) */
        private const val CAP = 0.711f
        /** where the top line's capitals start, px down the page: where the 28 px line has always had them */
        private const val TOP_PIN = TOP_BASELINE - CAP * BASE_SIZE

        /**
         * The baseline of top-line text of [size]. Both lines are pinned to their edge of the page (2026-10-01:
         * "they all either need to be pinned to the top for top, and pinned to the bottom for bottom"; until then a bar's
         * one baseline moved in with its largest size, so a size step floated the whole line). At the top every item's
         * capitals start [TOP_PIN] px down, whatever its size, and it grows downwards; at the foot every item stands on
         * the one baseline, [BOTTOM_LIFT] px up, and grows upwards. The 28 px line is where it always was.
         */
        fun topBaseline(size: Int): Float = (TOP_PIN + CAP * size).roundToInt().toFloat()
        /** the status line's side margins, px */
        const val INSET = 48f
        /** a side needing no more of the line than this is short: it is not cut while the center can move over for it */
        private const val SHORT = 0.4f
        const val RIBBON_W = 36f; const val RIBBON_H = 54f
        /** clear space between the ribbon and the text at the top right */
        const val RIBBON_GAP = 16f

        /** GREY is the status grey the line has always used; INK is the page's own ink, black on paper and white in dark mode. */
        fun toneColour(t: StatusTone, dark: Boolean): Int = when (t) {
            StatusTone.INK -> if (dark) Color.WHITE else Color.BLACK
            StatusTone.GREY -> if (dark) 0xFFB0B0AC.toInt() else 0xFF6A6A66.toInt()
        }

        /** [px] at [BASE_SIZE], grown or shrunk in proportion to [size] */
        private fun scaled(px: Int, size: Int) = (px * size / BASE_SIZE.toFloat()).roundToInt()

        /**
         * The bands [layout] needs, each as tall as its largest item needs from the edge it is pinned to: at the top that
         * item's baseline and the room under it, at the foot the baseline's lift and the item's height over it, each in
         * proportion to the 20 px the 28 px line has there (so that line's bands are 84 px and 60 px, as they always
         * were). An empty bar, or one switched off, takes none. Both readers lay the book out between these.
         */
        fun bands(layout: StatusLayout): Bands {
            val t = layout.maxSize(true); val b = layout.maxSize(false)
            return Bands(if (t > 0) topBaseline(t).toInt() + scaled(TOP_BAND - TOP_BASELINE, t) else 0, if (b > 0) BOTTOM_LIFT + scaled(BOTTOM_BAND - BOTTOM_LIFT, b) else 0)
        }

        /**
         * Widths for the left and right zones of a line [room] wide with nothing in the middle, [gap] between them. When
         * both fit, each keeps its own. When not, the shorter keeps its whole width if it needs no more than half (a clock
         * or a battery is never cut for a few letters) and the other takes the rest; two long ones take half each.
         */
        fun share(l: Float, r: Float, room: Float, gap: Float): FloatArray {
            val free = (room - if (l > 0f && r > 0f) gap else 0f).coerceAtLeast(0f)
            if (l + r <= free) return floatArrayOf(l, r)
            val half = free / 2f
            return when {
                l <= half -> floatArrayOf(l, free - l)
                r <= half -> floatArrayOf(free - r, r)
                else -> floatArrayOf(half, half)
            }
        }

        /** "84%", or "84% charging", from the battery's last sticky broadcast; nothing is kept registered. */
        fun battery(ctx: Context): String = try {
            val i = ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (i == null) "" else StatusLayout.batteryText(i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), i.getIntExtra(BatteryManager.EXTRA_SCALE, 100),
                i.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_CHARGING)
        } catch (_: Exception) { "" }
    }
}
