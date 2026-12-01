// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets

/** How long the pad must hold still before the daemon is told where it is. */
private const val SETTLE_MS = 150L

/**
 * A place to draw inside the settings screen, so a change to the stylus path can be judged
 * immediately instead of by leaving, finding a notes app, and trying to remember how the last
 * one felt.
 *
 * Deliberately plain: one bitmap, black ink, width from pressure. It is a measuring instrument,
 * not a drawing app, and anything clever here would sit between the pen and the panel and make
 * the thing we are measuring harder to see.
 *
 * It reports what the digitizer actually said (tool, pressure, tilt, report rate) because that
 * is the difference between "the pen feels wrong" and "the pen is being seen as a finger".
 */
class PenPad(context: Context) : View(context) {
    private var bmp: Bitmap? = null
    private var bmpCanvas: Canvas? = null
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private var lastX = 0f
    private var lastY = 0f
    private var points = 0
    private var strokes = 0
    private var downAt = 0L
    private var rate = 0
    private var tool = "none"
    private var maxPressure = 0f
    private var maxTilt = 0f

    /** Called after every stroke so the screen can show what the digitizer reported. */
    var onInfo: ((String) -> Unit)? = null

    /**
     * The part of the pad its host really shows, in window pixels, for a host that clips it
     * where the view tree cannot see: the settings page scrolls in Compose, which hides the pad
     * under the tab row by clipping its own layer, so the view's own visible rectangle would
     * still reach over the tabs. Null when the host does not clip.
     */
    var shownInWindow: Rect? = null
        set(v) { if (v != field) { field = v; lookSoon() } }

    /*
     * Tell the daemon where the pad is. It draws ink straight onto the panel from raw pen and
     * finger input, and the pad is the only part of this app where that is wanted: everywhere
     * else a drag is a slider. Panel coordinates equal screen coordinates in portrait; in any
     * other rotation the file is removed and the pad falls back to the app's own drawing.
     *
     * The file follows the pad on the glass, not its layout. Scrolling the page moves the view
     * that holds the pad without laying the pad out again, so a file written from onLayout kept
     * the spot the pad was first laid out at (2026-09-26: it said 1701..2126, below the screen,
     * while the pad sat at 1125..1550), and the daemon refused every pen sample on the pad while
     * it would have inked wherever the pad used to be. Now every frame is followed by a look at
     * where the pad is and how much of it shows, and the file changes only when that does.
     */
    private var published: String? = null   // the file's line; null = no file
    private var seen: String? = null        // the line at the last look, written yet or not
    private var lookPending = false
    private var observer: ViewTreeObserver? = null
    private val lookNow = Runnable { lookPending = false; look() }
    private val preDraw = ViewTreeObserver.OnPreDrawListener { lookSoon(); true }

    /**
     * After this frame, not now: the pre-draw comes before Compose places the pad (it does
     * that inside the draw), so a look from inside it would find the pad where it was a frame
     * ago, and a scroll's last frame would never be seen at all.
     */
    private fun lookSoon() {
        if (lookPending || !isAttachedToWindow) return
        lookPending = post(lookNow)
    }

    /**
     * A pad that has moved, or been covered or clipped, loses its rectangle at once and gets it
     * back only after holding still for [SETTLE_MS]. The daemon reads the file ten times a
     * second, so a rectangle chasing a moving pad is always a little behind it, and a pen
     * dragging the page toward the pad could walk into the spot the pad has just left.
     */
    private fun look() {
        if (!isAttachedToWindow) return   // a callback posted before the detach must not re-create the file
        val now = wanted()
        if (now == seen) return
        seen = now
        removeCallbacks(settled)
        if (published != null) write(null)
        if (now != null) postDelayed(settled, SETTLE_MS)
    }

    private val settled = Runnable { if (isAttachedToWindow) { if (wanted() == seen) write(seen) else look() } }

    /** The file's line for where the pad shows right now, in screen pixels, or null when there should be no file. */
    private fun wanted(): String? {
        // a dialog, the quick panel, the lock screen or another app is in front: the pen is not on the pad
        if (!hasWindowFocus()) return null
        if (display?.rotation != Surface.ROTATION_0) return null
        val r = Rect()
        if (!getLocalVisibleRect(r)) return null   // what the views around the pad leave showing, in its own pixels
        val onScreen = IntArray(2).also { getLocationOnScreen(it) }
        val inWindow = IntArray(2).also { getLocationInWindow(it) }
        val wx = onScreen[0] - inWindow[0]; val wy = onScreen[1] - inWindow[1]   // where the window sits on the screen
        r.offset(onScreen[0], onScreen[1])
        shownInWindow?.let { if (!r.intersect(it.left + wx, it.top + wy, it.right + wx, it.bottom + wy)) return null }
        // nor under the keyboard, which the page does not make room for, or the system bars
        rootWindowInsets?.getInsets(WindowInsets.Type.ime() or WindowInsets.Type.systemBars())?.let { i ->
            if (!r.intersect(wx + i.left, wy + i.top, wx + rootView.width - i.right, wy + rootView.height - i.bottom)) return null
        }
        return "${r.left} ${r.top} ${r.right} ${r.bottom}\n"
    }

    private fun write(line: String?) {
        published = line
        try { Store.file(context, "pad_rect").let { if (line == null) it.delete() else it.writeText(line) } } catch (_: Exception) {}
    }

    private val keepAlive = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            look()   // a change no frame reported
            // the daemon ignores (and deletes) a rect older than 30 s, so a pad that vanished without
            // detaching (process killed) cannot leave finger scrolls being inked for the rest of the
            // day; a pad that is still showing puts a deleted file back
            published?.let { line ->
                try { Store.file(context, "pad_rect").let { if (it.exists()) it.setLastModified(System.currentTimeMillis()) else write(line) } } catch (_: Exception) {}
            }
            postDelayed(this, 10_000)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observer = viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
        removeCallbacks(keepAlive); postDelayed(keepAlive, 10_000)
        lookSoon()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        observer?.let { if (it.isAlive) it.removeOnPreDrawListener(preDraw) }; observer = null
        removeCallbacks(keepAlive); removeCallbacks(lookNow); removeCallbacks(settled); lookPending = false
        seen = null; write(null)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        lookSoon()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w <= 0 || h <= 0) return
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.WHITE)
        bmp?.let { old -> Canvas(b).drawBitmap(old, 0f, 0f, null) }
        bmp = b; bmpCanvas = Canvas(b)
    }

    fun clear() {
        bmp?.eraseColor(Color.WHITE)
        points = 0; strokes = 0; maxPressure = 0f; maxTilt = 0f; tool = "none"
        invalidate(); report()
    }

    private fun toolName(e: MotionEvent) = when (e.getToolType(0)) {
        MotionEvent.TOOL_TYPE_STYLUS -> "stylus"
        MotionEvent.TOOL_TYPE_ERASER -> "eraser"
        MotionEvent.TOOL_TYPE_FINGER -> "finger"
        else -> "other"
    }

    private fun report() {
        onInfo?.invoke(
            if (points == 0) "Nothing drawn yet."
            else "$tool  ·  $strokes strokes  ·  $points points  ·  $rate per second  ·  " +
                 "pressure to ${(maxPressure * 100).toInt()}%  ·  tilt to ${(maxTilt * 100).toInt()}%"
        )
    }

    private fun widthFor(e: MotionEvent): Float {
        val p = e.pressure.coerceIn(0f, 1f)
        if (p > maxPressure) maxPressure = p
        val tilt = e.getAxisValue(MotionEvent.AXIS_TILT).coerceIn(0f, 1.6f) / 1.6f
        if (tilt > maxTilt) maxTilt = tilt
        return 1.5f + p * 7f
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // hold the gesture: without this the scrolling page underneath steals the stroke
        parent?.requestDisallowInterceptTouchEvent(true)
        val c = bmpCanvas ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tool = toolName(e); strokes++; downAt = System.currentTimeMillis()
                lastX = e.x; lastY = e.y; points = 1
                ink.strokeWidth = widthFor(e)
                c.drawPoint(e.x, e.y, ink)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                // every sample the digitizer batched into this event, not just the newest, or a
                // fast stroke comes out as a series of straight chords
                for (h in 0 until e.historySize) {
                    ink.strokeWidth = 1.5f + e.getHistoricalPressure(0, h).coerceIn(0f, 1f) * 7f
                    c.drawLine(lastX, lastY, e.getHistoricalX(0, h), e.getHistoricalY(0, h), ink)
                    lastX = e.getHistoricalX(0, h); lastY = e.getHistoricalY(0, h); points++
                }
                ink.strokeWidth = widthFor(e)
                c.drawLine(lastX, lastY, e.x, e.y, ink)
                lastX = e.x; lastY = e.y; points++
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val ms = System.currentTimeMillis() - downAt
                if (ms > 0) rate = (points * 1000L / ms).toInt()
                report()
            }
        }
        return true
    }

    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f
    }

    override fun onDraw(canvas: Canvas) {
        bmp?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        // an outline, or a white field on a white page is not visibly a place to draw
        canvas.drawRect(1.5f, 1.5f, width - 1.5f, height - 1.5f, frame)
    }
}
