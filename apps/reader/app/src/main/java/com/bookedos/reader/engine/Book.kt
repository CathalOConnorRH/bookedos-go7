// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.fb2.Fb2
import com.bookedos.reader.engine.fixed.CbzBook
import com.bookedos.reader.engine.fixed.ImageBook
import com.bookedos.reader.engine.fixed.PdfBook
import com.bookedos.reader.engine.fixed.UnreadableBook
import com.bookedos.reader.engine.html.Html
import com.bookedos.reader.engine.layout.ReflowBook
import com.bookedos.reader.engine.mobi.MobiDoc
import com.bookedos.reader.engine.epub.Epub
import com.bookedos.reader.engine.epub.ZipPaths
import java.io.File

/**
 * One open document, behind the app's own document engine (engine/layout for the reflowable formats on Android's
 * text layout, engine/fixed for pages that keep their own size; the parsers under engine/epub, mobi, fb2, html).
 *
 * Everything the UI needs is here and nothing else: page count, a page as a bitmap at a size, the
 * text on a page, search, the outline, links, and a way to say "where I was" that survives a
 * relayout. Reflowable books (EPUB, MOBI, FB2, HTML, TXT) are laid out to the panel's size in
 * points at the reader's em size, so a "page" is exactly one screen. Fixed books (PDF, CBZ, pictures)
 * keep their own pages and are scaled.
 *
 * An interface so the reading screen can be exercised with a stand-in (the tests' FakeBook). [open]
 * is the one way to the real thing.
 *
 * Not thread-safe: every call here is made on the reader's single engine thread. The UI never
 * touches this directly.
 */
interface Book {

    val path: String
    val format: String
    val isReflowable: Boolean
    val title: String
    val author: String

    /** Pixels per point at which pages are rendered: the panel's own density, so an 11 pt em is 11 pt on the glass. */
    var pixelsPerPoint: Float

    val pageCount: Int

    /**
     * Lay a reflowable book out for a viewport of [widthPx] x [heightPx] with [t]. Returns true when
     * the pages may have changed. Fixed-layout books ignore this.
     */
    fun layout(widthPx: Int, heightPx: Int, t: Typography): Boolean

    /** A token for "this spot in the text" that survives relayout. Fixed books: the page index. */
    fun tokenFor(page: Int): Long
    fun pageFor(token: Long): Int

    /** Size of [page] in points, as the engine has it after layout. */
    fun pageSize(page: Int): RectF

    /**
     * Render [page] at [scale] pixels per point into a fresh bitmap. [clip] (page points) renders only
     * that part, for a zoomed PDF; null renders the whole page. [abort] lets another thread stop it; a
     * render stopped that way is partial and says so in [Abort.aborted].
     */
    fun render(page: Int, scale: Float, clip: RectF? = null, abort: Abort? = null): Bitmap

    /**
     * Where the ink is on a fixed page, in page points, for margin cropping. Null when the page is
     * blank.
     */
    fun contentBox(page: Int): RectF?

    /** Where the book's own pictures are drawn on [page], in page points, so a dark page leaves them as they are. */
    fun pictures(page: Int): List<RectF> = emptyList()

    /** Every word on [page] with its box in page points, for selection and the dictionary. */
    fun words(page: Int): List<Word>

    /** The text between two page points, snapped to words, with the boxes to draw it. */
    fun select(page: Int, a: PointF, b: PointF): Selection?

    /** The whole text of a page, for the reading-progress index and text export. */
    fun text(page: Int): String

    /** Hits of [needle] on [page], as boxes in page points, in reading order. Case-insensitive. */
    fun search(page: Int, needle: String): List<RectF>

    fun toc(): List<TocEntry>

    fun links(page: Int): List<LinkHit>

    fun close()

    // ------------------------------------------------------------------ text anchors

    /**
     * A layout-independent handle on a page: its first run of at least three plain words (no punctuation, so the
     * engine's search matches it exactly), else the longest such run, else the first 40 characters. The reader
     * anchors positions, bookmarks and highlights to text rather than to layout tokens, which move with a relayout.
     */
    fun pageAnchor(page: Int): String = try { Anchors.anchorOf(text(page)) } catch (_: Exception) { "" }

    /**
     * The page whose text contains [anchor], searched outward from [guess]; -1 when nothing within [window] pages matches.
     * A new layout can break a page inside the anchor's words, and then no one page holds it: the page it starts on is
     * the one whose end and the next page's start hold it between them ([Anchors.runsAcross]). It used to go unfound, and
     * the reader landed at a guess, pages away.
     */
    fun locate(anchor: String, guess: Int, window: Int = 80): Int {
        if (anchor.isBlank() || pageCount <= 0) return -1
        val g = guess.coerceIn(0, pageCount - 1)
        val texts = HashMap<Int, String>()
        fun textOf(c: Int) = texts.getOrPut(c) { try { text(c) } catch (_: Exception) { "" } }
        for (d in 0..window) for (c in if (d == 0) intArrayOf(g) else intArrayOf(g + d, g - d)) {
            if (c < 0 || c >= pageCount) continue
            if (try { search(c, anchor).isNotEmpty() } catch (_: Exception) { false }) return c
            if (c + 1 < pageCount && Anchors.runsAcross(textOf(c), textOf(c + 1), anchor)) return c
        }
        return -1
    }

    class Word(val text: String, val box: RectF)
    class Selection(val text: String, val quads: List<RectF>)
    class TocEntry(val title: String, val page: Int, val depth: Int)
    class LinkHit(val box: RectF, val page: Int, val external: String?)

    /**
     * Stops a render from another thread. The engine binds what it can stop when the render starts, so this can be
     * made (and aborted) anywhere, the tests' stand-in included.
     */
    class Abort {
        @Volatile var aborted = false; private set
        @Volatile private var onAbort: (() -> Unit)? = null
        fun abort() { aborted = true; onAbort?.invoke() }
        /** The render has started: [f] stops it (at once, if the abort came first). Null: it has finished. */
        fun bind(f: (() -> Unit)?) { onAbort = f; if (f != null && aborted) f() }
    }

    object Anchors {
        private val PUNCT = Regex("[^\\p{L}\\p{N}' ]+")
        private val SPACE = Regex("\\s+")
        /** a character that joins letters into one word: a hyphen or an apostrophe, as well as the letters themselves */
        private fun inWord(c: Char) = c.isLetterOrDigit() || c == '-' || c == '\'' || c == '\u2019'

        private fun runs(text: String) = text.replace(SPACE, " ").split(PUNCT).map { it.trim() }.filter { it.isNotEmpty() }
        private fun words(run: String) = run.split(' ').size

        /** See [pageAnchor]. Pure so it can be unit-tested. */
        fun anchorOf(text: String): String {
            val runs = runs(text)
            ownAnchor(text)?.let { return it }
            runs.maxByOrNull { words(it) }?.let { if (words(it) >= 2) return it }
            return text.trim().take(40)
        }

        /**
         * The first run of three or more plain words in [text] (at most eight of them), or null when it has none. A
         * highlight is found after a relayout by its own words only when it has such a run: "of" alone would find the
         * nearest "of".
         */
        fun ownAnchor(text: String): String? = runs(text).firstOrNull { words(it) >= 3 }?.split(' ')?.take(8)?.joinToString(" ")

        /** Characters of the page kept either side of a highlight, to tell its words from every other copy of them. */
        const val AROUND = 40

        /**
         * Which of [pages] (the texts of pages in a row) [passage] starts on, found among the words it was read with
         * ([context]: the passage with up to [AROUND] characters of its page either side, as the page read when it was
         * made): the index, or -1 when no copy of the passage sits among those words there. A copy of the passage with
         * other words around it is not this one, however near. Case and whitespace do not count, and a page break reads
         * as a space, as for the engine's search.
         */
        fun startWithin(pages: List<String>, context: String, passage: String): Int {
            val raw = context.replace(SPACE, " "); val p = passage.replace(SPACE, " ").trim()
            if (p.isEmpty()) return -1
            // where the passage sits in its context: AROUND characters in, fewer only at the start of its page, and AROUND
            // short of the end, fewer only at the end of it (a short passage can also be among the words either side)
            val offsets = generateSequence(raw.indexOf(p, 0, ignoreCase = true).takeIf { it >= 0 }) { raw.indexOf(p, it + 1, ignoreCase = true).takeIf { i -> i >= 0 } }.toList()
            val inRaw = offsets.firstOrNull { it == AROUND } ?: offsets.firstOrNull { raw.length - it - p.length == AROUND } ?: offsets.firstOrNull() ?: return -1
            val ctx = raw.trim(); val offset = inRaw - (raw.length - raw.trimStart().length)
            val joined = StringBuilder(); val starts = IntArray(pages.size)
            pages.forEachIndexed { i, t ->
                val n = t.replace(SPACE, " ").trim()
                if (n.isNotEmpty() && joined.isNotEmpty()) joined.append(' ')
                starts[i] = joined.length; joined.append(n)
            }
            val at = joined.indexOf(ctx, 0, ignoreCase = true)
            if (at < 0) return -1
            val start = at + offset
            return starts.indices.last { starts[it] <= start }
        }

        /**
         * Whether [anchor] runs from the end of [page] onto the start of [next] (the texts of two pages in a row), as the
         * engine's search would find it were the two one page: case, whitespace and soft hyphens do not count, and the
         * break reads as a space. A word the break divides (a hyphenation at the foot of the page) reads whole as well,
         * so an anchor that begins with the tail of such a word, as a page's first words can, is found too.
         */
        fun runsAcross(page: String, next: String, anchor: String): Boolean {
            val a = flat(anchor); if (a.isEmpty()) return false
            val head = flat(page).takeLast(a.length); val tail = flat(next).take(a.length)
            val divided = page.isNotEmpty() && !page.last().isWhitespace() && next.isNotEmpty() && !next.first().isWhitespace()
            for (gap in if (divided) listOf(" ", "") else listOf(" ")) {
                val joined = head + gap + tail
                var i = joined.indexOf(a)
                while (i >= 0) {
                    if (i < head.length && i + a.length > head.length + gap.length) return true   // it starts on the one and ends on the other
                    i = joined.indexOf(a, i + 1)
                }
            }
            return false
        }

        /** [s] as the engine's search reads it: soft hyphens left out, each run of whitespace one space, lower case. */
        private fun flat(s: String) = s.filterNot { it == '\u00AD' }.replace(SPACE, " ").trim().lowercase()

        /**
         * Where [passage] splits when a layout breaks it across two pages: the longest run of its whole words that ends
         * [page]'s text, and the rest, which begins [next]'s. Null when it does not straddle that break. Case and
         * whitespace do not count, as they do not for the engine's search.
         */
        fun splitAcross(page: String, next: String, passage: String): Pair<String, String>? {
            val words = passage.trim().split(SPACE).filter { it.isNotEmpty() }
            if (words.size < 2) return null
            val end = page.replace(SPACE, " ").trim().lowercase(); val start = next.replace(SPACE, " ").trim().lowercase()
            for (k in words.size - 1 downTo 1) {
                val head = words.take(k).joinToString(" "); val tail = words.drop(k).joinToString(" ")
                val h = head.lowercase(); val t = tail.lowercase()
                if (!end.endsWith(h) || !start.startsWith(t)) continue
                // whole words only: "white" is not the end of "blue-white", nor "sky" the start of "sky-blue"
                val before = end.length - h.length - 1
                if (before >= 0 && inWord(end[before])) continue
                if (t.length < start.length && inWord(start[t.length])) continue
                return head to tail
            }
            return null
        }
    }

    /**
     * What a layout call has to do, as the reading screen reasons about it: a change of the stylesheet or of the
     * "publisher's styles" switch is a REOPEN, the viewport and the em size are layout arguments. The engine itself
     * re-parses only for the switch (the cascade is the parser's) and relays out for everything else. Pure, for the tests.
     */
    object Layouts {
        enum class Step { NONE, LAYOUT, REOPEN }
        data class Key(val w: Float, val h: Float, val em: Float, val style: String)
        /** The stylesheet and the document-CSS switch, together: both are read when the file is opened. */
        fun style(t: Typography): String = t.css() + (if (t.publisherStyles) "|doc" else "|nodoc")
        /** [next] against the style the document was [opened] under and the [last] layout made (null: none yet). */
        fun step(opened: String, last: Key?, next: Key): Step = when {
            next.style != opened -> Step.REOPEN
            next == last -> Step.NONE
            else -> Step.LAYOUT
        }
    }

    companion object {
        /** Formats the engine opens, by extension. The matrix in FORMATS.md is derived from this list and the tests. */
        val EXTENSIONS = setOf("pdf", "epub", "mobi", "azw", "azw3", "prc", "fb2", "cbz", "txt", "html", "htm", "xhtml", "jpg", "jpeg", "png")

        /** Whether a stored book of [format] (an [engineExt]) keeps its own pages: the formats [open] gives a fixed book for. */
        fun isFixed(format: String) = format == "pdf" || format == "cbz" || format == "jpg" || format == "png"

        /** The extension a stored book is kept under, one per format family. AZW3 is a MOBI container. */
        fun engineExt(ext: String) = when (ext.lowercase()) { "azw", "azw3", "prc" -> "mobi"; "htm", "xhtml" -> "html"; "jpeg" -> "jpg"; else -> ext.lowercase() }

        /**
         * Opens [file] under [t]: the reflowable formats are parsed to a Doc and laid out by the reader's own layout;
         * the fixed formats keep their pages. A file the engine cannot read throws with a message meant for the
         * user ("not an EPUB: no container.xml", "this book is encrypted (DRM)", ...).
         */
        fun open(file: File, t: Typography = Typography()): Book {
            val ext = engineExt(file.extension)
            val path = file.absolutePath
            return when (ext) {
                "epub" -> ReflowBook(Epub.open(file, t.publisherStyles), path, ext, t.publisherStyles) { ps -> Epub.open(file, ps) }
                "mobi" -> ReflowBook(MobiDoc.open(file, t.publisherStyles), path, ext, t.publisherStyles) { ps -> MobiDoc.open(file, ps) }
                "fb2" -> ReflowBook(Fb2.open(file).also { if (it.chapters.all { c -> c.blocks.isEmpty() }) throw UnreadableBook("${file.name} is not an FB2 book") }, path, ext, t.publisherStyles)
                "html", "txt" -> ReflowBook(Html.document(asHtml(file), t.publisherStyles), path, ext, t.publisherStyles) { ps -> Html.document(asHtml(file), ps) }
                "pdf" -> PdfBook(file)
                "cbz" -> CbzBook(file)
                "jpg", "png" -> ImageBook(file)
                else -> throw UnreadableBook("${file.name}: .$ext is not a format the reader opens")
            }
        }

        /**
         * The file's text as HTML: a text file that is not HTML already (the importer converts at import; a raw one gets
         * paragraphs by blank lines). Decoded as the engine decodes a book's own files: a byte-order mark first, then the
         * charset the file declares, else UTF-8. readText() kept the mark, which is not whitespace, so a file saved with
         * one was shown as its markup, and a declared code page came out as replacement marks.
         */
        internal fun asHtml(file: File): String {
            val text = ZipPaths.decodeText(file.readBytes())
            if (text.trimStart().startsWith("<")) return text
            val sb = StringBuilder("<html><body>\n")
            for (para in text.split(Regex("\\n\\s*\\n"))) {
                val p = para.trim(); if (p.isEmpty()) continue
                sb.append("<p>").append(p.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("</p>\n")
            }
            return sb.append("</body></html>").toString()
        }
    }
}
