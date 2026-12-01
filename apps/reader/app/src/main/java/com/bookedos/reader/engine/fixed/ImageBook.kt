// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fixed

import android.graphics.Bitmap
import android.graphics.RectF
import com.bookedos.reader.engine.Book
import java.io.File
import java.io.InputStream

/**
 * One picture (JPEG or PNG) as a one-page book: its pixels are its points. Decoded through Pictures, so a large photo
 * shown small is read at a fraction of its size.
 */
class ImageBook(private val file: File) : FixedBook(file) {

    private val lock = Any()
    private val size: Pictures.Size = Pictures.size { open() } ?: throw UnreadableBook("${file.name} is not a picture this device can decode")

    private fun open(): InputStream? = try { file.inputStream() } catch (_: Exception) { null }

    override val pageCount: Int get() = 1

    override fun pageSize(page: Int): RectF = RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())

    override fun render(page: Int, scale: Float, clip: RectF?, abort: Book.Abort?): Bitmap = synchronized(lock) {
        abort?.bind { }
        try { Pictures.render({ open() }, size, Frame.of(size.width.toFloat(), size.height.toFloat(), scale, clip), abort) }
        finally { abort?.bind(null) }
    }

    override fun contentBox(page: Int): RectF? = synchronized(lock) { Pictures.contentBox({ open() }, size) }

    override fun close() {}
}
