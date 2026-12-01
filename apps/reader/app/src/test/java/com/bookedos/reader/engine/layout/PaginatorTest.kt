// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.layout

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.BlockStyle
import com.bookedos.reader.engine.model.Chapter
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Resources
import com.bookedos.reader.engine.model.Run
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
import java.io.File

/**
 * The paginator's drawing and page breaking: glyphs that reach outside their lines' boxes at a page's edges, the
 * decoded pictures it keeps between draws, and the rule that a paragraph never leaves one line alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaginatorTest {
    private val ppp = 2f
    private val w = 600; private val h = 800
    private val fonts = File("src/main/assets/fonts/reading").absoluteFile

    private fun words(from: Int, n: Int) = (from until from + n).joinToString(" ") { "w%04d".format(it) }
    private fun para(text: String) = Block.Paragraph(listOf(Run(text)), BlockStyle())

    private fun paginate(blocks: List<Block>, t: Typography, resources: Resources = Resources.NONE): Paginator =
        Paginator(Doc(listOf(Chapter("c.xhtml", blocks)), Meta(), emptyList(), resources), t, w, h, ppp, Faces(t)).run()

    private fun render(p: Paginator, page: Int): Bitmap {
        val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); bm.eraseColor(Color.WHITE)
        p.draw(p.pages[page], Canvas(bm))
        return bm
    }

    /** Pixels darker than mid-grey in columns [x0, x1) and rows [y0, y1) of [bm]. */
    private fun ink(bm: Bitmap, x0: Float, x1: Float, y0: Float, y1: Float): Int {
        var n = 0
        for (y in y0.toInt().coerceAtLeast(0) until y1.toInt().coerceAtMost(bm.height)) for (x in x0.toInt().coerceAtLeast(0) until x1.toInt().coerceAtMost(bm.width))
            if (Color.red(bm.getPixel(x, y)) < 128) n++
        return n
    }

    private fun <T> withBundledFonts(f: () -> T): T {
        assertTrue("the bundled fonts at $fonts", File(fonts, "Literata-Regular.ttf").exists())
        Typography.bundledDir = fonts.absolutePath
        try { return f() } finally { Typography.bundledDir = null }
    }

    /**
     * Lines set closer than the face's own line box (Literata's is about 1.49 em; the Compact theme sets 1.15): the last
     * line of a page that breaks inside a paragraph keeps its descenders, and nothing of the next line, which opens the
     * next page, shows under it (L5). The paragraph's lines alternate: "gypsy" at the left, then ringed capitals at the
     * right, which rise into the band the descenders need.
     */
    @Test fun theLastLineOfAPageKeepsItsDescenders() = withBundledFonts {
        val text = (0 until 60).joinToString("\n") { if (it % 2 == 0) "gypsy" else " ".repeat(16) + "ÅÅÅ" }
        var checked = 0
        // a few sizes, so that some pages hold an odd number of lines and end on a "gypsy" line
        for (size in listOf(22f, 23f, 24f, 25f, 26f)) {
            val t = Typography(font = "Literata", fontSize = size, lineHeight = 1.15f)
            val em = t.fontSize * ppp
            val p = paginate(listOf(para(text)), t)
            for ((pi, page) in p.pages.withIndex()) {
                val it = page.items.last(); val l = it.layout!!
                val k = it.lastLine
                if (k == l.lineCount - 1 || k % 2 != 0) continue    // not a "gypsy" line with a line of capitals after it
                val bm = render(p, pi)
                val bottom = it.y + (l.getLineBottom(k) - l.getLineTop(it.firstLine))
                val gx0 = it.x + l.getLineLeft(k); val gx1 = it.x + l.getLineMax(k)
                val ax0 = it.x + l.getPrimaryHorizontal(l.getLineStart(k + 1) + 16); val ax1 = it.x + l.getLineRight(k + 1)
                assertTrue("the capitals are right of the descenders: $gx1 < $ax0", gx1 < ax0)
                assertTrue("$size pt, page $pi: the descenders under the line's box are drawn", ink(bm, gx0, gx1, bottom, bottom + 0.3f * em) > 10)
                assertEquals("$size pt, page $pi: nothing of the next line under it", 0, ink(bm, ax0 - 2f, ax1 + 2f, bottom - 2f, bottom + 0.5f * em))
                // the next page opens with the capitals: nothing of the descenders above them
                val next = p.pages[pi + 1].items.first()
                assertEquals(k + 1, next.firstLine)
                assertEquals("$size pt, page ${pi + 1}: nothing of the line before at its top", 0, ink(render(p, pi + 1), gx0, gx1, next.y - 0.5f * em, next.y + 0.15f * em))
                checked++
            }
        }
        assertTrue("some page ends on a line of descenders: $checked", checked > 0)
    }

    /** Accents that rise over the face's ascent (Merriweather's ring on an A) are drawn whole at the top of a paragraph and of a page (L5). */
    @Test fun accentsOverTheAscentAreDrawnWhole() = withBundledFonts {
        val t = Typography(font = "Merriweather", fontSize = 60f)
        val text = (0 until 24).joinToString("\n") { "ÅÅÅ" }
        val p = paginate(listOf(para(text)), t)
        assertTrue(p.pages.size > 2)
        for (pi in 0..1) {
            val it = p.pages[pi].items.first(); val l = it.layout!!
            assertEquals(pi == 0, it.firstLine == 0)
            val x0 = it.x + l.getLineLeft(it.firstLine); val x1 = it.x + l.getLineRight(it.firstLine)
            assertTrue("page $pi: the rings above the first line's box are drawn", ink(render(p, pi), x0, x1, it.y - 0.1f * t.fontSize * ppp, it.y) > 10)
        }
    }

    private fun png(side: Int): ByteArray {
        val bm = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888); bm.eraseColor(Color.BLACK)
        return ByteArrayOutputStream().also { bm.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Suppress("UNCHECKED_CAST")
    private fun cached(p: Paginator): Map<String, Bitmap?> = p.javaClass.getDeclaredField("imageCache").also { it.isAccessible = true }.get(p) as Map<String, Bitmap?>
    private fun bytes(p: Paginator) = cached(p).values.sumOf { it?.allocationByteCount?.toLong() ?: 0L }

    /**
     * Decoded pictures are kept within a budget as a book is read through (a comic EPUB held gigabytes), the least
     * recently drawn going first; each still draws (L6).
     */
    @Test fun thePictureCacheKeepsToItsBudget() {
        val big = png(1000)   // drawn 464 pixels wide on this page, decoded at half size: a megabyte each
        val p = paginate((0 until 50).map { Block.Image("p$it.png", "", 1000, 1000) }, Typography(fontSize = 11f), Resources { big })
        assertEquals(50, p.pages.size)
        var most = 0L
        for (i in p.pages.indices) {
            val r = p.pages[i].items.single().imageRect!!
            assertTrue("page $i draws its picture", ink(render(p, i), r.left + 4, r.right - 4, r.top + 4, r.bottom - 4) > 100)
            most = maxOf(most, bytes(p))
            assertTrue("the picture just drawn is kept", cached(p)["p$i.png"] != null)
        }
        assertTrue("held at most ${most / 1_000_000} MB of pictures", most <= Paginator.PICTURE_BUDGET)
        p.close()
        assertEquals(0L, bytes(p))
    }

    /** A page's own pictures are never given back while it draws, even when they alone are over the budget; the next page's draw lets them go. */
    @Test fun aPageOverTheBudgetStillDrawsEveryPicture() {
        val small = png(200)
        val p = paginate((0 until 6).map { Block.Image("p$it.png", "", 100, 100) }, Typography(fontSize = 11f), Resources { small })
        p.pictureBudget = 1L
        assertTrue("two or more pictures share the first page", p.pages[0].items.size >= 2)
        val first = cached(p)
        val bm = render(p, 0)
        for (it in p.pages[0].items) { val r = it.imageRect!!; assertTrue("${it.image} is drawn", ink(bm, r.left + 2, r.right - 2, r.top + 2, r.bottom - 2) > 100) }
        val kept = p.pages[0].items.map { first[it.image!!]!! }
        assertTrue(kept.none { it.isRecycled })
        render(p, p.pages.size - 1)
        assertTrue("the first page's pictures are let go once another page is drawn", kept.all { it.isRecycled })
    }

    private fun chapterPages(blocks: List<Block>, toc: List<TocEntry>): Paginator {
        val t = Typography(fontSize = 11f)
        return Paginator(Doc(listOf(Chapter("c.xhtml", blocks)), Meta(), toc), t, w, h, ppp, Faces(t)).run()
    }
    private fun entry(title: String, id: String?, depth: Int = 0) = TocEntry(title, Target.Internal(0, id), depth)
    private fun blank(id: String? = null) = Block.Paragraph(if (id != null) listOf(Run("", id = id), Run(" ")) else emptyList())
    private fun blocksOf(page: Paginator.Page) = page.items.map { it.block }.distinct()

    /**
     * A chapter of the contents opens a page (2026-10-16: his Life of Pi's chapters ran on under the last one's
     * final lines), and what else the contents list does not. In one file: chapter 2, whose contents mark stands in the
     * blank paragraphs over its name, as a converter leaves it (the blank lines go to its page with it); a section deeper
     * in the contents under a name of its own (it stays on its chapter's page); chapter 3, deeper in the contents but
     * named as a chapter, with its id on its name; and chapter 4, whose id a converter left inside a paragraph's text
     * (it cannot open a page without taking that paragraph's start along).
     */
    @Test fun aChapterOfTheContentsOpensAPage() {
        val blocks = listOf(
            para(words(0, 40)),                                                                // 0 chapter 1
            blank("c2"), blank(),                                                              // 1, 2 the mark over chapter 2's name
            para("Chapter 2"), para(words(100, 40)),                                           // 3, 4
            Block.Paragraph(listOf(Run("A Section")), BlockStyle(), "s1"), para(words(200, 40)),  // 5, 6
            Block.Paragraph(listOf(Run("Chapter 3")), BlockStyle(), "c3"),                     // 7
            Block.Paragraph(listOf(Run(words(300, 20) + " "), Run("Chapter 4", id = "c4"), Run(" " + words(400, 20)))),  // 8
            para(words(500, 20)),                                                              // 9
        )
        val toc = listOf(entry("Chapter 1", null), entry("Chapter 2", "c2"), entry("A Section", "s1", 1), entry("Chapter 3", "c3", 1), entry("Chapter 4", "c4"))
        val p = chapterPages(blocks, toc)
        assertEquals("three pages: ${p.pages.map { blocksOf(it) }}", 3, p.pages.size)
        assertEquals(listOf(0), blocksOf(p.pages[0]))
        assertEquals("chapter 2's page opens with the blank lines over its name, and its section stays on it", listOf(1, 2, 3, 4, 5, 6), blocksOf(p.pages[1]))
        assertEquals("chapter 3 opens a page; chapter 4's name inside a paragraph does not", listOf(7, 8, 9), blocksOf(p.pages[2]))
        // the contents mark and the ids find the pages their chapters open
        for ((id, page) in listOf("c2" to 1, "s1" to 1, "c3" to 2, "c4" to 2)) {
            val a = p.anchors["0#$id"]!!
            assertEquals(id, page, p.pages.indexOfLast { it.startOffset <= a.offset })
        }
        // the running text is the one a layout without contents has: every page break moved, no character added
        val bare = chapterPages(blocks, emptyList())
        assertTrue("fewer pages without the contents: ${bare.pages.size}", bare.pages.size < p.pages.size)
        assertEquals(bare.pages.last().items.last().charEnd, p.pages.last().items.last().charEnd)
    }

    /**
     * A chapter's opening never leaves a page blank: after the book's own page break its blank lines open the page and
     * nothing breaks again; and where a page holds only blank lines when a chapter's lead-in starts (a rule between the
     * book's blank lines and the chapter's), the chapter goes on that page instead of leaving those lines a page alone.
     */
    /**
     * A page of empty paragraphs over a chapter's name (a converter's way of pushing the name to a new print page) does not
     * fill the page the chapter opens (2026-10-17: "a full blank page before a new chapter begins"): at the head of a
     * page that shows nothing yet, blank lines stop at a third of it, and the name follows on that page. The same where a
     * file opens with them. Nothing is added to or taken from the running text.
     */
    @Test fun aPageOfBlankLinesOverAChapterLeavesNoBlankPage() {
        val lead = List(80) { blank() }
        val blocks = listOf(para(words(0, 40)), blank("c2")) + lead + listOf(para("Chapter 2"), para(words(100, 40)))
        val p = chapterPages(blocks, listOf(entry("Chapter 1", null), entry("Chapter 2", "c2")))
        assertEquals("two pages: ${p.pages.map { blocksOf(it) }}", 2, p.pages.size)
        val name = p.pages[1].items.first { it.text?.toString()?.contains("Chapter 2") == true }
        assertTrue("the name stands in the top half of its page, at ${name.y}", name.y < h / 2f)
        assertTrue("no page without visible text", p.pages.all { pg -> pg.items.any { it.text?.subSequence(it.layout!!.getLineStart(it.firstLine), it.layout!!.getLineEnd(it.lastLine))?.isNotBlank() == true } })
        val bare = chapterPages(blocks, emptyList())
        assertEquals("the running text is unchanged", bare.pages.last().items.last().charEnd, p.pages.last().items.last().charEnd)
        // a file that opens with a page of blank lines
        val t = Typography(fontSize = 11f)
        val files = listOf(Chapter("a.xhtml", listOf(para(words(0, 40)))), Chapter("b.xhtml", lead + listOf(para("Chapter 2"), para(words(100, 40)))))
        val q = Paginator(Doc(files, Meta(), listOf(entry("Chapter 1", null), TocEntry("Chapter 2", Target.Internal(1, null), 0))), t, w, h, ppp, Faces(t)).run()
        assertEquals("two pages: ${q.pages.map { blocksOf(it) }}", 2, q.pages.size)
    }

    @Test fun aChapterOpensNoBlankPage() {
        val blocks = listOf(para(words(0, 40)), Block.PageBreak(), blank("c2"), blank(), blank(), para("Chapter 2"), para(words(100, 40)))
        val p = chapterPages(blocks, listOf(entry("Chapter 1", null), entry("Chapter 2", "c2")))
        assertEquals(listOf(listOf(0), listOf(2, 3, 4, 5, 6)), p.pages.map { blocksOf(it) })
        val ruled = listOf(para(words(0, 40)), Block.PageBreak(), blank(), blank(), Block.Rule(), blank(), Block.Paragraph(listOf(Run("Chapter 2")), BlockStyle(), "c2"), para(words(100, 40)))
        val q = chapterPages(ruled, listOf(entry("Chapter 1", null), entry("Chapter 2", "c2")))
        assertEquals(listOf(listOf(0), listOf(2, 3, 5, 6, 7)), q.pages.map { blocksOf(it) })
        // a converter's mark closing one file for the chapter the next file opens (Life of Pi's chapter 25): no page of its own
        val t = Typography(fontSize = 11f)
        val files = listOf(Chapter("a.xhtml", listOf(para(words(0, 40)), blank("c2"), blank())), Chapter("b.xhtml", listOf(blank(), para("Chapter 2"), para(words(100, 40)))))
        val r = Paginator(Doc(files, Meta(), listOf(entry("Chapter 1", null), entry("Chapter 2", "c2"))), t, w, h, ppp, Faces(t)).run()
        assertEquals(listOf(0 to listOf(0, 1, 2), 1 to listOf(0, 1, 2)), r.pages.map { it.chapter to blocksOf(it) })
    }

    /** Two paragraphs' margins overlap: 1 em under the one and 1 em over the next make 1 em between them, not 2 (2026-10-16). */
    @Test fun theMarginsBetweenParagraphsOverlap() {
        val t = Typography(fontSize = 11f)
        val styled = BlockStyle(marginTop = 1f, marginBottom = 1f)
        val p = paginate(listOf(Block.Paragraph(listOf(Run("alpha")), styled), Block.Paragraph(listOf(Run("beta")), styled)), t)
        val (a, b) = p.pages.single().items
        assertEquals("one em between them", t.fontSize * ppp, b.top - a.bottom, 0.5f)
        val q = paginate(listOf(Block.Paragraph(listOf(Run("alpha")), BlockStyle(marginBottom = 0.5f)), Block.Paragraph(listOf(Run("beta")), BlockStyle(marginTop = 2f))), t)
        val (c, d) = q.pages.single().items
        assertEquals("the larger of the two", 2f * t.fontSize * ppp, d.top - c.bottom, 0.5f)
    }

    /**
     * A paragraph never leaves one line alone at the foot of a page: a three-line paragraph that meets a gap of two
     * lines goes to the next page whole, since keeping two lines together at the head would leave one at the foot.
     */
    @Test fun aParagraphNeverLeavesOneLineAtTheFoot() {
        val t = Typography(fontSize = 11f)
        var met = 0
        for (filler in 100..220 step 3) {
            val p = paginate(listOf(para(words(0, filler)), para(words(1000, 17))), t)
            val items = p.pages.flatMap { it.items }
            val three = items.first { it.block == 1 }.layout!!
            assertEquals("the second paragraph has three lines", 3, three.lineCount)
            // the room left under the first paragraph, where the second would start
            val end = items.last { it.block == 0 }
            val room = p.pageHeightPx - (end.bottom - t.marginV * ppp) - t.paragraphSpacing * t.fontSize * ppp
            if (room >= three.getLineBottom(1) - three.getLineTop(0) && room < three.getLineBottom(2) - three.getLineTop(0)) met++
            for ((pi, page) in p.pages.withIndex()) for (it in page.items) {
                val l = it.layout ?: continue
                val whole = it.firstLine == 0 && it.lastLine == l.lineCount - 1
                if (!whole) assertTrue("filler $filler, page $pi: a part of a paragraph has two lines or more", it.lastLine - it.firstLine + 1 >= 2)
            }
        }
        assertTrue("some filler leaves a gap of two lines: $met", met > 0)
    }

    /**
     * One chapter laid out alone (Paginator only=, ReflowBook.preview) gives exactly the pages the whole book's layout
     * gives that chapter: the same number, the same starts, the same pixels. The open's preview depends on it.
     */
    @Test fun aChapterAloneIsLaidOutAsInTheWholeBook() = withBundledFonts {
        val t = Typography(fontSize = 13f)
        val chapters = (0 until 4).map { c -> Chapter("c$c.xhtml", (0 until 30 + c * 7).map { para(words(c * 1000 + it * 40, 25 + (it % 5) * 9)) }) }
        val doc = Doc(chapters, Meta(), emptyList())
        val whole = Paginator(doc, t, w, h, ppp, Faces(t)).run()
        for (c in chapters.indices) {
            val alone = Paginator(doc, t, w, h, ppp, Faces(t), only = c).run()
            val mine = whole.pages.filter { it.chapter == c }
            assertEquals("chapter $c page count", mine.size, alone.pages.size)
            for ((i, pg) in mine.withIndex()) {
                assertEquals("chapter $c page $i start", pg.startOffset, alone.pages[i].startOffset)
                val a = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); a.eraseColor(Color.WHITE); whole.draw(pg, Canvas(a))
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(Color.WHITE); alone.draw(alone.pages[i], Canvas(b))
                assertTrue("chapter $c page $i pixels", a.sameAs(b))
            }
        }
    }
}
