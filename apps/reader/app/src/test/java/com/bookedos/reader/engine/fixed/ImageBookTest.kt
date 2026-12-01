// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fixed

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** One picture as a book: a 300 x 200 PNG written here with a black box at 60..180 x 40..160. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageBookTest {
    @get:Rule val tmp = TemporaryFolder()

    private val box = RectF(60f, 40f, 180f, 160f)

    private fun picture(name: String = "one.png", drawBox: Boolean = true): File {
        val bm = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888); bm.eraseColor(Color.WHITE)
        if (drawBox) Canvas(bm).drawRect(box, Paint().apply { color = Color.BLACK })
        val f = File(tmp.root, name)
        f.outputStream().use { bm.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f
    }

    private fun Bitmap.dark(x: Int, y: Int) = Ink.isInk(getPixel(x, y))

    @Test fun onePageOfThePicturesSize() {
        val b = ImageBook(picture())
        assertEquals(1, b.pageCount)
        assertEquals(RectF(0f, 0f, 300f, 200f), b.pageSize(0))
        assertEquals(RectF(0f, 0f, 300f, 200f), b.pageSize(7))
        assertEquals("png", b.format); assertFalse(b.isReflowable); assertEquals("", b.author)
        assertEquals(0L, b.tokenFor(5)); assertEquals(0, b.pageFor(5L))
    }

    @Test fun renderAtScale2DoublesThePixels() {
        val bm = ImageBook(picture()).render(0, 2f)
        assertEquals(600, bm.width); assertEquals(400, bm.height)
        assertFalse(bm.dark(100, 60)); assertTrue(bm.dark(130, 90)); assertTrue(bm.dark(350, 310)); assertFalse(bm.dark(380, 340))
        assertEquals(Color.WHITE, bm.getPixel(5, 5))
    }

    @Test fun aClipRenderStartsAtTheClip() {
        val bm = ImageBook(picture()).render(0, 1f, RectF(120f, 100f, 220f, 180f))
        assertEquals(100, bm.width); assertEquals(80, bm.height)
        assertTrue(bm.dark(5, 5)); assertTrue(bm.dark(55, 55)); assertFalse(bm.dark(90, 70))
    }

    @Test fun contentBoxIsTheDrawnBox() {
        val found = ImageBook(picture()).contentBox(0)!!
        val tol = 300f / Ink.SCAN_SIDE + 0.01f
        assertEquals(60f, found.left, tol); assertEquals(40f, found.top, tol); assertEquals(180f, found.right, tol); assertEquals(160f, found.bottom, tol)
        assertNull(ImageBook(picture("blank.png", drawBox = false)).contentBox(0))
    }

    @Test fun aFileThatIsNotAPictureIsRefused() {
        val f = File(tmp.root, "words.jpg").apply { writeText("not a picture") }
        try { ImageBook(f); fail("opened") } catch (e: UnreadableBook) { assertTrue("not a picture" in e.message!!) }
        try { ImageBook(File(tmp.root, "missing.png")); fail("opened") } catch (_: UnreadableBook) {}
    }

    @Test fun inkTellsPaperFromMarks() {
        assertFalse(Ink.isInk(Color.WHITE)); assertFalse(Ink.isInk(0xFFF0F0F0.toInt())); assertFalse(Ink.isInk(0x00000000))
        assertTrue(Ink.isInk(Color.BLACK)); assertTrue(Ink.isInk(0xFF808080.toInt())); assertTrue(Ink.isInk(Color.RED))
    }
}
