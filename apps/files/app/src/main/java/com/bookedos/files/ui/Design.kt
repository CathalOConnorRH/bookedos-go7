// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The BookedOS house style (plan section 2) for BookedFiles, kept local until libs/booked-ui (com.bookedos.ui) lands;
 * the names follow that library's (Palette, IconDrawable, HeaderView, ActionRow, TabBarView, SheetHost, PagedListView)
 * so the swap is an import change.
 *
 * No colour, no grey for anything meant to be read; a chosen state fills with ink, alternatives are outlined. Nothing
 * animates, nothing ripples, nothing appears for a moment and goes; decisions are sheets in the same window. Lists
 * page with visible Previous / n of m / Next and never scroll.
 */
object Design {

    // ------------------------------------------------------------------ palette (light; swapped in Dark theme)

    var INK = 0xFF0A0A09.toInt(); private set
    var PAPER = 0xFFFFFFFF.toInt(); private set
    var CHROME = 0xFFFAFAF8.toInt(); private set
    var HAIRLINE = 0xFFE4E2DD.toInt(); private set
    var OUTLINE = 0xFFCFCDC7.toInt(); private set
    /** Only for what cannot be used right now. */
    var DISABLED = 0xFFC6C4BE.toInt(); private set
    /** The hint in an empty text field. */
    var HINT = 0xFFA9A7A1.toInt(); private set

    var dark = false; private set

    /** Set before any view of a screen is built (App, from the device's Dark theme). */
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

    // ------------------------------------------------------------------ geometry

    const val HEADER_DP = 56f
    const val ACTION_DP = 64f
    const val TABS_DP = 64f
    const val TAP_DP = 48f
    const val MARGIN_DP = 20f
    const val ROW_DP = 64f

    fun dp(ctx: Context, v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()
    fun dpf(ctx: Context, v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)
    /** A row's height grows with the font scale: large type shows fewer rows, never smaller ones. */
    fun rowPx(ctx: Context, baseDp: Float = ROW_DP): Int = dp(ctx, baseDp * maxOf(1f, ctx.resources.configuration.fontScale))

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
        fontFeatureSettings = "tnum"            // figures line up in sizes and dates
    }

    /** One line, cut in the middle so a long name keeps its end (the extension, a number). */
    fun line(ctx: Context, s: CharSequence, sizeSp: Float, weight: Int = 400, color: Int = INK): TextView = text(ctx, s, sizeSp, weight, color).apply {
        maxLines = 1; isSingleLine = true; ellipsize = TextUtils.TruncateAt.MIDDLE
    }

    // ------------------------------------------------------------------ icons, drawn on a 24 unit grid, one stroke weight

    enum class Icon { FOLDER, FILE, TEXT, IMAGE, BOOK, ARCHIVE, AUDIO, LINK, BACK, CLOSE, CHECK, SEARCH, SELECT, SORT, SETTINGS,
        TRASH, RESTORE, COPY, MOVE, SHARE, OPEN, RENAME, INFO, ADD, NEW_FOLDER, STORAGE, CARD, DOWNLOAD, DOCUMENT, PICTURE,
        RECENT, BOOKMARK, JOB, CHEVRON_RIGHT, PREV, NEXT, MORE, LOCATION, ZOOM_IN, ZOOM_OUT }

    private fun path(icon: Icon): Pair<Path, Path?> {
        val s = Path(); var f: Path? = null
        fun folder(p: Path) { p.moveTo(3f, 6f); p.lineTo(3f, 19f); p.lineTo(21f, 19f); p.lineTo(21f, 8.5f); p.lineTo(11.5f, 8.5f); p.lineTo(9.5f, 6f); p.close() }
        fun page(p: Path) { p.moveTo(6f, 3f); p.lineTo(14f, 3f); p.lineTo(19f, 8f); p.lineTo(19f, 21f); p.lineTo(6f, 21f); p.close(); p.moveTo(14f, 3f); p.lineTo(14f, 8f); p.lineTo(19f, 8f) }
        when (icon) {
            Icon.FOLDER -> folder(s)
            Icon.FILE -> page(s)
            Icon.TEXT, Icon.DOCUMENT -> { page(s); s.moveTo(9f, 12f); s.lineTo(16f, 12f); s.moveTo(9f, 15f); s.lineTo(16f, 15f); s.moveTo(9f, 18f); s.lineTo(13.5f, 18f) }
            Icon.IMAGE, Icon.PICTURE -> {
                s.addRoundRect(RectF(3.5f, 4.5f, 20.5f, 19.5f), 1.5f, 1.5f, Path.Direction.CW)
                s.moveTo(3.5f, 16f); s.lineTo(9f, 11f); s.lineTo(13f, 15f); s.lineTo(15.5f, 12.5f); s.lineTo(20.5f, 17f)
                s.addCircle(15.5f, 8.5f, 1.6f, Path.Direction.CW)
            }
            Icon.BOOK -> {
                s.moveTo(12f, 6.5f); s.cubicTo(9.5f, 4.8f, 6f, 4.5f, 3.5f, 5f); s.lineTo(3.5f, 18.5f); s.cubicTo(6f, 18f, 9.5f, 18.3f, 12f, 20f)
                s.cubicTo(14.5f, 18.3f, 18f, 18f, 20.5f, 18.5f); s.lineTo(20.5f, 5f); s.cubicTo(18f, 4.5f, 14.5f, 4.8f, 12f, 6.5f); s.lineTo(12f, 20f)
            }
            Icon.ARCHIVE -> {
                s.addRoundRect(RectF(4f, 3.5f, 20f, 20.5f), 1.5f, 1.5f, Path.Direction.CW)
                s.moveTo(12f, 3.5f); s.lineTo(12f, 5f); s.moveTo(10.5f, 6.5f); s.lineTo(12f, 6.5f); s.moveTo(12f, 8f); s.lineTo(13.5f, 8f)
                s.moveTo(10.5f, 9.5f); s.lineTo(12f, 9.5f); s.addRoundRect(RectF(10f, 12f, 14f, 16f), 1f, 1f, Path.Direction.CW)
            }
            Icon.AUDIO -> {
                s.moveTo(9f, 17.5f); s.lineTo(9f, 5f); s.lineTo(19f, 3.5f); s.lineTo(19f, 15.5f)
                s.addCircle(6.5f, 17.5f, 2.5f, Path.Direction.CW); s.addCircle(16.5f, 15.5f, 2.5f, Path.Direction.CW)
            }
            Icon.LINK -> {
                s.addRoundRect(RectF(2.5f, 8.5f, 12.5f, 15.5f), 3.5f, 3.5f, Path.Direction.CW)
                s.addRoundRect(RectF(11.5f, 8.5f, 21.5f, 15.5f), 3.5f, 3.5f, Path.Direction.CW)
            }
            Icon.BACK, Icon.PREV -> { s.moveTo(15f, 4.5f); s.lineTo(7.5f, 12f); s.lineTo(15f, 19.5f) }
            Icon.NEXT, Icon.CHEVRON_RIGHT -> { s.moveTo(9f, 4.5f); s.lineTo(16.5f, 12f); s.lineTo(9f, 19.5f) }
            Icon.CLOSE -> { s.moveTo(5.5f, 5.5f); s.lineTo(18.5f, 18.5f); s.moveTo(18.5f, 5.5f); s.lineTo(5.5f, 18.5f) }
            Icon.CHECK -> { s.moveTo(4.5f, 12.5f); s.lineTo(9.5f, 17.5f); s.lineTo(19.5f, 6.5f) }
            Icon.SEARCH -> { s.addCircle(10.5f, 10.5f, 6f, Path.Direction.CW); s.moveTo(14.9f, 14.9f); s.lineTo(20.5f, 20.5f) }
            Icon.SELECT -> { s.addRoundRect(RectF(4f, 4f, 20f, 20f), 2.5f, 2.5f, Path.Direction.CW); s.moveTo(8f, 12.5f); s.lineTo(11f, 15.5f); s.lineTo(16.5f, 9f) }
            Icon.SORT -> {
                s.moveTo(7f, 4f); s.lineTo(7f, 20f); s.moveTo(3.5f, 16.5f); s.lineTo(7f, 20f); s.lineTo(10.5f, 16.5f)
                s.moveTo(13f, 6f); s.lineTo(21f, 6f); s.moveTo(13f, 11f); s.lineTo(19f, 11f); s.moveTo(13f, 16f); s.lineTo(17f, 16f)
            }
            Icon.SETTINGS -> {
                s.moveTo(4f, 6.5f); s.lineTo(20f, 6.5f); s.moveTo(4f, 12f); s.lineTo(20f, 12f); s.moveTo(4f, 17.5f); s.lineTo(20f, 17.5f)
                f = Path().apply { addCircle(9f, 6.5f, 2.2f, Path.Direction.CW); addCircle(15.5f, 12f, 2.2f, Path.Direction.CW); addCircle(7.5f, 17.5f, 2.2f, Path.Direction.CW) }
            }
            Icon.TRASH -> {
                s.moveTo(4.5f, 6.5f); s.lineTo(19.5f, 6.5f)
                s.moveTo(9.5f, 6.5f); s.lineTo(9.5f, 4f); s.lineTo(14.5f, 4f); s.lineTo(14.5f, 6.5f)
                s.moveTo(6.5f, 6.5f); s.lineTo(7.5f, 20.5f); s.lineTo(16.5f, 20.5f); s.lineTo(17.5f, 6.5f)
                s.moveTo(10.5f, 10f); s.lineTo(10.5f, 17f); s.moveTo(13.5f, 10f); s.lineTo(13.5f, 17f)
            }
            Icon.RESTORE -> {
                s.addArc(RectF(4.5f, 4.5f, 19.5f, 19.5f), 200f, 290f)
                s.moveTo(3.5f, 5.5f); s.lineTo(4.4f, 9.6f); s.lineTo(8.5f, 8.7f)
            }
            Icon.COPY -> {
                s.addRoundRect(RectF(8.5f, 8.5f, 20f, 20f), 1.5f, 1.5f, Path.Direction.CW)
                s.moveTo(15.5f, 8.5f); s.lineTo(15.5f, 4f); s.lineTo(4f, 4f); s.lineTo(4f, 15.5f); s.lineTo(8.5f, 15.5f)
            }
            Icon.MOVE -> { folder(s); s.moveTo(8.5f, 13.5f); s.lineTo(15.5f, 13.5f); s.moveTo(13f, 11f); s.lineTo(15.5f, 13.5f); s.lineTo(13f, 16f) }
            Icon.SHARE -> {
                s.moveTo(12f, 3.5f); s.lineTo(12f, 15f); s.moveTo(8f, 7.5f); s.lineTo(12f, 3.5f); s.lineTo(16f, 7.5f)
                s.moveTo(8.5f, 11f); s.lineTo(5f, 11f); s.lineTo(5f, 20.5f); s.lineTo(19f, 20.5f); s.lineTo(19f, 11f); s.lineTo(15.5f, 11f)
            }
            Icon.OPEN -> {
                s.moveTo(13f, 4f); s.lineTo(20f, 4f); s.lineTo(20f, 11f); s.moveTo(20f, 4f); s.lineTo(11f, 13f)
                s.moveTo(17f, 14f); s.lineTo(17f, 20f); s.lineTo(4f, 20f); s.lineTo(4f, 7f); s.lineTo(10f, 7f)
            }
            Icon.RENAME -> { s.moveTo(4f, 20f); s.lineTo(4.8f, 16f); s.lineTo(15.5f, 5.3f); s.lineTo(18.7f, 8.5f); s.lineTo(8f, 19.2f); s.close(); s.moveTo(13.3f, 7.5f); s.lineTo(16.5f, 10.7f) }
            Icon.INFO -> { s.addCircle(12f, 12f, 8.8f, Path.Direction.CW); s.moveTo(12f, 11f); s.lineTo(12f, 16.5f); f = Path().apply { addCircle(12f, 7.8f, 1.2f, Path.Direction.CW) } }
            Icon.ADD, Icon.ZOOM_IN -> { s.moveTo(12f, 4.5f); s.lineTo(12f, 19.5f); s.moveTo(4.5f, 12f); s.lineTo(19.5f, 12f) }
            Icon.ZOOM_OUT -> { s.moveTo(4.5f, 12f); s.lineTo(19.5f, 12f) }
            Icon.NEW_FOLDER -> { folder(s); s.moveTo(12f, 11f); s.lineTo(12f, 17f); s.moveTo(9f, 14f); s.lineTo(15f, 14f) }
            Icon.STORAGE -> {
                s.addRoundRect(RectF(3.5f, 6f, 20.5f, 18f), 2f, 2f, Path.Direction.CW)
                s.moveTo(3.5f, 12f); s.lineTo(20.5f, 12f); f = Path().apply { addCircle(16.5f, 15f, 1.1f, Path.Direction.CW); addCircle(16.5f, 9f, 1.1f, Path.Direction.CW) }
            }
            Icon.CARD -> {
                s.moveTo(7f, 3.5f); s.lineTo(18.5f, 3.5f); s.lineTo(18.5f, 20.5f); s.lineTo(5.5f, 20.5f); s.lineTo(5.5f, 5f); s.close()
                s.moveTo(9f, 3.5f); s.lineTo(9f, 7f); s.moveTo(12f, 3.5f); s.lineTo(12f, 7f); s.moveTo(15f, 3.5f); s.lineTo(15f, 7f)
            }
            Icon.DOWNLOAD -> { s.moveTo(12f, 3.5f); s.lineTo(12f, 15f); s.moveTo(7.5f, 10.5f); s.lineTo(12f, 15f); s.lineTo(16.5f, 10.5f); s.moveTo(4.5f, 20f); s.lineTo(19.5f, 20f) }
            Icon.RECENT -> { s.addCircle(12f, 12f, 8.8f, Path.Direction.CW); s.moveTo(12f, 6.8f); s.lineTo(12f, 12f); s.lineTo(15.6f, 14.2f) }
            Icon.BOOKMARK -> { s.moveTo(6.5f, 3.5f); s.lineTo(17.5f, 3.5f); s.lineTo(17.5f, 20.5f); s.lineTo(12f, 16f); s.lineTo(6.5f, 20.5f); s.close() }
            Icon.JOB -> {
                s.moveTo(4f, 8f); s.lineTo(18f, 8f); s.moveTo(14.5f, 4.5f); s.lineTo(18f, 8f); s.lineTo(14.5f, 11.5f)
                s.moveTo(20f, 16f); s.lineTo(6f, 16f); s.moveTo(9.5f, 12.5f); s.lineTo(6f, 16f); s.lineTo(9.5f, 19.5f)
            }
            Icon.MORE -> { f = Path().apply { addCircle(5.5f, 12f, 1.7f, Path.Direction.CW); addCircle(12f, 12f, 1.7f, Path.Direction.CW); addCircle(18.5f, 12f, 1.7f, Path.Direction.CW) } }
            Icon.LOCATION -> { folder(s); s.addCircle(12f, 13.5f, 2.2f, Path.Direction.CW) }
        }
        return s to f
    }

    class IconDrawable(icon: Icon, private val sizePx: Int, private var tint: Int, private val weight: Float = 1.7f) : Drawable() {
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
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** A square tap target around an icon. [label] is what a screen reader says. */
    fun iconButton(ctx: Context, icon: Icon, label: String, sizeDp: Float = 23f, enabled: Boolean = true, onClick: () -> Unit): ImageView = ImageView(ctx).apply {
        setImageDrawable(IconDrawable(icon, dp(ctx, sizeDp), if (enabled) INK else DISABLED))
        scaleType = ImageView.ScaleType.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(ctx, TAP_DP), dp(ctx, TAP_DP))
        isClickable = enabled; isFocusable = enabled; isEnabled = enabled
        contentDescription = label
        if (enabled) setOnClickListener { onClick() }
    }

    // ------------------------------------------------------------------ surfaces

    fun rounded(ctx: Context, fill: Int, strokeColor: Int? = null, radiusDp: Float = 10f, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(ctx, radiusDp)
            setColor(fill)
            if (strokeColor != null) setStroke(maxOf(1, dp(ctx, strokeDp)), strokeColor)
        }

    fun hairline(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(HAIRLINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp(ctx, 1f)))
    }

    fun spacer(ctx: Context, weight: Float = 1f): View = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, weight) }
    fun gap(ctx: Context, heightDp: Float): View = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(ctx, heightDp)) }
    fun vertical(ctx: Context): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun horizontal(ctx: Context): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun matchWrap(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    fun weighted(weight: Float = 1f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
    fun fill(): FrameLayout.LayoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    /** A section's heading: rank by weight and place, never a paler grey. */
    fun sectionLabel(ctx: Context, s: String): TextView = text(ctx, s, 15f, 700).apply {
        setPadding(dp(ctx, MARGIN_DP), dp(ctx, 18f), dp(ctx, MARGIN_DP), dp(ctx, 8f))
    }

    /** A paragraph in the page's margins. */
    fun para(ctx: Context, s: String, sizeSp: Float = 16f, weight: Int = 400): TextView = text(ctx, s, sizeSp, weight).apply {
        setPadding(dp(ctx, MARGIN_DP), dp(ctx, 10f), dp(ctx, MARGIN_DP), dp(ctx, 10f))
        gravity = Gravity.START
        setLineSpacing(0f, 1.2f)
    }

    // ------------------------------------------------------------------ controls

    /** Filled is the one thing a screen is for; outlined is everything else; disabled is drawn in DISABLED and does nothing. */
    fun pill(ctx: Context, label: String, filled: Boolean, icon: Icon? = null, enabled: Boolean = true, heightDp: Float = 48f,
             labelSp: Float = 16f, onClick: () -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 14f), 0, dp(ctx, 14f), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, heightDp), 1f)
            val fg = when { !enabled -> DISABLED; filled -> PAPER; else -> INK }
            background = rounded(ctx, if (filled && enabled) INK else PAPER, if (filled && enabled) null else if (enabled) INK else DISABLED, heightDp / 2f, 1.5f)
            isClickable = enabled; isFocusable = enabled; isEnabled = enabled
            contentDescription = label
            if (enabled) setOnClickListener { onClick() }
            val glyph = labelSp * 1.25f
            if (icon != null) addView(ImageView(ctx).apply {
                setImageDrawable(IconDrawable(icon, dp(ctx, glyph), fg))
                layoutParams = LinearLayout.LayoutParams(dp(ctx, glyph), dp(ctx, glyph)).apply { rightMargin = dp(ctx, labelSp / 2.5f) }
            })
            addView(line(ctx, label, labelSp, 500, fg))
        }

    /** An on and off switch, drawn as one view so a flip is one small update. */
    class Toggle(ctx: Context, on: Boolean) : View(ctx) {
        var on: Boolean = on
            set(v) { if (field != v) { field = v; invalidate() } }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        init { layoutParams = LinearLayout.LayoutParams(dp(ctx, 52f), dp(ctx, 30f)) }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val l = dpf(context, 1.5f)
            r.set(l / 2, l / 2, w - l / 2, h - l / 2)
            p.style = Paint.Style.FILL; p.color = if (on) INK else PAPER
            c.drawRoundRect(r, h / 2, h / 2, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = l; p.color = INK
            c.drawRoundRect(r, h / 2, h / 2, p)
            p.style = Paint.Style.FILL; p.color = if (on) PAPER else INK
            c.drawCircle(if (on) w - h / 2 else h / 2, h / 2, h / 2 - dpf(context, 5f), p)
        }
    }

    /** Every choice visible, the chosen one filled. */
    fun segmented(ctx: Context, labels: List<String>, selected: Int, heightDp: Float = 48f, onPick: (Int) -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, heightDp))
            labels.forEachIndexed { i, label ->
                val on = i == selected
                addView(text(ctx, label, 15f, if (on) 700 else 500, if (on) PAPER else INK).apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = -dp(ctx, 1.5f) }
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
                    isSelected = on
                    contentDescription = if (on) "$label, selected" else label
                    setOnClickListener { if (i != selected) onPick(i) }
                })
            }
        }

    /** A row: an optional icon, a title, an optional second line, whatever sits on the right. The whole row is the target. */
    fun row(ctx: Context, title: String, sub: String = "", icon: Icon? = null, right: View? = null, bold: Boolean = false,
            enabled: Boolean = true, onLongClick: (() -> Unit)? = null, onClick: (() -> Unit)? = null): LinearLayout =
        horizontal(ctx).apply {
            setPadding(dp(ctx, MARGIN_DP), dp(ctx, 8f), dp(ctx, 12f), dp(ctx, 8f))
            minimumHeight = rowPx(ctx, 60f)
            layoutParams = matchWrap()
            val fg = if (enabled) INK else DISABLED
            if (onClick != null && enabled) { isClickable = true; setOnClickListener { onClick() } }
            if (onLongClick != null && enabled) setOnLongClickListener { onLongClick(); true }
            if (icon != null) addView(icon(ctx, icon, 26f, fg).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = dp(ctx, 16f) })
            addView(vertical(ctx).apply {
                layoutParams = weighted()
                addView(line(ctx, title, 17f, if (bold) 700 else 400, fg))
                if (sub.isNotEmpty()) addView(line(ctx, sub, 14f, 400, fg).apply { setPadding(0, dp(ctx, 5f), 0, 0) })
            })
            if (right != null) addView(right)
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

    /** Pad [root] clear of the system bars and the keyboard, whatever size the system says they are. */
    fun insetForSystemBars(root: View) {
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        root.requestApplyInsets()
    }
}

// ---------------------------------------------------------------------- the page parts

/** The 56 dp header: an optional back, a title, icon buttons on the right. */
class HeaderView(ctx: Context) : LinearLayout(ctx) {
    private val back = Design.iconButton(ctx, Design.Icon.BACK, "Back") { onBack() }
    private val title = Design.line(ctx, "", 24f, 700).apply { layoutParams = Design.weighted() }
    private val actions = Design.horizontal(ctx)
    var onBack: () -> Unit = {}

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Design.PAPER)
        setPadding(Design.dp(ctx, 8f), 0, Design.dp(ctx, 6f), 0)
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, Design.HEADER_DP))
        addView(back); addView(title); addView(actions)
        title.isAccessibilityHeading = true
    }

    fun set(text: String, showBack: Boolean, buttons: List<View>) {
        title.text = text
        back.visibility = if (showBack) View.VISIBLE else View.GONE
        title.setPadding(if (showBack) 0 else Design.dp(context, 12f), 0, 0, 0)
        actions.removeAllViews(); buttons.forEach { actions.addView(it) }
    }
}

/** The 64 dp action area above the tabs (or the foot of the page): the page's main actions, fixed in place. */
class ActionRow(ctx: Context) : LinearLayout(ctx) {
    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Design.PAPER)
        setPadding(Design.dp(ctx, Design.MARGIN_DP), Design.dp(ctx, 8f), Design.dp(ctx, Design.MARGIN_DP), Design.dp(ctx, 8f))
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, Design.ACTION_DP))
        visibility = View.GONE
    }

    fun set(buttons: List<View>) {
        removeAllViews()
        buttons.forEachIndexed { i, b -> if (i > 0) (b.layoutParams as? LayoutParams)?.leftMargin = Design.dp(context, 10f); addView(b) }
        visibility = if (buttons.isEmpty()) View.GONE else View.VISIBLE
    }
}

/** The 64 dp tab bar: the chosen tab filled. Files has no tabs; kept for the shared library's shape. */
class TabBarView(ctx: Context, private val names: List<String>, private val icons: List<Design.Icon>, private val onPick: (Int) -> Unit) : LinearLayout(ctx) {
    init {
        orientation = HORIZONTAL
        setBackgroundColor(Design.CHROME)
        setPadding(Design.dp(ctx, 8f), Design.dp(ctx, 6f), Design.dp(ctx, 8f), Design.dp(ctx, 6f))
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, Design.TABS_DP + 12f))
    }

    fun select(tab: Int) {
        removeAllViews()
        names.forEachIndexed { i, name ->
            val on = i == tab
            addView(Design.vertical(context).apply {
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = Design.dp(context, 6f) }
                background = if (on) Design.rounded(context, Design.INK, null, 14f) else null
                isClickable = true; isSelected = on
                contentDescription = if (on) "$name, selected" else name
                setOnClickListener { if (i != tab) onPick(i) }
                addView(Design.icon(context, icons[i], 25f, if (on) Design.PAPER else Design.INK))
                addView(Design.text(context, name, 13f, if (on) 700 else 500, if (on) Design.PAPER else Design.INK).apply { gravity = Gravity.CENTER; setPadding(0, Design.dp(context, 5f), 0, 0) })
            })
        }
    }
}

/**
 * A page laid over the page in the same window: a header with its title and a close, a body that does not scroll,
 * and fixed buttons at the foot. [bottom] lays it over the lower part only; the part above still covers the page
 * (a tap there closes the sheet) so the page under it takes no input.
 */
open class Sheet(ctx: Context, title: String, bottom: Boolean = false, onClose: () -> Unit) : FrameLayout(ctx) {
    val panel: LinearLayout = Design.vertical(ctx)
    val body: LinearLayout = Design.vertical(ctx)
    private val head: LinearLayout = Design.horizontal(ctx)
    private val foot: LinearLayout = Design.horizontal(ctx).apply {
        setPadding(Design.dp(ctx, Design.MARGIN_DP), Design.dp(ctx, 10f), Design.dp(ctx, Design.MARGIN_DP), Design.dp(ctx, 14f))
        layoutParams = Design.matchWrap()
        visibility = View.GONE
    }

    init {
        layoutParams = Design.fill()
        isClickable = true; isFocusable = true
        if (bottom) setOnClickListener { onClose() }
        panel.setBackgroundColor(Design.PAPER)
        panel.isClickable = true
        head.apply {
            setBackgroundColor(Design.CHROME)
            setPadding(Design.dp(ctx, Design.MARGIN_DP), 0, Design.dp(ctx, 6f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, Design.HEADER_DP))
            addView(Design.line(ctx, title, 20f, 700).apply { layoutParams = Design.weighted(); isAccessibilityHeading = true })
            addView(Design.iconButton(ctx, Design.Icon.CLOSE, "Close") { onClose() })
        }
        if (bottom) panel.addView(View(ctx).apply { setBackgroundColor(Design.INK); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, 1.5f)) })
        panel.addView(head)
        panel.addView(Design.hairline(ctx))
        panel.addView(body.apply { layoutParams = if (bottom) Design.matchWrap() else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) })
        panel.addView(foot)
        addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            if (bottom) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT, if (bottom) Gravity.BOTTOM else Gravity.TOP))
    }

    /** An icon button in the sheet's header, left of its close. */
    fun headerButton(v: View) { head.addView(v, head.childCount - 1) }

    fun footer(vararg buttons: View) {
        foot.removeAllViews(); foot.visibility = View.VISIBLE
        buttons.forEachIndexed { i, b -> if (i > 0) (b.layoutParams as? LinearLayout.LayoutParams)?.leftMargin = Design.dp(context, 10f); foot.addView(b) }
    }
}

/** The sheets over a page. The page under an open sheet loses input and accessibility focus. */
class SheetHost(private val root: FrameLayout, private val under: ViewGroup) {
    private val stack = ArrayList<View>()
    val isOpen: Boolean get() = stack.isNotEmpty()
    val top: View? get() = stack.lastOrNull()
    var onChange: () -> Unit = {}

    fun open(v: View) {
        stack.lastOrNull()?.let { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        stack += v
        under.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        under.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        root.addView(v)
        onChange()
    }

    fun close(): Boolean {
        val v = stack.removeLastOrNull() ?: return false
        root.removeView(v)
        val next = stack.lastOrNull()
        if (next != null) next.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        else { under.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO; under.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS }
        onChange()
        return true
    }

    fun closeAll() { while (close()) Unit }
}

/**
 * A list that pages: as many fixed-height rows as fit, and a foot with Previous, "n of m" and Next. No scrolling and
 * no fling; the page count follows the space and the font scale.
 */
class PagedListView<T>(ctx: Context, private val rowPx: Int, private val bind: (T) -> View) : LinearLayout(ctx) {
    private val rows = Design.vertical(ctx)
    private val foot = Design.horizontal(ctx)
    private var items: List<T> = emptyList()
    private var perPage = 1
    var page = 0; private set
    var empty: View? = null
    var onPage: (Int) -> Unit = {}

    init {
        orientation = VERTICAL
        addView(rows, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(Design.hairline(ctx))
        foot.setPadding(Design.dp(ctx, 8f), 0, Design.dp(ctx, 8f), 0)
        addView(foot, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, 56f)))
        rows.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) post { fit() }
        }
    }

    val pages: Int get() = maxOf(1, (items.size + perPage - 1) / perPage)

    fun setItems(list: List<T>, keepPage: Boolean = false) {
        items = list
        if (!keepPage) page = 0
        render()
    }

    /** Shows the page that holds item [index]. */
    fun showItem(index: Int) { if (index >= 0) { page = index / perPage; render() } }

    private fun fit() {
        val h = rows.height
        if (h <= 0) return
        val line = maxOf(1, Design.dp(context, 1f))
        val n = maxOf(1, (h + line) / (rowPx + line))
        if (n != perPage) { val first = page * perPage; perPage = n; page = first / n; render() }
    }

    fun next() { if (page < pages - 1) { page++; render(); onPage(page) } }
    fun prev() { if (page > 0) { page--; render(); onPage(page) } }

    fun render() {
        page = page.coerceIn(0, pages - 1)
        rows.removeAllViews()
        if (items.isEmpty()) {
            empty?.let { (it.parent as? ViewGroup)?.removeView(it); rows.addView(it, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        } else {
            val from = page * perPage
            for (i in from until minOf(items.size, from + perPage)) {
                val v = bind(items[i])
                rows.addView(v, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowPx))
                if (i < from + perPage - 1 && i < items.size - 1) rows.addView(Design.hairline(context))
            }
        }
        foot.removeAllViews()
        val prevOn = page > 0; val nextOn = page < pages - 1
        foot.addView(Design.pill(context, "Previous", false, Design.Icon.PREV, enabled = prevOn, heightDp = 44f) { prev() })
        foot.addView(Design.text(context, "${page + 1} of $pages", 16f, 500).apply {
            gravity = Gravity.CENTER; layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.8f)
        })
        foot.addView(Design.pill(context, "Next", false, Design.Icon.NEXT, enabled = nextOn, heightDp = 44f) { next() })
    }
}
