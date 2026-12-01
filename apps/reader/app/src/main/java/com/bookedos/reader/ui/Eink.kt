// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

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
 * The panel has no colour and a slow refresh, so two rules fall out of the hardware rather than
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

    /** A button that shows whether it is on by inverting, not by changing colour. */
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
            setStroke(dp(ctx, 2f), Color.BLACK)
            setColor(if (on) Color.BLACK else Color.WHITE)
        }
        b.setTextColor(if (on) Color.WHITE else Color.BLACK)
        b.isSelected = on
    }

    fun label(ctx: Context, text: String, sizeSp: Float = 15f): TextView =
        TextView(ctx).apply {
            this.text = text
            setTextColor(Color.BLACK)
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
     *
     * The bar's icons are set to the app's ink here too: white over the dark app, black over the
     * light one. The theme alone asks for black icons, which over the dark app's black strip left
     * the clock, notifications and Wi-Fi invisible and only the battery's "100" (drawn in the
     * bar's background colour inside the battery) showing.
     *
     * And the keyboard: every insets pass says whether the window's own keyboard is up (a dialog's keyboard is the
     * dialog window's, not this one's). When it goes, the screen gets the one clean a dialog gets once it has gone
     * (PanelClean.keyboardGone): the shelf's search field raises it in the screen itself, with no dialog to mark it.
     */
    // [keepRoom] false: the room always follows the bar. The reading page hides the bars and never keeps a bar's room: it
    // opened with the shelf's bar still up and kept a white strip over the page (2026-11-04)
    fun insetForStatusBar(root: View, keepRoom: Boolean = true) {
        var keyboard = false
        root.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            // the bar hidden by a screen in front (a Libby book opening see-through over the shelf, which hides the
            // bars at once) leaves this one's room for it: the shelf jumped up a bar's height under the opening book
            // (2026-10-31: "the library shifts a touch when you initially open it")
            if (!keepRoom || top >= v.paddingTop || v.hasWindowFocus()) v.setPadding(v.paddingLeft, top, v.paddingRight, v.paddingBottom)
            val up = insets.isVisible(android.view.WindowInsets.Type.ime())
            if (keyboard && !up) PanelClean.activityOf(v.context)?.let { PanelClean.keyboardGone(it) }
            keyboard = up
            insets
        }
        root.requestApplyInsets()
        (root.context as? android.app.Activity)?.window?.let { statusIcons(it, Design.dark) }
    }

    /** Status bar icons that show against the app: light (white) icons over the dark app, dark ones over the light app. */
    fun statusIcons(w: android.view.Window, dark: Boolean) {
        androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).isAppearanceLightStatusBars = !dark
    }

    /** A hairline, which on this panel is the cheapest way to separate two areas. */
    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(Color.BLACK)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1f))
    }

    fun spacer(ctx: Context, weight: Float = 1f): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, weight)
    }
}
