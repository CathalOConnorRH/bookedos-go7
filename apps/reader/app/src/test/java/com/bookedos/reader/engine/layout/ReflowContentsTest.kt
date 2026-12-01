// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.layout

import com.bookedos.reader.data.Chapters
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.Book
import com.bookedos.reader.engine.HalfTableEpub
import com.bookedos.reader.engine.epub.Epub
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.BlockStyle
import com.bookedos.reader.engine.model.Chapter
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Mark
import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Run
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A book whose contents stop short, laid out (2026-10-01: the page read "Chapter 92" and the status line
 * "Chapter 50", the last entry of his copy's table). On the made-up book of HalfTableEpub, which lists five of its
 * twelve chapters: every chapter opens on the page its name stands on, the status line's chapter and the end of the
 * chapter are right on every page, and the text is what it was. And every chapter starts a page of its own (2026-10-16).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReflowContentsTest {
    private val ppp = 2f
    private val w = 600; private val h = 800
    private val file: File = HalfTableEpub.write(File.createTempFile("half-table", ".epub"))

    @After fun tearDown() { file.delete() }

    private fun open(t: Typography = Typography(fontSize = 11f)): Book {
        val b = Book.open(file, t)
        b.pixelsPerPoint = ppp
        assertTrue(b.layout(w, h, t))
        return b
    }

    /** The book's text as one string, a page's break and a paragraph's as one space, and where each page starts in it. */
    private class Pages(b: Book) {
        val all = StringBuilder(); val starts = IntArray(b.pageCount)
        init { for (p in 0 until b.pageCount) { if (p > 0) all.append(' '); starts[p] = all.length; all.append(b.text(p).replace(Regex("\\s+"), " ").trim()) } }
        /** The page [needle] starts on; it is in the book once. */
        fun pageOf(needle: String): Int {
            val at = all.indexOf(needle)
            assertTrue("'$needle' is in the book", at >= 0)
            assertEquals("'$needle' is there once", -1, all.indexOf(needle, at + 1))
            return starts.indices.last { starts[it] <= at }
        }
    }

    private val chapters = 1..HalfTableEpub.CHAPTERS

    @Test fun everyChapterOpensOnThePageItsNameStandsOn() {
        val b = open()
        for (size in listOf(11f, 9f, 14f, 18f)) {
            b.layout(w, h, Typography(fontSize = size))
            val pages = Pages(b)
            val toc = b.toc()
            assertEquals(listOf("Author's Note") + chapters.map { "Chapter $it" }, toc.map { it.title })
            assertEquals("at $size pt", pages.pageOf("Author's Note ${HalfTableEpub.word(0, 0)}"), toc[0].page)
            for (n in chapters) assertEquals("chapter $n at $size pt", pages.pageOf(HalfTableEpub.needle(n)), toc[n].page)
            assertEquals("in reading order", toc.map { it.page }.sorted(), toc.map { it.page })
            assertTrue("the book runs over pages enough to tell: ${b.pageCount}", b.pageCount > 2 * HalfTableEpub.CHAPTERS)
        }
    }

    /** What the status line shows, on every page of the book: the chapter the page is in, and where that chapter ends. */
    @Test fun theStatusLineNamesTheChapterOfEveryPage() {
        val b = open()
        for (size in listOf(11f, 14f)) {
            b.layout(w, h, Typography(fontSize = size))
            val pages = Pages(b)
            val starts = listOf("Author's Note" to pages.pageOf("Author's Note ${HalfTableEpub.word(0, 0)}")) + chapters.map { "Chapter $it" to pages.pageOf(HalfTableEpub.needle(it)) }
            val status = Chapters.of(b.toc().map { it.title to it.page })
            for (page in 0 until b.pageCount) {
                val want = starts.lastOrNull { it.second <= page }?.first ?: ""
                assertEquals("page $page of ${b.pageCount} at $size pt", want, status.titleAt(page))
                assertEquals("where the chapter of page $page ends", starts.map { it.second }.filter { it > page }.minOrNull() ?: b.pageCount, status.endOf(page, b.pageCount))
            }
            // the report itself: a page of a late chapter read the table's last entry, "Chapter 6" here
            val late = pages.pageOf(HalfTableEpub.needle(11))
            assertTrue(b.text(late).contains("Chapter 11"))
            assertEquals("Chapter 11", status.titleAt(late))
            assertEquals("Chapter 12", status.titleAt(b.pageCount - 1))
        }
    }

    /** Every chapter opens a page: 4 and 10, whose names the converter left inside a paragraph, by a cut there (Contents.cut). */
    private val ownStarts = chapters.toList()

    private fun flat(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /**
     * Every chapter starts a page of its own (2026-10-16: in his Life of Pi chapters "start wherever the previous
     * text ends from that previous chapter"): nothing of the chapter before stands above a chapter's name, at any size,
     * whether the book's contents list the chapter or the reader found it in the text, and whether its mark stands in the
     * blank lines over its name or on the name itself, or the converter left its name inside a paragraph (chapters 4 and
     * 10: the paragraph is cut there). No page is left blank.
     */
    @Test fun everyChapterStartsAPageOfItsOwn() {
        val b = open()
        for (size in listOf(11f, 9f, 14f, 18f)) {
            b.layout(w, h, Typography(fontSize = size))
            val pages = Pages(b)
            for (n in ownStarts) {
                val page = pages.pageOf(HalfTableEpub.needle(n))
                val text = flat(b.text(page))
                assertTrue("chapter $n at $size pt opens page $page: '${text.take(60)}'", text.startsWith(HalfTableEpub.needle(n)))
            }
            val note = "Author's Note ${HalfTableEpub.word(0, 0)}"
            assertTrue("the Author's Note opens its page", flat(b.text(pages.pageOf(note))).startsWith(note))
            for (p in 0 until b.pageCount) assertTrue("page $p of ${b.pageCount} at $size pt shows something", b.text(p).isNotBlank())
        }
    }

    /**
     * The chapters' pages are cut from the same text: the new entries are places in it, not changes to it, and the breaks
     * at chapters move where pages end, nothing else. The book reads the same from its first word to its last, and every
     * page starts at a place (its token) that a layout without the contents finds those words at.
     */
    @Test fun theTextIsWhatItWas() {
        val t = Typography(fontSize = 11f)
        val b = open(t)
        val given = Epub.open(file, t.publisherStyles)
        val plain = Doc(given.chapters, given.meta, emptyList(), given.resources)   // no table: nothing to complete, no chapter to break at
        val bare = ReflowBook(plain, "plain", "epub", t.publisherStyles)
        bare.pixelsPerPoint = ppp
        assertTrue(bare.layout(w, h, t))
        assertTrue(bare.toc().isEmpty())
        fun all(x: Book) = flat((0 until x.pageCount).joinToString(" ") { x.text(it) })
        assertEquals(all(bare), all(b))
        assertTrue("the chapters open pages of their own: ${bare.pageCount} pages before, ${b.pageCount} now", b.pageCount > bare.pageCount)
        for (p in 0 until b.pageCount) {
            val first = flat(b.text(p)).split(' ').take(3).joinToString(" ")
            val q = bare.pageFor(b.tokenFor(p))
            val there = flat(bare.text(q) + " " + (if (q + 1 < bare.pageCount) bare.text(q + 1) else ""))
            assertTrue("page $p ('$first') starts at a place of the same text (bare page $q)", there.contains(first))
            assertEquals("the token of page $p", p, b.pageFor(b.tokenFor(p)))
        }
    }

    /** "Publisher's styles" re-reads the file: the chapters are found again in what it reads. */
    @Test fun turningThePublishersStylesOffKeepsTheChapters() {
        val b = open(Typography(fontSize = 11f, publisherStyles = true))
        val before = b.toc().map { it.title }
        assertTrue(b.layout(w, h, Typography(fontSize = 11f, publisherStyles = false)))
        val pages = Pages(b)
        val toc = b.toc()
        assertEquals(before, toc.map { it.title })
        for (n in chapters) assertEquals("chapter $n", pages.pageOf(HalfTableEpub.needle(n)), toc[n].page)
    }

    /**
     * A mark counts the characters of its paragraph's own text. The running text the layout keeps has more: a list
     * item's bullet and the space after it. And a paragraph that is not shown has no characters there at all.
     */
    @Test fun aMarkStandsAtItsCharacterOfTheRunningText() {
        val blocks = listOf(
            Block.Paragraph(listOf(Run("alpha beta gamma"))),
            Block.Paragraph(listOf(Run("delta "), Run("epsilon zeta")), BlockStyle(bullet = "•")),
            Block.Paragraph(listOf(Run("not shown")), BlockStyle(hidden = true)),
            Block.Paragraph(listOf(Run("eta theta"))),
        )
        val marks = listOf(Mark("a", 0, 0, 6), Mark("b", 0, 1, 6), Mark("c", 0, 2, 4), Mark("d", 0, 3, 4), Mark("e", 0, 3, 0))
        val t = Typography(fontSize = 11f)
        val p = Paginator(Doc(listOf(Chapter("c.xhtml", blocks)), Meta(), emptyList(), marks = marks), t, w, h, ppp, Faces(t)).run()
        val text = p.pages.single().items.joinToString("\n") { it.text.toString() }   // the running text: a paragraph's break is one character
        fun at(id: String) = text.substring(p.anchors["0#$id"]!!.offset)
        assertTrue(at("a"), at("a").startsWith("beta gamma"))
        assertTrue(at("b"), at("b").startsWith("epsilon zeta"))
        assertTrue(at("c"), at("c").startsWith("eta theta"))
        assertTrue(at("d"), at("d").startsWith("theta"))
        assertTrue(at("e"), at("e").startsWith("eta theta"))
    }
}
