// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fixed

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.bookedos.reader.engine.Book
import java.io.InputStream

/**
 * Pictures (JPEG, PNG, GIF, WebP) through android.graphics.BitmapFactory as its reference documentation describes it:
 * Options.inJustDecodeBounds reads the size without the pixels, Options.inSampleSize decodes at 1/n (rounded down to
 * a power of two) so a page shown small never holds its full pixels, and decodeStream answers null for data it cannot
 * read. One source pixel is one page point. Shared by CbzBook and ImageBook.
 */
internal object Pictures {
    val EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif")

    /** A zip entry (or file) name that is a picture by extension; dot-files (a Mac's resource forks) are not pages. */
    fun isPicture(name: String): Boolean {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        return !base.startsWith(".") && base.substringAfterLast('.', "").lowercase() in EXTENSIONS
    }

    class Size(val width: Int, val height: Int)

    /** The picture's pixel size, or null when it does not open or decode. */
    fun size(open: () -> InputStream?): Size? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try { open()?.use { BitmapFactory.decodeStream(it, null, o) } } catch (_: Exception) { return null }
        return if (o.outWidth > 0 && o.outHeight > 0) Size(o.outWidth, o.outHeight) else null
    }

    /** The largest power of two the decoder may shrink by and still give at least [scale] pixels per point. */
    fun sampleFor(scale: Float): Int {
        if (!scale.isFinite() || scale <= 0f || scale >= 1f) return 1
        var s = 1
        while (s * 2 <= 1f / scale) s *= 2
        return s
    }

    /** The picture at about [scale] pixels per point, or null when it does not decode (a broken page stays white). */
    fun decode(open: () -> InputStream?, scale: Float): Bitmap? {
        val o = BitmapFactory.Options().apply { inSampleSize = sampleFor(scale); inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return try { open()?.use { BitmapFactory.decodeStream(it, null, o) } } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
    }

    /** The picture, [size] source pixels, drawn onto [frame]'s bitmap over white. [abort] is honoured between the steps. */
    fun render(open: () -> InputStream?, size: Size, frame: Frame, abort: Book.Abort?): Bitmap {
        val out = frame.blank()
        if (abort?.aborted == true) return out
        val src = decode(open, frame.scale) ?: return out
        try {
            if (abort?.aborted == true) return out
            // the decoder's shrink is its own rounding of the sample: draw by the ratio of what came back to the source
            val m = frame.matrix
            m.preScale(size.width.toFloat() / src.width, size.height.toFloat() / src.height)
            Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        } finally { src.recycle() }
        return out
    }

    /** The ink box of the picture, by a small decode. See [Ink]. */
    fun contentBox(open: () -> InputStream?, size: Size): android.graphics.RectF? {
        val w = size.width.toFloat(); val h = size.height.toFloat()
        val scale = Ink.scale(w, h)
        val small = render(open, size, Frame.of(w, h, scale, null), null)
        try { return Ink.box(small, scale) } finally { small.recycle() }
    }
}
