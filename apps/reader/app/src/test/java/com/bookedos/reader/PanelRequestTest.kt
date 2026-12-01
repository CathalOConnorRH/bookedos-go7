// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.graphics.Rect
import android.view.Surface
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.epd.EpdBridgeBackend
import com.bookedos.reader.epd.UpdateQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * What the reader puts in the daemon's update ring for a page, at the byte level.
 *
 * The bug this guards: every tap turn flashed the whole screen. The page is the whole panel, the reader asked for a
 * GC16 partial of it, and the daemon sends any GC16 request covering nine tenths of the panel both ways in full
 * mode (epdbridge.c ering_quality_tick). A side-button turn escaped only because the daemon's page hold dropped its
 * request. Now a whole-page TEXT request is not posted at all, and a flash is posted only when one is meant.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PanelRequestTest {

    // the Go 7's panel, as the daemon's SCREEN_W and SCREEN_H
    @Test fun `the daemon's nine tenths rule, on this panel`() {
        assertTrue(EpdBridgeBackend.wouldFlash(0, 0, 1264, 1680, 1264, 1680))       // the reader's page
        assertTrue(EpdBridgeBackend.wouldFlash(0, 84, 1264, 1596, 1264, 1680))      // below the top band: still 95%
        assertTrue(EpdBridgeBackend.wouldFlash(0, 0, 4000, 4000, 1264, 1680))       // clamped to the panel first
        assertFalse(EpdBridgeBackend.wouldFlash(0, 286, 1264, 1394, 1264, 1680))    // the notes app's canvas: 83% tall
        assertTrue(EpdBridgeBackend.wouldFlash(100, 0, 1264, 1680, 1264, 1680))     // clamped to 1164 wide, over 1137
        assertFalse(EpdBridgeBackend.wouldFlash(200, 0, 1264, 1680, 1264, 1680))    // clamped to 1064 wide, under
        assertFalse(EpdBridgeBackend.wouldFlash(0, 0, 1264, 1680, 0, 0))            // no panel size: never
    }

    // The ring is in panel pixels (portrait); a rotated screen's rectangle has to be turned back first.
    @Test fun `screen rectangles in every rotation map back to the panel`() {
        val pw = 1264; val ph = 1680
        // the whole landscape page is the whole panel, whichever way the device was turned
        for (rot in listOf(Surface.ROTATION_90, Surface.ROTATION_270)) {
            assertEquals(Rect(0, 0, pw, ph), EpdBridgeBackend.toPanel(Rect(0, 0, ph, pw), rot, pw, ph))
            assertTrue(EpdBridgeBackend.toPanel(Rect(0, 0, ph, pw), rot, pw, ph).let { EpdBridgeBackend.wouldFlash(it.left, it.top, it.width(), it.height(), pw, ph) })
        }
        assertEquals(Rect(0, 0, pw, ph), EpdBridgeBackend.toPanel(Rect(0, 0, pw, ph), Surface.ROTATION_180, pw, ph))
        assertEquals(Rect(10, 20, 30, 40), EpdBridgeBackend.toPanel(Rect(10, 20, 30, 40), Surface.ROTATION_0, pw, ph))
        // a small box in the screen's top-left corner: device turned a quarter counter-clockwise (90), the screen's top
        // edge is the panel's right edge and its left edge the panel's top; turned clockwise (270), the mirror of that
        assertEquals(Rect(pw - 50, 0, pw, 100), EpdBridgeBackend.toPanel(Rect(0, 0, 100, 50), Surface.ROTATION_90, pw, ph))
        assertEquals(Rect(0, ph - 100, 50, ph), EpdBridgeBackend.toPanel(Rect(0, 0, 100, 50), Surface.ROTATION_270, pw, ph))
        assertEquals(Rect(pw - 100, ph - 50, pw, ph), EpdBridgeBackend.toPanel(Rect(0, 0, 100, 50), Surface.ROTATION_180, pw, ph))
        // before this, the landscape page went out as 1680 x 1264, which the daemon clamps to 1264 x 1264: no flash
        // recognized, and a flash-clean over three quarters of the glass
        assertFalse(EpdBridgeBackend.wouldFlash(0, 0, ph, pw, pw, ph))
    }

    private fun ctx() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun ringFile() = File(ctx().createDeviceProtectedStorageContext().filesDir, "epd_ring")
    private fun head(): Int = RandomAccessFile(ringFile(), "r").use { f ->
        val b = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, 16).order(ByteOrder.LITTLE_ENDIAN); b.getInt(8)
    }
    /** wave and flags of the slot [head] - 1 points at */
    private fun lastSlot(): Pair<Int, Int> = RandomAccessFile(ringFile(), "r").use { f ->
        val b = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, EpdBridgeBackend.RING_BYTES.toLong()).order(ByteOrder.LITTLE_ENDIAN)
        val slot = 16 + ((b.getInt(8) - 1) and 255) * 12
        (b.get(slot + 8).toInt() and 0xFF) to (b.get(slot + 9).toInt() and 0xFF)
    }

    /** The whole screen, as the reader's page is (the window metrics, or the display's when those are empty). */
    private fun whole(): Rect {
        val bounds = ctx().getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val dm = ctx().resources.displayMetrics
        return if (!bounds.isEmpty) Rect(bounds) else Rect(0, 0, dm.widthPixels, dm.heightPixels)
    }

    @Test fun `a whole-page TEXT is left to the daemon's settle, a CLEAN is a flash, a small TEXT a partial`() {
        Robolectric.buildActivity(Activity::class.java).setup()     // a screen of the app in front, as when the reader asks
        val whole = whole()
        assertFalse(whole.isEmpty)
        val backend = EpdBridgeBackend(ctx())
        val h0 = head()

        assertFalse(backend.requestUpdate(whole, UpdateQuality.TEXT))
        assertEquals(h0, head())

        assertTrue(backend.requestUpdate(whole, UpdateQuality.CLEAN))
        assertEquals(h0 + 1, head())
        assertEquals(2 to 1, lastSlot())            // GC16 with flag bit 0: the flash-clean the reader asked for

        assertTrue(backend.requestUpdate(Rect(40, 60, 300, 200), UpdateQuality.TEXT))
        assertEquals(h0 + 2, head())
        assertEquals(2 to 0, lastSlot())            // GC16 partial, no flash asked

        assertTrue(backend.requestUpdate(Rect(500, 300, 760, 380), UpdateQuality.TICK))
        assertEquals(h0 + 3, head())
        assertEquals(5 to 0, lastSlot())            // the countdown's line: Regal partial, flag bit 0 never set
    }

    private fun pageFile() = File(ctx().createDeviceProtectedStorageContext().filesDir, "epd_page")
    private fun pictureHeader(): List<Int> = RandomAccessFile(pageFile(), "r").use { f ->
        val b = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, 16).order(ByteOrder.LITTLE_ENDIAN)
        listOf(b.get(0).toInt(), b.get(1).toInt(), b.get(2).toInt(), b.get(3).toInt(), b.getInt(4), b.getShort(8).toInt(), b.getShort(10).toInt(), b.getShort(12).toInt(), b.getShort(14).toInt())
    }

    // The app's own picture with a request (2026-10-16): the daemon paints it into the panel's buffer instead of taking a
    // screencap, and a whole-page TEXT, left to the settle without one, is posted with it as the partial it is.
    @Test fun `a request with the app's picture writes the page file and posts flag bit 4`() {
        Robolectric.buildActivity(Activity::class.java).setup()
        val whole = whole()
        val backend = EpdBridgeBackend(ctx())
        EpdBridgeBackend.darkPages = false
        val h0 = head()
        val pic = android.graphics.Bitmap.createBitmap(whole.width(), whole.height(), android.graphics.Bitmap.Config.ARGB_8888)

        assertTrue(backend.requestUpdate(whole, UpdateQuality.TEXT, pic))      // the whole page, with its picture: posted
        assertEquals(h0 + 1, head())
        assertEquals(2 to EpdBridgeBackend.FLAG_PICTURE, lastSlot())            // GC16, no flash, the picture flag
        assertTrue(pageFile().exists())
        assertEquals(16L + 4L * whole.width() * whole.height(), pageFile().length())
        assertEquals(listOf('E'.code, 'P'.code, 'D'.code, 'P'.code, 1, whole.left, whole.top, whole.width(), whole.height()), pictureHeader())

        // a picture of the wrong size is not a picture: the plain request, which leaves a whole-page TEXT to the settle
        val small = android.graphics.Bitmap.createBitmap(10, 10, android.graphics.Bitmap.Config.ARGB_8888)
        assertFalse(backend.requestUpdate(whole, UpdateQuality.TEXT, small))
        assertEquals(h0 + 1, head())
        // and so is none
        assertFalse(backend.requestUpdate(whole, UpdateQuality.TEXT, null))
        assertEquals(h0 + 1, head())

        // a small TEXT with its picture: the partial as before, plus the flag
        val box = Rect(40, 60, 300, 200)
        val boxPic = android.graphics.Bitmap.createBitmap(box.width(), box.height(), android.graphics.Bitmap.Config.ARGB_8888)
        assertTrue(backend.requestUpdate(box, UpdateQuality.TEXT, boxPic))
        assertEquals(h0 + 2, head())
        assertEquals(2 to EpdBridgeBackend.FLAG_PICTURE, lastSlot())
        assertEquals(listOf('E'.code, 'P'.code, 'D'.code, 'P'.code, 1, 40, 60, 260, 140), pictureHeader())

        // dark pages: the whole-page turn keeps its own table and flash flag, with the picture flag beside it
        EpdBridgeBackend.darkPages = true
        try {
            assertTrue(backend.requestUpdate(whole, UpdateQuality.TEXT, pic))
            assertEquals(h0 + 3, head())
            assertEquals(6 to (EpdBridgeBackend.FLAG_FLASH or EpdBridgeBackend.FLAG_PICTURE), lastSlot())
        } finally { EpdBridgeBackend.darkPages = false }
        backend.close()
    }

    // Dark pages (rolled back 2026-09-25, replaced 2026-09-26): a CLEAN on dark pages is the daemon's dark clean (DU,
    // FLAG_DARK_CLEAN), not a partial repaint of the page; a quality repaint (TEXT, FAST, TICK) takes the light's own
    // wave, whole-page ones included (the nine-tenths flash rule and the TEXT guard, wouldFlash, apply in both
    // palettes); a FLASH is always the white flash, in either palette.
    @Test fun `on dark pages a CLEAN is the dark clean, a repaint is the light's own wave`() {
        Robolectric.buildActivity(Activity::class.java).setup()
        val whole = whole(); val backend = EpdBridgeBackend(ctx())
        try {
            EpdBridgeBackend.darkPages = true
            val h0 = head()
            // 2026-09-29: a dark-page turn is posted, one full update in the dark-mode table (the settle could not see a
            // turn, one buffer flip, and painted it a second late in a GC16 partial that ghosts on black)
            assertTrue("a whole-page dark repaint is posted: the dark-mode table, full", backend.requestUpdate(whole, UpdateQuality.TEXT))
            assertEquals(h0 + 1, head())
            assertEquals(EpdBridgeBackend.WAVE_GLD16 to EpdBridgeBackend.FLAG_FLASH, lastSlot())
            assertTrue(backend.requestUpdate(whole, UpdateQuality.CLEAN))
            assertEquals("a clean: the GC16 wave byte with the dark-clean flag, no flash flag", EpdBridgeBackend.WAVE_GC16 to EpdBridgeBackend.FLAG_DARK_CLEAN, lastSlot())
            assertTrue(backend.requestUpdate(Rect(40, 60, 300, 200), UpdateQuality.TEXT))
            assertEquals("a small TEXT: GC16 partial, as in the light", 2 to 0, lastSlot())
            assertTrue(backend.requestUpdate(whole, UpdateQuality.FLASH))
            assertEquals("asked for by name: the white flash", 2 to 1, lastSlot())
            assertTrue(backend.requestUpdate(Rect(500, 300, 760, 380), UpdateQuality.TICK))
            assertEquals(5 to 0, lastSlot())
            assertEquals(h0 + 5, head())   // the dark turn is posted now (one more than before 2026-09-29)
            EpdBridgeBackend.darkPages = false
            assertTrue(backend.requestUpdate(whole, UpdateQuality.FLASH))
            assertEquals("the light's flash too", 2 to 1, lastSlot())
            assertTrue(backend.requestUpdate(whole, UpdateQuality.CLEAN))
            assertEquals("the light's own clean: GC16 with the flash flag", 2 to 1, lastSlot())
            assertFalse(backend.requestUpdate(whole, UpdateQuality.TEXT))
        } finally { EpdBridgeBackend.darkPages = false }
    }

    @Test fun `the palette sets the panel's refresh`() {
        try {
            com.bookedos.reader.ui.Design.setDark(true)
            assertTrue(EpdBridgeBackend.darkPages)
            assertEquals(EpdBridgeBackend.WAVE_GC16 to EpdBridgeBackend.FLAG_DARK_CLEAN, EpdBridgeBackend.waveFor(UpdateQuality.CLEAN, EpdBridgeBackend.darkPages))
            com.bookedos.reader.ui.Design.setDark(false)
            assertFalse(EpdBridgeBackend.darkPages)
            assertEquals(2 to 1, EpdBridgeBackend.waveFor(UpdateQuality.CLEAN, EpdBridgeBackend.darkPages))
            assertEquals(2 to 0, EpdBridgeBackend.waveFor(UpdateQuality.TEXT, false))
            assertEquals("a small dark TEXT keeps the light's wave; the whole-page one is post's business", 2 to 0, EpdBridgeBackend.waveFor(UpdateQuality.TEXT, true))
            assertEquals(4 to 0, EpdBridgeBackend.waveFor(UpdateQuality.FAST, true))
            assertEquals("a dialog paged on dark pages: the dark turn's update", EpdBridgeBackend.WAVE_GLD16 to EpdBridgeBackend.FLAG_FLASH, EpdBridgeBackend.waveFor(UpdateQuality.TURN, true))
            assertEquals("in the light a GC16 partial", 2 to 0, EpdBridgeBackend.waveFor(UpdateQuality.TURN, false))
            assertEquals("a launch on light pages: the reset first (bit 5) with the flash", 2 to (EpdBridgeBackend.FLAG_FLASH or EpdBridgeBackend.FLAG_RESET), EpdBridgeBackend.waveFor(UpdateQuality.RESET, false))
            assertEquals("on dark pages the dark clean", EpdBridgeBackend.WAVE_GC16 to EpdBridgeBackend.FLAG_DARK_CLEAN, EpdBridgeBackend.waveFor(UpdateQuality.RESET, true))
            assertEquals("a flash is a flash in either palette", 2 to 1, EpdBridgeBackend.waveFor(UpdateQuality.FLASH, true))
        } finally { com.bookedos.reader.ui.Design.setDark(false) }
    }

    // A request posted while another app (or the lock screen) is in front waited in the ring, and the daemon replayed it
    // as a flash when the app came back. Nothing is posted until a screen of the app is resumed again.
    @Test fun `nothing is posted while no screen of the app is in front`() {
        val ctl = Robolectric.buildActivity(Activity::class.java).setup()
        val backend = EpdBridgeBackend(ctx())
        val h0 = head()
        ctl.pause()                                  // another app, the lock screen: this screen is paused
        assertFalse(backend.requestUpdate(Rect(0, 1340, 1264, 1680), UpdateQuality.CLEAN))
        assertFalse(backend.requestUpdate(Rect(40, 60, 300, 200), UpdateQuality.TEXT))
        assertEquals("the ring is untouched", h0, head())
        ctl.resume()
        assertTrue(backend.requestUpdate(Rect(0, 1340, 1264, 1680), UpdateQuality.CLEAN))
        assertEquals(h0 + 1, head())
        // two screens, one paused as the other comes up (the shelf opening the reader): still in front
        val second = Robolectric.buildActivity(Activity::class.java).setup()
        ctl.pause()
        assertTrue(backend.requestUpdate(Rect(40, 60, 300, 200), UpdateQuality.TEXT))
        second.pause()
        assertFalse(backend.requestUpdate(Rect(40, 60, 300, 200), UpdateQuality.TEXT))
    }
}
