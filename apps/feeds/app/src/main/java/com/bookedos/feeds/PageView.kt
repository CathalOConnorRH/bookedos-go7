// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * A laid-out page, drawn as it is (Dark theme: inverted). Input, in order (the Feeds design,
 * finding 7): a link or picture under the finger first ([hit]), then the page turn: a tap on the left 30% goes back,
 * anywhere else forward; a horizontal swipe turns the way it goes. No animation: the next page replaces this one.
 */
class PageView(ctx: Context) : View(ctx) {
    var page: Bitmap? = null; set(v) { field = v; invalidate() }
    var dark = false; set(v) { field = v; paint.colorFilter = if (v) invert else null; invalidate() }
    /** a link or picture at (x, y) took the tap: true stops the page turn */
    var hit: (Float, Float) -> Boolean = { _, _ -> false }
    var turn: (Int) -> Unit = {}
    var sizeChanged: (Int, Int) -> Unit = { _, _ -> }
    /** where the page's pictures are (page pixels): in Dark theme they are drawn as they are, not inverted with the text */
    var pictures: List<android.graphics.RectF> = emptyList()
    /** the page's words, for TalkBack (read with the page turns as its scroll actions) */
    var describe: () -> String = { "" }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.text = describe()
        info.isScrollable = true
        info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, args: android.os.Bundle?): Boolean = when (action) {
        android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { turn(1); true }
        android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { turn(-1); true }
        else -> super.performAccessibilityAction(action, args)
    }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val plain = Paint(Paint.FILTER_BITMAP_FLAG)
    private var downX = 0f; private var downY = 0f

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (w > 0 && h > 0) sizeChanged(w, h) }

    override fun onDraw(c: Canvas) {
        c.drawColor(if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        page?.let { b ->
            c.drawBitmap(b, 0f, 0f, paint)
            if (dark) for (r in pictures) {   // a photo is a photo: its own tones, over the inverted page
                val src = android.graphics.Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
                c.drawBitmap(b, src, src, plain)
            }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y }
            MotionEvent.ACTION_UP -> {
                val dx = e.x - downX; val dy = e.y - downY; val slop = resources.displayMetrics.density * 40
                if (abs(dx) > slop && abs(dx) > abs(dy) * 1.5f) turn(if (dx < 0) 1 else -1)
                else if (abs(dx) < slop / 2 && abs(dy) < slop / 2) {
                    if (!hit(e.x, e.y)) turn(if (e.x < width * 0.3f) -1 else 1)
                }
            }
        }
        return true
    }

    private companion object {
        val invert = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))
    }
}
