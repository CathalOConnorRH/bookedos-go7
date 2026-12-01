// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The small amount of house style this app needs, in one place.
 *
 * The panel has no color and a slow refresh, so two rules fall out of the hardware rather than
 * taste: a control's state is shown by fill and outline, never by shade or hue, and nothing moves
 * that does not have to. A selected tool is black on white inverted to white on black, which is
 * legible at a glance and costs one update.
 *
 * Touch targets are 48dp minimum, which on this display is also about the width of the nib plus a
 * finger, and the smallest thing that can be hit reliably while holding a stylus.
 */
object Eink {
    const val MIN_TOUCH_DP = 48

    fun dp(ctx: Context, v: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics
    ).toInt()

    /** A button that shows whether it is on by inverting, not by changing color. */
    fun button(ctx: Context, label: String, onClick: (View) -> Unit): Button =
        Button(ctx).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            minWidth = dp(ctx, MIN_TOUCH_DP.toFloat())
            minHeight = dp(ctx, MIN_TOUCH_DP.toFloat())
            setPadding(dp(ctx, 12f), dp(ctx, 6f), dp(ctx, 12f), dp(ctx, 6f))
            stateListAnimator = null
            elevation = 0f
            setSelected(ctx, this, false)
            setOnClickListener(onClick)
        }

    fun setSelected(ctx: Context, b: Button, on: Boolean) {
        b.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 6f).toFloat()
            setStroke(dp(ctx, 2f), Design.INK)
            setColor(if (on) Design.INK else Design.PAPER)
        }
        b.setTextColor(if (on) Design.PAPER else Design.INK)
        b.isSelected = on
    }

    fun label(ctx: Context, text: String, sizeSp: Float = 15f): TextView =
        TextView(ctx).apply {
            this.text = text
            setTextColor(Design.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            gravity = Gravity.CENTER_VERTICAL
        }

    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(ctx, 8f), dp(ctx, 6f), dp(ctx, 8f), dp(ctx, 6f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    /**
     * Keep content out from under the status bar.
     *
     * Without this the first toolbar row sits beneath the clock and the battery icon, and worse,
     * the status bar swallows every tap that lands in that strip, so the top row of buttons looks
     * present and does nothing.
     */
    fun insetForStatusBar(root: View) {
        root.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            v.setPadding(v.paddingLeft, top, v.paddingRight, v.paddingBottom)
            insets
        }
        root.requestApplyInsets()
    }

    /** A hairline, which on this panel is the cheapest way to separate two areas. */
    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(Design.INK)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1f))
    }

    fun spacer(ctx: Context, weight: Float = 1f): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, weight)
    }
}
