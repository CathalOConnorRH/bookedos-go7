// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fixed

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import com.bookedos.reader.engine.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/**
 * PdfBook's geometry (clip and scale matrix, ink scan, aborts, refusals) on a stand-in for the renderer: Robolectric's
 * native graphics carry Bitmap and Canvas but no PdfRenderer (its JNI is not in the runtime library), so the real
 * renderer is verified on the device. The header check that refuses testdocs/notabook.pdf runs for real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfBookTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun testdoc(name: String): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) { val f = File(d, "testdocs/$name"); if (f.exists()) return f; d = d.parentFile }
        error("testdocs/$name not found from ${System.getProperty("user.dir")}")
    }

    /** Fifteen US Letter pages, each with one black square at [ink] in page points (none: blank pages). */
    private class FakePages(val ink: RectF? = RectF(100f, 100f, 200f, 200f), val refuse: Boolean = false) : PdfPages {
        var draws = 0; var closed = false
        override val count = 15
        override fun size(index: Int) = RectF(0f, 0f, 612f, 792f)
        override fun draw(index: Int, into: Bitmap, matrix: Matrix) {
            draws++
            if (refuse) throw IllegalStateException("broken page")
            val c = Canvas(into); c.concat(matrix)
            ink?.let { c.drawRect(it, Paint().apply { color = Color.BLACK }) }
        }
        override fun close() { closed = true }
    }

    private fun open(pages: PdfPages = FakePages()) = PdfBook(File(tmp.root, "fake.pdf"), pages)
    private fun Bitmap.dark(x: Int, y: Int) = Ink.isInk(getPixel(x, y))

    @Test fun notabookIsRefusedReadably() {
        try { PdfBook(testdoc("notabook.pdf")); fail("opened") }
        catch (e: UnreadableBook) { assertTrue(e.message!!, "not a PDF" in e.message!!) }
    }

    @Test fun aMissingFileIsRefused() {
        try { PdfBook(File(tmp.root, "gone.pdf")); fail("opened") } catch (e: UnreadableBook) { assertTrue("no such file" in e.message!!) }
    }

    @Test fun attentionPdfPassesTheHeaderCheck() = assertTrue(RendererPages.looksLikePdf(testdoc("attention.pdf")))

    /**
     * The real renderer on the sample: on the device it opens 15 pages; under Robolectric 4.14 (SDK 35) PdfRenderer's
     * constructor throws NoSuchMethodError for java.io.FileDescriptor.getOwnerId$(), a libcore method the desktop JDK
     * lacks, and that must surface as the readable refusal, never as a crash. Either outcome passes; a Robolectric
     * that gains the renderer will take the first branch.
     */
    @Test fun theRealRendererOpensOrIsRefusedReadably() {
        val opened = try { PdfBook(testdoc("attention.pdf")) } catch (e: UnreadableBook) { assertTrue(e.message!!, "no PDF renderer" in e.message!!); return }
        try { assertEquals(15, opened.pageCount); assertEquals(RectF(0f, 0f, 612f, 792f), opened.pageSize(0)) } finally { opened.close() }
    }

    @Test fun countAndSizesComeFromThePages() {
        val b = open()
        assertEquals(15, b.pageCount)
        assertEquals(RectF(0f, 0f, 612f, 792f), b.pageSize(0))
        assertEquals(RectF(0f, 0f, 612f, 792f), b.pageSize(99))
        assertEquals("pdf", b.format); assertFalse(b.isReflowable); assertEquals("", b.title)
    }

    @Test fun aWholePageRenderIsThePageAtScale() {
        val bm = open().render(3, 2f)
        assertEquals(1224, bm.width); assertEquals(1584, bm.height)
        assertFalse(bm.dark(150, 150)); assertTrue(bm.dark(250, 250)); assertTrue(bm.dark(390, 390)); assertFalse(bm.dark(450, 450))
        assertEquals(Color.WHITE, bm.getPixel(10, 10))
    }

    @Test fun aClipRenderPutsTheClipOriginAtPixelZero() {
        val b = open()
        val whole = b.render(0, 1f, RectF(100f, 100f, 200f, 200f))
        assertEquals(100, whole.width); assertEquals(100, whole.height)
        assertTrue(whole.dark(1, 1)); assertTrue(whole.dark(98, 98))
        val half = b.render(0, 1f, RectF(50f, 50f, 150f, 150f))
        assertFalse(half.dark(10, 10)); assertTrue(half.dark(90, 90))
        val zoomed = b.render(0, 3f, RectF(50f, 50f, 150f, 150f))
        assertEquals(300, zoomed.width); assertFalse(zoomed.dark(140, 140)); assertTrue(zoomed.dark(160, 160))
    }

    @Test fun frameMapsPagePointsToPixels() {
        val f = Frame.of(612f, 792f, 2f, null)
        assertEquals(1224, f.width); assertEquals(1584, f.height)
        val p = floatArrayOf(100f, 100f); f.matrix.mapPoints(p); assertEquals(200f, p[0]); assertEquals(200f, p[1])
        val c = Frame.of(612f, 792f, 3f, RectF(50f, 50f, 150f, 150f))
        assertEquals(300, c.width); assertEquals(300, c.height)
        val q = floatArrayOf(50f, 50f, 150f, 150f); c.matrix.mapPoints(q)
        assertEquals(listOf(0f, 0f, 300f, 300f), q.toList())
        // nonsense scale and an empty clip fall back to the whole page at 1:1 rather than a zero-size bitmap
        val z = Frame.of(612f, 792f, 0f, RectF(10f, 10f, 10f, 10f)); assertEquals(612, z.width); assertEquals(792, z.height)
    }

    @Test fun contentBoxFindsTheInkWithinAScanPixel() {
        val box = open().contentBox(0)!!
        val tol = 792f / Ink.SCAN_SIDE + 0.01f
        assertEquals(100f, box.left, tol); assertEquals(100f, box.top, tol); assertEquals(200f, box.right, tol); assertEquals(200f, box.bottom, tol)
    }

    @Test fun aBlankPageHasNoContentBox() = assertNull(open(FakePages(ink = null)).contentBox(0))

    @Test fun anAbortBeforeTheDrawSkipsIt() {
        val pages = FakePages(); val b = open(pages)
        val a = Book.Abort(); a.abort()
        val bm = b.render(0, 1f, null, a)
        assertEquals(0, pages.draws); assertTrue(a.aborted)
        assertEquals(Color.WHITE, bm.getPixel(150, 150))
        // and one that has not been aborted draws
        assertTrue(b.render(0, 1f, null, Book.Abort()).dark(150, 150)); assertEquals(1, pages.draws)
    }

    @Test fun aPageTheRendererRefusesStaysWhite() {
        val b = open(FakePages(refuse = true))
        assertEquals(Color.WHITE, b.render(0, 1f).getPixel(150, 150))
        assertNull(b.contentBox(0))
    }

    @Test fun closeClosesThePages() { val p = FakePages(); open(p).close(); assertTrue(p.closed) }

    @Test fun tokensAreTheirPages() {
        val b = open()
        assertEquals(3L, b.tokenFor(3)); assertEquals(3, b.pageFor(3L)); assertEquals(14, b.pageFor(99L)); assertEquals(0, b.pageFor(-5L))
        assertFalse(b.layout(1000, 1000, com.bookedos.reader.data.Typography()))
        assertTrue(b.words(0).isEmpty()); assertEquals("", b.text(0)); assertTrue(b.search(0, "the").isEmpty())
        assertTrue(b.toc().isEmpty()); assertTrue(b.links(0).isEmpty()); assertNotNull(b.pageSize(0))
    }
}
