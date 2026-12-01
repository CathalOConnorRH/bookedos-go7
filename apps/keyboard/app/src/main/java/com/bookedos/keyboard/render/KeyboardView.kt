// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.util.SparseArray
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import com.bookedos.keyboard.input.EnterKind
import com.bookedos.keyboard.input.KeyRepeat
import com.bookedos.keyboard.input.ShiftMode
import com.bookedos.keyboard.layout.Board
import com.bookedos.keyboard.layout.Geometry
import com.bookedos.keyboard.layout.Key
import com.bookedos.keyboard.layout.KeyKind
import com.bookedos.keyboard.layout.Layout
import com.bookedos.keyboard.layout.PlacedKey
import com.bookedos.keyboard.layout.Placement
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** How a pressed key shows itself: not at all, a bold outline while the finger is on it (the default since 2026-10-25,
 *  The owner: "some sort of indication a button is pressed such as bolding the outline"), or inverted in its own box. */
enum class PressFeedback { MINIMAL, OUTLINE, INVERT }

/**
 * The keyboard: the suggestion strip, the keys and the long-press panel, all drawn by this one view in the
 * keyboard's own window. Nothing animates and nothing opens a window of its own (a window that goes leaves a ghost
 * on the panel); a change invalidates only the box it changes (the strip, one key, the panel), the whole board only
 * when every label changes (Shift, another board, the theme).
 *
 * A key is chosen where the finger lands and typed when it lifts; a finger that wanders off the key types nothing.
 * A second finger landing types the first key at once (rolling taps). Backspace acts at the press and repeats while
 * held.
 */
class KeyboardView(context: Context) : View(context) {

    interface Actions {
        fun onKey(key: Key)
        fun onBackspace(repeat: Boolean)
        fun onAlternate(text: String)
        /** A strip slot, 0 to 2 left to right. */
        fun onPick(slot: Int)
        /** A long press on space: the system's input method picker (only when there is another to pick). */
        fun onSpaceHeld()
        fun canSwitchInputMethod(): Boolean
    }

    var actions: Actions? = null

    // ---------------------------------------------------------------- what the service sets

    var palette = Palette(false); private set
    private var layout: Layout? = null
    private var placement: Placement? = null
    private var heightScale = 1f
    private var stripShown = true
    var feedback = PressFeedback.MINIMAL
    /** Called as a finger lands on a key, before anything is drawn: the key click (Settings, Key click). */
    var onPress: ((Key) -> Unit)? = null
    private var shiftMode = ShiftMode.OFF
    private var enterKind = EnterKind.NEWLINE
    private var slots: List<String> = emptyList()   // three, left to right, "" for an empty slot
    private var strongSlot = -1                      // the slot a space would put in (autocorrection)
    private var bottomInset = 0
    /** The navigation bar's height as the window manager reports it, whatever this window is told (2026-10-25: once the bar
     *  enters keyboard mode, with its hide arrow and switcher, the inset delivered here drops to 0 and the bar is drawn over
     *  the bottom row; the arrow then sits on ?123 and a tap on it hides the keyboard). The keys keep clear of the larger. */
    var navFloor = 0
        set(v) { if (v != field) { field = v; placement = null; requestLayout() } }

    fun setLayout(l: Layout) { if (l === layout) return; layout = l; cancelAll(); placement = null; requestLayout(); invalidate() }
    fun setPalette(p: Palette) { if (p.dark == palette.dark) return; palette = p; invalidate() }
    fun setHeightScale(s: Float) { if (s == heightScale) return; heightScale = s; placement = null; requestLayout(); invalidate() }
    fun setStripShown(shown: Boolean) { if (shown == stripShown) return; stripShown = shown; placement = null; requestLayout(); invalidate() }
    fun setEnterKind(k: EnterKind) { if (k == enterKind) return; enterKind = k; placement?.keys?.firstOrNull { it.key.kind == KeyKind.ENTER }?.let { invalidateBox(it.box) } }

    fun setShift(mode: ShiftMode) {
        if (mode == shiftMode) return
        val letterCaseChanged = (mode != ShiftMode.OFF) != (shiftMode != ShiftMode.OFF)
        shiftMode = mode
        val p = placement ?: return
        if (letterCaseChanged) p.keys.forEach { if (it.key.isLetter || it.key.kind == KeyKind.SHIFT) invalidateBox(it.box) }
        else p.keys.firstOrNull { it.key.kind == KeyKind.SHIFT }?.let { invalidateBox(it.box) }
        p.keys.indexOfFirst { it.key.kind == KeyKind.SHIFT }.takeIf { it >= 0 }?.let { a11yChanged(it) }
    }

    /** The strip's words, left to right; [strong] is the one a space would put in, -1 none. */
    fun setStrip(words: List<String>, strong: Int) {
        val s = List(3) { words.getOrElse(it) { "" } }
        if (s == slots && strong == strongSlot) return
        slots = s; strongSlot = strong
        placement?.strip?.let { invalidateBox(it) }
    }

    // ---------------------------------------------------------------- geometry

    private val density = resources.displayMetrics.density
    private fun dpf(v: Float) = v * density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private fun landscape() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    private fun placementFor(width: Int): Placement? {
        val l = layout ?: return null
        val p = placement
        if (p != null && p.width == width) return p
        return Geometry.place(l, width, density, landscape(), heightScale, stripShown, maxOf(bottomInset, navFloor)).also { placement = it }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val p = placementFor(w)
        setMeasuredDimension(w, p?.height ?: 0)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        // the keys stay above the navigation handle; its inset is ours to keep clear, and it counts in the height
        val b = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        if (b != bottomInset) { bottomInset = b; placement = null; requestLayout() }
        return insets
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        placement = null; cancelAll(); requestLayout(); invalidate()
    }

    // ---------------------------------------------------------------- drawing

    private val fill = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    private val line = Paint().apply { style = Paint.Style.STROKE; isAntiAlias = true }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tmp = RectF()
    private val metrics = Paint.FontMetrics()
    private val dirty = Rect()
    private val pressed = HashSet<PlacedKey>()

    /** A stroke a whole number of pixels wide, never less than one. */
    private fun strokePx(dp: Float) = max(1, (dp * density).roundToInt()).toFloat()

    override fun onDraw(canvas: Canvas) {
        val p = placement ?: return
        canvas.drawColor(palette.paper)
        p.strip?.let {
            // the keyboard's top edge, a whole number of pixels, ink in either theme
            fill.color = palette.ink
            canvas.drawRect(0f, 0f, width.toFloat(), strokePx(Tokens.TOP_RULE), fill)
            drawStrip(canvas, it)
        }
        for (k in p.keys) drawKey(canvas, k)
        panel?.let { drawPanel(canvas, it) }
    }

    private enum class Look { OUTLINE, STRONG, PRESSED, FILLED }

    private fun lookOf(k: PlacedKey): Look = when {
        k in pressed && feedback == PressFeedback.INVERT -> Look.FILLED
        k in pressed && feedback == PressFeedback.OUTLINE -> Look.PRESSED
        k.key.kind == KeyKind.SHIFT && shiftMode == ShiftMode.LOCKED -> Look.FILLED
        k.key.kind == KeyKind.ENTER || (k.key.kind == KeyKind.SHIFT && shiftMode == ShiftMode.ONE_SHOT) ->
            if (palette.dark) Look.FILLED else Look.STRONG
        else -> Look.OUTLINE
    }

    private fun drawKey(c: Canvas, k: PlacedKey) {
        val look = lookOf(k)
        val r = dpf(Tokens.CORNER)
        val w = strokePx(when (look) { Look.PRESSED -> Tokens.OUTLINE_PRESSED; Look.STRONG -> Tokens.OUTLINE_STRONG; else -> palette.outlineDp })
        val labelColor: Int
        if (look == Look.FILLED) {
            fill.color = palette.ink
            c.drawRoundRect(k.box, r, r, fill)
            labelColor = palette.paper
        } else {
            // inset by half the stroke: the line stays inside the box and its straight sides fall on whole pixels
            tmp.set(k.box); tmp.inset(w / 2f, w / 2f)
            line.color = palette.ink; line.strokeWidth = w
            c.drawRoundRect(tmp, max(0f, r - w / 2f), max(0f, r - w / 2f), line)
            labelColor = palette.ink
        }
        drawFace(c, k, labelColor)
    }

    private fun drawFace(c: Canvas, k: PlacedKey, color: Int) {
        val key = k.key
        val iconPx = dpf(Tokens.ICON_BOX)
        when (key.kind) {
            KeyKind.SHIFT -> Icons.draw(c, when (shiftMode) { ShiftMode.OFF -> Icon.SHIFT; ShiftMode.ONE_SHOT -> Icon.SHIFT_ON; ShiftMode.LOCKED -> Icon.SHIFT_LOCKED }, k.box, iconPx, color)
            KeyKind.BACKSPACE -> Icons.draw(c, Icon.BACKSPACE, k.box, iconPx, color)
            KeyKind.ENTER -> Icons.draw(c, enterIcon(), k.box, iconPx, color)
            KeyKind.SPACE, KeyKind.GAP -> {}
            KeyKind.TO_SYMBOLS, KeyKind.TO_LETTERS, KeyKind.TO_MORE_SYMBOLS -> label(c, key.label, k.box, Tokens.FUNCTION, color)
            KeyKind.CHAR -> {
                val shown = if (key.isLetter && shiftMode != ShiftMode.OFF) key.label.uppercase(java.util.Locale.US) else key.label
                val size = when {
                    layout?.board == Board.NUMBER || layout?.board == Board.PHONE -> Tokens.DIGIT_PAD
                    key.isLetter -> Tokens.LETTER
                    else -> Tokens.SYMBOL
                }
                label(c, shown, k.box, size, color)
            }
        }
    }

    private fun enterIcon() = when (enterKind) {
        EnterKind.NEWLINE -> Icon.RETURN
        EnterKind.GO -> Icon.GO
        EnterKind.SEARCH -> Icon.SEARCH
        EnterKind.SEND -> Icon.SEND
        EnterKind.NEXT -> Icon.NEXT
        EnterKind.PREVIOUS -> Icon.PREVIOUS
        EnterKind.DONE -> Icon.DONE
    }

    private fun label(c: Canvas, s: String, box: RectF, sizeSp: Float, color: Int, bold: Boolean = true) {
        text.typeface = if (bold) Tokens.LABEL else Tokens.TEXT
        text.textSize = sp(sizeSp); text.color = color
        text.getFontMetrics(metrics)
        val shown = TextUtils.ellipsize(s, text, box.width() - dpf(8f), TextUtils.TruncateAt.END).toString()
        c.drawText(shown, box.centerX(), box.centerY() - (metrics.ascent + metrics.descent) / 2f, text)
    }

    private fun drawStrip(c: Canvas, r: RectF) {
        if (slots.all { it.isEmpty() }) return   // an empty strip is blank: the same height, nothing drawn
        val third = r.width() / 3f
        line.color = palette.ink; line.strokeWidth = strokePx(Tokens.STRIP_DIVIDER)
        for (i in 1..2) {
            val x = (r.left + third * i).roundToInt() + 0.5f * (line.strokeWidth % 2)
            c.drawLine(x, r.top + r.height() * 0.28f, x, r.bottom - r.height() * 0.28f, line)
        }
        for (i in 0..2) {
            if (slots[i].isEmpty()) continue
            tmp.set(r.left + third * i, r.top + strokePx(Tokens.TOP_RULE), r.left + third * (i + 1), r.bottom)
            label(c, slots[i], tmp, Tokens.STRIP_TEXT, palette.ink, bold = i == strongSlot)
        }
    }

    private fun invalidateBox(r: RectF) {
        val pad = 2
        dirty.set(r.left.toInt() - pad, r.top.toInt() - pad, r.right.toInt() + pad, r.bottom.toInt() + pad)
        invalidate(dirty)
    }

    // ---------------------------------------------------------------- the long-press panel

    private class Panel(val anchor: PlacedKey, val items: List<String>, val cells: List<RectF>, val box: RectF, var selected: Int, val pointer: Int)
    private var panel: Panel? = null

    private fun openPanel(k: PlacedKey, pointer: Int) {
        val p = placement ?: return
        val items = k.key.alternates.map { if (k.key.isLetter && shiftMode != ShiftMode.OFF) it.uppercase(java.util.Locale.US) else it }
        if (items.isEmpty()) return
        val cellW = max(k.box.width(), p.unitPx - dpf(Tokens.KEY_GAP_H))
        val cellH = k.box.height()
        val side = dpf(Tokens.SIDE_PAD)
        val perRow = max(1, ((width - 2 * side) / cellW).toInt()).coerceAtMost(items.size)
        val rows = (items.size + perRow - 1) / perRow
        val pw = cellW * perRow; val ph = cellH * rows
        val left = (k.box.centerX() - pw / 2f).coerceIn(side, width - side - pw)
        // above the key the finger holds, so it stays in view; at the top of the keyboard if there is no room
        val top = (k.box.top - dpf(4f) - ph).coerceAtLeast(0f)
        val box = RectF(left.roundToInt().toFloat(), top.roundToInt().toFloat(), (left + pw).roundToInt().toFloat(), (top + ph).roundToInt().toFloat())
        val cells = items.indices.map { i ->
            val cx = box.left + cellW * (i % perRow); val cy = box.top + cellH * (i / perRow)
            RectF(cx, cy, cx + cellW, cy + cellH)
        }
        panel = Panel(k, items, cells, box, 0, pointer)
        invalidateBox(box)
    }

    private fun closePanel() { val p = panel ?: return; panel = null; invalidateBox(p.box) }

    private fun panelPick(p: Panel, x: Float, y: Float) {
        // a finger dragged well below the panel's key row picks nothing; anywhere sideways picks the nearest cell
        val far = y > p.anchor.box.bottom + p.anchor.box.height() || y < p.box.top - p.anchor.box.height()
        val i = if (far) -1 else p.cells.indices.minByOrNull { val c = p.cells[it]; abs(c.centerX() - x) + abs(c.centerY() - y) * 0.6f } ?: -1
        if (i != p.selected) { p.selected = i; invalidateBox(p.box) }
    }

    private fun drawPanel(c: Canvas, p: Panel) {
        val r = dpf(Tokens.CORNER)
        fill.color = palette.paper; c.drawRoundRect(p.box, r, r, fill)
        p.items.forEachIndexed { i, s ->
            val cell = p.cells[i]
            if (i == p.selected) {
                fill.color = palette.ink
                tmp.set(cell); tmp.inset(dpf(3f), dpf(3f))
                c.drawRoundRect(tmp, r, r, fill)
                label(c, s, cell, Tokens.POPUP_TEXT, palette.paper)
            } else label(c, s, cell, Tokens.POPUP_TEXT, palette.ink)
        }
        val w = strokePx(Tokens.POPUP_OUTLINE)
        tmp.set(p.box); tmp.inset(w / 2f, w / 2f)
        line.color = palette.ink; line.strokeWidth = w
        c.drawRoundRect(tmp, r, r, line)
    }

    // ---------------------------------------------------------------- touch

    /** One finger on the keyboard: on a key, or on a strip slot ([key] null). */
    private class Finger(val id: Int, val key: PlacedKey?, val downX: Float, val downY: Float) {
        var done = false          // already typed (rolling) or acted at the press (Backspace)
        var cancelled = false     // wandered off the key
        var repeats = 0
        var stripSlot = -1
    }

    private val fingers = SparseArray<Finger>()
    private val longPress = HashMap<Int, Runnable>()
    private var repeatRunnable: Runnable? = null

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex; val id = e.getPointerId(i); val x = e.getX(i); val y = e.getY(i)
                // rolling taps: a key still held is typed now that the next one lands. That key can switch the board, which
                // drops every finger, so the count is read each time round
                var j = 0
                while (j < fingers.size()) fingers.valueAt(j++).let { f -> if (!f.done && !f.cancelled && panel == null) typeNow(f) }
                // this finger is on the board those keys left, laid out here if its frame is still to come; a board of
                // another height than the window is not guessed at
                val p = placementFor(width)?.takeIf { it.height == height } ?: return false
                val strip = p.strip
                if (strip != null && strip.contains(x, y)) {
                    if (slots.any { it.isNotEmpty() }) fingers.put(id, Finger(id, null, x, y).apply { stripSlot = ((x - strip.left) / (strip.width() / 3f)).toInt().coerceIn(0, 2); done = true })
                    return true
                }
                val k = p.keyAt(x, y) ?: return true
                val f = Finger(id, k, x, y)
                fingers.put(id, f)
                onPress?.invoke(k.key)
                press(k, true)
                when (k.key.kind) {
                    KeyKind.BACKSPACE -> { f.done = true; actions?.onBackspace(false); startRepeat(f) }
                    KeyKind.SPACE -> if (actions?.canSwitchInputMethod() == true) armLongPress(f)
                    else -> if (k.key.alternates.isNotEmpty()) armLongPress(f)
                }
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) {
                val f = fingers[e.getPointerId(i)] ?: continue
                move(f, e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                val f = fingers[e.getPointerId(i)] ?: return true
                up(f, e.getX(i), e.getY(i))
                fingers.remove(f.id)
            }
            MotionEvent.ACTION_CANCEL -> cancelAll()
        }
        return true
    }

    private fun move(f: Finger, x: Float, y: Float) {
        val pan = panel
        if (pan != null && pan.pointer == f.id) { panelPick(pan, x, y); return }
        val k = f.key ?: return
        if (f.done && k.key.kind != KeyKind.BACKSPACE) return
        // off the key by more than its slack: abandoned (Backspace keeps repeating only while the finger stays on it)
        val slackX = k.hit.width() * 0.35f; val slackY = k.hit.height() * 0.35f
        val off = x < k.hit.left - slackX || x > k.hit.right + slackX || y < k.hit.top - slackY || y > k.hit.bottom + slackY
        if (off && !f.cancelled) {
            f.cancelled = true; disarm(f); press(k, false)
            if (k.key.kind == KeyKind.BACKSPACE) stopRepeat()
        }
    }

    private fun up(f: Finger, x: Float, y: Float) {
        disarm(f)
        val pan = panel
        if (pan != null && pan.pointer == f.id) {
            panelPick(pan, x, y)
            val pick = pan.items.getOrNull(pan.selected)
            closePanel(); f.key?.let { press(it, false) }
            if (pick != null) actions?.onAlternate(pick)
            return
        }
        if (f.stripSlot >= 0) {
            val strip = placementFor(width)?.strip
            if (strip != null && strip.contains(x, y) && ((x - strip.left) / (strip.width() / 3f)).toInt().coerceIn(0, 2) == f.stripSlot && slots[f.stripSlot].isNotEmpty())
                actions?.onPick(f.stripSlot)
            return
        }
        val k = f.key ?: return
        press(k, false)
        if (k.key.kind == KeyKind.BACKSPACE) { stopRepeat(); return }
        if (f.done || f.cancelled) return
        typeNow(f)
    }

    private fun typeNow(f: Finger) {
        val k = f.key ?: return
        f.done = true; disarm(f); press(k, false)
        actions?.onKey(k.key)
    }

    private fun press(k: PlacedKey, down: Boolean) {
        val changed = if (down) pressed.add(k) else pressed.remove(k)
        if (changed && feedback != PressFeedback.MINIMAL) invalidateBox(k.box)
    }

    private fun armLongPress(f: Finger) {
        val r = Runnable {
            longPress.remove(f.id)
            val k = f.key
            if (fingers[f.id] !== f || f.done || f.cancelled || k == null) return@Runnable
            if (k.key.kind == KeyKind.SPACE) { f.done = true; press(k, false); actions?.onSpaceHeld() }
            else openPanel(k, f.id)
        }
        longPress[f.id] = r
        postDelayed(r, LONG_PRESS_MS)
    }

    private fun disarm(f: Finger) { longPress.remove(f.id)?.let { removeCallbacks(it) } }

    private fun startRepeat(f: Finger) {
        stopRepeat()
        val r = object : Runnable {
            override fun run() {
                if (fingers[f.id] !== f || f.cancelled) return
                f.repeats++
                actions?.onBackspace(true)
                postDelayed(this, KeyRepeat.delayBefore(f.repeats + 1))
            }
        }
        repeatRunnable = r
        postDelayed(r, KeyRepeat.delayBefore(1))
    }

    private fun stopRepeat() { repeatRunnable?.let { removeCallbacks(it) }; repeatRunnable = null }

    /** Everything a finger had started, dropped without typing (a cancel, a new board, the keyboard hidden). */
    fun cancelAll() {
        for (j in 0 until fingers.size()) disarm(fingers.valueAt(j))
        fingers.clear(); stopRepeat(); closePanel()
        if (pressed.isNotEmpty()) { val was = pressed.toList(); pressed.clear(); if (feedback != PressFeedback.MINIMAL) was.forEach { invalidateBox(it.box) } }
    }

    override fun onDetachedFromWindow() { cancelAll(); super.onDetachedFromWindow() }

    // ---------------------------------------------------------------- accessibility: every key a virtual view

    private val a11y = context.getSystemService(AccessibilityManager::class.java)
    private var hovered = -1

    fun describe(key: Key): String = when (key.kind) {
        KeyKind.SHIFT -> "Shift"
        KeyKind.BACKSPACE -> "Delete"
        KeyKind.SPACE -> "Space"
        KeyKind.ENTER -> when (enterKind) {
            EnterKind.NEWLINE -> "Enter"; EnterKind.GO -> "Go"; EnterKind.SEARCH -> "Search"; EnterKind.SEND -> "Send"
            EnterKind.NEXT -> "Next"; EnterKind.PREVIOUS -> "Previous"; EnterKind.DONE -> "Done"
        }
        KeyKind.TO_SYMBOLS -> "Symbols"
        KeyKind.TO_LETTERS -> "Letters"
        KeyKind.TO_MORE_SYMBOLS -> "More symbols"
        KeyKind.GAP -> ""
        KeyKind.CHAR -> if (key.isLetter && shiftMode != ShiftMode.OFF) key.label.uppercase(java.util.Locale.US) else key.label
    }

    private fun shiftState() = when (shiftMode) { ShiftMode.OFF -> "off"; ShiftMode.ONE_SHOT -> "on"; ShiftMode.LOCKED -> "caps lock" }

    private fun a11yChanged(index: Int) {
        if (a11y?.isEnabled != true) return
        val ev = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        ev.setSource(this, index); ev.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION
        ev.packageName = context.packageName
        parent?.requestSendAccessibilityEvent(this, ev)
    }

    private fun sendVirtual(index: Int, type: Int) {
        if (a11y?.isEnabled != true || index < 0) return
        val ev = AccessibilityEvent(type)
        ev.setSource(this, index); ev.packageName = context.packageName; ev.className = KEY_CLASS
        placement?.keys?.getOrNull(index)?.let { ev.text.add(describe(it.key)); ev.contentDescription = describe(it.key) }
        parent?.requestSendAccessibilityEvent(this, ev)
    }

    override fun dispatchHoverEvent(e: MotionEvent): Boolean {
        if (a11y?.isTouchExplorationEnabled != true) return super.dispatchHoverEvent(e)
        val p = placement ?: return true
        val i = p.keyAt(e.x, e.y)?.let { p.keys.indexOf(it) } ?: -1
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> if (i != hovered) {
                sendVirtual(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT); hovered = i; sendVirtual(i, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                // lift to type, as screen readers expect of a keyboard
                val k = p.keys.getOrNull(hovered)
                sendVirtual(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT); hovered = -1
                if (k != null) performKey(k.key)
            }
        }
        return true
    }

    private fun performKey(key: Key) {
        when (key.kind) {
            KeyKind.BACKSPACE -> actions?.onBackspace(false)
            KeyKind.GAP -> {}
            else -> actions?.onKey(key)
        }
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = provider

    private val provider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            val p = placement
            if (virtualViewId == HOST_VIEW_ID) {
                val info = AccessibilityNodeInfo(this@KeyboardView)
                onInitializeAccessibilityNodeInfo(info)
                p?.keys?.indices?.forEach { info.addChild(this@KeyboardView, it) }
                return info
            }
            val k = p?.keys?.getOrNull(virtualViewId) ?: return null
            val info = AccessibilityNodeInfo(this@KeyboardView, virtualViewId)
            info.setParent(this@KeyboardView)
            info.packageName = context.packageName
            info.className = KEY_CLASS
            info.contentDescription = describe(k.key)
            if (k.key.kind == KeyKind.SHIFT) info.stateDescription = shiftState()
            val r = Rect(k.box.left.toInt(), k.box.top.toInt(), k.box.right.toInt(), k.box.bottom.toInt())
            info.setBoundsInParent(r)
            val loc = IntArray(2); getLocationOnScreen(loc); r.offset(loc[0], loc[1]); info.setBoundsInScreen(r)
            info.isClickable = true; info.isEnabled = true; info.isVisibleToUser = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            info.addAction(if (hovered == virtualViewId) AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS else AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == HOST_VIEW_ID) return performAccessibilityAction(action, arguments)
            val k = placement?.keys?.getOrNull(virtualViewId) ?: return false
            return when (action) {
                AccessibilityNodeInfo.ACTION_CLICK -> { performKey(k.key); sendVirtual(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED); true }
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> { hovered = virtualViewId; sendVirtual(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED); true }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> { if (hovered == virtualViewId) hovered = -1; sendVirtual(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED); true }
                else -> false
            }
        }
    }

    companion object {
        const val LONG_PRESS_MS = 380L
        private const val KEY_CLASS = "android.inputmethodservice.Keyboard\$Key"
    }
}
