// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The Quick Panel being edited, laid out as the panel lays itself out: rows across the page, tiles four to a line.
 * Every item has a minus at its corner (it comes off at a tap). A press held on an item lifts it; moved, a bar shows
 * where it will land; let go, it is put there. Nothing follows the finger: the page changes only when the landing
 * place does, so each change is one small update on the panel, and the display service paints it with the finger still
 * down (the editor tells it a drag is on: the DRAG event lifts the hold it keeps on our pages while a finger moves).
 * Below the items, Add opens every option there is, with a search.
 */
class PanelEditView(context: Context, private val describe: (String) -> Item?) : View(context) {

    class Item(val title: String, val icon: Drawable?, val tint: Boolean)

    interface Listener {
        fun onRemove(key: String)
        fun onMove(key: String, index: Int)
        fun onAdd()
        fun onDrag(active: Boolean)
    }

    var listener: Listener? = null
    var ink = 0xFF000000.toInt()
    var paper = 0xFFFFFFFF.toInt()

    var keys: List<String> = emptyList()
        set(v) { field = v; slots = emptyList(); requestLayout(); invalidate() }

    private val dens = resources.displayMetrics.density
    private fun dp(v: Float) = v * dens
    private fun px(v: Float) = Math.round(v * dens).toFloat()

    private var slots: List<PanelLayout.Slot> = emptyList()
    private val addBox = RectF()

    // ---------------------------------------------------------------- layout

    private fun place(width: Int): Float {
        val out = mutableListOf<PanelLayout.Slot>()
        val side = px(4f); val gap = px(GAP); var y = px(16f)
        for (block in PanelLayout.blocks(keys.filter { describe(it) != null })) {
            if (PanelLayout.isRow(block.first())) {
                out += PanelLayout.Slot(block.first(), side, y, width - side, y + px(ROW_H), true)
                y += px(ROW_H) + gap
            } else {
                val cell = (width - 2 * side) / PanelLayout.COLUMNS
                block.forEachIndexed { i, k ->
                    val l = side + cell * i + gap / 2
                    out += PanelLayout.Slot(k, Math.round(l).toFloat(), y, Math.round(l + cell - gap).toFloat(), y + px(TILE_H), false)
                }
                y += px(TILE_H) + gap
            }
        }
        slots = out
        addBox.set(side, y + px(6f), width - side, y + px(6f) + px(ADD_H))
        return addBox.bottom + px(16f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, place(w).toInt())
    }

    // ---------------------------------------------------------------- drawing

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD }
    private val dash = DashPathEffect(floatArrayOf(px(6f), px(5f)), 0f)
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        if (slots.isEmpty() && keys.isNotEmpty()) place(width)
        c.drawColor(paper)
        val w = px(1.5f)
        for (s in slots) {
            val item = describe(s.key) ?: continue
            val ghost = dragKey == s.key
            r.set(s.l, s.t, s.r, s.b); r.inset(w / 2, w / 2)
            line.color = ink; line.strokeWidth = w; line.pathEffect = if (ghost) dash else null
            c.drawRoundRect(r, px(8f), px(8f), line)
            line.pathEffect = null
            if (!ghost) drawFace(c, s, item)
            if (dragKey == null) drawBadge(c, s)
        }
        // Add, below everything
        r.set(addBox); r.inset(w / 2, w / 2)
        line.color = ink; line.strokeWidth = w
        c.drawRoundRect(r, px(8f), px(8f), line)
        text.color = ink; text.textSize = dp(16f)
        c.drawText("+  Add", addBox.centerX(), addBox.centerY() - (text.ascent() + text.descent()) / 2, text)
        drawBar(c)
    }

    private fun drawFace(c: Canvas, s: PanelLayout.Slot, item: Item) {
        val icon = px(24f)
        text.color = ink
        if (s.row) {
            val left = s.l + px(40f)   // clear of the minus at the corner
            item.icon?.mutate()?.let { d ->
                d.setBounds(left.toInt(), (s.t + (s.b - s.t - icon) / 2).toInt(), (left + icon).toInt(), (s.t + (s.b - s.t + icon) / 2).toInt())
                if (item.tint) d.setTint(ink) else d.setTintList(null)
                d.draw(c)
            }
            text.textAlign = Paint.Align.LEFT; text.textSize = dp(15f)
            val t = TextUtils.ellipsize(item.title, text, s.r - left - icon - px(24f), TextUtils.TruncateAt.END).toString()
            c.drawText(t, left + icon + px(14f), (s.t + s.b) / 2 - (text.ascent() + text.descent()) / 2, text)
            text.textAlign = Paint.Align.CENTER
        } else {
            val cx = (s.l + s.r) / 2
            item.icon?.mutate()?.let { d ->
                d.setBounds((cx - icon / 2).toInt(), (s.t + px(12f)).toInt(), (cx + icon / 2).toInt(), (s.t + px(12f) + icon).toInt())
                if (item.tint) d.setTint(ink) else d.setTintList(null)
                d.draw(c)
            }
            text.textSize = dp(12f)
            val t = TextUtils.ellipsize(item.title, text, s.r - s.l - px(8f), TextUtils.TruncateAt.END).toString()
            c.drawText(t, cx, s.t + px(12f) + icon + px(18f), text)
        }
    }

    /** The minus: an ink disc on the item's top left corner, a paper bar across it. */
    private fun badgeCenter(s: PanelLayout.Slot) = Pair(s.l + px(10f), s.t + px(10f))

    private fun drawBadge(c: Canvas, s: PanelLayout.Slot) {
        val (x, y) = badgeCenter(s); val rad = px(BADGE / 2)
        fill.color = ink; c.drawCircle(x, y, rad, fill)
        fill.color = paper; c.drawRect(x - rad * 0.5f, y - px(1.25f), x + rad * 0.5f, y + px(1.25f), fill)
    }

    /** Where the lifted item will land: a thick bar before the item it will go in front of, or after the last. */
    private fun barBox(): RectF? {
        val k = dragKey ?: return null
        if (target == ownIndex) return null
        val others = slots.filter { it.key != k }
        if (others.isEmpty()) return null
        val t = px(4f); val g = px(GAP) / 2
        val before = others.getOrNull(target)
        val s = before ?: others.last()
        return if (s.row) {
            val y = if (before != null) s.t - g else s.b + g
            RectF(s.l, y - t / 2, s.r, y + t / 2)
        } else {
            val x = if (before != null) s.l - g else s.r + g
            RectF(x - t / 2, s.t, x + t / 2, s.b)
        }
    }

    private fun drawBar(c: Canvas) {
        val b = barBox() ?: return
        fill.color = ink
        c.drawRoundRect(b, px(2f), px(2f), fill)
    }

    // ---------------------------------------------------------------- touch

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f; private var downY = 0f
    private var pressed: PanelLayout.Slot? = null
    private var pressedBadge: PanelLayout.Slot? = null
    private var pressedAdd = false
    private var dragKey: String? = null
    private var ownIndex = -1
    private var target = -1
    private val lift = Runnable {
        val s = pressed ?: return@Runnable
        dragKey = s.key
        ownIndex = slots.indexOfFirst { it.key == s.key }   /* putting it back at this index of the others leaves it in place */
        target = ownIndex
        parent?.requestDisallowInterceptTouchEvent(true)
        listener?.onDrag(true)
        invalidate()
    }

    private fun slotAt(x: Float, y: Float) = slots.firstOrNull { x >= it.l && x < it.r && y >= it.t && y < it.b }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                pressedBadge = slots.firstOrNull { val (bx, by) = badgeCenter(it); hypot(e.x - bx, e.y - by) <= px(BADGE_HIT / 2) }
                pressedAdd = pressedBadge == null && addBox.contains(e.x, e.y)
                pressed = if (pressedBadge == null && !pressedAdd) slotAt(e.x, e.y) else null
                if (pressed != null) postDelayed(lift, HOLD_MS)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val k = dragKey
                if (k != null) {
                    val i = PanelLayout.dropIndex(slots, k, e.x, e.y)
                    if (i != target) { val old = barBox(); target = i; old?.let { invalidateBox(it) }; barBox()?.let { invalidateBox(it) } }
                } else if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) {
                    removeCallbacks(lift); pressed = null; pressedBadge = null; pressedAdd = false   // a scroll, not a press
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(lift)
                val k = dragKey
                when {
                    k != null -> { val to = target; endDrag(); if (to != ownIndex) listener?.onMove(k, to) }
                    pressedBadge != null -> pressedBadge?.let { listener?.onRemove(it.key) }
                    pressedAdd -> listener?.onAdd()
                }
                pressed = null; pressedBadge = null; pressedAdd = false
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(lift); if (dragKey != null) endDrag(); pressed = null; pressedBadge = null; pressedAdd = false }
        }
        return true
    }

    private fun endDrag() {
        dragKey = null; target = -1; ownIndex = -1
        parent?.requestDisallowInterceptTouchEvent(false)
        listener?.onDrag(false)
        invalidate()
    }

    private fun invalidateBox(b: RectF) { val p = px(4f).toInt(); invalidate(b.left.toInt() - p, b.top.toInt() - p, b.right.toInt() + p, b.bottom.toInt() + p) }

    override fun onDetachedFromWindow() { removeCallbacks(lift); if (dragKey != null) endDrag(); super.onDetachedFromWindow() }

    companion object {
        const val ROW_H = 56f
        const val TILE_H = 70f
        const val GAP = 8f
        const val ADD_H = 52f
        const val BADGE = 22f
        const val BADGE_HIT = 44f
        /** A press held this long lifts the item; shorter, and a finger moving is a scroll of the page. */
        const val HOLD_MS = 300L
    }
}
