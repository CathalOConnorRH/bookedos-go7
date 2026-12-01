// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.bookedos.inknotes.ink.TextBox
import com.bookedos.inknotes.ink.TextRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Each text box is drawn in its own type, whatever other boxes are on the page (sweep of 2026-10-01).
 *
 * A box's layout is built once and kept. All the layouts were built with one shared paint, and a layout draws with
 * the paint it was built with as that paint is NOW: laying out a second box of another size, family or weight
 * changed how the first was drawn from then on (its words at the second box's size on the first box's lines).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextBoxOwnTypeTest {

    private fun render(box: TextBox): Bitmap {
        val bmp = Bitmap.createBitmap(700, 260, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.WHITE)
        TextRenderer.draw(c, box, null)
        return bmp
    }

    private fun ink(b: Bitmap): Int { val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); return px.count { it != Color.WHITE } }

    @Test fun `a box is drawn in its own type after another box has been laid out`() {
        val small = TextBox(1L, 10f, 10f, 600f, "small words on a line", 24f)
        val alone = render(small)
        assertTrue("the box draws something", ink(alone) > 100)
        val big = TextBox(2L, 10f, 10f, 600f, "BIG", 54f, font = 1, bold = true)
        big.bounds()   // the second box is laid out, as drawing the page does
        val after = render(small)
        assertEquals("the same ink as before the other box existed", ink(alone), ink(after))
        assertTrue("and the same picture", alone.sameAs(after))
    }

    @Test fun `each box keeps the size it was given`() {
        val small = TextBox(1L, 0f, 0f, 600f, "words", 24f)
        val big = TextBox(2L, 0f, 0f, 600f, "words", 54f)
        small.bounds(); big.bounds()
        assertEquals(24f, small.layout.paint.textSize, 0.01f)
        assertEquals(54f, big.layout.paint.textSize, 0.01f)
    }
}
