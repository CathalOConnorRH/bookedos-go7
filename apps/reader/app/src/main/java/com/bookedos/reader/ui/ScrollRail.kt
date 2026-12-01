// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * A dialog's scroll bar for the panel (2026-10-16: "a scroll bar to show there's more text and it's scrollable",
 * and paging that does not flash, "leverage how the page turns work"). Down the dialog's right edge, in the margin its
 * text leaves: an arrow up at the top, an arrow down at the bottom, and between them a thin track with a marker for the
 * part showing, its length the share of the text in view. It never fades or animates: it is drawn where the list is and
 * moves with it, in the same frame, so the page turn that paints the list paints it too.
 *
 * An arrow, or a tap on the track above or below the marker, turns a page ([InkScroll.pageBy]); the side buttons
 * (PAGE_UP and PAGE_DOWN) and a keyboard's arrows do the same. The rail holds the dialog's key focus for that: Android
 * spends the first key after a touch on leaving touch mode and focusing a button, unless a plain view already has the
 * focus (ViewRootImpl.leaveTouchMode), so the first press of a side button turns the page as every later one does. An
 * arrow with nothing more that way is drawn faint. The rail is gone when everything fits.
 */
@SuppressLint("ViewConstructor")
class ScrollRail(ctx: Context, private val list: InkScroll) : View(ctx) {

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arrowH = Design.dp(ctx, ARROW_DP)
    private val chevron = Path()
    private val box = RectF()

    init {
        isFocusable = true; isFocusableInTouchMode = true
        defaultFocusHighlightEnabled = false
        contentDescription = "Scroll"
        list.onMoved = { follow() }
    }

    /** Shown while the list scrolls at all, and redrawn where it now is. */
    private fun follow() {
        invalidate()
        // shown or hidden after the pass that found it (a change inside the list's layout is never measured)
        if (visibility != (if (list.range() > 0) VISIBLE else GONE)) post {
            val want = if (list.range() > 0) VISIBLE else GONE
            if (visibility != want) { visibility = want; if (want == VISIBLE) post { if (isShown && !hasFocus()) requestFocus() } }
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post { follow() } }

    override fun onDraw(c: Canvas) {
        val range = list.range(); if (range <= 0) return
        val on = Design.DIALOG_INK; val off = Design.DISABLED
        val cx = width / 2f; val wing = Design.dpf(context, 6f)
        ink.strokeWidth = Design.dpf(context, 2.2f)
        fun arrow(midY: Float, up: Boolean, can: Boolean) {
            val d = if (up) -1f else 1f
            chevron.reset(); chevron.moveTo(cx - wing, midY - d * wing / 2); chevron.lineTo(cx, midY + d * wing / 2); chevron.lineTo(cx + wing, midY - d * wing / 2)
            ink.color = if (can) on else off; c.drawPath(chevron, ink)
        }
        arrow(arrowH / 2f, true, list.scrollY > 0)
        arrow(height - arrowH / 2f, false, list.scrollY < range)
        // the track and the marker between the arrows
        val top = arrowH.toFloat(); val bottom = (height - arrowH).toFloat(); val track = bottom - top
        if (track <= 0f) return
        val content = list.range() + list.height
        val len = (track * list.height / content).coerceIn(Design.dpf(context, 24f).coerceAtMost(track), track)
        val y = top + (track - len) * list.scrollY / range
        fill.color = off; box.set(cx - Design.dpf(context, 0.75f), top, cx + Design.dpf(context, 0.75f), bottom); c.drawRect(box, fill)
        fill.color = on; val half = Design.dpf(context, 2.5f); box.set(cx - half, y, cx + half, y + len)
        c.drawRoundRect(box, half, half, fill)
    }

    /** The marker's span on the rail, for a tap beside it. */
    private fun markerSpan(): Pair<Float, Float> {
        val range = list.range().coerceAtLeast(1); val top = arrowH.toFloat(); val track = (height - 2 * arrowH).toFloat()
        val len = track * list.height / (list.range() + list.height)
        val y = top + (track - len) * list.scrollY / range
        return y to y + len
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val y = e.y
            val (m0, m1) = markerSpan()
            val dir = when { y < arrowH -> -1; y > height - arrowH -> 1; y < m0 -> -1; y > m1 -> 1; else -> 0 }
            if (dir != 0) list.pageBy(dir)
            if (!hasFocus()) requestFocus()
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_DOWN -> { list.pageBy(1); true }
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_UP -> { list.pageBy(-1); true }
        else -> super.onKeyDown(keyCode, event)
    }

    companion object {
        /** The rail's width: the dialog text's right margin, which it sits in. */
        const val WIDTH_DP = 24f
        /** Each arrow's height: a finger's tap. */
        const val ARROW_DP = 48f

        /**
         * [content] in a paged list with its rail over its right margin ([WIDTH_DP]; the dialogs' text keeps 24 dp there).
         * The list is the frame's first child and the one [InkScroll] in it.
         */
        fun around(ctx: Context, content: View): FrameLayout {
            // not focusable itself: a focused ScrollView takes the arrows as its smooth scroll, a glide of repaints
            val list = InkScroll(ctx).apply { addView(content); turns = true; isFocusable = false }
            val frame = FrameLayout(ctx)
            list.turnArea = frame
            frame.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val m = Design.dp(ctx, 10f)
            frame.addView(ScrollRail(ctx, list).apply { visibility = GONE },
                FrameLayout.LayoutParams(Design.dp(ctx, WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT, android.view.Gravity.END).apply { topMargin = m; bottomMargin = m; marginEnd = Design.dp(ctx, 2f) })
            return frame
        }
    }
}
