// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.layout

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.RectF
import android.text.Spanned
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.Book
import com.bookedos.reader.engine.epub.ZipPaths
import com.bookedos.reader.engine.model.Contents
import com.bookedos.reader.engine.model.PrintBreaks
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Target
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A reflowable book (EPUB, MOBI, FB2, HTML, TXT) on our own layout: the Doc a format parser produced, paginated by
 * [Paginator] for the viewport and typography the reader asks for. Everything the reading screen needs comes from
 * that one layout: pages as bitmaps, words with boxes, the text, search, links, the contents.
 *
 * [reopen] re-parses the file when "publisher's styles" flips (the cascade is the parser's), the one change a
 * relayout cannot absorb. Not thread-safe: the reader's single engine thread makes every call.
 */
class ReflowBook(doc: Doc, override val path: String, override val format: String, publisherStyles: Boolean,
                 private val reopen: ((Boolean) -> Doc)? = null) : Book {

    /** The book as parsed, with the chapters its own contents leave out added to them ([Contents]). */
    private var doc: Doc = PrintBreaks.joined(Contents.completed(doc))

    override val isReflowable = true
    override val title: String get() = doc.meta.title
    override val author: String get() = doc.meta.author
    override var pixelsPerPoint = 340f / 72f

    private var publisher = publisherStyles
    private var key: Book.Layouts.Key? = null
    private var pag: Paginator? = null
    private var viewW = 0; private var viewH = 0
    private var typo = Typography()

    /** A layout for a small page when something asks before the reader has laid the book out (the importer's count). */
    private fun ensure(): Paginator {
        pag?.let { return it }
        return paginate(400, 600, Typography())
    }

    private fun paginate(w: Int, h: Int, t: Typography): Paginator {
        pag?.close()
        viewW = w; viewH = h; typo = t
        val p = Paginator(doc, t, w, h, pixelsPerPoint, Faces(t)).run()
        pag = p
        return p
    }

    override val pageCount: Int get() = ensure().pages.size

    override fun layout(widthPx: Int, heightPx: Int, t: Typography): Boolean {
        val k = Book.Layouts.Key(widthPx / pixelsPerPoint, heightPx / pixelsPerPoint, t.fontSize, Book.Layouts.style(t))
        if (k == key && pag != null) return false
        if (t.publisherStyles != publisher && reopen != null) {
            publisher = t.publisherStyles
            doc = PrintBreaks.joined(Contents.completed(reopen.invoke(publisher)))
        }
        paginate(widthPx, heightPx, t)
        key = k
        return true
    }

    // ------------------------------------------------------------------ the first page of an open

    /**
     * The page a book was left on, from a layout of its chapter alone (2026-11-14: an EPUB took over a second to
     * show its text, 0.9 s of it laying out every chapter). Chapters are laid out independently, so this chapter's pages
     * are exactly the full layout's: only one that starts at the saved place itself ([token]: chapter, offset) is used,
     * which also means the book is laid out for the same page size and type as when it was left. Null otherwise.
     */
    fun preview(widthPx: Int, heightPx: Int, t: Typography, token: Long): Preview? {
        if (token < 0 || t.publisherStyles != publisher) return null
        val chapter = (token shr 32).toInt(); val offset = (token and 0xffffffffL).toInt()
        if (chapter !in doc.chapters.indices) return null
        val p = Paginator(doc, t, widthPx, heightPx, pixelsPerPoint, Faces(t), only = chapter).run()
        val pg = p.pages.firstOrNull { it.chapter == chapter && it.startOffset == offset && it.items.isNotEmpty() }
        if (pg == null) { p.close(); return null }
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFFFFFFFF.toInt())
        p.draw(pg, Canvas(bmp))
        val pics = pg.items.mapNotNull { if (it.image != null) it.imageRect?.let { r -> RectF(r) } else null }
        p.close()
        return Preview(bmp, pics)
    }

    /** A page drawn ahead of the layout: the bitmap at the panel's pixels, and its pictures' boxes in the same pixels. */
    class Preview(val bitmap: Bitmap, val pictures: List<RectF>)

    // ------------------------------------------------------------------ positions

    override fun tokenFor(page: Int): Long {
        val p = ensure().pages.getOrNull(page) ?: return 0
        return (p.chapter.toLong() shl 32) or (p.startOffset.toLong() and 0xffffffffL)
    }

    override fun pageFor(token: Long): Int {
        if (token < 0) return 0
        val chapter = (token shr 32).toInt(); val offset = (token and 0xffffffffL).toInt()
        // The last page that starts at or before the place. Pages are in reading order (by chapter, then by where they
        // start), so it is found by halving: every contents entry and every link asks this, and walking all the pages
        // for each made the contents of a long book cost 60 ms at every layout (101 entries over 1,574 pages).
        val pages = ensure().pages
        var lo = 0; var hi = pages.size - 1; var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1; val p = pages[mid]
            if (p.chapter < chapter || (p.chapter == chapter && p.startOffset <= offset)) { best = mid; lo = mid + 1 } else hi = mid - 1
        }
        return best
    }

    override fun pageSize(page: Int): RectF { ensure(); return RectF(0f, 0f, viewW / pixelsPerPoint, viewH / pixelsPerPoint) }

    // ------------------------------------------------------------------ pages

    override fun render(page: Int, scale: Float, clip: RectF?, abort: Book.Abort?): Bitmap {
        val p = ensure()
        val pg = p.pages.getOrNull(page.coerceIn(0, p.pages.size - 1))
        val r = clip ?: pageSize(page)
        val w = (r.width() * scale + 0.5f).toInt().coerceAtLeast(1); val h = (r.height() * scale + 0.5f).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFFFFFFFF.toInt())
        if (pg != null && (abort == null || !abort.aborted)) {
            val c = Canvas(bmp)
            val s = scale / pixelsPerPoint   // the layout is in px at the panel's density; another scale is a zoom of it
            c.scale(s, s)
            c.translate(-r.left * pixelsPerPoint, -r.top * pixelsPerPoint)
            p.draw(pg, c)
        }
        return bmp
    }

    override fun contentBox(page: Int): RectF? = null

    override fun pictures(page: Int): List<RectF> {
        val pg = ensure().pages.getOrNull(page) ?: return emptyList()
        return pg.items.mapNotNull { if (it.image != null) it.imageRect?.let(::pt) else null }
    }

    // ------------------------------------------------------------------ text

    private fun pt(r: RectF) = RectF(r.left / pixelsPerPoint, r.top / pixelsPerPoint, r.right / pixelsPerPoint, r.bottom / pixelsPerPoint)

    /** Every word of a page with the item it is in and its offsets in that item's text. */
    private class W(val item: Paginator.Item, val start: Int, val end: Int, val text: String, val box: RectF)

    private fun wordsOf(page: Int): List<W> {
        val p = ensure(); val pg = p.pages.getOrNull(page) ?: return emptyList()
        val out = ArrayList<W>()
        for (it in pg.items) {
            val l = it.layout ?: continue
            val text = it.text.toString()
            val a = l.getLineStart(it.firstLine); val b = l.getLineEnd(it.lastLine)
            var i = a
            while (i < b) {
                while (i < b && text[i].isWhitespace()) i++
                if (i >= b) break
                var j = i
                while (j < b && !text[j].isWhitespace()) j++
                // soft hyphens are breaks the book offers the line breaker, not letters of the word (the dictionary's lookup)
                val word = text.substring(i, j).filterNot { c -> c == SOFT_HYPHEN }
                // a word the line breaks (a hyphenation) has a box on each of its lines, so a tap on either part finds it;
                // every part carries the whole word, and a selection takes it once (select)
                var s = i
                while (s < j && word.isNotEmpty()) {
                    val e = min(j, l.getLineEnd(l.getLineForOffset(s)))
                    if (e <= s) break
                    out.add(W(it, i, j, word, pt(p.boxOf(it, s, e))))
                    s = e
                }
                i = j
            }
        }
        return out
    }

    override fun words(page: Int): List<Book.Word> = wordsOf(page).map { Book.Word(it.text, it.box) }

    override fun select(page: Int, a: PointF, b: PointF): Book.Selection? {
        val ws = wordsOf(page); if (ws.isEmpty()) return null
        fun dist(w: W, q: PointF): Float { val r = w.box; return max(r.left - q.x, max(0f, q.x - r.right)) + 10f * max(r.top - q.y, max(0f, q.y - r.bottom)) }
        val i = ws.indices.minByOrNull { dist(ws[it], a) }!!; val j = ws.indices.minByOrNull { dist(ws[it], b) }!!
        val run = ws.subList(min(i, j), max(i, j) + 1)
        val p = ensure()
        val quads = ArrayList<RectF>()
        val text = StringBuilder()
        var item: Paginator.Item? = null; var s = 0; var e = 0
        fun flushQuads() { item?.let { for (q in p.boxesOf(it, s, e)) quads.add(pt(q)) } }
        for (w in run) {
            if (w.item !== item) { flushQuads(); if (text.isNotEmpty()) text.append('\n'); item = w.item; s = w.start; e = w.end; text.append(w.text) }
            else if (w.start < e) continue   // the next line's part of a word the run has already
            else { text.append(' ').append(w.text); e = w.end }
        }
        flushQuads()
        return Book.Selection(text.toString(), quads)
    }

    /** Soft hyphens left out, as from words and selections: a highlight's words are found in the page's text by them. */
    override fun text(page: Int): String {
        val p = ensure(); val pg = p.pages.getOrNull(page) ?: return ""
        val sb = StringBuilder()
        for (it in pg.items) {
            val l = it.layout ?: continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(it.text!!.subSequence(l.getLineStart(it.firstLine), l.getLineEnd(it.lastLine)))
        }
        return sb.toString().filterNot { it == SOFT_HYPHEN }
    }

    /** A page's text as one string, paragraph breaks as spaces, with the way back to each item and its offsets. */
    private class Joined(val text: String, val items: List<Paginator.Item>, val starts: IntArray, val itemStarts: IntArray)

    private fun joined(pg: Paginator.Page): Joined {
        val sb = StringBuilder(); val items = ArrayList<Paginator.Item>(); val starts = ArrayList<Int>(); val itemStarts = ArrayList<Int>()
        for (it in pg.items) {
            val l = it.layout ?: continue
            val a = l.getLineStart(it.firstLine); val b = l.getLineEnd(it.lastLine)
            if (sb.isNotEmpty()) sb.append(' ')
            items.add(it); starts.add(sb.length); itemStarts.add(a)
            sb.append(it.text!!.subSequence(a, b))
        }
        return Joined(sb.toString(), items, starts.toIntArray(), itemStarts.toIntArray())
    }

    /**
     * Case does not count, any run of whitespace (a line's break, a paragraph's end) matches one space, and a hit
     * may run across paragraphs: the previous engine searched the page's text as a whole, and the anchors the reader
     * keeps (Book.pageAnchor) begin wherever a page's words begin. Soft hyphens do not count either: a word written with
     * them is found by its letters, as it reads.
     */
    override fun search(page: Int, needle: String): List<RectF> {
        val n = needle.filterNot { it == SOFT_HYPHEN }.trim().replace(Regex("\\s+"), " ").lowercase()
        if (n.isEmpty()) return emptyList()
        val p = ensure(); val pg = p.pages.getOrNull(page) ?: return emptyList()
        val j = joined(pg)
        // the page's text with whitespace runs folded to one space, and each folded character's place in the original
        val flat = StringBuilder(); val map = ArrayList<Int>()
        var space = false
        for ((i, ch) in j.text.withIndex()) {
            if (ch == SOFT_HYPHEN) continue   // not in the folded text: a hit across one maps to the characters either side
            if (ch.isWhitespace()) { if (!space && flat.isNotEmpty()) { flat.append(' '); map.add(i) }; space = true }
            else { flat.append(ch.lowercaseChar()); map.add(i); space = false }
        }
        val out = ArrayList<RectF>()
        var i = flat.indexOf(n)
        while (i >= 0) {
            val from = map[i]; val to = map[i + n.length - 1] + 1
            val boxes = ArrayList<RectF>()
            for (k in j.items.indices) {
                val itemFrom = j.starts[k]; val itemTo = itemFrom + (j.items[k].let { it.layout!!.getLineEnd(it.lastLine) } - j.itemStarts[k])
                val s = max(from, itemFrom); val e = min(to, itemTo)
                if (e <= s) continue
                boxes.addAll(p.boxesOf(j.items[k], j.itemStarts[k] + (s - itemFrom), j.itemStarts[k] + (e - itemFrom)))
            }
            if (boxes.isNotEmpty()) out.add(union(boxes))
            i = flat.indexOf(n, i + 1)
        }
        return out
    }

    private fun union(rs: List<RectF>): RectF { val r = RectF(); var first = true; for (q in rs) { val qq = pt(q); if (first) { r.set(qq); first = false } else r.union(qq) }; return r }

    // ------------------------------------------------------------------ contents and links

    private fun pageOf(chapter: Int, offset: Int): Int = pageFor((chapter.toLong() shl 32) or (offset.toLong() and 0xffffffffL))

    /**
     * The first page of [chapter]. A chapter can make no page (a file of hidden or empty elements): then the next chapter
     * that does begins where it would have, and the last page stands in when none follows.
     */
    private fun firstPageOf(chapter: Int): Int {
        val pages = ensure().pages
        var lo = 0; var hi = pages.size   // the first page of a chapter at or after [chapter]: by halving, as pageFor
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (pages[mid].chapter >= chapter) hi = mid else lo = mid + 1 }
        return if (lo < pages.size) lo else pages.size - 1
    }

    /**
     * The page a contents entry or a link opens: the page holding the element the fragment names, or the file's first
     * page when there is no fragment or the id is not in it. The id is looked up as written, then percent-decoded, as the
     * HTML standard finds a fragment's element ("#%C3%A9t%C3%A9" names id="été"). An anchor with nothing after it on its
     * page (an empty marker paragraph closing a file, as books split by a converter have: the marker ends one file, the
     * chapter's heading opens the next) names the page that follows, where what it stands for begins.
     */
    private fun pageOfTarget(t: Target.Internal): Int {
        val p = ensure()
        val fragment = t.fragment ?: return firstPageOf(t.chapter)
        val a = p.anchors["${t.chapter}#$fragment"] ?: p.anchors["${t.chapter}#${ZipPaths.percentDecode(fragment)}"] ?: return firstPageOf(t.chapter)
        val idx = pageOf(a.chapter, a.offset)
        // the id is in a chapter that made no page: the page its place falls on is the chapter before's
        if (p.pages[idx].chapter != a.chapter) return firstPageOf(a.chapter)
        return if (idx + 1 < p.pages.size && !shownFrom(p.pages[idx], a.chapter, a.offset)) idx + 1 else idx
    }

    /** Whether [pg] shows anything of chapter [chapter] at or after running [offset]: a non-blank character, or a picture. */
    private fun shownFrom(pg: Paginator.Page, chapter: Int, offset: Int): Boolean {
        for (it in pg.items) {
            if (it.chapter != chapter) return true   // another chapter's words follow on this page (a page never mixes them, but be safe)
            if (it.charEnd <= offset) continue
            val l = it.layout ?: return true          // a picture at or after the place
            val start = l.getLineStart(it.firstLine) + (offset - it.charStart).coerceAtLeast(0)
            if (it.text!!.subSequence(start, l.getLineEnd(it.lastLine)).isNotBlank()) return true
        }
        return false
    }

    override fun toc(): List<Book.TocEntry> = doc.toc.map { e -> Book.TocEntry(e.title, e.target?.let { pageOfTarget(it) } ?: -1, e.depth) }

    override fun links(page: Int): List<Book.LinkHit> {
        val p = ensure(); val pg = p.pages.getOrNull(page) ?: return emptyList()
        val out = ArrayList<Book.LinkHit>()
        for (it in pg.items) {
            val l = it.layout ?: continue
            val sp = it.text as? Spanned ?: continue
            val a = l.getLineStart(it.firstLine); val b = l.getLineEnd(it.lastLine)
            for (span in sp.getSpans(a, b, Paginator.LinkSpan::class.java)) {
                val s = max(a, sp.getSpanStart(span)); val e = min(b, sp.getSpanEnd(span))
                if (e <= s) continue
                for (box in p.boxesOf(it, s, e)) {
                    when (val tg = span.target) {
                        is Target.External -> out.add(Book.LinkHit(pt(box), -1, tg.url))
                        is Target.Internal -> out.add(Book.LinkHit(pt(box), pageOfTarget(tg), null))
                    }
                }
            }
        }
        return out
    }

    override fun close() { pag?.close(); pag = null }

    private companion object {
        /** U+00AD, a break a book offers the line breaker: a hyphen where the line breaks there, nothing anywhere else. */
        const val SOFT_HYPHEN = '\u00AD'
    }
}
