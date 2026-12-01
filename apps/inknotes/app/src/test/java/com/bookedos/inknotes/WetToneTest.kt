// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.bookedos.inknotes.epd.EpdBridgeBackend
import com.bookedos.inknotes.ink.StrokeRenderer
import com.bookedos.inknotes.ink.Tool
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** The wet line's darkness the notes app hands the daemon, and the pad_rect line it travels in. */
@RunWith(RobolectricTestRunner::class)
class WetToneTest {
    @After fun pressureBack() { StrokeRenderer.pressureEnabled = true }

    @Test fun grainyBrushesGetTheirDarknessEverythingElseStaysSolid() {
        assertEquals(145 to 145, StrokeRenderer.wetTone(Tool.CHARCOAL))
        assertEquals(143 to 143, StrokeRenderer.wetTone(Tool.PASTEL))
        assertEquals(153 to 153, StrokeRenderer.wetTone(Tool.OILS))
        assertEquals(70 to 255, StrokeRenderer.wetTone(Tool.OPACITY))
        for (t in listOf(Tool.PEN, Tool.FINELINER, Tool.MARKER, Tool.FOUNTAIN, Tool.BRUSH, Tool.CALLIGRAPHY,
                         Tool.INKING, Tool.CARTOONIST, Tool.PENCIL, Tool.SOFT))
            assertEquals("$t", 255 to 255, StrokeRenderer.wetTone(t))
    }

    /** The highlighter is plotted by the daemon since 2026-09-26: dots at the band's darkness, a flat nib five times the pen's. */
    @Test fun highlighterIsDotsAtTheBandsDarkness() {
        assertEquals(90 to 90, StrokeRenderer.wetTone(Tool.HIGHLIGHTER))
        // the daemon keeps (tone * 64 + 127) / 255 cells of its 8x8 tile: 23, the density LiveDither draws for the 0xA5 band
        assertEquals(23, (90 * 64 + 127) / 255)
        assertEquals(23, com.bookedos.inknotes.ink.LiveDither.mask(90 / 255f).count { it })
        assertEquals(8 to false, StrokeRenderer.wetNib(Tool.HIGHLIGHTER, 3f))
    }

    @Test fun opacityWithoutPressureIsItsMiddleTone() {
        StrokeRenderer.pressureEnabled = false
        assertEquals(162 to 162, StrokeRenderer.wetTone(Tool.OPACITY))
    }

    @Test fun padRectCarriesTheToneAfterTheNib() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val f = File(ctx.createDeviceProtectedStorageContext().filesDir, "pad_rect")
        val b = EpdBridgeBackend(ctx)
        b.claimWritingSurface(Rect(10, 20, 300, 400), 4, false, 145, 145)
        assertEquals("10 20 300 400 4 0 145 145 0", f.readText().trim())
        b.claimWritingSurface(Rect(10, 20, 300, 400), 3, true)   // a solid brush: the defaults
        assertEquals("10 20 300 400 3 1 255 255 0", f.readText().trim())
        b.claimWritingSurface(Rect(10, 20, 300, 400), 3, true, whiteInk = true)   // dark notes: field 9, white ink
        assertEquals("10 20 300 400 3 1 255 255 1", f.readText().trim())
        b.releaseWritingSurface()
    }
}
