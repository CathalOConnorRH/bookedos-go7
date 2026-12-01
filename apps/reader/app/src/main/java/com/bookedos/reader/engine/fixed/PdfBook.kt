// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fixed

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.bookedos.reader.engine.Book
import java.io.Closeable
import java.io.File

/**
 * A PDF through Android's own renderer, android.graphics.pdf.PdfRenderer, as its reference documentation describes
 * it: opened on a seekable, read-only ParcelFileDescriptor; pages opened one at a time (the open page must be closed
 * before another is opened), each with a width and height in points (1/72 inch); Page.render draws onto an ARGB_8888
 * bitmap through an optional transform from page points to bitmap pixels (null fits the page to the bitmap), over
 * whatever the bitmap already holds; RENDER_MODE_FOR_DISPLAY; and none of it is thread-safe, so every call here runs
 * under one lock. The file itself is checked first for the header the PDF specification (ISO 32000-1, 7.5.2) requires,
 * "%PDF-" within the first kilobyte, so anything but a PDF is refused readably before the renderer sees it.
 *
 * PDF text (words, select, search, links, contents) is PHASE 2: this Android has only the classic page renderer, and
 * a text layer of our own (content streams, fonts, encodings) is the next project. Until then those calls answer
 * empty (FixedBook), as they always did for scanned PDFs.
 */
class PdfBook internal constructor(file: File, private val pages: PdfPages) : FixedBook(file) {

    constructor(file: File) : this(file, RendererPages.open(file))

    private val lock = Any()
    override val pageCount: Int = pages.count
    private val sizes = arrayOfNulls<RectF>(pageCount.coerceAtLeast(0))

    /** A page the renderer cannot measure is given a US Letter sheet, so the reader has something to show. */
    private fun sizeOf(i: Int): RectF {
        if (i !in sizes.indices) return RectF(0f, 0f, 612f, 792f)
        sizes[i]?.let { return it }
        val s = try { pages.size(i) } catch (_: Exception) { null }
        val ok = if (s != null && s.width() > 0f && s.height() > 0f) s else RectF(0f, 0f, 612f, 792f)
        sizes[i] = ok
        return ok
    }

    override fun pageSize(page: Int): RectF = synchronized(lock) { RectF(sizeOf(clamp(page))) }

    override fun render(page: Int, scale: Float, clip: RectF?, abort: Book.Abort?): Bitmap = synchronized(lock) {
        val i = clamp(page); val s = sizeOf(i)
        val frame = Frame.of(s.width(), s.height(), scale, clip)
        val out = frame.blank()
        // the renderer's draw cannot be stopped midway: an abort that arrives first skips it, and the bitmap says so
        abort?.bind { }
        try {
            if (abort?.aborted == true) return out
            if (i in sizes.indices) try { pages.draw(i, out, frame.matrix) } catch (_: Exception) { /* a page the renderer refuses stays white */ }
        } finally { abort?.bind(null) }
        out
    }

    override fun contentBox(page: Int): RectF? = synchronized(lock) {
        val i = clamp(page); val s = sizeOf(i)
        if (i !in sizes.indices) return null
        val scale = Ink.scale(s.width(), s.height())
        val small = Frame.of(s.width(), s.height(), scale, null).blank()
        try {
            pages.draw(i, small, Matrix().apply { setScale(scale, scale) })
            Ink.box(small, scale)
        } catch (_: Exception) { null } finally { small.recycle() }
    }

    override fun close() = synchronized(lock) { try { pages.close() } catch (_: Exception) {} }
}

/**
 * The pages a PdfBook draws from: the renderer on the device, a stand-in in the JVM tests (Robolectric's native
 * graphics carry Bitmap and Canvas but no PdfRenderer). Every call is made under the book's lock.
 */
internal interface PdfPages : Closeable {
    val count: Int
    /** [index]'s size in points. */
    fun size(index: Int): RectF
    /** [index] drawn onto [into] through [matrix] (page points to bitmap pixels), over what is already there. */
    fun draw(index: Int, into: Bitmap, matrix: Matrix)
}

/** PdfRenderer behind [PdfPages]: one page open at a time, reopened only when another index is asked for. */
internal class RendererPages private constructor(private val fd: ParcelFileDescriptor, private val renderer: PdfRenderer) : PdfPages {
    private var open: PdfRenderer.Page? = null
    private var openIndex = -1

    override val count: Int get() = renderer.pageCount

    private fun page(index: Int): PdfRenderer.Page {
        open?.let { if (openIndex == index) return it; it.close() }
        open = null; openIndex = -1
        return renderer.openPage(index).also { open = it; openIndex = index }
    }

    override fun size(index: Int): RectF { val p = page(index); return RectF(0f, 0f, p.width.toFloat(), p.height.toFloat()) }

    override fun draw(index: Int, into: Bitmap, matrix: Matrix) =
        page(index).render(into, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

    override fun close() {
        try { open?.close() } catch (_: Exception) {}
        open = null
        try { renderer.close() } catch (_: Exception) {}
        try { fd.close() } catch (_: Exception) {}
    }

    companion object {
        /** How far in the header may sit: the specification asks for the first line, and viewers accept a kilobyte of junk before it. */
        private const val HEADER_WINDOW = 1024

        fun looksLikePdf(file: File): Boolean = try {
            val head = ByteArray(HEADER_WINDOW)
            val n = file.inputStream().use { it.read(head) }
            n > 0 && String(head, 0, n, Charsets.ISO_8859_1).contains("%PDF-")
        } catch (_: Exception) { false }

        fun open(file: File): RendererPages {
            if (!file.isFile) throw UnreadableBook("${file.name}: no such file")
            if (!looksLikePdf(file)) throw UnreadableBook("${file.name} is not a PDF (no %PDF header in its first kilobyte)")
            val fd = try { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }
                catch (e: Exception) { throw UnreadableBook("${file.name} cannot be opened for reading", e) }
            // IOException for a damaged file, SecurityException for a password, a link error where the renderer is absent
            val renderer = try { PdfRenderer(fd) }
                catch (e: Exception) { try { fd.close() } catch (_: Exception) {}; throw UnreadableBook("${file.name} is not a PDF this device can open: ${e.message}", e) }
                catch (e: LinkageError) { try { fd.close() } catch (_: Exception) {}; throw UnreadableBook("${file.name}: no PDF renderer on this system", e) }
            return RendererPages(fd, renderer)
        }
    }
}
