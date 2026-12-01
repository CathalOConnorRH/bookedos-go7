// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path

/**
 * Turns strokes into marks on a canvas.
 *
 * Width follows pressure, so it has to vary along a single stroke, and a Path cannot do that. The
 * stroke is therefore drawn as a run of short segments, each with its own width, joined round.
 * Between the sample points it uses the midpoint quadratic: each segment curves through the
 * sample rather than cornering on it, which is what stops fast handwriting coming out faceted.
 *
 * This is the only place that decides how ink looks, and it never touches the stored samples.
 */
class StrokeRenderer {

    /**
     * Grain for the dry media, as tiling alpha bitmaps behind a BitmapShader. Fixed in canvas
     * space, which is what paper grain is: a stroke that crosses the same spot twice hits the same
     * tooth. Seeded, so a page renders the same every time it is opened.
     */
    private object Grain {
        private var fine: android.graphics.BitmapShader? = null
        private var coarse: android.graphics.BitmapShader? = null
        private var pastel: android.graphics.BitmapShader? = null
        private var streak: android.graphics.BitmapShader? = null

        private fun make(size: Int, seed: Long, fill: (java.util.Random, Int, Int) -> Int): android.graphics.BitmapShader {
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ALPHA_8)
            val rnd = java.util.Random(seed)
            val px = IntArray(size * size)
            for (y in 0 until size) for (x in 0 until size) px[y * size + x] = fill(rnd, x, y) shl 24
            bmp.setPixels(px, 0, size, 0, 0, size, size)
            return android.graphics.BitmapShader(bmp, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT)
        }
        /** Pencil: fine tooth, most of the surface takes graphite. */
        fun fine() = fine ?: make(64, 11) { r, _, _ -> if (r.nextFloat() < 0.62f) 255 else (r.nextFloat() * 90).toInt() }.also { fine = it }
        /** Charcoal: coarse, clumpy, with bare paper between the clumps. */
        fun coarse() = coarse ?: make(96, 23) { r, x, y ->
            val v = r.nextFloat(); val clump = ((x / 3 + y / 3) * 7919 % 13) < 8
            if (v < (if (clump) 0.7f else 0.35f)) 255 else 0
        }.also { coarse = it }
        /** Pastel: heavy, ragged, broken by the paper tooth. */
        fun pastel() = pastel ?: make(128, 37) { r, _, _ -> val v = r.nextFloat(); if (v < 0.5f) 255 else if (v < 0.7f) 140 else 0 }.also { pastel = it }
        /** Oils: bristle streaks, long along x. */
        fun streak() = streak ?: make(128, 41) { r, x, y ->
            val row = ((y * 2654435761L) ushr 8).toInt() and 255
            val on = row < 175 && !(x % 64 == 0 && r.nextFloat() < 0.3f)
            if (on && r.nextFloat() < 0.9f) 255 else 0
        }.also { streak = it }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.BLACK
    }
    private val seg = Path()
    private val mapped = FloatArray(2)

    /**
     * On the panel the highlighter is drawn the way the daemon plots it while the pen moves: black dots of the 8x8
     * ordered pattern at the band's darkness on transparent (LiveDither), keyed to the screen's pixel grid as the
     * daemon's dots are (its pattern is indexed by panel coordinates), at the width of the daemon's round nib. The
     * lift then changes nothing on the glass: the dry stroke is the wet one, so no pass has to redraw it (the owner,
     * 2026-09-26: "the textured brush and highlighter are quite delayed ... what these brushes command to draw in the
     * first place"). [panelOriginX], [panelOriginY]: where this canvas's (0, 0) sits on the screen. Off (exports, the
     * brush picker): the translucent band as before.
     */
    var panelDots = false
    var panelOriginX = 0
    var panelOriginY = 0
    private var dotShader: android.graphics.BitmapShader? = null
    private var dotPhaseX = -1
    private var dotPhaseY = -1

    /** The dot pattern for this canvas, aligned to the screen grid; shared with the live tail so both draw the same dots. */
    fun panelDotShader(): android.graphics.BitmapShader {
        val px = panelOriginX and 7; val py = panelOriginY and 7
        dotShader?.let { if (dotPhaseX == px && dotPhaseY == py) return it }
        val n = LiveDither.N
        val m = LiveDither.mask(HIGHLIGHTER_DARKNESS)
        val pix = IntArray(n * n) { if (m[it]) Color.BLACK else Color.TRANSPARENT }
        val sh = android.graphics.BitmapShader(android.graphics.Bitmap.createBitmap(pix, n, n, android.graphics.Bitmap.Config.ARGB_8888),
            android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT)
        // canvas pixel (x, y) is screen pixel (x + ox, y + oy): shifted so the tile's cell (0, 0) sits on a screen multiple of 8
        sh.setLocalMatrix(Matrix().apply { setTranslate(-px.toFloat(), -py.toFloat()) })
        dotShader = sh; dotPhaseX = px; dotPhaseY = py
        return sh
    }
    private fun panelHighlighter(t: Tool) = panelDots && t == Tool.HIGHLIGHTER

    /**
     * Draw [s] with [transform] taking document coordinates to canvas coordinates.
     *
     * [scale] is that transform's scale, needed separately because widths scale with the view but
     * cannot be read back out of a Matrix cheaply per segment.
     */
    fun draw(canvas: Canvas, s: Stroke, transform: Matrix?, scale: Float = 1f) {
        val n = s.pointCount
        if (n == 0) return
        val dots = panelHighlighter(s.tool)
        paint.alpha = if (dots) 255 else when (s.tool) { Tool.HIGHLIGHTER -> 90; Tool.PENCIL -> 150; Tool.PASTEL -> 235; else -> 255 }
        paint.isAntiAlias = !dots   // a dot's edge shade is a grey the fast waveform cannot draw, and the daemon draws none
        // texture and edge: grain shaders for the dry media, a blur for the soft round, the panel's dots, none otherwise
        paint.shader = if (dots) panelDotShader() else when (s.tool) {
            Tool.PENCIL -> Grain.fine(); Tool.CHARCOAL -> Grain.coarse(); Tool.PASTEL -> Grain.pastel(); Tool.OILS -> Grain.streak()
            else -> null
        }
        paint.maskFilter = if (s.tool == Tool.SOFT) {
            var sum = 0f; for (i in 0 until n) sum += widthAt(s, i)
            android.graphics.BlurMaskFilter((sum / n * scale * 0.45f).coerceAtLeast(0.5f), android.graphics.BlurMaskFilter.Blur.NORMAL)
        } else null

        if (n == 1) {
            map(transform, s.x(0), s.y(0))
            paint.strokeWidth = widthAt(s, 0) * scale
            if (s.tool == Tool.OPACITY) paint.alpha = opacityAt(s, 0)
            canvas.drawPoint(mapped[0], mapped[1], paint)
            return
        }

        map(transform, s.x(0), s.y(0))
        var px = mapped[0]; var py = mapped[1]
        var mx = px; var my = py          // previous midpoint, where the last segment ended

        if (isFlat(s.tool)) {
            // One path, drawn once. Segment by segment, each translucent piece would composite over
            // the last where the round caps overlap, and at 1.4 px between samples and a brush ten
            // times that wide, every pixel is under a dozen pieces: alpha 90 compounds to black.
            // Every one-width brush takes this path: it is also the cheapest way to draw a stroke.
            // The soft round and pressure opacity are here too: a blur or a wash applied segment by
            // segment sums to solid where the caps overlap, so both take one width from the
            // stroke's mean pressure and draw once.
            seg.rewind(); seg.moveTo(mx, my)
            for (i in 1 until n) {
                map(transform, s.x(i), s.y(i))
                val cx = mapped[0]; val cy = mapped[1]
                seg.quadTo(px, py, (px + cx) / 2f, (py + cy) / 2f)
                px = cx; py = cy
            }
            seg.lineTo(px, py)
            when (s.tool) {
                Tool.SOFT, Tool.OPACITY -> {
                    var sum = 0f; for (i in 0 until n) sum += widthAt(s, i)
                    paint.strokeWidth = (sum / n * scale).coerceAtLeast(0.7f)
                    if (s.tool == Tool.OPACITY) { var a = 0; for (i in 0 until n) a += opacityAt(s, i); paint.alpha = a / n }
                }
                Tool.HIGHLIGHTER -> paint.strokeWidth = if (dots) panelHighlighterWidth(s.width * scale) else (widthAt(s, 0) * scale).coerceAtLeast(0.7f)
                else -> paint.strokeWidth = (widthAt(s, 0) * scale).coerceAtLeast(0.7f)
            }
            canvas.drawPath(seg, paint)
            return
        }

        for (i in 1 until n) {
            map(transform, s.x(i), s.y(i))
            val cx = mapped[0]; val cy = mapped[1]
            val nx = (px + cx) / 2f
            val ny = (py + cy) / 2f
            paint.strokeWidth = ((widthAt(s, i - 1) + widthAt(s, i)) / 2f * scale).coerceAtLeast(0.7f)
            seg.rewind()
            seg.moveTo(mx, my)
            // the sample itself is the control point, so the curve passes near it rather than
            // through a corner at it
            seg.quadTo(px, py, nx, ny)
            canvas.drawPath(seg, paint)
            mx = nx; my = ny
            px = cx; py = cy
        }
        // the last sample is a control point above and would otherwise never be reached
        paint.strokeWidth = (widthAt(s, n - 1) * scale).coerceAtLeast(0.7f)
        seg.rewind(); seg.moveTo(mx, my); seg.lineTo(px, py)
        canvas.drawPath(seg, paint)
    }

    /** A filled circle of radius [r] in the material of [s]'s brush: texture and edge, not width. */
    fun drawDot(canvas: Canvas, s: Stroke, cx: Float, cy: Float, r: Float) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.BLACK }
        fill.alpha = when (s.tool) { Tool.HIGHLIGHTER -> 90; Tool.PENCIL -> 150; Tool.PASTEL -> 235; Tool.OPACITY -> 150; else -> 255 }
        fill.shader = when (s.tool) {
            Tool.PENCIL -> Grain.fine(); Tool.CHARCOAL -> Grain.coarse(); Tool.PASTEL -> Grain.pastel(); Tool.OILS -> Grain.streak()
            else -> null
        }
        if (s.tool == Tool.SOFT) fill.maskFilter = android.graphics.BlurMaskFilter((r * 0.45f).coerceAtLeast(0.5f), android.graphics.BlurMaskFilter.Blur.NORMAL)
        canvas.drawCircle(cx, cy, r, fill)
    }

    /** Maps into [mapped]; no return value, because a Pair per point is two boxed floats per sample. */
    private fun map(m: Matrix?, x: Float, y: Float) {
        mapped[0] = x; mapped[1] = y
        if (m != null) m.mapPoints(mapped)
    }

    companion object {
        /**
         * Pressure to width. A pen that goes to nothing at light pressure feels like it is skipping,
         * so the floor is deliberately well above zero and the range is narrow.
         */
        /** Settings > Pressure sensitivity. Off: every stroke is the nib's plain width. */
        @JvmStatic var pressureEnabled = true

        /** The real pressure band of this pen; see widthAt. */
        const val PRESSURE_LOW = 0.3f
        const val PRESSURE_HIGH = 0.72f

        /** The design draws the marker at five times the nib. */
        const val HIGHLIGHTER_GAIN = 5f
        /** The band's darkness: alpha 90 black over paper reads as 0xA5, 35 %, which is 23 of the 64 cells of the dot tile. */
        const val HIGHLIGHTER_DARKNESS = 1f - 0xA5 / 255f

        /** The width the daemon's round nib gives the highlighter on the panel: twice its half-width plus the centre pixel. */
        fun panelHighlighterWidth(nibWidthPx: Float): Float = (2 * wetNib(Tool.HIGHLIGHTER, nibWidthPx).first + 1).toFloat()

        /**
         * What the daemon should plot while the pen is down, for [t] at nib [widthPx] (document
         * pixels times the zoom): the wet half-width in panel pixels and whether it follows
         * pressure. The daemon's half-width is nib times pressure over the pen's full range, and
         * this pen reaches about 0.71 of it, so a pressure brush maps its widest line (gain at
         * full pressure, below) onto that: nib = width * gain / 1.42. A flat brush is one width.
         * The gains are the ones in [widthAt]; keep them together.
         */
        fun wetNib(t: Tool, widthPx: Float): Pair<Int, Boolean> {
            val flatWidth = when (t) {
                Tool.FINELINER -> widthPx
                Tool.PENCIL -> widthPx * 0.9f
                Tool.MARKER -> widthPx * 2.2f
                Tool.PASTEL -> widthPx * 2.6f
                Tool.SOFT -> widthPx * 1.55f       // drawn once at the mean of 0.9 .. 2.2
                Tool.OPACITY -> widthPx * 1.2f
                Tool.HIGHLIGHTER -> widthPx * HIGHLIGHTER_GAIN
                else -> -1f
            }
            if (flatWidth >= 0f) return Math.round(flatWidth / 2f).coerceIn(1, 12) to false
            val gainAtFull = when (t) {
                Tool.FOUNTAIN -> 2.5f
                Tool.BRUSH -> 3.35f
                Tool.INKING -> 2.2f
                Tool.CARTOONIST -> 2.55f
                Tool.CHARCOAL -> 2.08f
                Tool.OILS -> 2.6f
                Tool.CALLIGRAPHY -> 2.9f           // the full nib edge, leaned on
                else -> 1.5f                       // the pen
            }
            return Math.round(widthPx * gainAtFull / 1.42f).coerceIn(1, 12) to true
        }

        /**
         * Does the dry stroke look different from the daemon's wet line? The pen, the fineliner
         * and the marker are solid black at the width the daemon already plots; everything else
         * has grain, blur, a wash or a nib shape the wet line cannot show.
         */
        fun dryDiffers(t: Tool) = t != Tool.PEN && t != Tool.FINELINER && t != Tool.MARKER && t != Tool.HIGHLIGHTER   /* the highlighter's dry stroke is its wet one on the panel (panelDots) */

        /**
         * The live line's darkness for the daemon, 0..255 at light and at firm pressure (255 = solid black, as today).
         * The daemon plots a grainy brush's wet line as black dots at this darkness instead of solid black (key
         * wet_tone), because the fast waveform can draw black dots but no grey. Measured from the dry rendering:
         * charcoal is its coarse grain's coverage (0.57), pastel alpha 235 over its grain (0.56), oils its streaks (0.6),
         * pressure opacity its alpha, 70..255 across the same pressure band as [opacityAt]. Pencil stays solid (too
         * thin for dots to read as a line) and so does soft round (black in the middle, only the edge is soft).
         */
        fun wetTone(t: Tool): Pair<Int, Int> = when (t) {
            Tool.HIGHLIGHTER -> 90 to 90   // alpha 90 over paper: the band is 0xA5, 35 % dark, the same 23 of 64 cells LiveDither draws
            Tool.CHARCOAL -> 145 to 145
            Tool.PASTEL -> 143 to 143
            Tool.OILS -> 153 to 153
            Tool.OPACITY -> if (pressureEnabled) 70 to 255 else 162 to 162   // 162: opacityAt at the band's middle
            else -> 255 to 255
        }

        /**
         * How far from a stroke's points its ink can lie, for [t] at nib [width] (document units): half the widest
         * line [widthAt] can give it, and for the soft round what its blurred edge spreads past that. The gains are
         * the ones in [widthAt] at full pressure; keep them together. InkedBoundsTest draws every brush and checks.
         */
        fun reach(t: Tool, width: Float): Float {
            val gain = when (t) {
                Tool.HIGHLIGHTER -> HIGHLIGHTER_GAIN
                Tool.FINELINER -> 1f
                Tool.PENCIL -> 0.9f
                Tool.MARKER -> 2.2f
                Tool.PASTEL -> 2.6f
                Tool.OPACITY -> 1.2f
                Tool.CALLIGRAPHY -> (0.3f + 2.2f) * 1.15f
                Tool.FOUNTAIN -> 2.5f
                Tool.BRUSH -> 3.35f
                Tool.SOFT -> 2.2f
                Tool.INKING -> 2.2f
                Tool.CARTOONIST -> 2.55f
                Tool.CHARCOAL -> 1.6f * 1.3f
                Tool.OILS -> 2f * 1.3f
                Tool.PEN -> 1.5f
            }
            val half = width * gain / 2f
            return when (t) {
                // the blur's radius is 0.45 of the line's width (draw); a blur of radius r reaches three sigmas, sigma = 0.577 r + 0.5
                Tool.SOFT -> half + 3f * (width * gain * 0.45f * 0.57735f + 0.5f)
                // on the panel the band is the daemon's round nib, whose half-width is rounded up to a whole pixel
                Tool.HIGHLIGHTER -> half + 1.5f
                else -> half
            }
        }

        /** Brushes with one width along the whole stroke. */
        fun isFlat(t: Tool) = t == Tool.HIGHLIGHTER || t == Tool.FINELINER || t == Tool.PENCIL || t == Tool.MARKER || t == Tool.PASTEL ||
            t == Tool.SOFT || t == Tool.OPACITY

        private fun band(s: Stroke, i: Int): Float =
            if (!pressureEnabled) 0.5f else ((s.pressure(i) - PRESSURE_LOW) / (PRESSURE_HIGH - PRESSURE_LOW)).coerceIn(0f, 1f)

        /** Pressure opacity: the width holds, the ink goes from a wash to solid with pressure. */
        fun opacityAt(s: Stroke, i: Int): Int = (70 + band(s, i) * 185).toInt()

        fun widthAt(s: Stroke, i: Int): Float {
            when (s.tool) {
                Tool.HIGHLIGHTER -> return s.width * HIGHLIGHTER_GAIN   // one width, a broad one
                Tool.FINELINER -> return s.width                       // one width, the nib's
                Tool.PENCIL -> return s.width * 0.9f                    // a shade under the nib, and grey
                Tool.MARKER -> return s.width * 2.2f                    // bold, and blind to pressure
                Tool.PASTEL -> return s.width * 2.6f                    // a broad stick, one width, all grain
                Tool.OPACITY -> return s.width * 1.2f                   // one width; pressure is in the alpha
                else -> {}
            }
            if (s.tool == Tool.CALLIGRAPHY) return calligraphyWidth(s, i)
            if (!pressureEnabled) return s.width
            val p = s.pressure(i)
            // Measured on this pen (13,246 samples of real handwriting, 2026-09-18): pressure sits
            // between 0.32 and 0.69 for 90 % of samples, median 0.54. Curves over the nominal 0..1
            // therefore all collapsed to the same width. Stretch the real band to 0..1 first, so
            // the light end of a stroke and the firm end are what the brushes respond to.
            val q = ((p - PRESSURE_LOW) / (PRESSURE_HIGH - PRESSURE_LOW)).coerceIn(0f, 1f)
            // Each brush is a different line through that band. The pen stays narrow so ordinary
            // handwriting keeps one weight; the fountain and the brush open the range up.
            val gain = when (s.tool) {
                Tool.FOUNTAIN -> 0.4f + q * 2.1f                     // 0.4 .. 2.5
                Tool.BRUSH -> (0.15f + q * q * 3.2f) * speedFactor(s, i)   // 0.15 .. 3.35, thinner when fast
                Tool.SOFT -> 0.9f + q * 1.3f                         // 0.9 .. 2.2, and blurred at the edge
                Tool.INKING -> (0.5f + q * 1.7f) * speedFactor(s, i)  // a nib that thins as the hand flicks
                Tool.CARTOONIST -> 0.35f + q * q * 2.2f              // hairline until you lean on it
                Tool.CHARCOAL -> 1.6f * (0.7f + q * 0.6f)            // a stick: broad, a little pressure
                Tool.OILS -> 2f * (0.8f + q * 0.5f)                  // a loaded flat brush
                else -> 0.75f + q * 0.75f                            // 0.75 .. 1.5
            }
            return s.width * gain.coerceIn(0.12f, 3.5f)
        }

        /**
         * A real brush thins as the hand speeds up: the bristles trail and less of them touch. Speed
         * is read off the stored timestamps, so a stroke re-rendered later looks the same.
         */
        private fun speedFactor(s: Stroke, i: Int): Float {
            if (i == 0) return 1f
            val dt = (s.timeMs(i) - s.timeMs(i - 1)).coerceAtLeast(1f)
            val dx = s.x(i) - s.x(i - 1); val dy = s.y(i) - s.y(i - 1)
            val v = kotlin.math.sqrt(dx * dx + dy * dy) / dt              // document px per ms
            // 0.5 px/ms is a leisurely letter, 3 px/ms a flick; map that to 1.0 .. 0.45
            return (1f - ((v - 0.5f) / 2.5f).coerceIn(0f, 1f) * 0.55f)
        }

        /**
         * A chisel nib held at 45 degrees: a stroke running across the edge lays down the whole
         * width, a stroke running along it only the edge. Direction comes from the neighbours.
         */
        private fun calligraphyWidth(s: Stroke, i: Int): Float {
            val n = s.pointCount
            val a = if (i > 0) i - 1 else i
            val b = if (i < n - 1) i + 1 else i
            val dx = s.x(b) - s.x(a); val dy = s.y(b) - s.y(a)
            val len = kotlin.math.sqrt(dx * dx + dy * dy)
            if (len < 0.001f) return s.width * 1.2f
            // the nib edge runs down-right; |cross| with the stroke direction is how much of it shows
            val cross = kotlin.math.abs(dx * 0.7071f - dy * 0.7071f) / len
            val p = if (pressureEnabled) ((s.pressure(i) - PRESSURE_LOW) / (PRESSURE_HIGH - PRESSURE_LOW)).coerceIn(0f, 1f) else 0.5f
            return s.width * (0.3f + cross * 2.2f) * (0.85f + p * 0.3f)
        }
    }
}
