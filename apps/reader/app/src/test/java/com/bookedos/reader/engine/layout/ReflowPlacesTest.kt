// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.layout

import android.graphics.Bitmap
import android.graphics.Color
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.BlockStyle
import com.bookedos.reader.engine.model.Chapter
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Resources
import com.bookedos.reader.engine.model.Run
import com.bookedos.reader.engine.model.RunStyle
import com.bookedos.reader.engine.model.Target
import com.bookedos.reader.engine.model.TocEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * Where contents entries, links, tokens and text anchors land on our own layout in the cases a plain run of paragraphs
 * does not reach: pictures that start or end a page, chapters that make no page, fragments written percent-encoded, and
 * page anchors that a new layout breaks across two pages. Words are numbered and unique, as in ReflowBookTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReflowPlacesTest {
    private val ppp = 2f
    private val w = 600; private val h = 800

    private fun words(from: Int, n: Int) = (from until from + n).joinToString(" ") { "w%04d".format(it) }
    private fun para(from: Int, n: Int = 60, id: String? = null) = Block.Paragraph(listOf(Run(words(from, n))), BlockStyle(indent = 1.2f), id)
    private fun heading(title: String, level: Int = 1, id: String? = null) = Block.Paragraph(listOf(Run(title, RunStyle(bold = true))), BlockStyle(heading = level), id)

    private val png: ByteArray by lazy {
        val bm = Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888); bm.eraseColor(Color.BLACK)
        ByteArrayOutputStream().also { bm.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun book(chapters: List<List<Block>>, toc: List<TocEntry> = emptyList(), t: Typography = Typography(fontSize = 11f)): ReflowBook {
        val d = Doc(chapters.mapIndexed { i, blocks -> Chapter("c$i.xhtml", blocks) }, Meta("Places", "Nobody"), toc, Resources { if (it.endsWith(".png")) png else null })
        val b = ReflowBook(d, "fake", "epub", t.publisherStyles) { d }
        b.pixelsPerPoint = ppp
        assertTrue(b.layout(w, h, t))
        return b
    }

    private fun pag(b: ReflowBook) = b.javaClass.getDeclaredField("pag").also { it.isAccessible = true }.get(b) as Paginator

    /**
     * A contents entry for a picture that ends its page opens that page, not the chapter after it (L1). The entry is one
     * under a chapter (depth 1, a name of its own), as a figure listed in its chapter is: a chapter's own entry would
     * open a page for the picture (Paginator.chapterOpenings).
     */
    @Test fun aContentsEntryForAPictureThatEndsItsPageOpensThatPage() {
        val b = book(listOf(listOf(Block.Image("pic.png", "", 100, 50, id = "plate")), listOf(para(0), para(60)), listOf(para(120), Block.Image("pic.png", "", 100, 50, id = "tail")), listOf(para(180))),
            listOf(TocEntry("Plate", Target.Internal(0, "plate"), 0), TocEntry("Text", Target.Internal(1, null), 0), TocEntry("Tail", Target.Internal(2, "tail"), 1), TocEntry("After", Target.Internal(3, null), 0)))
        val pages = b.toc().map { it.page }
        assertEquals("the plate's own page", 0, pages[0])
        assertEquals("a picture after words, the last thing on its page", pages[3] - 1, pages[2])
        assertTrue(b.text(pages[2]).startsWith("w0120"))
    }

    /**
     * A picture has a place of its own in the running text, as a paragraph's break does, so a page that starts with one
     * is not taken for the page after it: by its token, or by a contents entry for the picture (L2).
     */
    @Test fun aPageThatStartsWithAPictureKeepsItsOwnPlace() {
        val b = book(listOf(listOf(para(0), Block.Image("tall.png", "", 100, 1000, id = "fig"), para(60, id = "after"))),
            listOf(TocEntry("Figure", Target.Internal(0, "fig"), 0), TocEntry("After", Target.Internal(0, "after"), 0)))
        val pages = pag(b).pages
        val fig = pages.indexOfFirst { p -> p.items.any { it.image != null } }
        assertEquals("the picture opens the second page", 1, fig)
        assertTrue("and is alone on it", pages[fig].items.all { it.image != null })
        assertTrue(b.pageCount > fig + 1)
        assertEquals(listOf(fig, fig + 1), b.toc().map { it.page })
        for (p in 0 until b.pageCount) assertEquals("the token of page $p", p, b.pageFor(b.tokenFor(p)))
        assertEquals("every page starts at a place of its own", b.pageCount, (0 until b.pageCount).map { b.tokenFor(it) }.distinct().size)
        // the words either side keep their pages
        assertTrue(b.text(0).startsWith("w0000")); assertTrue(b.text(fig + 1).startsWith("w0060"))
        assertTrue(b.search(fig + 1, "w0060 w0061").isNotEmpty())
        assertEquals(fig + 1, b.locate(b.pageAnchor(fig + 1), 0))
    }

    /** A contents entry for a chapter that makes no page opens the next chapter that does, or the last page when none follows (L8). */
    @Test fun aChapterWithNoPagesOpensTheNextOne() {
        val gone = listOf(Block.Paragraph(listOf(Run("not shown")), BlockStyle(hidden = true), id = "gone"))
        val b = book(listOf(listOf(heading("One"), para(0), para(60), para(120)), gone, listOf(heading("Three")) + (3 until 9).map { para(it * 60) }, gone),
            listOf(TocEntry("One", Target.Internal(0, null), 0), TocEntry("Two", Target.Internal(1, null), 0), TocEntry("Two by its id", Target.Internal(1, "gone"), 0),
                TocEntry("Three", Target.Internal(2, null), 0), TocEntry("Four", Target.Internal(3, null), 0), TocEntry("Four by its id", Target.Internal(3, "gone"), 0)))
        val pages = b.toc().map { it.page }
        val three = pages[3]
        assertTrue(three > 0); assertTrue(b.text(three).startsWith("Three"))
        val last = b.pageCount - 1
        assertTrue("chapter three runs over pages: $three, $last", last > three)
        assertEquals(listOf(0, three, three, three, last, last), pages)
    }

    /**
     * The page of a place is found by halving the pages. It is the page a walk over all of them finds: for a place on a
     * page's first character, just before it and just after, inside a page, past the last page, and in a chapter that
     * made no page.
     */
    @Test fun thePageOfAPlaceIsTheOneAWalkOverThePagesFinds() {
        val gone = listOf(Block.Paragraph(listOf(Run("not shown")), BlockStyle(hidden = true), id = "gone"))
        val b = book(listOf(listOf(heading("One"), para(0), para(60), para(120)), gone, listOf(heading("Three")) + (3 until 12).map { para(it * 60) }, gone, listOf(para(900))))
        val pages = pag(b).pages
        assertTrue("pages enough to tell: ${pages.size}", pages.size > 6)
        fun walk(chapter: Int, offset: Int): Int {
            var best = 0
            for ((i, p) in pages.withIndex()) { if (p.chapter < chapter) { best = i; continue }; if (p.chapter > chapter) break; if (p.startOffset <= offset) best = i else break }
            return best
        }
        var asked = 0
        for (chapter in 0..6) {
            val starts = pages.filter { it.chapter == chapter }.flatMap { listOf(it.startOffset - 1, it.startOffset, it.startOffset + 1) }
            for (offset in (listOf(0, 1, 59, 60, 61, 500, 2000, 100000) + starts).filter { it >= 0 }) {
                assertEquals("chapter $chapter, character $offset", walk(chapter, offset), b.pageFor((chapter.toLong() shl 32) or offset.toLong()))
                asked++
            }
        }
        assertTrue(asked > 60)
        assertEquals(0, b.pageFor(-1))
    }

    /** A fragment written percent-encoded finds its element by the decoded id, once the id as written is not there (P9). */
    @Test fun aPercentEncodedFragmentFindsItsElement() {
        val link = Block.Paragraph(listOf(Run(words(0, 20) + " "), Run("see summer", link = Target.Internal(0, "%C3%A9t%C3%A9")), Run(" " + words(20, 20))))
        val body = listOf(heading("One"), link, para(60), para(120), para(180),
            heading("Summer", 2, id = "été"), para(240), para(300),
            heading("Sale", 2, id = "50%25off"), para(360), para(420), para(480),
            heading("Other", 2, id = "50%off"), para(540))
        val b = book(listOf(body), listOf(TocEntry("Summer", Target.Internal(0, "%C3%A9t%C3%A9"), 0), TocEntry("Summer as written", Target.Internal(0, "été"), 0),
            TocEntry("Sale", Target.Internal(0, "50%25off"), 0), TocEntry("Other", Target.Internal(0, "50%off"), 0)))
        val pages = b.toc().map { it.page }
        assertTrue(pages[1] > 0); assertTrue(b.text(pages[1]).contains("Summer"))
        assertEquals("the encoded fragment", pages[1], pages[0])
        assertTrue("the id as written comes first: '50%25off' is its own element", b.text(pages[2]).contains("Sale"))
        assertTrue(pages[3] > pages[2]); assertTrue(b.text(pages[3]).contains("Other"))
        val hit = b.links(0).single { it.external == null }
        assertEquals("a link with the encoded fragment", pages[1], hit.page)
    }

    /**
     * Book.locate finds a page anchor that a new layout breaks across two pages, on the page where its words start (L3).
     * Anchors taken at 11 pt are looked for after relayouts at other sizes; a few of them straddle a break each time.
     */
    @Test fun anAnchorThatARelayoutBreaksAcrossPagesIsFound() {
        val one = listOf(heading("Chapter One")) + (0 until 30).map { para(it * 60) }
        val two = listOf(heading("Chapter Two")) + (30 until 45).map { para(it * 60) }
        val b = book(listOf(one, two))
        val count = b.pageCount
        val anchors = (0 until count).map { b.pageAnchor(it) }
        var across = 0
        for (size in listOf(9f, 10f, 12f, 13f, 14f, 16f, 18f)) {
            assertTrue(b.layout(w, h, Typography(fontSize = size)))
            val n = b.pageCount
            // the book's text as one string, a page break as a space, and where each page starts in it
            val all = StringBuilder(); val starts = IntArray(n)
            for (p in 0 until n) { if (p > 0) all.append(' '); starts[p] = all.length; all.append(b.text(p).replace(Regex("\\s+"), " ").trim()) }
            for ((p, a) in anchors.withIndex()) {
                val at = all.indexOf(a, ignoreCase = true)
                assertTrue("'$a' is in the book at $size pt", at >= 0)
                val want = starts.indices.last { starts[it] <= at }
                if (want + 1 < n && at + a.length > starts[want + 1]) across++
                val guess = if (count > 1) p * (n - 1) / (count - 1) else 0
                assertEquals("the anchor of page $p ('$a') at $size pt, guessed at $guess", want, b.locate(a, guess))
            }
        }
        assertTrue("some anchors straddle a break in the new layouts: $across", across > 0)
    }
}
