// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Measures, type and the small building blocks every page uses (plan section 2: a 56 dp header, 20 dp margins, 48 dp
 * targets, 16 to 18 sp body text, tabular figures for numbers).
 */
object Ui {
    const val HEADER_DP = 56f
    const val TABS_DP = 64f
    const val ACTION_DP = 64f
    const val TAP_DP = 48f
    const val MARGIN_DP = 20f

    const val TITLE_SP = 24f
    const val BODY_SP = 17f
    const val SMALL_SP = 15f

    fun dp(ctx: Context, v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()
    fun dpf(ctx: Context, v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    /** The system font scale, never below 1: rows grow with it, so large type shows fewer rows, never smaller ones. */
    fun fontScale(ctx: Context): Float = maxOf(1f, ctx.resources.configuration.fontScale)

    /** [v] dp grown by the font scale: the height of anything that holds a line of text. */
    fun dpText(ctx: Context, v: Float): Int = dp(ctx, v * fontScale(ctx))

    // ------------------------------------------------------------------ type

    val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val BOLD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    fun face(weight: Int): Typeface = when { weight >= 700 -> BOLD; weight >= 500 -> MEDIUM; else -> REGULAR }

    fun text(ctx: Context, s: CharSequence, sizeSp: Float = BODY_SP, weight: Int = 400, color: Int = Palette.INK): TextView =
        TextView(ctx).apply {
            text = s
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            typeface = face(weight)
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
        }

    /** Numbers: tabular figures, so a changing digit never shifts the rest of the line. */
    fun digits(ctx: Context, s: CharSequence, sizeSp: Float, weight: Int = 400, color: Int = Palette.INK): TextView =
        text(ctx, s, sizeSp, weight, color).apply { fontFeatureSettings = "tnum" }

    // ------------------------------------------------------------------ surfaces and layout

    fun rounded(ctx: Context, fill: Int, stroke: Int? = null, radiusDp: Float = 10f, strokeDp: Float = 1.5f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(ctx, radiusDp)
            setColor(fill)
            if (stroke != null) setStroke(maxOf(1, dp(ctx, strokeDp)), stroke)
        }

    fun hairline(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(Palette.HAIRLINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp(ctx, 1f)))
    }

    fun vertical(ctx: Context): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    fun horizontal(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    }

    fun matchWrap(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    fun weighted(weight: Float = 1f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
    fun fill(weight: Float = 1f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight)

    /**
     * A button. Filled is the one thing an area is for, or a chosen state; outlined is everything else. [enabled] false
     * draws it in [Palette.DISABLED] and takes no taps.
     */
    fun button(ctx: Context, label: String, filled: Boolean = false, icon: Icon? = null, heightDp: Float = 52f,
               labelSp: Float = 16f, enabled: Boolean = true, onClick: () -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 14f), 0, dp(ctx, 14f), 0)
            minimumHeight = dp(ctx, TAP_DP)
            layoutParams = LinearLayout.LayoutParams(0, dpText(ctx, heightDp), 1f)
            val ink = if (enabled) Palette.INK else Palette.DISABLED
            val fg = if (filled && enabled) Palette.PAPER else ink
            background = rounded(ctx, if (filled && enabled) Palette.INK else Palette.PAPER, if (filled && enabled) null else ink, 12f)
            isClickable = enabled; isEnabled = enabled; isFocusable = enabled
            isSelected = filled
            contentDescription = label
            if (enabled) setOnClickListener { onClick() }
            if (icon != null) {
                val g = labelSp * 1.25f
                addView(android.widget.ImageView(ctx).apply {
                    setImageDrawable(IconDrawable(icon, dp(ctx, g), fg))
                    layoutParams = LinearLayout.LayoutParams(dp(ctx, g), dp(ctx, g)).apply { if (label.isNotEmpty()) rightMargin = dp(ctx, 8f) }
                })
            }
            // two lines when the label runs out of width (the largest text size), never a word silently cut off
            if (label.isNotEmpty()) addView(text(ctx, label, labelSp, 500, fg).apply { maxLines = 2; gravity = Gravity.CENTER })
        }

    /** A square tap target around an icon. */
    fun iconButton(ctx: Context, icon: Icon, description: String, sizeDp: Float = 23f, onClick: () -> Unit): android.widget.ImageView =
        android.widget.ImageView(ctx).apply {
            setImageDrawable(IconDrawable(icon, dp(ctx, sizeDp), Palette.INK))
            scaleType = android.widget.ImageView.ScaleType.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(ctx, TAP_DP), dp(ctx, TAP_DP))
            isClickable = true; isFocusable = true
            contentDescription = description
            setOnClickListener { onClick() }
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

    /** Pad [root] clear of the status bar, the gesture bar, the cutout and the keyboard, whatever size they are. */
    fun insetForSystemBars(root: View) {
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        root.requestApplyInsets()
    }
}
