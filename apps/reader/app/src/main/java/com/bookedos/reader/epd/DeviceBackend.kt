// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.epd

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
    fun claimWritingSurface(screenRect: Rect)

    /** Give the surface up. Safe to call when nothing is claimed. */
    fun releaseWritingSurface()

    /**
     * Ask for [rect] (screen coordinates) to be pushed to the panel at [quality].
     *
     * This exists for changes the daemon cannot see coming because no pen was lifted: an erase, an
     * undo, a paste, a page turn. After an ordinary stroke the daemon runs its own settled repaint
     * and calling this as well would only cost a second panel update.
     *
     * Returns true when a request was actually posted. A [UpdateQuality.TEXT] request over nearly
     * the whole panel is not posted (see [EpdBridgeBackend.wouldFlash]): the daemon's settled
     * repaint of the app's frame paints it, without the flash the daemon would add. Nothing is
     * posted while no screen of the app is in front ([InFront]).
     */
    fun requestUpdate(rect: Rect, quality: UpdateQuality): Boolean

    /** A page turn is under way: what the panel shows next is that turn (EpdBridgeBackend.turnHint). False when not told. */
    fun turnHint(): Boolean = false

    /**
     * The screen that made this backend is gone: let go of what it holds open. Nothing is asked of the panel after it.
     * Nothing to let go of by default (PlainBackend, the tests' recorders).
     */
    fun close() {}
}

/**
 * Named for what it is for, not for the waveform number, because the numbers mean nothing at the
 * call site and the right one differs per panel.
 */
enum class UpdateQuality {
    /** Fastest, coarsest. Moving a selection under the finger. */
    FAST,
    /** The normal one. A stroke that has just dried, an erase. */
    TEXT,
    /**
     * Slowest, cleanest, clears residue: the palette's clean. In the light the flash (DU then GC16 over the whole screen).
     * On dark pages the daemon's dark clean instead (EpdBridgeBackend.waveFor, 2026-09-26): every background pixel pushed
     * a full waveform toward black with nothing bright, the text untouched. Residue a partial cannot reach (a dialog's
     * window gone, a toast's fade, the keyboard gone) is reached by either.
     */
    CLEAN,
    /** The white flash whatever the palette: "Flash the screen", offered by name on dark pages beside Clean the screen. */
    FLASH,
    /**
     * A few characters that change by themselves, once a second (the Libby code's countdown): Regal, partial, never a
     * flash. Quicker than TEXT's GC16, which flickers when asked every second.
     */
    TICK,
    /**
     * A box that changed as a page turns (a dialog's text paged by its arrows or the side buttons, the owner 2026-10-16:
     * "leverage how the page turns work"): on dark pages the page turn's own update, the dark-mode table in full mode,
     * over just the box: no white swing and no clean after it. In the light a GC16 partial of the box, as a light turn.
     */
    TURN,
    /**
     * The strongest clean, for a screen arriving from outside the app (the reader launched from the home screen): on light
     * pages the panel's own reset (every pixel black, white, black, white) and then the picture in GC16 full, in the
     * daemon (flag bit 5, epdbridge.c app_reset); on dark pages the dark clean, as [CLEAN]. The owner, 2026-10-17: the home
     * screen still showed, "a bit grayish", under the deep clean.
     */
    RESET,
}

/** Used when there is no daemon. Deliberately empty: Android already draws the app. */
class PlainBackend : DeviceBackend {
    override val fastPathAvailable = false
    override val fastPathConfirmed = false
    override val describe = "Standard Android drawing"
    override fun claimWritingSurface(screenRect: Rect) {}
    override fun releaseWritingSurface() {}
    override fun requestUpdate(rect: Rect, quality: UpdateQuality) = false
}
