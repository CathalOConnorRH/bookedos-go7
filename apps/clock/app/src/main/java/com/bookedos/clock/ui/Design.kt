// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The BookedOS house style, as BookedNotes and BookedReader use it, for the clock.
 *
 * The panel decides it. There is no color, so a state reads as fill or outline: a chosen tab, an alarm
 * that is on, a picked hour are all ink with paper on it. An update costs a tenth of a second and leaves
 * a trace, so nothing animates, nothing slides, and nothing is shown for a moment and taken away again
 * (no toasts, no dialogs: a window of its own leaves a ghost when it goes). Everything meant to be read
 * is ink; grey is only for something that cannot be used.
 *
 * The icons are drawn here, on a 24 unit grid, at one stroke weight, like the other two apps' sets.
 */
object Design {

    // The palette (plan section 2): ink on paper by day, swapped in Dark theme with the greys re-derived for black paper,
    // the same values BookedNotes and BookedReader use at night. Set by [setDark] before a screen builds its views (App),
    // so every view reads the theme it was made in; a change of Dark theme recreates the screens.
    var INK = 0xFF0A0A09.toInt(); private set
    var PAPER = 0xFFFFFFFF.toInt(); private set
    var CHROME = 0xFFFAFAF8.toInt(); private set
    var HAIRLINE = 0xFFE4E2DD.toInt(); private set
    var OUTLINE = 0xFFCFCDC7.toInt(); private set
    /** Only for a control that cannot be used right now, and the knob of a switch that is off. */
    var DISABLED = 0xFFC6C4BE.toInt(); private set
    /** The hint in an empty text field. */
    var HINT = 0xFFA9A7A1.toInt(); private set

    var dark = false; private set

    fun setDark(on: Boolean) {
        dark = on
        if (on) {
            INK = 0xFFFFFFFF.toInt(); PAPER = 0xFF000000.toInt(); CHROME = 0xFF0C0C0C.toInt(); HAIRLINE = 0xFF2A2A2A.toInt()
            OUTLINE = 0xFF3C3C3A.toInt(); DISABLED = 0xFF4A4A48.toInt(); HINT = 0xFF7A7A76.toInt()
        } else {
            INK = 0xFF0A0A09.toInt(); PAPER = 0xFFFFFFFF.toInt(); CHROME = 0xFFFAFAF8.toInt(); HAIRLINE = 0xFFE4E2DD.toInt()
            OUTLINE = 0xFFCFCDC7.toInt(); DISABLED = 0xFFC6C4BE.toInt(); HINT = 0xFFA9A7A1.toInt()
        }
    }

    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** Status and navigation bar icons dark on paper by day, light on black at night. */
    fun barIcons(w: android.view.Window) {
        val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        w.insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
    }

    const val HEADER_DP = 56f
    const val TABS_DP = 64f
    const val TAP_DP = 48f
    const val ACTION_DP = 64f

    fun dp(ctx: Context, v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()
    fun dpf(ctx: Context, v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    // ------------------------------------------------------------------ type

    val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val BOLD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    fun face(weight: Int): Typeface = when { weight >= 700 -> BOLD; weight >= 500 -> MEDIUM; else -> REGULAR }

    fun text(ctx: Context, s: CharSequence, sizeSp: Float, weight: Int = 400, color: Int = INK): TextView = TextView(ctx).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        typeface = face(weight)
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
    }

    /** Big digits. Tabular, so a ticking second never shifts the rest of the line sideways. */
    fun digits(ctx: Context, s: CharSequence, sizeSp: Float, weight: Int = 400): TextView = text(ctx, s, sizeSp, weight).apply {
        fontFeatureSettings = "tnum"
        letterSpacing = -0.02f
    }

    // ------------------------------------------------------------------ icons

    enum class Icon { ALARM, CLOCK, TIMER, STOPWATCH, ADD, CLOSE, BACK, CHECK, DELETE, CHEVRON_RIGHT, SETTINGS,
        SEARCH, PLAY, PAUSE, RESET, SOUND, SNOOZE, LAP, MINUS, BACKSPACE, EXPORT }

    private fun path(icon: Icon): Pair<Path, Path?> {
        val s = Path(); var f: Path? = null
        when (icon) {
            Icon.ALARM -> {
                // Our own alarm clock (redrawn 2026-09-26, provenance sweep P-1: the first drawing sat within a
                // hair of a Lucide icon's points). A 7-unit face, two domed bells as quarter arcs over the
                // shoulders, hands at ten o'clock, and two feet splayed a little. The same drawing is in
                // res/drawable/ic_stat_alarm.xml for the status bar.
                s.addCircle(12f, 13.5f, 7f, Path.Direction.CW)
                s.addArc(4.2f, 4.2f, 12.2f, 12.2f, 180f, 90f)
                s.addArc(11.8f, 4.2f, 19.8f, 12.2f, 0f, -90f)
                s.moveTo(8.7f, 11.5f); s.lineTo(12f, 13.5f); s.lineTo(12f, 8.5f)
                s.moveTo(7.6f, 19.9f); s.lineTo(6.6f, 22.3f)
                s.moveTo(16.4f, 19.9f); s.lineTo(17.4f, 22.3f)
            }
            Icon.CLOCK -> {
                s.addCircle(12f, 12f, 8.8f, Path.Direction.CW)
                s.moveTo(12f, 6.8f); s.lineTo(12f, 12f); s.lineTo(15.6f, 14.2f)
            }
            Icon.TIMER -> {
                s.moveTo(6f, 3.5f); s.lineTo(18f, 3.5f)
                s.moveTo(6f, 20.5f); s.lineTo(18f, 20.5f)
                s.moveTo(7.5f, 3.5f); s.cubicTo(7.5f, 8.5f, 11f, 10f, 11f, 12f); s.cubicTo(11f, 14f, 7.5f, 15.5f, 7.5f, 20.5f)
                s.moveTo(16.5f, 3.5f); s.cubicTo(16.5f, 8.5f, 13f, 10f, 13f, 12f); s.cubicTo(13f, 14f, 16.5f, 15.5f, 16.5f, 20.5f)
            }
            Icon.STOPWATCH -> {
                s.addCircle(12f, 13.5f, 7.5f, Path.Direction.CW)
                s.moveTo(9.5f, 2.5f); s.lineTo(14.5f, 2.5f)
                s.moveTo(12f, 2.5f); s.lineTo(12f, 6f)
                s.moveTo(12f, 13.5f); s.lineTo(14.8f, 10.7f)
                s.moveTo(18.2f, 7.2f); s.lineTo(19.8f, 5.6f)
            }
            Icon.ADD -> { s.moveTo(12f, 4.5f); s.lineTo(12f, 19.5f); s.moveTo(4.5f, 12f); s.lineTo(19.5f, 12f) }
            Icon.MINUS -> { s.moveTo(4.5f, 12f); s.lineTo(19.5f, 12f) }
            Icon.CLOSE -> { s.moveTo(5.5f, 5.5f); s.lineTo(18.5f, 18.5f); s.moveTo(18.5f, 5.5f); s.lineTo(5.5f, 18.5f) }
            Icon.BACK -> { s.moveTo(15f, 4.5f); s.lineTo(7.5f, 12f); s.lineTo(15f, 19.5f) }
            Icon.CHECK -> { s.moveTo(4.5f, 12.5f); s.lineTo(9.5f, 17.5f); s.lineTo(19.5f, 6.5f) }
            Icon.CHEVRON_RIGHT -> { s.moveTo(9.5f, 6f); s.lineTo(15.5f, 12f); s.lineTo(9.5f, 18f) }
            Icon.DELETE -> {
                s.moveTo(4.5f, 6.5f); s.lineTo(19.5f, 6.5f)
                s.moveTo(9.5f, 6.5f); s.lineTo(9.5f, 4f); s.lineTo(14.5f, 4f); s.lineTo(14.5f, 6.5f)
                s.moveTo(6.5f, 6.5f); s.lineTo(7.5f, 20.5f); s.lineTo(16.5f, 20.5f); s.lineTo(17.5f, 6.5f)
                s.moveTo(10.5f, 10f); s.lineTo(10.5f, 17f); s.moveTo(13.5f, 10f); s.lineTo(13.5f, 17f)
            }
            Icon.SETTINGS -> {
                // three sliders: the settings of a clock are levels and choices, not machinery
                s.moveTo(4f, 6.5f); s.lineTo(20f, 6.5f); s.moveTo(4f, 12f); s.lineTo(20f, 12f); s.moveTo(4f, 17.5f); s.lineTo(20f, 17.5f)
                f = Path().apply {
                    addCircle(9f, 6.5f, 2.2f, Path.Direction.CW); addCircle(15.5f, 12f, 2.2f, Path.Direction.CW)
                    addCircle(7.5f, 17.5f, 2.2f, Path.Direction.CW)
                }
            }
            Icon.SEARCH -> { s.addCircle(10.5f, 10.5f, 6f, Path.Direction.CW); s.moveTo(14.9f, 14.9f); s.lineTo(20.5f, 20.5f) }
            Icon.PLAY -> {
                // Solid, not an outline: on the panel the outline's two slanted edges (thin, anti-aliased grey) faded
                // and left the upright one standing, so Start read as "[ Start" (2026-09-23).
                s.moveTo(7.5f, 4.5f); s.lineTo(19f, 12f); s.lineTo(7.5f, 19.5f); s.close()
                f = Path().apply { moveTo(7.5f, 4.5f); lineTo(19f, 12f); lineTo(7.5f, 19.5f); close() }
            }
            Icon.PAUSE -> { s.moveTo(8.5f, 5f); s.lineTo(8.5f, 19f); s.moveTo(15.5f, 5f); s.lineTo(15.5f, 19f) }
            Icon.RESET -> {
                s.addArc(RectF(4.5f, 4.5f, 19.5f, 19.5f), -60f, 300f)
                s.moveTo(15.5f, 2.8f); s.lineTo(16.2f, 6.4f); s.lineTo(12.6f, 7.1f)
            }
            Icon.SOUND -> {
                s.moveTo(4f, 9.5f); s.lineTo(7.5f, 9.5f); s.lineTo(12f, 5f); s.lineTo(12f, 19f); s.lineTo(7.5f, 14.5f); s.lineTo(4f, 14.5f); s.close()
                s.moveTo(15.5f, 9f); s.cubicTo(17f, 10.5f, 17f, 13.5f, 15.5f, 15f)
                s.moveTo(18.2f, 6.5f); s.cubicTo(21.2f, 9.5f, 21.2f, 14.5f, 18.2f, 17.5f)
            }
            Icon.SNOOZE -> {
                s.moveTo(4f, 10f); s.lineTo(11f, 10f); s.lineTo(4f, 19f); s.lineTo(11f, 19f)
                s.moveTo(13.5f, 4.5f); s.lineTo(19.5f, 4.5f); s.lineTo(13.5f, 11.5f); s.lineTo(19.5f, 11.5f)
            }
            Icon.LAP -> {
                s.moveTo(6f, 21f); s.lineTo(6f, 3.5f)
                s.moveTo(6f, 4.5f); s.lineTo(18.5f, 4.5f); s.lineTo(15.5f, 8.5f); s.lineTo(18.5f, 12.5f); s.lineTo(6f, 12.5f)
            }
            Icon.EXPORT -> {
                // an arrow up out of an open tray: the laps go out to a file
                s.moveTo(12f, 15f); s.lineTo(12f, 3.5f)
                s.moveTo(7.5f, 8f); s.lineTo(12f, 3.5f); s.lineTo(16.5f, 8f)
                s.moveTo(4.5f, 13.5f); s.lineTo(4.5f, 20f); s.lineTo(19.5f, 20f); s.lineTo(19.5f, 13.5f)
            }
            Icon.BACKSPACE -> {
                s.moveTo(8.5f, 5.5f); s.lineTo(20.5f, 5.5f); s.lineTo(20.5f, 18.5f); s.lineTo(8.5f, 18.5f); s.lineTo(3f, 12f); s.close()
                s.moveTo(11.5f, 9f); s.lineTo(17.5f, 15f); s.moveTo(17.5f, 9f); s.lineTo(11.5f, 15f)
            }
        }
        return s to f
    }

    class IconDrawable(private val icon: Icon, private val sizePx: Int, private var tint: Int, private val weight: Float = 1.7f) : Drawable() {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val paths = path(icon)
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
            canvas.drawPath(paths.first, stroke)
            paths.second?.let { canvas.drawPath(it, fill) }
            canvas.restoreToCount(save)
        }
        fun recolor(c: Int) { if (c != tint) { tint = c; invalidateSelf() } }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("deprecated in Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    fun icon(ctx: Context, icon: Icon, sizeDp: Float, color: Int = INK): ImageView = ImageView(ctx).apply {
        setImageDrawable(IconDrawable(icon, dp(ctx, sizeDp), color))
        layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp))
    }

    /** A square tap target around an icon. */
    fun iconButton(ctx: Context, icon: Icon, sizeDp: Float = 22f, boxDp: Float = TAP_DP, onClick: () -> Unit): ImageView = ImageView(ctx).apply {
        setImageDrawable(IconDrawable(icon, dp(ctx, sizeDp), INK))
        scaleType = ImageView.ScaleType.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(ctx, boxDp), dp(ctx, boxDp))
        isClickable = true; isFocusable = true
        contentDescription = icon.name.lowercase().replace('_', ' ')
        setOnClickListener { onClick() }
    }

    // ------------------------------------------------------------------ surfaces

    fun rounded(ctx: Context, fill: Int, strokeColor: Int? = null, radiusDp: Float = 10f, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(ctx, radiusDp)
            setColor(fill)
            if (strokeColor != null) setStroke(maxOf(1, dp(ctx, strokeDp)), strokeColor)
        }

    /** A row's background: paper with a one-pixel hairline along its foot, drawn inside the row's own height. */
    class BottomRule : Drawable() {
        private val p = Paint().apply { style = Paint.Style.FILL }
        override fun draw(canvas: Canvas) {
            val b = bounds
            p.color = PAPER; canvas.drawRect(b, p)
            p.color = HAIRLINE; canvas.drawRect(b.left.toFloat(), (b.bottom - 1).toFloat(), b.right.toFloat(), b.bottom.toFloat(), p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("deprecated in Drawable") override fun getOpacity() = PixelFormat.OPAQUE
    }

    fun hairline(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(HAIRLINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    fun spacer(ctx: Context, weight: Float = 1f): View = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, weight) }

    fun gap(ctx: Context, heightDp: Float): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(ctx, heightDp))
    }

    fun vertical(ctx: Context): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    fun horizontal(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    }

    fun matchWrap(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    fun weighted(weight: Float = 1f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)

    fun scroll(ctx: Context, child: View): ScrollView = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isFillViewport = true
        addView(child)
    }

    /** A section's heading. The size of the rows under it, in ink: rank is weight and place, never a paler grey. */
    fun sectionLabel(ctx: Context, s: String): TextView = text(ctx, s, 15f, 700).apply {
        setPadding(dp(ctx, 20f), dp(ctx, 22f), dp(ctx, 20f), dp(ctx, 10f))
    }

    // ------------------------------------------------------------------ controls

    /**
     * The buttons: filled is the one thing a screen is for, outlined is everything else. One that cannot be used now is
     * drawn in [DISABLED] and does nothing (never faded with alpha: the panel dithers that into a smear).
     */
    fun pill(ctx: Context, label: String, filled: Boolean, icon: Icon? = null, heightDp: Float = 52f, labelSp: Float = 16f,
             enabled: Boolean = true, onClick: () -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 18f), 0, dp(ctx, 18f), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, heightDp), 1f)
            val fg = if (!enabled) DISABLED else if (filled) PAPER else INK
            background = if (!enabled) rounded(ctx, PAPER, DISABLED, heightDp / 2f, 1.5f)
                else rounded(ctx, if (filled) INK else PAPER, if (filled) null else INK, heightDp / 2f, 1.5f)
            isClickable = true
            isEnabled = enabled
            contentDescription = label
            setOnClickListener { if (enabled) onClick() }
            val glyph = labelSp * 1.25f
            if (icon != null) addView(ImageView(ctx).apply {
                setImageDrawable(IconDrawable(icon, dp(ctx, glyph), fg))
                layoutParams = LinearLayout.LayoutParams(dp(ctx, glyph), dp(ctx, glyph)).apply { rightMargin = dp(ctx, labelSp / 2f) }
            })
            addView(text(ctx, label, labelSp, 500, fg))
        }

    /**
     * The fixed action area above the tab bar (plan section 2: 60 to 64 dp): one or two buttons, the page's main action
     * filled. Always the same place and height, so the hand learns it.
     */
    fun actionRow(ctx: Context): LinearLayout = horizontal(ctx).apply {
        setPadding(dp(ctx, 20f), dp(ctx, 6f), dp(ctx, 20f), dp(ctx, 6f))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, ACTION_DP))
    }

    /** Fill [row] with [buttons], replacing what was there. */
    fun setActions(row: LinearLayout, vararg buttons: View) {
        row.removeAllViews()
        buttons.forEachIndexed { i, b ->
            (b.layoutParams as? LinearLayout.LayoutParams)?.let { it.height = dp(row.context, ACTION_DP - 12f); if (i > 0) it.leftMargin = dp(row.context, 12f) }
            row.addView(b)
        }
    }

    /**
     * An alarm's On/Off: its own 48 dp target with the word in it, filled when on (a chosen state fills and also says so).
     * Flipping it restyles this one view, so the row around it is not redrawn.
     */
    class OnOff(ctx: Context, on: Boolean, private val onFlip: (Boolean) -> Unit) : TextView(ctx) {
        var on: Boolean = on
            set(v) { field = v; paint() }
        init {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = BOLD
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 72f), dp(ctx, TAP_DP))
            isClickable = true
            setOnClickListener { this.on = !this.on; onFlip(this.on) }
            paint()
        }
        private fun paint() {
            text = if (on) "On" else "Off"
            setTextColor(if (on) PAPER else INK)
            background = rounded(context, if (on) INK else PAPER, if (on) null else INK, TAP_DP / 2f, 1.5f)
            contentDescription = if (on) "On" else "Off"
            isSelected = on
        }
    }

    /**
     * A list that pages instead of scrolling (plan section 2): as many rows as fit at [rowDp] (taller with large type,
     * never smaller), then Previous / n of m / Next under them. Rows come from [bind] by index; a page shows its rows in
     * place and keeps each view it was given, so a row that changes is updated, not rebuilt. The owner decides which page
     * is shown ([page]); a change in count never moves it on its own.
     */
    class PagedList(ctx: Context, private val rowDp: Float, private val bind: (Int) -> View) : LinearLayout(ctx) {
        private val rows = vertical(ctx).apply { layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        private val prev = pagerButton("Previous") { page -= 1; onPage() }
        private val next = pagerButton("Next") { page += 1; onPage() }
        private val where = text(ctx, "", 16f, 500).apply { gravity = Gravity.CENTER; layoutParams = weighted() }
        private val pager = horizontal(ctx).apply {
            setPadding(dp(ctx, 20f), 0, dp(ctx, 20f), 0)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, TAP_DP))
            addView(prev); addView(where); addView(next)
            visibility = View.GONE
        }
        var count = 0; private set
        var page = 0
            set(v) { field = v.coerceIn(0, maxOf(0, pages - 1)) }
        /** Rows on a page, from the height this list was given. Before the first layout, a guess. */
        var perPage = 4; private set
        val pages: Int get() = if (count == 0) 1 else (count + perPage - 1) / perPage
        /** Called after Previous, Next or a page key moved the page. */
        var onPage: () -> Unit = { render() }
        /** Called when the rows on a page changed with the space (a new layout, a keyboard): the owner may move [page]. */
        var onResize: () -> Unit = { render() }

        init {
            orientation = VERTICAL
            addView(rows); addView(pager)
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop && fit(bottom - top)) post { onResize() }
            }
        }

        private fun pagerButton(label: String, go: () -> Unit) = text(ctx = context, label, 16f, 700).apply {
            gravity = Gravity.CENTER
            setPadding(dp(context, 16f), 0, dp(context, 16f), 0)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
            isClickable = true
            setOnClickListener { if (isEnabled) go() }
        }

        private fun rowPx(): Int = dp(context, rowDp * maxOf(1f, context.resources.configuration.fontScale))

        /** Rows per page for [h] px of height; true if that changed. */
        private fun fit(h: Int): Boolean {
            if (h <= 0) return false
            val r = rowPx()
            val all = h / r
            val n = maxOf(1, if (count <= all) all else (h - dp(context, TAP_DP)) / r)
            if (n == perPage) return false
            perPage = n; page = page; return true
        }

        fun setCount(n: Int) { count = n; if (height > 0) fit(height); page = page }

        /** Move by [d] pages; false at the end (for the page keys). */
        fun pageBy(d: Int): Boolean {
            val p = page + d
            if (p < 0 || p >= pages) return false
            page = p; onPage(); return true
        }

        fun lastPage() { page = pages - 1 }

        /** The page of item [i]. */
        fun pageOf(i: Int): Int = i / perPage

        /** Draw [page]: each slot gets its row from [bind], kept in place if it is the same view. */
        fun render() {
            val from = page * perPage
            val until = minOf(count, from + perPage)
            val want = (from until until).map { bind(it) }
            for (i in want.indices) {
                val v = want[i]
                if (rows.getChildAt(i) === v) continue
                (v.parent as? ViewGroup)?.removeView(v)
                if (i < rows.childCount) rows.removeViewAt(i)
                rows.addView(v, i)
            }
            while (rows.childCount > want.size) rows.removeViewAt(rows.childCount - 1)
            val many = pages > 1
            pager.visibility = if (many) View.VISIBLE else View.GONE
            if (many) {
                where.text = "${page + 1} of $pages"
                paintPager(prev, page > 0); paintPager(next, page < pages - 1)
            }
        }

        private fun paintPager(v: TextView, on: Boolean) { v.isEnabled = on; v.setTextColor(if (on) INK else DISABLED) }
    }

    /** A row of buttons with gaps between them. */
    fun buttonRow(ctx: Context, vararg buttons: View, gapDp: Float = 12f): LinearLayout = horizontal(ctx).apply {
        buttons.forEachIndexed { i, b ->
            if (i > 0) (b.layoutParams as? LinearLayout.LayoutParams)?.leftMargin = dp(ctx, gapDp)
            addView(b)
        }
    }

    /**
     * An on and off switch. The track fills with ink when on: the one change the panel draws. Drawn as one view so a
     * flip is one small update, not a rebuilt row.
     */
    class Toggle(ctx: Context, on: Boolean) : View(ctx) {
        var on: Boolean = on
            set(v) { if (field != v) { field = v; invalidate() } }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        init { layoutParams = LinearLayout.LayoutParams(dp(ctx, 52f), dp(ctx, 30f)) }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val line = dpf(context, 1.5f)
            r.set(line / 2, line / 2, w - line / 2, h - line / 2)
            p.style = Paint.Style.FILL; p.color = if (on) INK else PAPER
            c.drawRoundRect(r, h / 2, h / 2, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = line; p.color = INK
            c.drawRoundRect(r, h / 2, h / 2, p)
            val knob = h / 2 - dpf(context, 5f)
            p.style = Paint.Style.FILL; p.color = if (on) PAPER else INK
            c.drawCircle(if (on) w - h / 2 else h / 2, h / 2, knob, p)
        }
    }

    /** The "which one of these" control: every choice visible, the chosen one inverted. */
    fun segmented(ctx: Context, labels: List<String>, selected: Int, heightDp: Float = 44f, onPick: (Int) -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, heightDp))
            labels.forEachIndexed { i, label ->
                val on = i == selected
                addView(text(ctx, label, 14f, 500, if (on) PAPER else INK).apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (i > 0) leftMargin = -dp(ctx, 1.5f)       // the outlines overlap into one line between segments
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        setColor(if (on) INK else PAPER)
                        setStroke(dp(ctx, 1.5f), INK)
                        val rr = dpf(ctx, 10f)
                        cornerRadii = when {
                            labels.size == 1 -> FloatArray(8) { rr }
                            i == 0 -> floatArrayOf(rr, rr, 0f, 0f, 0f, 0f, rr, rr)
                            i == labels.size - 1 -> floatArrayOf(0f, 0f, rr, rr, rr, rr, 0f, 0f)
                            else -> FloatArray(8)
                        }
                    }
                    isClickable = true
                    setOnClickListener { if (i != selected) onPick(i) }
                })
            }
        }

    /** A settings row: title, an optional line under it, and whatever sits on the right. The whole row is the target. */
    fun row(ctx: Context, title: String, sub: String = "", right: View? = null, onClick: (() -> Unit)? = null): LinearLayout =
        horizontal(ctx).apply {
            setPadding(dp(ctx, 20f), dp(ctx, 12f), dp(ctx, 20f), dp(ctx, 12f))
            minimumHeight = dp(ctx, 60f)
            layoutParams = matchWrap()
            if (onClick != null) { isClickable = true; setOnClickListener { onClick() } }
            addView(vertical(ctx).apply {
                layoutParams = weighted()
                addView(text(ctx, title, 16f))
                if (sub.isNotEmpty()) addView(text(ctx, sub, 13.5f).apply { setPadding(0, dp(ctx, 5f), 0, 0) })
            })
            if (right != null) addView(right)
        }

    /**
     * A page laid over the screen: a header with its title and a close, then the content. Not a dialog: it is part of
     * the same window, so closing it redraws the page under it in place and leaves no window's ghost behind.
     */
    open class Sheet(ctx: Context, title: String, onClose: () -> Unit) : LinearLayout(ctx) {
        val body: LinearLayout = vertical(ctx)
        val foot: LinearLayout = horizontal(ctx).apply {
            setPadding(dp(ctx, 20f), dp(ctx, 14f), dp(ctx, 20f), dp(ctx, 18f))
            layoutParams = matchWrap()
            visibility = View.GONE
        }
        init {
            orientation = VERTICAL
            setBackgroundColor(PAPER)
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            val head = horizontal(ctx).apply {
                setBackgroundColor(CHROME)
                setPadding(dp(ctx, 20f), 0, dp(ctx, 6f), 0)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, HEADER_DP))
                addView(text(ctx, title, 19f, 700).apply { layoutParams = weighted() })
                addView(iconButton(ctx, Icon.CLOSE, 22f) { onClose() })
            }
            addView(head)
            addView(hairline(ctx))
            addView(scroll(ctx, body).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) })
            addView(foot)
        }
        fun footer(vararg buttons: View) {
            foot.removeAllViews(); foot.visibility = View.VISIBLE
            buttons.forEachIndexed { i, b ->
                if (i > 0) (b.layoutParams as? LinearLayout.LayoutParams)?.leftMargin = dp(context, 12f)
                foot.addView(b)
            }
        }
    }

    /**
     * A number typed on the keyboard's number pad, whose text belongs to a model (the alarm's [com.bookedos.clock.model.TimeEntry],
     * the timer's DurationEntry) rather than to the field: typed digits and the keyboard's delete are handed to the
     * owner, which updates its model and writes the text back with [show]. So the field only ever shows a valid value,
     * however the digits arrive. No cursor and no selection; the owner fills the field that the next digit goes into.
     */
    class NumberField(ctx: Context, sizeSp: Float, minWidthDp: Float, desc: String, last: Boolean) : android.widget.EditText(ctx) {
        var onDigits: (String) -> Unit = {}
        var onDelete: () -> Unit = {}
        /** The field was picked by a tap (a click, or focus that code did not move). */
        var onPicked: () -> Unit = {}
        /** The keyboard's Next, or Done on the last field. */
        var onAction: () -> Unit = {}
        /** Focus came or went, for any reason: the owner redraws which field is filled. */
        var onFocus: () -> Unit = {}
        private var syncing = false
        private var moving = false

        init {
            setTextColor(INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            typeface = MEDIUM
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = dp(ctx, minWidthDp)
            setPadding(dp(ctx, 10f), dp(ctx, 6f), dp(ctx, 10f), dp(ctx, 10f))
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            imeOptions = (if (last) android.view.inputmethod.EditorInfo.IME_ACTION_DONE else android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) or
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
            isSingleLine = true
            isCursorVisible = false
            isLongClickable = false
            contentDescription = desc
            filters = arrayOf(android.text.InputFilter { source, start, end, dest, dstart, dend ->
                if (syncing) return@InputFilter null
                val digits = source.subSequence(start, end).filter { it in '0'..'9' }.toString()
                if (digits.isEmpty()) {
                    if (dend > dstart) onDelete()
                    return@InputFilter dest.subSequence(dstart, dend)      // unchanged: the text comes from the owner
                }
                onDigits(digits)
                ""
            })
            setOnFocusChangeListener { _, has -> if (has && !moving) onPicked(); post { onFocus() } }
            setOnClickListener { onPicked(); onFocus() }
            setOnEditorActionListener { _, _, _ -> onAction(); true }
        }

        /** Write the owner's value, and fill the field or not. */
        fun show(value: String, filled: Boolean) {
            syncing = true
            if (text.toString() != value) setText(value)
            setSelection(text.length)
            syncing = false
            background = if (filled) rounded(context, INK, null, 14f) else rounded(context, PAPER, INK, 14f, 1.5f)
            setTextColor(if (filled) PAPER else INK)
        }

        /** Move the keyboard here because the entry moved on, without it counting as a tap. */
        fun follow() { if (!hasFocus()) { moving = true; requestFocus(); moving = false } }
    }

    /**
     * Keeps key focus on [root] (a screen's outermost view), so the first page key after a touch turns the page. Android
     * spends the first navigation key after a touch on leaving touch mode, moving focus to the first button it finds,
     * unless a view that keeps focus in touch mode already holds it. Fields still take focus when tapped; when focus is
     * lost (a sheet or field closes), it comes back here. No focus outline is drawn on it.
     */
    fun holdKeyFocus(root: ViewGroup) {
        root.isFocusable = true; root.isFocusableInTouchMode = true
        root.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        root.defaultFocusHighlightEnabled = false
        root.requestFocus()
        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now == null) root.post { if (root.isAttachedToWindow && root.findFocus() == null) root.requestFocus() }
        }
    }

    /** Pad [root] clear of the status bar and the gesture bar, whatever size the system says they are. */
    fun insetForSystemBars(root: View) {
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        root.requestApplyInsets()
    }

    fun transparent(): Int = Color.TRANSPARENT
}
