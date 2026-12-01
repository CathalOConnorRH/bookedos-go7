// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.html

import com.bookedos.reader.engine.TestDocs
import com.bookedos.reader.engine.css.Css
import com.bookedos.reader.engine.model.Align
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** From tree to blocks: structure, whitespace, styles, ids and links. */
class HtmlBlocksTest {

    private fun blocks(html: String, css: String? = null, publisherStyles: Boolean = true): List<Block> =
        Html.blocks(html, css?.let { Css.parse(it) }, publisherStyles, hrefResolver = { href ->
            when {
                href.startsWith("#") -> Target.Internal(0, href.substring(1))
                Html.hasScheme(href) -> Target.External(href)
                else -> Target.Internal(7, href.substringAfter('#', "").takeIf { it.isNotEmpty() })
            }
        })

    private fun paragraphs(blocks: List<Block>) = blocks.filterIsInstance<Block.Paragraph>()

    @Test fun `alice html is a heading and many paragraphs`() {
        val doc = Html.document(TestDocs.text("alice.html"), publisherStyles = true)
        assertEquals("Alice (HTML)", doc.meta.title)
        val ps = paragraphs(doc.chapters[0].blocks)
        assertEquals(1, ps[0].style.heading)
        assertEquals("Alice in Wonderland", ps[0].text)
        assertTrue("expected 100+ paragraphs, got ${ps.size}", ps.size > 100)
        assertTrue(ps[1].text.startsWith("Alice was beginning to get very tired"))
        assertTrue(ps.all { it.text.isNotBlank() })
    }

    @Test fun `whitespace folds like a browser and stays in pre`() {
        val b = blocks("<div>\n<p>\n  Hello,\n\t <b> big </b>  world \n</p>\n<pre>\n  keep\n   this\n</pre>\n</div>")
        val ps = paragraphs(b)
        assertEquals(2, ps.size)
        assertEquals("Hello, big world", ps[0].text)
        assertEquals(listOf("Hello, ", "big ", "world"), ps[0].runs.map { it.text })   // the space inside <b> stays in the bold run, as browsers keep it
        assertTrue(ps[0].runs[1].style.bold)
        assertTrue(ps[1].style.pre)
        assertEquals("  keep\n   this", ps[1].text)   // the first newline after <pre> goes, the rest stays
        assertTrue(ps[1].runs[0].style.mono)
    }

    @Test fun `br is a newline inside the run text`() {
        val p = paragraphs(blocks("<p>CHAPTER I. <br/>\n Down the Rabbit-Hole</p>"))[0]
        assertEquals("CHAPTER I.\nDown the Rabbit-Hole", p.text)
    }

    @Test fun `text directly in a div is a paragraph of its own`() {
        val ps = paragraphs(blocks("<div>loose text<p>real</p>more loose</div>"))
        assertEquals(listOf("loose text", "real", "more loose"), ps.map { it.text })
    }

    @Test fun `lists carry bullets and numbers`() {
        val ps = paragraphs(blocks("<ul><li>a</li><li>b</li></ul><ol start=\"3\"><li>c</li><li>d</li></ol><ol type=\"i\"><li>e</li></ol>"))
        assertEquals(listOf("•", "•", "3.", "4.", "i."), ps.map { it.style.bullet })
        assertEquals(listOf("a", "b", "c", "d", "e"), ps.map { it.text })
    }

    @Test fun `headings quotes rules images and page breaks`() {
        val b = blocks("<h2 id=\"c1\">Title</h2><blockquote><p>quoted</p></blockquote><hr/><img src=\"pic.jpg\" alt=\"A pic\" width=\"200\" height=\"100px\"/><p style=\"page-break-before: always\">next</p>")
        assertEquals(2, (b[0] as Block.Paragraph).style.heading)
        assertEquals("c1", b[0].id)
        assertTrue((b[1] as Block.Paragraph).style.quote)
        assertTrue(b[2] is Block.Rule)
        val img = b[3] as Block.Image
        assertEquals("pic.jpg", img.href); assertEquals("A pic", img.alt); assertEquals(200, img.width); assertEquals(100, img.height)
        assertTrue(b[4] is Block.PageBreak)
        assertEquals("next", (b[5] as Block.Paragraph).text)
    }

    @Test fun `a page break at the very start or twice in a row is one or none`() {
        val b = blocks("<div class=\"chapter\"><h2>T</h2><p>body</p></div><div class=\"chapter\"><h2>U</h2></div>",
            css = "div.chapter { page-break-before: always } h2 { page-break-before: always }")
        assertFalse(b.first() is Block.PageBreak)
        assertEquals(1, b.count { it is Block.PageBreak })
        assertTrue(b[2] is Block.PageBreak)
    }

    @Test fun `table rows flatten to paragraphs`() {
        val ps = paragraphs(blocks("<table><tr><th>Name</th><th>Age</th></tr><tr><td>Ann</td><td>3</td></tr></table>"))
        assertEquals(2, ps.size)
        assertEquals("Name Age", ps[0].text)
        assertTrue(ps[0].runs[0].style.bold)
        assertEquals("Ann 3", ps[1].text)
    }

    @Test fun `every id lands on a block or on the first run of its element`() {
        val b = blocks("<div id=\"d\"><p id=\"p1\">one <a id=\"anchor\"/>two <span id=\"s\">three</span></p></div><a id=\"loose\"/><p>four</p><div id=\"empty\"></div>")
        val p1 = b[0] as Block.Paragraph
        assertEquals("d", p1.id)                                  // the div's id went to the first block it produced
        assertEquals("p1", p1.runs[0].id)                         // the paragraph's own id, as an anchor run
        assertTrue(p1.runs.any { it.id == "anchor" })
        val three = p1.runs.first { it.id == "s" }
        assertEquals("three", three.text)
        val p2 = b[1] as Block.Paragraph
        assertEquals("loose", p2.id)                              // an anchor between blocks waits for the next block
        val last = b.last() as Block.Paragraph
        assertEquals("empty", last.id)                            // an id with nothing after it still resolves
        assertTrue(last.style.hidden)
    }

    @Test fun `links resolve internal and external through the resolver`() {
        val p = paragraphs(blocks("<p><a href=\"#x\">here</a> <a href=\"ch2.xhtml#y\">there</a> <a href=\"https://example.org/\">out</a> <a>none</a></p>"))[0]
        val here = p.runs.first { it.text == "here" }.link as Target.Internal
        assertEquals(0, here.chapter); assertEquals("x", here.fragment)
        val there = p.runs.first { it.text == "there" }.link as Target.Internal
        assertEquals(7, there.chapter); assertEquals("y", there.fragment)
        assertEquals("https://example.org/", (p.runs.first { it.text == "out" }.link as Target.External).url)
        assertNull(p.runs.first { it.text.trim() == "none" }.link)   // an anchor without href is plain text, merged with the space before it
    }

    @Test fun `inline elements set the run style`() {
        val p = paragraphs(blocks("<p>a<b>b</b><i>i</i><u>u</u><s>s</s><code>c</code><sup>1</sup><sub>2</sub><small>sm</small><big>bg</big><span class=\"x\">x</span></p>"))[0]
        val by = p.runs.associateBy { it.text }
        assertTrue(by["b"]!!.style.bold); assertTrue(by["i"]!!.style.italic); assertTrue(by["u"]!!.style.underline)
        assertTrue(by["s"]!!.style.strike); assertTrue(by["c"]!!.style.mono); assertTrue(by["1"]!!.style.superscript)
        assertTrue(by["2"]!!.style.subscript); assertTrue(by["sm"]!!.style.size < 1f); assertTrue(by["bg"]!!.style.size > 1f)
        assertEquals(by["a"]!!.style, by["x"]!!.style)
    }

    @Test fun `publisher css reaches blocks and runs, and is ignored when turned off`() {
        val css = "p.poem { text-indent: 0; font-size: 90%; margin-top: 1em; text-align: center } .u { text-decoration: underline } h2 { font-size: 175%; font-weight: normal }"
        val html = "<h2>H</h2><p class=\"poem\">line <span class=\"u\">u</span></p><p align=\"right\" style=\"text-indent: 2em\">i</p>"
        val on = paragraphs(blocks(html, css))
        assertEquals(1.75f, on[0].runs[0].style.size, 0.001f); assertFalse(on[0].runs[0].style.bold)
        assertEquals(Align.CENTER, on[1].style.align); assertEquals(0.9f, on[1].style.marginTop, 0.001f); assertEquals(0f, on[1].style.indent, 0.001f)   // 1em of a 90% paragraph
        assertEquals(0.9f, on[1].runs[0].style.size, 0.001f); assertTrue(on[1].runs[1].style.underline)
        assertEquals(Align.END, on[2].style.align); assertEquals(2f, on[2].style.indent, 0.001f)
        val off = paragraphs(blocks(html, css, publisherStyles = false))
        assertEquals(2, off[0].style.heading); assertEquals(1f, off[0].runs[0].style.size, 0.001f); assertFalse(off[0].runs[0].style.bold)
        assertNull(off[1].style.align); assertEquals(1, off[1].runs.size); assertFalse(off[1].runs[0].style.underline)   // no underline, so the span merged into one plain run
        assertNull(off[2].style.align); assertEquals(0f, off[2].style.indent, 0.001f)
    }

    @Test fun `display none hides the content but keeps the id`() {
        val b = blocks("<p>a</p><div id=\"gone\" style=\"display:none\"><p>secret</p></div><p>b</p>")
        assertEquals(3, b.size)
        val hidden = b[1] as Block.Paragraph
        assertTrue(hidden.style.hidden); assertEquals("gone", hidden.id); assertEquals("", hidden.text)
    }

    @Test fun `a drop-cap image inside a paragraph becomes its letter`() {
        val ps = paragraphs(blocks("<p class=\"nind\"><span class=\"letra\"><img alt=\"W\" src=\"w.png\" id=\"w\"/></span>HEN the ladies removed</p>"))
        assertEquals(1, ps.size)
        assertEquals("WHEN the ladies removed", ps[0].text)
        assertNotNull(ps[0].runs.firstOrNull { it.id == "w" })
    }

    @Test fun `a chapter's front matter from the gutenberg alice epub parses without an open paragraph left behind`() {
        val html = "<div class=\"chapter\" id=\"c\"><h2><a id=\"chap01\"/>CHAPTER I.<br/>\nDown the Rabbit-Hole</h2>\n<p>\nAlice was beginning\n</p>\n</div>"
        val b = blocks(html, "div.chapter { page-break-before: always; margin-top: 4em } h2 { text-align: center }")
        val h = b[0] as Block.Paragraph
        assertEquals("c", h.id); assertEquals("chap01", h.runs[0].id)
        assertEquals("CHAPTER I.\nDown the Rabbit-Hole", h.text)
        assertEquals(Align.CENTER, h.style.align); assertEquals(4f, h.style.marginTop, 0.001f)
        assertEquals("Alice was beginning", (b[1] as Block.Paragraph).text)
    }

    @Test fun `a list item holding a paragraph or a div puts its number on the text`() {
        val ps = paragraphs(blocks("<ol>\n<li><p>First</p></li>\n<li><p>Second</p></li>\n</ol><ul><li><div>in div</div></li></ul>"))
        assertEquals(listOf("First", "Second", "in div"), ps.map { it.text })
        assertEquals(listOf("1.", "2.", "•"), ps.map { it.style.bullet })
    }

    @Test fun `an endnote list item keeps its id and its number on the note text`() {
        val ps = paragraphs(blocks("<ol>\n<li id=\"note-1\">\n<p>Note one.</p>\n</li>\n<li id=\"note-2\"><p id=\"p2\">Note two.</p><p>More of two.</p></li>\n</ol>"))
        assertEquals(listOf("Note one.", "Note two.", "More of two."), ps.map { it.text })
        assertEquals(listOf("1.", "2.", null), ps.map { it.style.bullet })
        assertEquals("note-1", ps[0].id)
        assertEquals("note-2", ps[1].id); assertEquals("p2", ps[1].runs[0].id)
    }

    @Test fun `white-space pre-wrap keeps the lines and indents of verse in the reader's own face`() {
        val html = "<p style=\"white-space:pre-wrap;text-align:left\">    Twinkle, twinkle, little star,\n    How I wonder what you are!</p>"
        val p = paragraphs(blocks(html))[0]
        assertEquals("    Twinkle, twinkle, little star,\n    How I wonder what you are!", p.text)
        assertFalse(p.style.pre)
        assertFalse(p.runs[0].style.mono)
        // the publisher's styles off: the style attribute goes, and the verse folds like any paragraph
        assertEquals("Twinkle, twinkle, little star, How I wonder what you are!", paragraphs(blocks(html, publisherStyles = false))[0].text)
    }

    @Test fun `white-space pre-line keeps the line breaks but folds the spaces, and it is inherited`() {
        val css = "div.poem { white-space: pre-line } span.flat { white-space: normal }"
        val html = "<div class=\"poem\"><p>  one   two  \n   three</p><p>four\n<span class=\"flat\">five\nsix</span></p></div><p>seven\neight</p><pre style=\"white-space: pre-wrap\">a  b\nc</pre>"
        val ps = paragraphs(blocks(html, css))
        assertEquals(listOf("one two\nthree", "four\nfive six", "seven eight", "a  b\nc"), ps.map { it.text })
        assertTrue(ps[3].style.pre)
    }

    @Test fun `two br in a row make an empty line, and a paragraph holding only a br is one`() {
        assertEquals("one\n\ntwo", paragraphs(blocks("<p>one<br/><br/>two</p>"))[0].text)
        val ps = paragraphs(blocks("<p>a</p><p><br/></p><p>b</p>"))
        assertEquals(listOf("a", "", "b"), ps.map { it.text })
        // a br at the very end of a paragraph adds nothing, as in a browser, but a second one does
        assertEquals("end", paragraphs(blocks("<p>end <br/></p>"))[0].text)
        assertEquals("end\n", paragraphs(blocks("<p>end<br/><br/></p>"))[0].text)
        // an XHTML br written with its own end tag is one break
        assertEquals("a\nb", paragraphs(blocks("<p>a<br></br>b</p>"))[0].text)
    }

    @Test fun `a document without a head end tag still shows its body`() {
        val doc = Html.document("<html><head><title>T</title><body><p>First.</p></body></html>", publisherStyles = true)
        assertEquals("T", doc.meta.title)
        assertEquals(listOf("First."), paragraphs(doc.chapters[0].blocks).map { it.text })
        // body content before the head end tag, and content after a stray head end tag, are kept
        val early = Html.document("<html><head><title>T</title><link rel=\"stylesheet\" href=\"a.css\"/><p>Early.</p></head><body><p>Late.</p></head><p>Later.</p></body></html>", true)
        assertEquals(listOf("Early.", "Late.", "Later."), paragraphs(early.chapters[0].blocks).map { it.text })
        val loose = Html.document("<html><head><title>T</title>Loose words<body><p>Body.</p></body></html>", true)
        assertEquals(listOf("Loose words", "Body."), paragraphs(loose.chapters[0].blocks).map { it.text })
    }

    @Test fun `a hidden inline element leaves only an anchor in its paragraph`() {
        val b = blocks("<p>Some text<span class=\"pn\" id=\"p5\">5</span> continues here.</p>", ".pn { display: none }")
        assertEquals(1, b.size)
        val p = b[0] as Block.Paragraph
        assertEquals("Some text continues here.", p.text)
        assertTrue(p.runs.any { it.id == "p5" })
        assertFalse(p.style.hidden)
    }

    @Test fun `a no-break space is text, not white space to fold`() {
        val ps = paragraphs(blocks("<div>a</div><div>&nbsp;</div><div>b&nbsp;&nbsp;c</div>"))
        assertEquals(listOf("a", "\u00A0", "b\u00A0\u00A0c"), ps.map { it.text })
    }

    @Test fun `list-style none takes the markers away while the numbering goes on`() {
        val html = "<ul class=\"plain\"><li>a</li></ul><ol style=\"list-style: none\"><li>b</li><li style=\"list-style-type: decimal\">c</li></ol>"
        val on = paragraphs(blocks(html, "ul.plain { list-style-type: none }"))
        assertEquals(listOf(null, null, "2."), on.map { it.style.bullet })
        val off = paragraphs(blocks(html, "ul.plain { list-style-type: none }", publisherStyles = false))
        assertEquals(listOf("•", "1.", "2."), off.map { it.style.bullet })
        // a list inside has its own type again, as the standard's sheet gives every list one
        val nested = paragraphs(blocks("<div class=\"toc\"><ul><li>a<ul style=\"list-style: none\"><li>b<ol><li>c</li></ol></li></ul></li></ul></div>", "div.toc { list-style-type: none }"))
        assertEquals(listOf("•", null, "1."), nested.map { it.style.bullet })
    }

    @Test fun `a named anchor is a link target like an id`() {
        val b = blocks("<p><a name=\"here\"></a>Text</p><a name=\"loose\"></a><p>More</p>")
        assertEquals("here", (b[0] as Block.Paragraph).runs[0].id)
        assertEquals("loose", b[1].id)
    }

    @Test fun `comment markers around a style body do not cost its first rule`() {
        val doc = Html.document("<html><head><style><!--\np.a { text-align: center }\n--></style></head><body><p class=\"a\">x</p></body></html>", true)
        assertEquals(Align.CENTER, paragraphs(doc.chapters[0].blocks)[0].style.align)
    }

    @Test fun `a heading closed by another level's end tag does not style what follows`() {
        val ps = paragraphs(blocks("<h2>Title</h3><p>Body</p>"))
        assertEquals(listOf("Title", "Body"), ps.map { it.text })
        assertFalse(ps[1].runs[0].style.bold)
        assertEquals(1f, ps[1].runs[0].style.size, 0.001f)
    }
}
