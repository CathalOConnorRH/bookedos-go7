// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.StrokeRenderer
import com.bookedos.inknotes.ink.Tool
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * A stroke's inked bounds hold every pixel the renderer draws for it, whatever the brush (sweep of 2026-10-01).
 *
 * The bounds are what the panel is asked to repaint when a stroke is erased or undone, and what a lasso measures.
 * They were grown by the pen's widest line (1.8 nibs across) for every brush, from before there were brushes: the
 * highlighter is 5 nibs across, the brush up to 3.35, and an erased or undone stroke of those left its edges outside
 * the box the panel was asked to clean.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkedBoundsTest {

    /** A stroke across the page and back up, pressed as hard as the pen reports. */
    private fun stroke(tool: Tool, width: Float): Stroke {
        val n = 40
        val pts = FloatArray(n * Stroke.STRIDE)
        for (i in 0 until n) {
            pts[i * 4] = 150f + i * 6f
            pts[i * 4 + 1] = 150f + (if (i < n / 2) i * 3f else (n - i) * 5f)
            pts[i * 4 + 2] = 1f
            pts[i * 4 + 3] = i * 20f      // slow enough that a brush is not thinned by speed
        }
        return Stroke.of(1L, tool, width, pts)
    }

    private fun inkOutside(tool: Tool, width: Float, panelDots: Boolean): Pair<Int, String> {
        val s = stroke(tool, width)
        val bmp = Bitmap.createBitmap(600, 500, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.WHITE)
        StrokeRenderer().apply { this.panelDots = panelDots }.draw(c, s, null, 1f)
        val b = s.inkedBounds()
        val px = IntArray(600 * 500); bmp.getPixels(px, 0, 600, 0, 0, 600, 500)
        var outside = 0; var l = 600; var t = 500; var r = -1; var bt = -1
        for (y in 0 until 500) for (x in 0 until 600) if (px[y * 600 + x] != Color.WHITE) {
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > bt) bt = y
            if (x + 1 <= b.left || x >= b.right || y + 1 <= b.top || y >= b.bottom) outside++
        }
        return outside to "ink $l,$t..$r,$bt, bounds ${b.left},${b.top}..${b.right},${b.bottom}"
    }

    @Test fun `the bounds hold all the ink of every brush`() {
        StrokeRenderer.pressureEnabled = true
        val wrong = ArrayList<String>()
        for (tool in Tool.entries) for (w in floatArrayOf(2f, 3f, 5f, 8f)) for (dots in listOf(false, true)) {
            val (outside, where) = inkOutside(tool, w, dots)
            if (outside > 0) wrong.add("$tool nib $w${if (dots) " (panel)" else ""}: $outside px outside ($where)")
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }
}
