// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.layout

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * The reflowable book on our own layout, over a hand-made document with numbered words (every word unique, so
 * search and selection can be checked to the word), two chapters, a contents list, links and a picture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReflowBookTest {
    private val ppp = 2f
    private val w = 600; private val h = 800

    private fun words(from: Int, n: Int) = (from until from + n).joinToString(" ") { "w%04d".format(it) }

    private fun png(): ByteArray {
        val bm = Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888); bm.eraseColor(Color.BLACK)
        return ByteArrayOutputStream().also { bm.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** Chapter one: a heading, 40 paragraphs of 60 words, one with links, a picture; chapter two: a heading and 5 paragraphs. */
    private fun doc(): Doc {
        val one = ArrayList<Block>()
        one.add(Block.Paragraph(listOf(Run("Chapter One", RunStyle(bold = true), id = "c1")), BlockStyle(heading = 1), id = "c1"))
        var k = 0
        for (i in 0 until 40) {
            val runs = if (i == 3) listOf(Run(words(k, 20) + " ", link = null), Run("go to two", RunStyle(underline = true), link = Target.Internal(1, "c2")),
                                          Run(" " + words(k + 20, 20) + " "), Run("outside", link = Target.External("https://example.com")), Run(" " + words(k + 40, 20)))
                       else listOf(Run(words(k, 60)))
            one.add(Block.Paragraph(runs, BlockStyle(indent = 1.2f)))
            k += 60
            if (i == 10) one.add(Block.Image("pic.png", "a picture", 100, 50))
        }
        val two = ArrayList<Block>()
        two.add(Block.Paragraph(listOf(Run("Chapter Two", RunStyle(bold = true), id = "c2")), BlockStyle(heading = 1), id = "c2"))
        for (i in 0 until 5) { two.add(Block.Paragraph(listOf(Run(words(k, 60))))); k += 60 }
        val toc = listOf(TocEntry("Chapter One", Target.Internal(0, "c1"), 0), TocEntry("Chapter Two", Target.Internal(1, "c2"), 0))
        val pic = png()
        return Doc(listOf(Chapter("one.xhtml", one), Chapter("two.xhtml", two)), Meta("A Test", "Nobody"), toc, Resources { if (it == "pic.png") pic else null })
    }

    /**
     * A converter that splits a book into files can leave a chapter's marker (an empty paragraph carrying the id the
     * contents point at) as the last thing in one file and the chapter's heading as the first thing in the next: the
     * entry opens on the heading's page, not on the tail of the chapter before (Life of Pi, the owner's copy, 2026-09-27).
     */
    @Test fun aMarkerClosingAFileOpensOnThePageThatFollows() {
        val d = doc()
        val one = ArrayList(d.chapters[0].blocks); one.add(Block.Paragraph(listOf(Run("", id = "c2mark")), BlockStyle(), id = "c2mark"))
        val toc = listOf(TocEntry("Chapter One", Target.Internal(0, "c1"), 0), TocEntry("Chapter Two", Target.Internal(0, "c2mark"), 0), TocEntry("Two again", Target.Internal(1, "c2"), 0))
        val split = Doc(listOf(Chapter("one.xhtml", one), d.chapters[1]), d.meta, toc, d.resources)
        val b = ReflowBook(split, "fake", "epub", true) { split }
        b.pixelsPerPoint = ppp
        assertTrue(b.layout(w, h, Typography(fontSize = 11f)))
        val pages = b.toc().map { it.page }
        assertEquals("the marker opens where Chapter Two begins", pages[2], pages[1])
        assertTrue(b.text(pages[1]).startsWith("Chapter Two"))
        // a marker with words after it on its page stays on that page
        val mid = ArrayList(d.chapters[0].blocks); mid.add(5, Block.Paragraph(listOf(Run("", id = "mid")), BlockStyle(), id = "mid"))
        val inline = Doc(listOf(Chapter("one.xhtml", mid), d.chapters[1]), d.meta, listOf(TocEntry("Mid", Target.Internal(0, "mid"), 0)), d.resources)
        val c = ReflowBook(inline, "fake", "epub", true) { inline }
        c.pixelsPerPoint = ppp; assertTrue(c.layout(w, h, Typography(fontSize = 11f)))
        val at = c.toc()[0].page
        assertTrue(c.text(at).contains((mid[6] as Block.Paragraph).runs[0].text.substring(0, 5)))
    }

    private fun open(t: Typography = Typography(fontSize = 11f)): ReflowBook {
        val b = ReflowBook(doc(), "fake", "epub", t.publisherStyles) { doc() }
        b.pixelsPerPoint = ppp
        assertTrue(b.layout(w, h, t))
        return b
    }

    private fun allWords(b: ReflowBook) = (0 until b.pageCount).flatMap { b.text(it).split(Regex("\\s+")).filter { w -> w.isNotEmpty() } }

    @Test fun everyWordLandsOnExactlyOnePageInOrder() {
        val b = open()
        assertTrue("several pages: ${b.pageCount}", b.pageCount > 6)
        val got = allWords(b).filter { it.startsWith("w") && it.length == 5 }
        val want = (0 until 45 * 60).map { "w%04d".format(it) }
        assertEquals(want, got)
        for (p in 0 until b.pageCount) assertTrue("page $p has text", b.text(p).isNotBlank())
        assertEquals("A Test", b.title); assertEquals("Nobody", b.author)
    }

    @Test fun wordsHaveBoxesInsidePageInReadingOrder() {
        val b = open()
        val size = b.pageSize(2)
        val ws = b.words(2)
        assertTrue(ws.size > 50)
        for (wd in ws) {
            val r = wd.box
            assertTrue("box ${r} inside the page $size", r.left >= 0f && r.top >= 0f && r.right <= size.right + 0.5f && r.bottom <= size.bottom + 0.5f && r.width() > 0f && r.height() > 0f)
        }
        assertEquals(b.text(2).split(Regex("\\s+")).filter { it.isNotEmpty() }, ws.map { it.text })
        // reading order: each word starts at or after the previous one on its line, or on a lower line
        for (i in 1 until ws.size) { val a = ws[i - 1].box; val c = ws[i].box; assertTrue("order at $i", c.top >= a.top - 0.5f && (c.top > a.top + 0.5f || c.left >= a.left)) }
    }

    @Test fun searchFindsARunOfWordsOnItsPageOnly() {
        val b = open()
        val needle = "w0130 w0131 w0132"
        val pages = (0 until b.pageCount).filter { b.search(it, needle).isNotEmpty() }
        assertEquals(1, pages.size)
        val hits = b.search(pages[0], needle)
        assertEquals(1, hits.size)
        val boxes = b.words(pages[0]).filter { it.text in setOf("w0130", "w0131", "w0132") }.map { it.box }
        val u = RectF(boxes[0]); for (x in boxes) u.union(x)
        assertTrue("the hit covers the words", hits[0].contains(u) || (abs(hits[0].left - u.left) < 1f && abs(hits[0].right - u.right) < 1f))
        assertTrue(b.search(pages[0], "W0130 W0131").isNotEmpty())   // case does not count
        assertTrue(b.search(pages[0], "nothing like this").isEmpty())
    }

    private fun abs(f: Float) = if (f < 0) -f else f

    @Test fun selectingBetweenTwoWordsGivesTheirText() {
        val b = open()
        val ws = b.words(1)
        val i = 5; val j = 9
        val a = PointF(ws[i].box.centerX(), ws[i].box.centerY()); val c = PointF(ws[j].box.centerX(), ws[j].box.centerY())
        val sel = b.select(1, a, c)
        assertNotNull(sel)
        assertEquals((i..j).joinToString(" ") { ws[it].text }, sel!!.text.replace("\n", " "))
        assertTrue(sel.quads.isNotEmpty())
    }

    @Test fun contentsAndLinksLandOnTheirPages() {
        val b = open()
        val toc = b.toc()
        assertEquals(listOf("Chapter One", "Chapter Two"), toc.map { it.title })
        assertEquals(0, toc[0].page)
        val two = toc[1].page
        assertTrue(two > 0)
        assertTrue("chapter two starts its page: '${b.text(two).take(20)}'", b.text(two).startsWith("Chapter Two"))
        assertTrue("the page before is chapter one's", !b.text(two - 1).contains("Chapter Two"))
        val linkPage = (0 until b.pageCount).first { b.search(it, "go to two").isNotEmpty() }
        val links = b.links(linkPage)
        val inside = links.first { it.external == null }; val outside = links.first { it.external != null }
        assertEquals(two, inside.page)
        assertEquals("https://example.com", outside.external)
        val box = b.words(linkPage).first { it.text == "outside" }.box
        assertTrue(outside.box.contains(box.centerX(), box.centerY()))
    }

    @Test fun tokensRoundTripAndSurviveARelayout() {
        val b = open()
        for (p in 0 until b.pageCount) assertEquals(p, b.pageFor(b.tokenFor(p)))
        val p = 4
        val token = b.tokenFor(p); val firstWords = b.text(p).split(Regex("\\s+")).take(3)
        assertTrue(b.layout(w, h, Typography(fontSize = 14f)))
        val q = b.pageFor(token)
        val words = b.text(q).split(Regex("\\s+"))
        assertTrue("the old page's first words ${firstWords} are on the new page $q, not later", words.indexOf(firstWords[0]) >= 0 || b.text(q + 1).split(Regex("\\s+")).indexOf(firstWords[0]) == 0)
        assertTrue(b.pageCount > 6)
        assertEquals("nothing changes: same key", false, b.layout(w, h, Typography(fontSize = 14f)))
    }

    @Test fun aChapterStartsANewPageAndParagraphsNeverLeaveALineAlone() {
        val b = open()
        val pag = b.javaClass.getDeclaredField("pag").also { it.isAccessible = true }.get(b) as Paginator
        val twoStart = pag.pages.indexOfFirst { it.chapter == 1 }
        assertTrue(twoStart > 0)
        assertTrue(pag.pages[twoStart].items.all { it.chapter == 1 })
        assertTrue(pag.pages[twoStart - 1].items.all { it.chapter == 0 })
        for ((pi, page) in pag.pages.withIndex()) for (it in page.items) {
            val l = it.layout ?: continue
            val lines = it.lastLine - it.firstLine + 1
            val whole = it.firstLine == 0 && it.lastLine == l.lineCount - 1
            if (!whole) assertTrue("page $pi: a split part has two or more lines ($lines)", lines >= 2 || l.lineCount < 2)
        }
    }

    @Test fun aPictureIsPlacedAndDrawn() {
        val b = open()
        val pag = b.javaClass.getDeclaredField("pag").also { it.isAccessible = true }.get(b) as Paginator
        val (pi, item) = pag.pages.withIndex().firstNotNullOf { (i, p) -> p.items.firstOrNull { it.image != null }?.let { i to it } }
        val r = item.imageRect!!
        assertTrue(r.width() > 0 && r.height() > 0 && r.right <= w && r.bottom <= h)
        val bm = b.render(pi, ppp)
        assertEquals(w, bm.width); assertEquals(h, bm.height)
        var dark = 0
        for (y in (r.top.toInt() + 2) until (r.bottom.toInt() - 2) step 4) for (x in (r.left.toInt() + 2) until (r.right.toInt() - 2) step 4) if (Color.red(bm.getPixel(x, y)) < 60) dark++
        assertTrue("the picture's pixels are dark: $dark", dark > 20)
    }

    @Test fun renderMatchesTheViewportAndAClipIsSmaller() {
        val b = open()
        val bm = b.render(0, ppp)
        assertEquals(w, bm.width); assertEquals(h, bm.height)
        var dark = 0
        for (y in 0 until h step 3) for (x in 0 until w step 3) if (Color.red(bm.getPixel(x, y)) < 100) dark++
        assertTrue("text on the page: $dark dark samples", dark > 200)
        val clip = b.render(0, ppp, RectF(0f, 0f, 100f, 50f))
        assertEquals(200, clip.width); assertEquals(100, clip.height)
    }

    @Test fun publisherStylesFlipReopensTheDocument() {
        var reopened = 0
        val b = ReflowBook(doc(), "fake", "epub", true) { reopened++; doc() }
        b.pixelsPerPoint = ppp
        b.layout(w, h, Typography(publisherStyles = true))
        assertEquals(0, reopened)
        b.layout(w, h, Typography(publisherStyles = false))
        assertEquals(1, reopened)
        b.layout(w, h, Typography(publisherStyles = false, fontSize = 13f))
        assertEquals("a size change is a relayout, not a reopen", 1, reopened)
    }

    @Test fun anchorsFromTheBookInterfaceLocateAPage() {
        val b = open()
        for (p in listOf(0, 3, b.pageCount - 1)) {
            val a = b.pageAnchor(p)
            assertTrue(a.isNotBlank())
            assertEquals(p, b.locate(a, 0))
        }
    }

    @Test fun aCountBeforeAnyLayoutUsesASmallPage() {
        val b = ReflowBook(doc(), "fake", "epub", true)
        b.pixelsPerPoint = ppp
        assertTrue(b.pageCount > 1)
    }
}
