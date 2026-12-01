// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.bookedos.inknotes.ink.LiveDither
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.StrokeBuilder
import com.bookedos.inknotes.ink.StrokeRenderer
import com.bookedos.inknotes.ink.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * On the panel the highlighter's dry stroke is the daemon's wet line: black dots of the 8x8 ordered pattern at the
 * band's darkness, keyed to the screen's pixel grid, at the daemon's nib width. So the lift changes nothing and no
 * pass has to redraw it (2026-09-26: the highlighter "quite delayed"). Exports keep the translucent band.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HighlighterPanelTest {
    private fun stroke(y: Float, width: Float = 3f): Stroke {
        val b = StrokeBuilder(); b.begin(Tool.HIGHLIGHTER, width, 0L)
        for (i in 0..40) b.add(20f + i * 8f, y, 0.5f, i * 10L)
        return b.build(1)!!
    }
    private fun render(s: Stroke, panel: Boolean, ox: Int, oy: Int): Bitmap {
        val bmp = Bitmap.createBitmap(400, 120, Bitmap.Config.ARGB_8888)
        val r = StrokeRenderer().apply { panelDots = panel; panelOriginX = ox; panelOriginY = oy }
        r.draw(Canvas(bmp), s, null, 1f)
        return bmp
    }
    /** the daemon's rule: cell (x & 7, y & 7) of the Bayer tile, in panel coordinates, kept when under 23 of 64 (tone 90) */
    private fun daemonDot(sx: Int, sy: Int) = LiveDither.BAYER8[((sy and 7) shl 3) or (sx and 7)] < (90 * 64 + 127) / 255

    @Test fun onThePanelTheBandIsTheDaemonsDotsOnTheScreenGrid() {
        for ((ox, oy) in listOf(0 to 286, 0 to 235, 5 to 291)) {
            val bmp = render(stroke(60f), panel = true, ox = ox, oy = oy)
            val nib = StrokeRenderer.wetNib(Tool.HIGHLIGHTER, 3f).first   // 8: a 17 px band on the panel
            assertEquals(17f, StrokeRenderer.panelHighlighterWidth(3f), 0f)
            var black = 0; var other = 0; var agree = 0; var n = 0
            for (y in 60 - nib + 2 until 60 + nib - 1) for (x in 40 until 340) {
                val c = bmp.getPixel(x, y)
                if (c == Color.BLACK) black++ else if (c != Color.TRANSPARENT) other++
                if ((c == Color.BLACK) == daemonDot(x + ox, y + oy)) agree++
                n++
            }
            assertEquals("no grey and no shade at $ox,$oy: black dots on transparent only", 0, other)
            assertEquals("every pixel inside the band is the daemon's dot or its gap ($ox,$oy)", n, agree)
            val share = black.toFloat() / n
            assertTrue("23 of 64 cells black, got $share", share > 0.33f && share < 0.39f)
        }
    }

    @Test fun offThePanelTheBandIsTranslucentAsBefore() {
        val bmp = render(stroke(60f), panel = false, ox = 0, oy = 0)
        var black = 0; var translucent = 0
        for (y in 55..65) for (x in 40 until 340) { val c = bmp.getPixel(x, y); if (c == Color.BLACK) black++ else if (Color.alpha(c) in 60..120) translucent++ }
        assertEquals("exports keep the alpha-90 band", 0, black)
        assertTrue(translucent > 3000)
    }

    @Test fun overlappingStrokesLandOnTheSameDotsAndTheDryStrokeNeedsNoPass() {
        val a = render(stroke(60f), panel = true, ox = 0, oy = 286)
        val both = Bitmap.createBitmap(400, 120, Bitmap.Config.ARGB_8888)
        val r = StrokeRenderer().apply { panelDots = true; panelOriginY = 286 }
        r.draw(Canvas(both), stroke(60f), null, 1f); r.draw(Canvas(both), stroke(62f), null, 1f)
        var extra = 0
        for (y in 54..66) for (x in 40 until 340) if (both.getPixel(x, y) == Color.BLACK && a.getPixel(x, y) != Color.BLACK && a.getPixel(x, y + 0) != Color.BLACK) extra += if (daemonDot(x, y + 286)) 0 else 1
        assertEquals("a second stroke over the first adds no dot off the grid", 0, extra)
        assertFalse("nothing to redraw at the lift", StrokeRenderer.dryDiffers(Tool.HIGHLIGHTER))
        assertTrue(StrokeRenderer.dryDiffers(Tool.PASTEL))
        assertFalse(StrokeRenderer.dryDiffers(Tool.PEN))
    }
}
