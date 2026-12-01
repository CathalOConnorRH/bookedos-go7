// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.epd

import android.graphics.Bitmap
import android.graphics.Rect

/**
 * What the app needs from the screen, stated without reference to how it is achieved.
 *
 * There are two implementations. [EpdBridgeBackend] talks to the root daemon and gets ink on the
 * panel in about 100 ms. [PlainBackend] does nothing at all and lets Android composite normally,
 * which is what runs when the daemon is absent, when the rectangle is refused, or when the device
 * is not this one. Every caller has to work with either, so nothing above this interface may
 * assume the fast path exists.
 */
interface DeviceBackend {

    /** True when the daemon is present and this process has a channel to it. Cheap, cached. */
    val fastPathAvailable: Boolean

    /**
     * True only once the daemon has actually answered.
     *
     * The difference matters. [fastPathAvailable] says the binary is installed and the ring is
     * mapped, which is what decides whether to bother claiming a surface. It does NOT prove
     * anything is running: the service could be stopped, or attached to a different app. Only
     * suppress the app's own live drawing on THIS, because being wrong about it means the pen
     * leaves no mark at all, which is the worst failure this app has.
     */
    val fastPathConfirmed: Boolean

    /** A word for the UI. Never a promise about latency, just what is actually in use. */
    val describe: String

    /**
     * Claim [screenRect] as a writing surface, in SCREEN coordinates. While it is claimed the
     * daemon paints raw pen input inside it directly, so the app must not paint the wet stroke
     * itself or the same ink lands twice.
     *
     * Must be called again whenever the rectangle moves, and [releaseWritingSurface] must be
     * called the instant it stops being on screen.
     */
    fun claimWritingSurface(screenRect: Rect, nibPx: Int = 3, pressure: Boolean = true, toneLo: Int = 255, toneHi: Int = 255, whiteInk: Boolean = false)

    /** Give the surface up. Safe to call when nothing is claimed. */
    fun releaseWritingSurface()

    /**
     * Ask for [rect] (screen coordinates) to be pushed to the panel at [quality].
     *
     * This exists for changes the daemon cannot see coming because no pen was lifted: an erase, an
     * undo, a paste, a page turn. After an ordinary stroke the daemon runs its own settled repaint
     * and calling this as well would only cost a second panel update.
     */
    fun requestUpdate(rect: Rect, quality: UpdateQuality)

    /**
     * The finished stroke over [rect] (screen coordinates), with [picture], exactly the pixels this view shows there (the
     * rectangle's size): the daemon paints it in and runs the dry pass about 0.1 s after the lift instead of waiting for a
     * frame and 0.3 s (epdbridge.c dry_pic). Without a picture, or where it cannot be written, an ordinary DRY.
     */
    fun requestDry(rect: Rect, picture: Bitmap?) = requestUpdate(rect, UpdateQuality.DRY)

    /**
     * [requestUpdate] with [picture], exactly the pixels this view shows over [rect]: the daemon paints it in and sends at
     * once (epdbridge.c ring_picture) instead of waiting up to 1.5 s for the plane to change, which it never did when the
     * app had drawn the change before asking (an undo went out 1.5 s late, 2026-11-14).
     */
    fun requestUpdate(rect: Rect, quality: UpdateQuality, picture: Bitmap?) = requestUpdate(rect, quality)
}

/**
 * The palette the screens are drawn in, for the panel side: on black pages (Dark theme) every clean is the daemon's dark
 * clean, not a flash that ends on the light table (white ghosts of the text on black). Set by Design.setDark.
 */
object Palette { @Volatile var dark = false }

/**
 * Named for what it is for, not for the waveform number, because the numbers mean nothing at the
 * call site and the right one differs per panel.
 */
enum class UpdateQuality {
    /** Fastest, coarsest. Moving a selection under the finger. */
    FAST,
    /** The normal one. A stroke that has just dried, an erase. */
    TEXT,
    /** Slowest, cleanest, clears residue. A page turn, a template change, closing a note. */
    CLEAN,
    /**
     * [CLEAN] for an erase or a lasso delete: the daemon follows it with one full-mode pass over the first partial that
     * lands on the box within 3 s, for what the clean missed while the plane buffer lagged the frame (the erased ink's
     * outline, the owner 2026-09-26). Only these: on a page-open clean that follow-up was a whole-page full-mode pass.
     */
    SCRUB,
    /**
     * The real stroke has just been drawn over the daemon's wet line and looks different from it:
     * a fountain nib, a pencil's grain, a blurred round. The daemon runs its pen-up cleanup of that
     * box now (a moment after the pen lifts) instead of after a long pause in writing, which is
     * the only time a plain pen needs it. Never for a brush whose wet line is already the dry one.
     */
    DRY,
    /**
     * The strongest clean, for the library coming back from a note (2026-10-17: "still minor retention of the
     * note"): the panel's own reset first (every pixel black, white, black, white), then the picture in GC16 full, in the
     * daemon (flag bit 5, epdbridge.c app_reset and app_second).
     */
    RESET
}

/** Used when there is no daemon. Deliberately empty: Android already draws the app. */
class PlainBackend : DeviceBackend {
    override val fastPathAvailable = false
    override val fastPathConfirmed = false
    override val describe = "Standard Android drawing"
    override fun claimWritingSurface(screenRect: Rect, nibPx: Int, pressure: Boolean, toneLo: Int, toneHi: Int, whiteInk: Boolean) {}
    override fun releaseWritingSurface() {}
    override fun requestUpdate(rect: Rect, quality: UpdateQuality) {}
}
