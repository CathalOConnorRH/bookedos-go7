// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds

import android.graphics.Bitmap
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.Book
import com.bookedos.reader.engine.html.Html
import com.bookedos.reader.engine.layout.ReflowBook
import com.bookedos.reader.engine.model.Chapter
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Resources
import com.bookedos.reader.engine.model.Target

/**
 * One article laid out in pages by Reader's engine: the same pagination, hyphenation and faces as a book. [html] is
 * clean HTML with absolute links (Sanitize or Extract made it); `#id` links stay inside the article (footnotes), other
 * links go out; pictures are read through [pictures] (the app's picture cache, by absolute URL), so a picture not yet
 * downloaded is simply left out of the page.
 */
class ArticlePages(html: String, title: String, pictures: (String) -> ByteArray?) {
    private val book: ReflowBook

    init {
        val blocks = Html.blocks(html, null, false, hrefResolver = { href ->
            val h = href.trim()
            when {
                h.startsWith("#") -> Target.Internal(0, h.substring(1).takeIf { it.isNotEmpty() })
                Html.hasScheme(h) -> Target.External(h)
                else -> null
            }
        })
        // headings set ragged: justified, a two-line title stretches its few words apart
        val ragged = blocks.map { b -> if (b is com.bookedos.reader.engine.model.Block.Paragraph && b.style.heading > 0 && b.style.align == null)
            com.bookedos.reader.engine.model.Block.Paragraph(b.runs, b.style.copy(align = com.bookedos.reader.engine.model.Align.START), b.id) else b }
        book = ReflowBook(Doc(listOf(Chapter("", ragged)), Meta(title = title), emptyList(), Resources { pictures(it) }), "article", "html", false)
    }

    /** True when the pages changed (another size or type). */
    fun layout(widthPx: Int, heightPx: Int, t: Typography): Boolean = book.layout(widthPx, heightPx, t)

    val count: Int get() = book.pageCount

    /** The page at the panel's pixels (the layout is in pixels at [ReflowBook.pixelsPerPoint]). */
    fun render(page: Int): Bitmap = book.render(page, book.pixelsPerPoint)

    /** Links on a page, in page pixels; [Book.LinkHit.external] null = inside the article, at [Book.LinkHit.page]. */
    fun links(page: Int): List<Book.LinkHit> = book.links(page).map { Book.LinkHit(android.graphics.RectF(it.box.left * book.pixelsPerPoint,
        it.box.top * book.pixelsPerPoint, it.box.right * book.pixelsPerPoint, it.box.bottom * book.pixelsPerPoint), it.page, it.external) }
    fun pictures(page: Int) = book.pictures(page).map { android.graphics.RectF(it.left * book.pixelsPerPoint, it.top * book.pixelsPerPoint,
        it.right * book.pixelsPerPoint, it.bottom * book.pixelsPerPoint) }
    /** The page's words, for TalkBack. */
    fun text(page: Int): String = try { book.text(page) } catch (_: Exception) { "" }
    fun close() = book.close()
}
