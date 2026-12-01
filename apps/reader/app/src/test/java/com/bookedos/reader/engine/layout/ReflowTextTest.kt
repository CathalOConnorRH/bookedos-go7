// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.layout

import android.graphics.PointF
import android.graphics.RectF
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.BlockStyle
import com.bookedos.reader.engine.model.Chapter
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Run
import com.bookedos.reader.engine.model.TocEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Words, selection, text and search where a word is more than a plain run of letters: one the line breaker hyphenates
 * across two lines, and one that carries soft hyphens (U+00AD), the breaks a book offers the line breaker.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReflowTextTest {
    private val ppp = 2f
    private val w = 600; private val h = 800
    private val shy = '\u00AD'
    private val compound = "Donau${shy}dampf${shy}schiff${shy}fahrts${shy}gesell${shy}schaft"
    private val whole = "Donaudampfschifffahrtsgesellschaft"

    private fun book(vararg paragraphs: String, t: Typography = Typography(fontSize = 11f)): ReflowBook {
        val d = Doc(listOf(Chapter("c.xhtml", paragraphs.map { Block.Paragraph(listOf(Run(it)), BlockStyle()) })), Meta("Text", "Nobody"), emptyList<TocEntry>())
        val b = ReflowBook(d, "fake", "epub", t.publisherStyles) { d }
        b.pixelsPerPoint = ppp
        assertTrue(b.layout(w, h, t))
        return b
    }

    private fun pag(b: ReflowBook) = b.javaClass.getDeclaredField("pag").also { it.isAccessible = true }.get(b) as Paginator
    private fun pt(r: RectF) = RectF(r.left / ppp, r.top / ppp, r.right / ppp, r.bottom / ppp)

    /** A part of a word the line breaks: the page, the item, the word's reach in the item's text, and where the part starts. */
    private class Part(val page: Int, val item: Paginator.Item, val start: Int, val end: Int, val at: Int)

    /** Each place in the book where a line ends inside a word, with the word it divides. */
    private fun broken(b: ReflowBook): List<Part> {
        val out = ArrayList<Part>()
        for ((p, page) in pag(b).pages.withIndex()) for (it in page.items) {
            val l = it.layout ?: continue
            val s = it.text.toString()
            for (line in it.firstLine until it.lastLine) {
                val end = l.getLineEnd(line)
                if (s[end - 1].isWhitespace() || s[end].isWhitespace()) continue
                var a = end; while (a > 0 && !s[a - 1].isWhitespace()) a--
                var e = end; while (e < s.length && !s[e].isWhitespace()) e++
                out.add(Part(p, it, a, e, end))
            }
        }
        return out
    }

    /**
     * A word the line breaks has a box on each of its lines, so a tap on either part finds it, and a selection has it once
     * (L7): a word hyphenated at its soft hyphens, and one too long for a line, which the breaker cuts where it must.
     */
    @Test fun aHyphenatedWordHasABoxOnEachLine() {
        val long = "Pneumonoultramicroscopicsilicovolcanoconiosis".repeat(2)
        for ((b, word) in listOf(book((0 until 60).joinToString(" ") { if (it % 3 == 2) compound else "word$it" }) to whole,
                                 book((0 until 12).joinToString(" ") { if (it % 4 == 2) long else "word$it" }, t = Typography(fontSize = 11f, hyphenate = false)) to long)) {
            val pag = pag(b)
            val parts = broken(b)
            assertTrue("some word is broken across two lines", parts.isNotEmpty())
            for (part in parts) {
                val ws = b.words(part.page)
                val first = pt(pag.boxOf(part.item, part.start, part.at))
                val second = pt(pag.boxOf(part.item, part.at, part.end))
                assertTrue("the parts are on two lines", second.top >= first.bottom - 0.5f)
                val hits = listOf(first, second).map { box -> ws.firstOrNull { it.box.contains(box.centerX(), box.centerY()) } }
                for ((k, hit) in hits.withIndex()) assertNotNull("a tap on part ${k + 1} of '${part.item.text!!.substring(part.start, part.end)}' finds the word", hit)
                for (hit in hits) assertEquals(word, hit!!.text)
                // a selection from the word before to the word after has it once, and both parts in its boxes; a word too
                // long for a line has three parts or more (no two copies of a word stand together in these paragraphs)
                var i = ws.indexOfFirst { it.box.contains(first.centerX(), first.centerY()) }
                var j = ws.indexOfLast { it.box.contains(second.centerX(), second.centerY()) }
                while (i > 0 && ws[i - 1].text == word) i--
                while (j + 1 < ws.size && ws[j + 1].text == word) j++
                if (i < 1 || j + 1 >= ws.size) continue
                val sel = b.select(part.page, PointF(ws[i - 1].box.centerX(), ws[i - 1].box.centerY()), PointF(ws[j + 1].box.centerX(), ws[j + 1].box.centerY()))!!
                assertEquals("${ws[i - 1].text} $word ${ws[j + 1].text}", sel.text.replace('\n', ' '))
                assertTrue("the selection covers both parts", sel.quads.any { it.contains(first.centerX(), first.centerY()) } && sel.quads.any { it.contains(second.centerX(), second.centerY()) })
                // and a selection of the second part alone is the whole word
                assertEquals(word, b.select(part.page, PointF(second.centerX(), second.centerY()), PointF(second.centerX(), second.centerY()))!!.text)
            }
        }
    }

    /** Soft hyphens do not count in search, a word keeps none, and the page's text has none (L9). */
    @Test fun softHyphensAreInvisibleToSearchWordsAndText() {
        val b = book("Ein Bei${shy}spiel und noch ein Satz mit vielen W${shy}ör${shy}tern.", "Zweiter Absatz ohne Trennung.")
        assertEquals(1, b.search(0, "Beispiel").size)
        assertEquals("across words and case", 1, b.search(0, "ein beispiel UND").size)
        assertEquals("a needle with a soft hyphen finds it too", 1, b.search(0, "Bei${shy}spiel").size)
        assertEquals(1, b.search(0, "vielen Wörtern").size)
        val word = b.words(0).single { it.text.startsWith("Bei") }
        assertEquals("Beispiel", word.text)
        assertEquals("Wörtern.", b.words(0).single { it.text.startsWith("W") }.text)
        val hit = b.search(0, "Beispiel")[0]
        assertTrue("the hit covers the word: $hit ${word.box}", hit.contains(word.box.centerX(), word.box.centerY()))
        assertTrue(b.text(0).contains("Beispiel"))
        assertTrue("no soft hyphen in the page's text", shy !in b.text(0))
        val sel = b.select(0, PointF(word.box.centerX(), word.box.centerY()), PointF(word.box.centerX(), word.box.centerY()))!!
        assertEquals("Beispiel", sel.text)
        // a soft hyphen that breaks the line: the parts carry the whole word
        val c = book((0 until 60).joinToString(" ") { if (it % 3 == 2) compound else "word$it" })
        assertTrue(broken(c).isNotEmpty())
        for (p in 0 until c.pageCount) {
            assertTrue(c.words(p).none { shy in it.text }); assertTrue(shy !in c.text(p))
            val n = c.text(p).split(Regex("\\s+")).count { it == whole }
            if (n > 0) assertEquals("page $p", n, c.search(p, whole).size)
        }
    }
}
