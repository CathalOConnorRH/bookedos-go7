// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fixed

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.bookedos.reader.engine.Book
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Comic archives: the sample (testdocs/pages.cbz, three 600 x 800 pages) and archives written here for the ordering and the faults. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CbzBookTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun testdoc(name: String): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) { val f = File(d, "testdocs/$name"); if (f.exists()) return f; d = d.parentFile }
        error("testdocs/$name not found from ${System.getProperty("user.dir")}")
    }

    /** A white [w] x [h] PNG with a black [box], if any. */
    private fun png(w: Int, h: Int, box: RectF? = null): ByteArray {
        val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); bm.eraseColor(Color.WHITE)
        box?.let { Canvas(bm).drawRect(it, Paint().apply { color = Color.BLACK }) }
        return ByteArrayOutputStream().also { bm.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** A zip of [entries]; a name ending in "/" with null bytes is a directory entry. */
    private fun zip(vararg entries: Pair<String, ByteArray?>): File {
        val f = File(tmp.root, "t${System.nanoTime()}.cbz")
        ZipOutputStream(f.outputStream()).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); if (b != null) z.write(b); z.closeEntry() } }
        return f
    }

    private fun Bitmap.dark(x: Int, y: Int) = Ink.isInk(getPixel(x, y))
    private fun Bitmap.anyInk(): Boolean { for (y in 0 until height step 4) for (x in 0 until width step 4) if (dark(x, y)) return true; return false }

    private val square = RectF(100f, 200f, 300f, 500f)

    // ------------------------------------------------------------------ the sample

    @Test fun pagesCbzHasThreePagesOf600x800() {
        val b = CbzBook(testdoc("pages.cbz"))
        assertEquals(3, b.pageCount)
        for (i in 0 until 3) assertEquals(RectF(0f, 0f, 600f, 800f), b.pageSize(i))
        assertEquals(listOf("page1.png", "page2.png", "page3.png"), b.names())
        assertEquals("cbz", b.format); assertFalse(b.isReflowable)
        b.close()
    }

    @Test fun page0RendersInkAtScale1() {
        val bm = CbzBook(testdoc("pages.cbz")).render(0, 1f)
        assertEquals(600, bm.width); assertEquals(800, bm.height)
        assertTrue(bm.anyInk())
    }

    @Test fun halfScaleHalvesTheBitmap() {
        val bm = CbzBook(testdoc("pages.cbz")).render(1, 0.5f)
        assertEquals(300, bm.width); assertEquals(400, bm.height)
        assertTrue(bm.anyInk())
    }

    // ------------------------------------------------------------------ ordering

    @Test fun pagesComeInNaturalOrderWithoutDirectoriesOrOtherFiles() {
        val b = CbzBook(zip("p10.png" to png(8, 8), "p2.png" to png(8, 8), "notes.txt" to "x".toByteArray(), "art/" to null,
            "p1.png" to png(8, 8), "cover.jpg" to png(8, 8), "__MACOSX/._p1.png" to png(8, 8), "art/p3.png" to png(8, 8)))
        assertEquals(listOf("art/p3.png", "cover.jpg", "p1.png", "p2.png", "p10.png"), b.names())
        assertEquals(5, b.pageCount)
    }

    @Test fun naturalOrderComparesNumbersAsNumbers() {
        val sorted = listOf("page10.png", "Page2.png", "page1.png", "page010.png", "x9", "x10", "b", "a").sortedWith(NaturalOrder)
        assertEquals(listOf("a", "b", "page1.png", "Page2.png", "page010.png", "page10.png", "x9", "x10"), sorted)
        assertTrue(NaturalOrder.compare("page2", "page10") < 0)
        assertTrue(NaturalOrder.compare("page10", "page2") > 0)
        assertEquals(0, NaturalOrder.compare("same", "same"))
    }

    // ------------------------------------------------------------------ geometry

    @Test fun aClipRenderMapsPagePointsToPixels() {
        val b = CbzBook(zip("p.png" to png(600, 800, square)))
        val whole = b.render(0, 1f)
        assertFalse(whole.dark(50, 50)); assertTrue(whole.dark(200, 300)); assertFalse(whole.dark(350, 300))
        val clip = b.render(0, 1f, RectF(100f, 200f, 300f, 500f))
        assertEquals(200, clip.width); assertEquals(300, clip.height)
        assertTrue(clip.dark(2, 2)); assertTrue(clip.dark(197, 297))
        val off = b.render(0, 2f, RectF(50f, 150f, 150f, 250f))
        assertEquals(200, off.width); assertFalse(off.dark(50, 50)); assertTrue(off.dark(150, 150))
    }

    @Test fun aSmallScaleUsesASampledDecodeAndStillLandsTheInk() {
        val b = CbzBook(zip("p.png" to png(600, 800, square)))
        assertEquals(4, Pictures.sampleFor(0.25f)); assertEquals(2, Pictures.sampleFor(0.3f)); assertEquals(1, Pictures.sampleFor(1f)); assertEquals(1, Pictures.sampleFor(2f))
        val bm = b.render(0, 0.25f)
        assertEquals(150, bm.width); assertEquals(200, bm.height)
        assertFalse(bm.dark(10, 10)); assertTrue(bm.dark(50, 87))
    }

    @Test fun contentBoxFindsTheSquare() {
        val box = CbzBook(zip("p.png" to png(600, 800, square))).contentBox(0)!!
        val tol = 800f / Ink.SCAN_SIDE + 0.01f
        assertEquals(100f, box.left, tol); assertEquals(200f, box.top, tol); assertEquals(300f, box.right, tol); assertEquals(500f, box.bottom, tol)
    }

    @Test fun aBlankPageHasNoContentBox() = assertNull(CbzBook(zip("p.png" to png(600, 800))).contentBox(0))

    // ------------------------------------------------------------------ faults

    @Test fun aFileThatIsNotAZipIsRefused() {
        val f = File(tmp.root, "text.cbz").apply { writeText("this is not a zip archive") }
        try { CbzBook(f); fail("opened") } catch (e: UnreadableBook) { assertTrue("not a zip" in e.message!!) }
    }

    /** Entry names in the DOS code page (7-Zip and Explorer write them so) are not UTF-8: the archive still opens, in their order (L10). */
    @Test fun namesInALegacyCodePageStillOpen() {
        val f = File(tmp.root, "legacy.cbz")
        ZipOutputStream(f.outputStream(), Charset.forName("IBM437")).use { z ->
            for (n in listOf("P\u00E1gina02.png", "P\u00E1gina01.png")) { z.putNextEntry(ZipEntry(n)); z.write(png(20, 30, RectF(0f, 0f, 20f, 30f))); z.closeEntry() }
        }
        val b = CbzBook(f)
        assertEquals(listOf("P\u00E1gina01.png", "P\u00E1gina02.png"), b.names())
        assertTrue(b.render(0, 1f).dark(10, 10))
        b.close()
    }

    @Test fun aZipWithoutPicturesIsRefused() {
        try { CbzBook(zip("readme.txt" to "hi".toByteArray(), "dir/" to null)); fail("opened") }
        catch (e: UnreadableBook) { assertTrue("no pictures" in e.message!!) }
    }

    @Test fun aCorruptPictureIsAWhitePage() {
        val b = CbzBook(zip("p1.png" to byteArrayOf(1, 2, 3, 4, 5), "p2.png" to png(20, 30, RectF(0f, 0f, 20f, 30f))))
        assertEquals(2, b.pageCount)
        assertEquals(RectF(0f, 0f, 600f, 800f), b.pageSize(0))
        val bm = b.render(0, 1f)
        assertEquals(600, bm.width); assertFalse(bm.anyInk())
        assertNull(b.contentBox(0))
        assertEquals(RectF(0f, 0f, 20f, 30f), b.pageSize(1)); assertTrue(b.render(1, 1f).dark(10, 10))
    }

    @Test fun anAbortBeforeTheRenderLeavesPaper() {
        val b = CbzBook(zip("p.png" to png(600, 800, square)))
        val a = Book.Abort(); a.abort()
        assertFalse(b.render(0, 1f, null, a).anyInk())
        assertTrue(b.render(0, 1f, null, Book.Abort()).anyInk())
    }

    @Test fun tokensAreTheirPages() {
        val b = CbzBook(testdoc("pages.cbz"))
        assertEquals(2L, b.tokenFor(2)); assertEquals(2, b.pageFor(2L)); assertEquals(2, b.pageFor(9L)); assertEquals(0, b.pageFor(-1L))
        assertFalse(b.layout(100, 100, com.bookedos.reader.data.Typography()))
        assertTrue(b.words(0).isEmpty()); assertTrue(b.toc().isEmpty()); assertNull(b.select(0, android.graphics.PointF(), android.graphics.PointF()))
    }
}
