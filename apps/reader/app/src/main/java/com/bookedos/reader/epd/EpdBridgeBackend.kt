// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.epd

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.WindowManager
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

    /**
     * The panel in its natural (portrait) orientation, which is what the daemon's SCREEN_W and SCREEN_H are. Read
     * here, from the caller's (visual) context: WindowManager from the application context is a StrictMode violation.
     */
    private val panel: Pair<Int, Int> = run {
        val b = try { context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds } catch (_: Exception) { null }
        val (w, h) = if (b != null && !b.isEmpty) b.width() to b.height()
                     else context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        minOf(w, h) to maxOf(w, h)
    }

    /**
     * The caller's display, for its rotation at request time. Null from a non-visual context (the tests), which reads
     * as the natural orientation, the only one the ring understood before.
     */
    private val display: Display? = try { context.display } catch (_: Exception) { null }

    override fun requestUpdate(rect: Rect, quality: UpdateQuality): Boolean {
        val (wave, flags) = waveFor(quality, darkPages)
        // the nine-tenths guard is GC16's (the daemon sends a GC16 that big in full); the dark clean goes out as asked
        return post(rect, wave, flags, textGuard = (quality == UpdateQuality.TEXT || quality == UpdateQuality.TURN) && wave == WAVE_GC16)
    }

    /**
     * [requestUpdate] with the app's own picture of [rect]: [picture] is the screen there as this app draws it (ARGB_8888,
     * exactly the rectangle's size, in the screen's pixels). The daemon paints it into the panel's buffer and sends at
     * once (2026-10-16, epdbridge.c ring_picture), instead of waiting for the compositor's picture: a screencap of 175 to
     * 215 ms, which every page turn paid, the panel's buffer holding the previous page on most turns. A whole-page TEXT,
     * which [requestUpdate] leaves to the daemon's settle, is posted with its picture and stays a partial. Only in the
     * natural orientation (the ring is in panel pixels and the picture is not turned); otherwise, or with a picture of
     * the wrong size, this is [requestUpdate].
     */
    fun requestUpdate(rect: Rect, quality: UpdateQuality, picture: Bitmap?): Boolean {
        val rotation = try { display?.rotation ?: Surface.ROTATION_0 } catch (_: Exception) { Surface.ROTATION_0 }
        val fits = picture != null && !picture.isRecycled && picture.config == Bitmap.Config.ARGB_8888
            && picture.width == rect.width() && picture.height == rect.height() && rotation == Surface.ROTATION_0
            && rect.left >= 0 && rect.top >= 0 && rect.right <= 0xFFFF && rect.bottom <= 0xFFFF
        if (!fits) return requestUpdate(rect, quality)
        val (wave, flags) = waveFor(quality, darkPages)
        return post(rect, wave, flags, textGuard = (quality == UpdateQuality.TEXT || quality == UpdateQuality.TURN) && wave == WAVE_GC16, pic = picture)
    }

    /**
     * [rect] at the driver's own waveform number [wave] (the user mode numbers of reports/wave-probe-results.txt and the
     * kernel's table: 2 GC16, 5 GLR16, 15 GLR16NM, 12 and 16 GLR16PLUS), partial, or with [full] a flash-clean (the
     * daemon honours full only for GC16, which it sends as its big waveform). For the refresh lab and the content-aware
     * scheduler under test (2026-09-24); the app's own screens ask by [UpdateQuality].
     */
    fun requestWave(rect: Rect, wave: Int, full: Boolean = false): Boolean = post(rect, wave, if (full) 1 else 0, textGuard = false)

    /**
     * [requestWave] with the slot's flags byte written as [flags] (its low 8 bits) instead of 0 or 1: bit 0 the
     * flash-clean, the other bits whatever the daemon under test reads (5, full plus bit 2, a confined clean). For the
     * refresh lab only (debug builds); the app's own screens never set a flag but bit 0.
     */
    fun requestWave(rect: Rect, wave: Int, flags: Int): Boolean = post(rect, wave, flags and 0xFF, textGuard = false)

    /** The ring's writer: the main thread and the page picture thread (ReaderActivity.PagePictures) both post, one at a time. */
    private val lock = Any()

    private fun post(rect: Rect, wave: Int, flags: Int, textGuard: Boolean, pic: Bitmap? = null): Boolean = synchronized(lock) {
        val buf = ring ?: return false
        if (rect.isEmpty) return false
        // Nothing while no screen of this app is in front: the daemon is not reading this ring then, and would replay
        // the request as a flash when the app comes back (InFront).
        if (!InFront.any) return false
        // The ring is in panel pixels, the natural (portrait) orientation: Android rotates its image inside the same
        // framebuffer and the daemon never turns a ring rectangle. In landscape the page's screen rectangle
        // (1680 x 1264) arrived as it was, clamped to 1264 x 1264: a flash-clean covered three quarters of the glass,
        // and wouldFlash, which reasons in panel pixels, could not recognize the whole page.
        val rotation = try { display?.rotation ?: Surface.ROTATION_0 } catch (_: Exception) { Surface.ROTATION_0 }
        val pr = toPanel(rect, rotation, panel.first, panel.second)
        val x = pr.left.coerceAtLeast(0)
        val y = pr.top.coerceAtLeast(0)
        val w = (pr.right - x).coerceIn(1, 0xFFFF)
        val h = (pr.bottom - y).coerceIn(1, 0xFFFF)
        if (x > 0xFFFF || y > 0xFFFF) return false
        // A quality partial this big comes back from the daemon as a flash (see wouldFlash). The daemon's own
        // settled repaint of the frame paints it instead, in the app's quality waveform and without the flash:
        // what a page turn from the side buttons has always got (the daemon's page hold swallows its request).
        var wv = wave; var fl = flags
        if (textGuard && wouldFlash(x, y, w, h, panel.first, panel.second)) {
            // with the app's own picture the daemon keeps a whole-page TEXT a partial (it has the page, nothing to paint blind)
            if (!darkPages && pic == null) return false
            // A dark-page turn (2026-09-29: "build it, I'll judge the feel"): ONE update of the page in the
            // dark-mode table, full mode, the kernel's regal path. The settle could not see a turn (one buffer flip):
            // it waited for the daemon's screencap cross-check, about a second, then a GC16 partial that ghosts on
            // black. GLD16 paints changed text as GC16 does, no white swing, and pushes the black that stays. With the
            // stock waveform file the daemon sends it as a plain GC16 partial instead.
            if (darkPages) { wv = WAVE_GLD16; fl = FLAG_FLASH }
        }
        if (pic != null) { if (!writePicture(x, y, w, h, pic)) return post(rect, wave, flags, textGuard); fl = fl or FLAG_PICTURE }
        write(buf, x, y, w, h, wv, fl)
    }

    /**
     * The picture for a request, files/epd_page: a 16-byte header ("EPDP", version 1, then x y w h as u16 in panel pixels),
     * then the rows, RGBA as ARGB_8888 lies in memory and as the daemon's buffer holds them. Written to a temporary file and
     * renamed into place, so the daemon never reads half a picture; the daemon removes the file once it has painted it,
     * so nothing of it is written back to the flash. False when it could not be written (the request then goes without).
     */
    private fun writePicture(x: Int, y: Int, w: Int, h: Int, pic: Bitmap): Boolean = try {
        val tmp = File(dir, "epd_page.tmp"); val out = File(dir, "epd_page")
        val n = PICTURE_HEADER.toLong() + 4L * w * h
        RandomAccessFile(tmp, "rw").use { f ->
            f.setLength(n)
            val m = f.channel.map(FileChannel.MapMode.READ_WRITE, 0, n).order(ByteOrder.LITTLE_ENDIAN)
            m.put(0, 'E'.code.toByte()); m.put(1, 'P'.code.toByte()); m.put(2, 'D'.code.toByte()); m.put(3, 'P'.code.toByte())
            m.putInt(4, 1)
            m.putShort(8, x.toShort()); m.putShort(10, y.toShort()); m.putShort(12, w.toShort()); m.putShort(14, h.toShort())
            m.position(PICTURE_HEADER)
            pic.copyPixelsToBuffer(m)
        }
        tmp.renameTo(out)
    } catch (e: Exception) { Log.w(TAG, "page picture not written: ${e.message}"); false }

    /**
     * A page turn is under way (flag bit 3 on an empty slot): the daemon paints the change it then finds on a dark page
     * as the turn it is, with no clean, and the clean stays this app's own (Auto Clean Screen, every N turns). A daemon
     * that does not know the flag drops an empty slot unread. (2026-10-09: "All I asked was for me to be able to
     * set when a screen cleans ... just have the page turn fix".) Only while a screen of this app is in front.
     */
    override fun turnHint(): Boolean = synchronized(lock) {
        val buf = ring ?: return false
        if (!InFront.any) return false
        write(buf, 0, 0, 0, 0, 0, FLAG_TURN)
    }

    /** One slot, then the head moved past it. */
    private fun write(buf: java.nio.ByteBuffer, x: Int, y: Int, w: Int, h: Int, wv: Int, fl: Int): Boolean {
        try {
            val head = buf.getInt(OFF_HEAD)      // we are the only writer of head
            // RING_SLOTS is a power of two, so masking matches the daemon's unsigned modulo
            // exactly, including once head has wrapped past Int.MAX_VALUE.
            val slot = OFF_SLOTS + (head and (RING_SLOTS - 1)) * SLOT_BYTES
            buf.putShort(slot + 0, x.toShort())
            buf.putShort(slot + 2, y.toShort())
            buf.putShort(slot + 4, w.toShort())
            buf.putShort(slot + 6, h.toShort())
            buf.put(slot + 8, wv.toByte())
            // flag bit 0: a flash-clean; the daemon paints it with its big waveform (DEEP_GC here): CLEAN in the light, FLASH
            buf.put(slot + 9, fl.toByte())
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
            if (!daemonAnswered) main.postDelayed({ checkAnswered() }, 400)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "update request dropped: ${e.message}")
            return false
        }
    }

    /**
     * The daemon writes tail_seen as it drains, and writes it nowhere else. Seeing it reach the
     * head we posted is the only evidence that something is actually reading this file, as opposed
     * to us writing into a ring nobody attached to.
     */
    private fun checkAnswered() {
        val buf = ring ?: return
        try {
            if (buf.getInt(OFF_TAIL_SEEN) == buf.getInt(OFF_HEAD)) {
                daemonAnswered = true
                Log.i(TAG, "display daemon acknowledged the update ring")
            }
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ the writing surface

    private var claimed: Rect? = null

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

    override fun claimWritingSurface(screenRect: Rect) {
        if (screenRect.isEmpty) { releaseWritingSurface(); return }
        if (claimed == screenRect) return
        claimed = Rect(screenRect)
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
     * The file and its map let go (sweep of 2026-09-26: each reading screen left its handle and map open until the garbage
     * collector came). The ring file itself stays as it is: its head and slots are the daemon's to drain, and the next
     * screen maps the same ring (openRing leaves a stamped ring alone). A surface still claimed is given up first, as the
     * screen that claimed it is going (the reader never claims one). Requests after this are not posted.
     */
    override fun close() {
        if (claimed != null) releaseWritingSurface()
        ring = null
        val f = raf; raf = null
        try { f?.close() } catch (e: Exception) { Log.w(TAG, "update ring close failed: ${e.message}") }
    }

    private fun write(r: Rect) {
        try { padRect.writeText("${r.left} ${r.top} ${r.right} ${r.bottom}\n") } catch (e: Exception) { Log.w(TAG, "pad_rect write failed: $e") }
    }

    companion object {
        private const val TAG = "Reader/epd"

        /**
         * The app's pages are dark (Design.setDark sets it with the palette): a clean goes out as the daemon's dark clean
         * ([FLAG_DARK_CLEAN]) instead of the flash (2026-09-26: "a quick clean cycle ... not bright white ... keeps
         * the bg nice and very dark"). Turns are the daemon's settle in either palette, as they were before 2026-09-24.
         */
        @Volatile @JvmStatic var darkPages = false

        const val WAVE_GC16 = 2
        /** The driver's request number for the dark-mode table (GLD16, slot 5 of the modified waveform file). */
        const val WAVE_GLD16 = 6

        /** Flag bit 0: a flash-clean, painted by the daemon with its big waveform (DEEP_GC here). */
        const val FLAG_FLASH = 1
        /**
         * Flag bit 2: the daemon's dark clean of the box (epdbridge.c dark_clean_tick). Every near-black pixel gets one full
         * push toward black with no frame toward white, through three passes the daemon paints and sends itself (the
         * driver's record of the pixel moved to grey, then white, undriven, then driven white to black); the text is never
         * touched. Nothing bright happens. The 24q dark refresh (GLR16NM on every turn) that this replaces was judged by
         * The owner after real use on 2026-09-25 and rolled back; its wave stays out. Sent with the GC16 wave byte and the
         * flash flag off: a daemon that does not know the flag (one rolled back) then paints the old flash, not a wave 1
         * request's whole-page two-tone flush.
         */
        const val FLAG_DARK_CLEAN = 4

        /** Flag bit 3, on an empty slot: a page turn is under way ([turnHint]; epdbridge.c, turn_hint_at). */
        const val FLAG_TURN = 8
        /** Flag bit 4: the request brings the app's own picture of its box in files/epd_page (epdbridge.c, ring_picture). */
        const val FLAG_PICTURE = 16
        /** Flag bit 5, with bit 0: the clean is the panel's reset first (epdbridge.c app_reset), light pages only. */
        const val FLAG_RESET = 32
        /** Flag bit 6: the box is already on screen as meant (a clean of unchanged pictures): sent without waiting for a frame (epdbridge.c, steady). */
        const val FLAG_STEADY = 64
        /** the picture file's header: magic, version, x, y, w, h */
        const val PICTURE_HEADER = 16

        /**
         * The driver's waveform and the flags byte for [q], on dark pages or not. Dark: a [UpdateQuality.CLEAN] is the dark
         * clean; a [UpdateQuality.FLASH] is the white flash whatever the palette; a quality repaint is GC16 partial as in
         * the light (and a whole-page one is left to the daemon's settle, see [wouldFlash]).
         */
        fun waveFor(q: UpdateQuality, dark: Boolean): Pair<Int, Int> = when {
            dark && q == UpdateQuality.CLEAN -> WAVE_GC16 to FLAG_DARK_CLEAN
            // a box turned as a page: the dark turn's update (GLD16, full mode in the daemon), confined to the box
            dark && q == UpdateQuality.TURN -> WAVE_GLD16 to FLAG_FLASH
            dark && q == UpdateQuality.RESET -> WAVE_GC16 to FLAG_DARK_CLEAN
            q == UpdateQuality.RESET -> WAVE_GC16 to (FLAG_FLASH or FLAG_RESET)
            // a whole-page dark TEXT (a turn) becomes one full update in the dark-mode table inside post (2026-09-29)
            else -> q.wave.toInt() to (if (q == UpdateQuality.CLEAN || q == UpdateQuality.FLASH) FLAG_FLASH else 0)
        }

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

        /**
         * True when the daemon would send a GC16 partial over this rectangle in full mode, i.e. as a flash.
         *
         * epdbridge.c ering_quality_tick: `full = qreq_full || (w >= SCREEN_W * 9 / 10 && h >= SCREEN_H * 9 / 10
         * && qreq_wave == WAVE_GC16)`. Flag bit 0 is not needed: any GC16 request covering nine tenths of the
         * panel both ways goes out full. The reader's page is the whole panel, so every TEXT request it made
         * flashed the screen: each tap turn, closing the menu, closing a sheet. A turn from the side buttons did
         * not, only because the daemon's page hold (page_hold_ms) refuses every update for 300 ms after the
         * press and the ring request is dropped after eight refused tries; the settled repaint paints that page.
         * Same arithmetic as the daemon, after the same clamping to the panel.
         */
        fun wouldFlash(x: Int, y: Int, w: Int, h: Int, panelW: Int, panelH: Int): Boolean {
            if (panelW <= 0 || panelH <= 0 || x >= panelW || y >= panelH) return false
            val cw = minOf(x + w, panelW) - x; val ch = minOf(y + h, panelH) - y
            return cw >= panelW * 9 / 10 && ch >= panelH * 9 / 10
        }

        /**
         * [r] in screen pixels at display [rotation] (a Surface.ROTATION_ value) to panel pixels, the natural orientation
         * of a [panelW] x [panelH] panel. ROTATION_90 is the device turned a quarter counter-clockwise: the screen's top
         * edge is the panel's right edge, so screen x runs down the panel and screen y runs from its right edge leftward.
         */
        fun toPanel(r: Rect, rotation: Int, panelW: Int, panelH: Int): Rect = when (rotation) {
            Surface.ROTATION_90 -> Rect(panelW - r.bottom, r.left, panelW - r.top, r.right)
            Surface.ROTATION_180 -> Rect(panelW - r.right, panelH - r.bottom, panelW - r.left, panelH - r.top)
            Surface.ROTATION_270 -> Rect(r.top, panelH - r.right, r.bottom, panelH - r.left)
            else -> Rect(r)
        }
    }
}

/** Waveform numbers the daemon understands. Kept here so no caller has to know them. */
private val UpdateQuality.wave: Byte
    get() = when (this) {
        UpdateQuality.FAST -> 4      // A2, two tone, fastest
        // TEXT was DU (1), two-tone like A2: an erase or an undo repainted in DU kept the residue it
        // was meant to clear. Full grey, partial mode, no flash. Measured 335 ms against DU's 184.
        UpdateQuality.TEXT -> 2      // GC16 partial
        UpdateQuality.CLEAN -> 2     // GC16, with the full-mode flag set above
        UpdateQuality.FLASH -> 2     // the same, whatever the palette
        UpdateQuality.TICK -> 5      // Regal: 23 frames against GC16's 29, no flash; BookedClock's seconds
        UpdateQuality.TURN -> 2      // GC16 partial in the light; the dark-mode table on dark pages (waveFor)
        UpdateQuality.RESET -> 2     // GC16 with the flash flag and bit 5 in the light (waveFor)
    }
