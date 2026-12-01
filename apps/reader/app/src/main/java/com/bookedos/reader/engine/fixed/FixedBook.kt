// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fixed

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.Book
import java.io.File

/**
 * What the fixed-page formats (PDF, CBZ, a single picture) share: a page is a picture of a known size in points, a
 * position token is the page index, and no layout ever changes anything. Written from first principles on Android's
 * own graphics classes (android.graphics.Bitmap, Canvas and Matrix, as their reference documentation describes them).
 *
 * The text calls (words, select, text, search, links, toc) answer empty here: pictures have no text, and a text layer
 * for PDF is phase 2 (see PdfBook).
 */

/** A file this format cannot read: not a PDF, not a zip, no picture inside, a picture that does not decode. */
class UnreadableBook(message: String, cause: Throwable? = null) : Exception(message, cause)

abstract class FixedBook(file: File) : Book {
    override val path: String = file.absolutePath
    override val format: String = file.extension.lowercase()
    override val isReflowable: Boolean get() = false
    /** The reader takes the file name for these. */
    override val title: String get() = ""
    override val author: String get() = ""
    /** The panel's density, set by the reader; renders take their scale explicitly, so this is kept for its callers. */
    override var pixelsPerPoint: Float = 340f / 72f

    override fun layout(widthPx: Int, heightPx: Int, t: Typography): Boolean = false
    override fun tokenFor(page: Int): Long = clamp(page).toLong()
    override fun pageFor(token: Long): Int = if (token < 0) 0 else clamp(token.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())

    override fun words(page: Int): List<Book.Word> = emptyList()
    override fun select(page: Int, a: PointF, b: PointF): Book.Selection? = null
    override fun text(page: Int): String = ""
    override fun search(page: Int, needle: String): List<RectF> = emptyList()
    override fun toc(): List<Book.TocEntry> = emptyList()
    override fun links(page: Int): List<Book.LinkHit> = emptyList()

    protected fun clamp(page: Int): Int = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
}

/**
 * The bitmap a render fills and the transform that puts the page on it: page point (x, y) lands on pixel
 * ((x - clip.left) * scale, (y - clip.top) * scale), so a clip of the whole page starts at its top-left corner and a
 * clip of a zoomed corner starts at that corner. Pure, so the geometry is tested without a renderer.
 */
internal class Frame(val width: Int, val height: Int, val clip: RectF, val scale: Float) {
    val matrix: Matrix get() = Matrix().apply { setScale(scale, scale); postTranslate(-clip.left * scale, -clip.top * scale) }

    /** A white, opaque bitmap of this frame's size: every render starts from paper. */
    fun blank(): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(WHITE) }

    companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        /** A side longer than this is cut: a render that large would take the app's memory before it could be shown. */
        const val MAX_SIDE = 8192

        fun of(pageWidth: Float, pageHeight: Float, scale: Float, clip: RectF?): Frame {
            val s = if (scale.isFinite() && scale > 0f) scale else 1f
            val c = if (clip != null && clip.width() > 0f && clip.height() > 0f) RectF(clip) else RectF(0f, 0f, pageWidth, pageHeight)
            val w = (c.width() * s + 0.5f).toInt().coerceIn(1, MAX_SIDE)
            val h = (c.height() * s + 0.5f).toInt().coerceIn(1, MAX_SIDE)
            return Frame(w, h, c, s)
        }
    }
}

/** Where the ink is on a small render: every pixel darker than near-white, mapped back to page points. */
internal object Ink {
    /** Long side of the scan render, in pixels: enough to find the margins, cheap enough to do for every page. */
    const val SCAN_SIDE = 200
    /** Anti-aliased edges and JPEG noise sit just under 255; only clearly darker pixels count as ink. */
    const val NEAR_WHITE = 235

    fun scale(pageWidth: Float, pageHeight: Float): Float = SCAN_SIDE / maxOf(pageWidth, pageHeight, 1f)

    /** Mostly transparent pixels read as the paper behind them. */
    fun isInk(argb: Int): Boolean {
        if ((argb ushr 24) < 128) return false
        val r = (argb shr 16) and 0xff; val g = (argb shr 8) and 0xff; val b = argb and 0xff
        return (r * 299 + g * 587 + b * 114) / 1000 < NEAR_WHITE
    }

    /** The box of the ink on [bitmap], a render of the whole page at [scale] pixels per point, in page points; null when blank. */
    fun box(bitmap: Bitmap, scale: Float): RectF? {
        val w = bitmap.width; val h = bitmap.height
        if (w < 1 || h < 1 || scale <= 0f) return null
        val row = IntArray(w)
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) if (isInk(row[x])) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        }
        return if (x1 < 0) null else RectF(x0 / scale, y0 / scale, (x1 + 1) / scale, (y1 + 1) / scale)
    }
}
