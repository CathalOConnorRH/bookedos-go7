// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.epd

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.lang.invoke.VarHandle
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * The fast path, which is a root daemon called epdbridge that owns the panel.
 *
 * Two channels, both of them files in this app's device-protected directory. The daemon derives
 * their paths from whichever package is in the foreground, so there is no registration step and
 * nothing to configure: putting the files here IS the opt-in, and they only ever apply while this
 * app is the app on screen.
 *
 *   files/pad_rect   one line, "left top right bottom" in screen pixels. While it is fresh the
 *                    daemon reads the digitizer itself and paints strokes inside that rectangle
 *                    straight onto the panel, about 100 ms from pen to visible ink, with neither
 *                    this process nor the compositor in the way.
 *
 *   files/epd_ring   a 256-slot ring of update requests. This is for changes no pen lift will
 *                    announce: an erase, an undo, a paste, a page turn. After an ordinary stroke
 *                    the daemon already runs its own settled repaint, and asking again there would
 *                    only buy a second panel update.
 *
 * Three rules about pad_rect, each of which has already cost a real bug on this device:
 *
 *  1. keep the mtime fresh while the surface is on screen; the daemon drops a rect older than 30 s
 *  2. delete it the instant the surface goes away, or every finger scroll starting inside that
 *     rectangle becomes an inked black stroke, in every app on the device
 *  3. delete it in any rotation but the natural one, because panel coordinates only equal screen
 *     coordinates in portrait
 */
class EpdBridgeBackend(context: Context) : DeviceBackend {

    private val appCtx = context.applicationContext
    private val dir: File = appCtx.createDeviceProtectedStorageContext().filesDir.also { it.mkdirs() }
    private val padRect = File(dir, "pad_rect")
    private val ringFile = File(dir, "epd_ring")
    private val main = Handler(Looper.getMainLooper())

    /** The daemon is installed. Says nothing about whether it is running or has seen us. */
    private val daemonInstalled = File("/system/bin/epdbridge").exists()

    private var ring: MappedByteBuffer? = null
    private var raf: RandomAccessFile? = null
    private var seq = 0
    /** Set once the daemon acknowledges a request, which is the only proof it is really there. */
    @Volatile private var daemonAnswered = false
    private var requestsPosted = 0

    override val fastPathAvailable: Boolean get() = ring != null && daemonInstalled
    override val fastPathConfirmed: Boolean get() = daemonAnswered

    override val describe: String
        get() = when {
            !daemonInstalled -> "Standard drawing, no display daemon"
            ring == null -> "Standard drawing, daemon refused"
            daemonAnswered -> "Direct to panel"
            else -> "Panel, not confirmed"
        }

    init { openRing() }

    // ------------------------------------------------------------------ the ring

    private fun openRing() {
        try {
            // We create it, not the daemon: a file the root daemon created inside our directory
            // carries the daemon's SELinux label rather than ours, and we would then be unable to
            // open the very file meant for us.
            val f = RandomAccessFile(ringFile, "rw")
            f.setLength(RING_BYTES.toLong())
            val buf = f.channel.map(FileChannel.MapMode.READ_WRITE, 0, RING_BYTES.toLong())
            buf.order(ByteOrder.LITTLE_ENDIAN)
            // Only stamp a ring that is not already one. Resetting head on every start looks
            // tidy and is a bug: a daemon still attached from our last run holds a tail far ahead
            // of a zeroed head, sees a gap of nearly 2^32, and replays 256 slots of stale
            // rectangles as real update requests. Leaving head alone lets the tail simply catch up.
            if (buf.getInt(OFF_MAGIC) != MAGIC) {
                for (i in 0 until RING_BYTES) buf.put(i, 0)
                buf.putInt(OFF_MAGIC, MAGIC)
                buf.putInt(OFF_VERSION, 1)
            }
            seq = buf.getInt(OFF_HEAD)
            raf = f; ring = buf
        } catch (e: Exception) {
            Log.w(TAG, "update ring unavailable, falling back to ordinary drawing: ${e.message}")
            ring = null
        }
    }

    override fun requestUpdate(rect: Rect, quality: UpdateQuality) {
        val buf = ring ?: return
        if (rect.isEmpty) return
        val x = rect.left.coerceAtLeast(0)
        val y = rect.top.coerceAtLeast(0)
        val w = (rect.right - x).coerceIn(1, 0xFFFF)
        val h = (rect.bottom - y).coerceIn(1, 0xFFFF)
        if (x > 0xFFFF || y > 0xFFFF) return
        try {
            val head = buf.getInt(OFF_HEAD)      // we are the only writer of head
            // RING_SLOTS is a power of two, so masking matches the daemon's unsigned modulo
            // exactly, including once head has wrapped past Int.MAX_VALUE.
            val slot = OFF_SLOTS + (head and (RING_SLOTS - 1)) * SLOT_BYTES
            buf.putShort(slot + 0, x.toShort())
            buf.putShort(slot + 2, y.toShort())
            buf.putShort(slot + 4, w.toShort())
            buf.putShort(slot + 6, h.toShort())
            buf.put(slot + 8, quality.wave)
            // flag bit 0: a flash-clean; the daemon paints it with its big waveform (DEEP_GC here), for CLEAN and SCRUB;
            // bit 3 with it: SCRUB, the erase's clean the daemon follows up in full mode; bit 1: DRY
            // dark pages (Palette.dark): every clean is the daemon's dark clean, bit 2 (a flash ends on the light table and
            // leaves white ghosts of the text on black); bit 4 with DRY: the finished stroke's picture is in files/epd_dry
            val dark = Palette.dark
            val flags: Int = when (quality) {
                UpdateQuality.CLEAN -> if (dark) 4 else 1; UpdateQuality.SCRUB -> if (dark) 4 else 9; UpdateQuality.RESET -> if (dark) 4 else 33
                UpdateQuality.DRY -> if (dryPicture) 18 else 2; else -> 0 }
            buf.put(slot + 9, (if (pagePicture && quality != UpdateQuality.DRY) flags or 16 else flags).toByte())   /* RESET: bit 0 and bit 5, the reset first (app_reset); bit 4: the picture */
            dryPicture = false; pagePicture = false
            buf.putShort(slot + 10, (++seq).toShort())
            // A release fence, then the head store. The daemon must never see a head that runs
            // ahead of the slot it points at, or it reads a rectangle that is half written.
            //
            // This was a VarHandle setRelease, which is the textbook way to write it and does not
            // work here: VarHandle's accessors are signature polymorphic, Kotlin cannot emit a
            // signature polymorphic call site, and every single call threw
            //   Expected (java.nio.ByteBuffer, int)int but was (java.lang.Object[])java.lang.Object
            // at runtime. It was caught and logged rather than crashing, so the app looked fine
            // and silently posted nothing for its whole first run on the device. releaseFence is
            // an ordinary static method and gives exactly the ordering that was wanted.
            VarHandle.releaseFence()
            buf.putInt(OFF_HEAD, head + 1)
            requestsPosted++
            if (!daemonAnswered && answerChecks == 0) main.postDelayed({ checkAnswered() }, 400)
        } catch (e: Exception) {
            Log.w(TAG, "update request dropped: ${e.message}")
        }
    }

    /**
     * The daemon writes tail_seen as it drains, and writes it nowhere else. Seeing it reach the
     * head we posted is the only evidence that something is actually reading this file, as opposed
     * to us writing into a ring nobody attached to.
     */
    private var answerChecks = 0
    private fun checkAnswered() {
        val buf = ring ?: return
        try {
            if (buf.getInt(OFF_TAIL_SEEN) == buf.getInt(OFF_HEAD)) {
                daemonAnswered = true; answerChecks = 0
                Log.i(TAG, "display daemon acknowledged the update ring")
                return
            }
        } catch (_: Exception) {}
        /* 2026-09-21: one look 400 ms after the request was not enough. The daemon drains a request only once the
           panel is free, and a whole-screen quality pass just before (the library's clean when a card closes, the
           note's own on open) keeps it busy for over a second: the ring was answered late, this stayed false, and
           the app drew its own wet ink over the daemon's until the next request happened to be checked in time.
           Keep looking, every 400 ms for 6 s. */
        if (!daemonAnswered && ++answerChecks < 15) main.postDelayed({ checkAnswered() }, 400)
    }

    // ------------------------------------------------------------------ the writing surface

    private var claimed: Rect? = null
    private var claimedNib = 3
    private var claimedPress = true
    private var claimedTone = 255 to 255
    private var claimedWhite = false

    private val keepFresh = object : Runnable {
        override fun run() {
            val r = claimed ?: return
            // A rect that outlives its view turns finger scrolls into ink everywhere, so the
            // daemon ignores one older than 30 s. Touching it is how we say the surface is still
            // on screen; if this process dies the file goes stale on its own and the damage stops.
            try { if (padRect.exists()) padRect.setLastModified(System.currentTimeMillis()) else write(r) } catch (_: Exception) {}
            // A backlog the daemon has not drained means it is no longer reading this ring, which
            // on this device happens when it believes a different app is in front. That matters
            // more than it sounds: while the app thinks the fast path is live it does not draw its
            // own wet ink, so the pen would leave no mark at all until it lifted. Withdrawing the
            // confirmation puts the app back to drawing for itself until the daemon answers again.
            checkStillDraining()
            main.postDelayed(this, 10_000)
        }
    }

    private fun checkStillDraining() {
        val buf = ring ?: return
        try {
            if (buf.getInt(OFF_TAIL_SEEN) != buf.getInt(OFF_HEAD) && daemonAnswered) {
                daemonAnswered = false
                Log.w(TAG, "display daemon stopped draining the ring, drawing ink here instead")
            }
        } catch (_: Exception) {}
    }

    override fun claimWritingSurface(screenRect: Rect, nibPx: Int, pressure: Boolean, toneLo: Int, toneHi: Int, whiteInk: Boolean) {
        if (screenRect.isEmpty) { releaseWritingSurface(); return }
        val nib = nibPx.coerceIn(1, 12)
        val tone = toneLo.coerceIn(1, 255) to toneHi.coerceIn(1, 255)
        if (claimed == screenRect && claimedNib == nib && claimedPress == pressure && claimedTone == tone && claimedWhite == whiteInk) return
        claimed = Rect(screenRect); claimedNib = nib; claimedPress = pressure; claimedTone = tone; claimedWhite = whiteInk
        write(screenRect)
        main.removeCallbacks(keepFresh)
        main.postDelayed(keepFresh, 10_000)
    }

    override fun releaseWritingSurface() {
        claimed = null
        main.removeCallbacks(keepFresh)
        try { padRect.delete() } catch (_: Exception) {}
    }

    /**
     * The rectangle, then the wet nib the daemon should plot with: half-width in panel pixels and
     * whether it follows pressure, then the wet line's darkness at light and firm pressure (255 = solid;
     * StrokeRenderer.wetTone). A daemon that reads fewer numbers ignores the rest, so an older one still
     * gets its rectangle and plots with its own nib.
     */
    private fun write(r: Rect) {
        try { padRect.writeText("${r.left} ${r.top} ${r.right} ${r.bottom} $claimedNib ${if (claimedPress) 1 else 0} ${claimedTone.first} ${claimedTone.second} ${if (claimedWhite) 1 else 0}\n") } catch (e: Exception) { Log.w(TAG, "pad_rect write failed: $e") }
    }

    /** The next DRY carries its picture (requestDry wrote files/epd_dry). */
    private var dryPicture = false
    /** The next request carries its picture (files/epd_page, the ring picture). */
    private var pagePicture = false

    override fun requestUpdate(rect: Rect, quality: UpdateQuality, picture: Bitmap?) {
        // a dark page's clean carries it too (2026-11-14): the daemon paints it and flashes the box at once (dc_pic) instead of
        // waiting for the compositor's frames to land and settle; without one it takes the compositor's picture, as before
        if (picture != null && quality != UpdateQuality.DRY) pagePicture = writePicture("epd_page", rect, picture)
        requestUpdate(rect, quality)
    }

    /**
     * The finished stroke's picture, files/epd_dry: the ring picture's format (epdbridge.c ring_pic_header_ok), a 16-byte
     * header ("EPDP", version 1, x y w h as u16 in panel pixels) and the rows as RGBA, written to a temporary file and
     * renamed into place so the daemon never reads half of it; the daemon deletes it once painted. The view's rectangle is
     * in screen pixels, which are the panel's in the only orientation this app claims in (portrait, ROTATION_0).
     */
    override fun requestDry(rect: Rect, picture: Bitmap?) {
        if (picture != null && !rect.isEmpty && picture.width == rect.width() && picture.height == rect.height()
            && rect.left >= 0 && rect.top >= 0 && rect.right <= 0xFFFF && rect.bottom <= 0xFFFF) {
            dryPicture = writePicture("epd_dry", rect, picture)
        }
        requestUpdate(rect, UpdateQuality.DRY)
    }

    /** [picture] over [rect] into files/[name] in the ring picture's format; false when it could not be (then none goes). */
    private fun writePicture(name: String, rect: Rect, picture: Bitmap): Boolean {
        if (rect.isEmpty || picture.width != rect.width() || picture.height != rect.height()
            || rect.left < 0 || rect.top < 0 || rect.right > 0xFFFF || rect.bottom > 0xFFFF) return false
        return try {
            val tmp = File(dir, "$name.tmp"); val out = File(dir, name)
            val n = 16L + 4L * rect.width() * rect.height()
            RandomAccessFile(tmp, "rw").use { f ->
                f.setLength(n)
                val m = f.channel.map(FileChannel.MapMode.READ_WRITE, 0, n).order(ByteOrder.LITTLE_ENDIAN)
                m.put(0, 'E'.code.toByte()); m.put(1, 'P'.code.toByte()); m.put(2, 'D'.code.toByte()); m.put(3, 'P'.code.toByte())
                m.putInt(4, 1)
                m.putShort(8, rect.left.toShort()); m.putShort(10, rect.top.toShort()); m.putShort(12, rect.width().toShort()); m.putShort(14, rect.height().toShort())
                m.position(16)
                picture.copyPixelsToBuffer(m)
            }
            tmp.renameTo(out)
        } catch (e: Exception) { Log.w(TAG, "$name not written: ${e.message}"); false }
    }

    companion object {
        private const val TAG = "InkNotes/epd"

        // struct ering { u32 magic, version; volatile u32 head; u32 tail_seen;
        //                struct { u16 x,y,w,h; u8 wave,flags; u16 seq; } slot[256]; }
        private const val MAGIC = 0x52445045.toInt()   // 'E','P','D','R' little endian
        private const val RING_SLOTS = 256
        private const val SLOT_BYTES = 12
        private const val OFF_MAGIC = 0
        private const val OFF_VERSION = 4
        private const val OFF_HEAD = 8
        private const val OFF_TAIL_SEEN = 12
        private const val OFF_SLOTS = 16
        const val RING_BYTES = OFF_SLOTS + RING_SLOTS * SLOT_BYTES   // 3088

    }
}

/** Waveform numbers the daemon understands. Kept here so no caller has to know them. */
private val UpdateQuality.wave: Byte
    get() = when (this) {
        UpdateQuality.FAST -> 4      // A2, two tone, fastest
        // TEXT was DU (1), two-tone like A2: an erase or an undo repainted in DU kept the residue it
        // was meant to clear. Full gray, partial mode, no flash. Measured 335 ms against DU's 184.
        UpdateQuality.TEXT -> 2      // GC16 partial
        UpdateQuality.CLEAN -> 2     // GC16, with the full-mode flag set above
        UpdateQuality.SCRUB -> 2     // the same, with flag bit 3 as well
        UpdateQuality.DRY -> 2       // GC16; flag bit 1 makes it the pen-up cleanup, run now
        UpdateQuality.RESET -> 2     // GC16 with flag bits 0 and 5: the daemon's reset, then a GC16 full
    }
