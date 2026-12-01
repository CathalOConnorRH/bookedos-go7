// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.app.Activity
import android.graphics.Rect
import android.util.Log
import android.view.Display
import android.view.Surface
import android.widget.TextView
import java.io.File
import java.io.RandomAccessFile
import java.lang.invoke.VarHandle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.ceil

/**
 * The clock's own requests to the e-ink display daemon (epdbridge), for the one thing on its pages that changes by
 * itself every second: the running timer's and the stopwatch's digits.
 *
 * Left to the daemon, seconds went missing (2026-09-23: "it showed 43 seconds, then went down to 41"). The
 * daemon paints another app's change once it has settled, and finds a change as small as one digit only with a
 * screenshot it allows itself once a second; its own panel update right before often used that allowance, so the
 * next second found nothing and was never painted. So the clock says what changed, as BookedReader and BookedNotes
 * do: one request a second, for the box the digits sit in, written just before the frame that draws them. The daemon
 * waits for that frame and sends it to the panel at once.
 *
 * The request is Regal (waveform 5), partial: the grey-keeping text waveform, with no flash and 23 frames against
 * GC16's 29, so each second's update is over well before the next. Never DU or A2, which on this device go down the
 * pen's tile path, and never flag bit 0, which turns a request into a flash-clean.
 *
 * The channel is a 256-slot ring in a file in this app's device-protected directory. The daemon reads it for
 * whichever package is in front, so writing the file is the whole opt-in and it only applies while the clock is on
 * screen. Without the daemon (another device, the tests) nothing is written and the pages draw as any app does.
 */
class Panel(activity: Activity, private val inFront: () -> Boolean = { true }) {

    private var ring: ByteBuffer? = null
    private var seq = 0

    /** The panel in its natural (portrait) orientation: the daemon's rectangles are in its pixels. */
    private val panel: Pair<Int, Int> = run {
        val b = try { activity.windowManager.maximumWindowMetrics.bounds } catch (_: Exception) { null }
        val (w, h) = if (b != null && !b.isEmpty) b.width() to b.height()
            else activity.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        minOf(w, h) to maxOf(w, h)
    }
    private val display: Display? = try { activity.display } catch (_: Exception) { null }

    init {
        // Opened now, with the page, not at the first second: the daemon looks for a ring once a second, and the first
        // request should find it attached. Created by this app, never by the daemon: a file the root daemon made here
        // would carry its SELinux label, and this app could not open it.
        if (File("/system/bin/epdbridge").exists()) try {
            val dir = activity.createDeviceProtectedStorageContext().filesDir.also { it.mkdirs() }
            val f = RandomAccessFile(File(dir, "epd_ring"), "rw")
            f.setLength(RING_BYTES.toLong())
            val buf = f.channel.map(FileChannel.MapMode.READ_WRITE, 0, RING_BYTES.toLong()).order(ByteOrder.LITTLE_ENDIAN)
            // Stamped only when it is not a ring yet. Zeroing the head of one a daemon is still attached to would make
            // it replay the old slots as new requests.
            if (buf.getInt(OFF_MAGIC) != MAGIC) {
                for (i in 0 until RING_BYTES) buf.put(i, 0)
                buf.putInt(OFF_MAGIC, MAGIC); buf.putInt(OFF_VERSION, 1)
            }
            seq = buf.getInt(OFF_HEAD)
            ring = buf
        } catch (e: Exception) {
            Log.w(TAG, "no update ring, the daemon paints the digits on its own: ${e.message}")
        }
    }

    /**
     * Show [s] in [v], a line of big digits centred in its view, and ask the panel to paint it now. Nothing is asked
     * when the text is unchanged. The box is the old text's and the new one's, whichever is wider, so a countdown that
     * goes from 10:00 to 9:59 clears the digit it loses.
     *
     * Only while the digits are really on the glass: not under one of the app's sheets ([inFront]), and not under the
     * notification shade, which takes the window's focus. A request then would paint the box every second over
     * whatever covers it, in the middle of a drag through it. The text still changes; the daemon paints the page
     * when what covered it goes.
     */
    fun digits(v: TextView, s: String) {
        val old = v.text.toString()
        if (old == s) return
        val box = if (v.isLaidOut && v.isShown && v.hasWindowFocus() && inFront()) textBox(v, old, s) else null
        v.text = s
        if (box != null) request(box)
    }

    /** [v]'s text box on the screen, as wide as the wider of [a] and [b], padded so the anti-aliased edges are in it. */
    private fun textBox(v: TextView, a: String, b: String): Rect {
        val xy = IntArray(2); v.getLocationOnScreen(xy)
        val w = ceil(maxOf(v.paint.measureText(a), v.paint.measureText(b))).toInt()
        val cx = xy[0] + v.paddingLeft + (v.width - v.paddingLeft - v.paddingRight) / 2
        return box(cx, w, xy[1], xy[1] + v.height, PAD)
    }

    private fun request(screen: Rect) {
        sink?.let { it(screen, WAVE_REGAL); return }
        val buf = ring ?: return
        val rotation = try { display?.rotation ?: Surface.ROTATION_0 } catch (_: Exception) { Surface.ROTATION_0 }
        val r = toPanel(screen, rotation, panel.first, panel.second)
        if (!r.intersect(0, 0, panel.first, panel.second) || r.isEmpty) return
        try {
            val head = buf.getInt(OFF_HEAD)             // this app is the only writer of head
            put(buf, head, r, WAVE_REGAL, ++seq)
            // The slot is whole before the head moves past it. A fence, not VarHandle.setRelease, which Kotlin cannot
            // call (signature polymorphic; it threw on every call in BookedReader).
            VarHandle.releaseFence()
            buf.putInt(OFF_HEAD, head + 1)
        } catch (e: Exception) {
            Log.w(TAG, "update request dropped: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "BookedClock/panel"
        /** Where the requests go instead of the ring, in the tests. */
        @JvmStatic var sink: ((Rect, Int) -> Unit)? = null

        const val WAVE_REGAL = 5
        /** Pixels around the text: the glyphs' anti-aliasing and the tabular digits' side bearings. */
        const val PAD = 12

        // struct ering { u32 magic, version; volatile u32 head; u32 tail_seen;
        //                struct { u16 x,y,w,h; u8 wave,flags; u16 seq; } slot[256]; }   (epdbridge.c)
        private const val MAGIC = 0x52445045       // 'E','P','D','R' little endian
        private const val RING_SLOTS = 256
        private const val SLOT_BYTES = 12
        private const val OFF_MAGIC = 0
        private const val OFF_VERSION = 4
        const val OFF_HEAD = 8
        const val OFF_SLOTS = 16
        const val RING_BYTES = OFF_SLOTS + RING_SLOTS * SLOT_BYTES   // 3088

        /** A box [w] wide centred on [cx], from [top] to [bottom], with [pad] all round. */
        fun box(cx: Int, w: Int, top: Int, bottom: Int, pad: Int): Rect =
            Rect(cx - (w + 1) / 2 - pad, top - pad, cx + (w + 1) / 2 + pad, bottom + pad)

        /** Slot [head] (masked into the ring, as the daemon's unsigned modulo reads it) set to [r], partial, in [wave]. */
        fun put(buf: ByteBuffer, head: Int, r: Rect, wave: Int, seq: Int) {
            val slot = OFF_SLOTS + (head and (RING_SLOTS - 1)) * SLOT_BYTES
            buf.putShort(slot + 0, r.left.coerceIn(0, 0xFFFF).toShort())
            buf.putShort(slot + 2, r.top.coerceIn(0, 0xFFFF).toShort())
            buf.putShort(slot + 4, r.width().coerceIn(1, 0xFFFF).toShort())
            buf.putShort(slot + 6, r.height().coerceIn(1, 0xFFFF).toShort())
            buf.put(slot + 8, wave.toByte())
            buf.put(slot + 9, 0)                        // flags: a plain partial; bit 0 would be a flash-clean
            buf.putShort(slot + 10, seq.toShort())
        }

        /**
         * [r] in screen pixels at display [rotation] to panel pixels, the natural orientation of a [panelW] x [panelH]
         * panel (the same turn BookedReader makes: Android rotates its picture inside the one framebuffer).
         */
        fun toPanel(r: Rect, rotation: Int, panelW: Int, panelH: Int): Rect = when (rotation) {
            Surface.ROTATION_90 -> Rect(panelW - r.bottom, r.left, panelW - r.top, r.right)
            Surface.ROTATION_180 -> Rect(panelW - r.right, panelH - r.bottom, panelW - r.left, panelH - r.top)
            Surface.ROTATION_270 -> Rect(r.top, panelH - r.right, r.bottom, panelH - r.left)
            else -> Rect(r)
        }
    }
}
