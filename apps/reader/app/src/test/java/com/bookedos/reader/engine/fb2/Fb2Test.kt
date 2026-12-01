// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fb2

import com.bookedos.reader.engine.model.Align
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Target
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.Charset
import java.util.Base64

/** FictionBook 2 to the model: the sample book (testdocs/alice.fb2) and small books written here for each construct. */
class Fb2Test {

    private fun testdoc(name: String): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) { val f = File(d, "testdocs/$name"); if (f.exists()) return f; d = d.parentFile }
        error("testdocs/$name not found from ${System.getProperty("user.dir")}")
    }

    private fun book(body: String, description: String = "", binaries: String = ""): Doc = Fb2.open((
        "<?xml version=\"1.0\"?>\n" +
        "<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" xmlns:l=\"http://www.w3.org/1999/xlink\">" +
        "<description><title-info>$description</title-info></description><body>$body</body>$binaries</FictionBook>").byteInputStream())

    private val Doc.blocks get() = chapters[0].blocks
    private val Doc.paragraphs get() = blocks.filterIsInstance<Block.Paragraph>()

    // ------------------------------------------------------------------ the sample book

    private val alice by lazy { Fb2.open(testdoc("alice.fb2")) }

    @Test fun aliceTitleAndAuthor() {
        assertEquals("Alice (FB2)", alice.meta.title)
        assertEquals("Lewis Carroll", alice.meta.author)
        assertNull(alice.meta.cover)
    }

    @Test fun aliceIsOneChapter() {
        assertEquals(1, alice.chapters.size)
        assertEquals("", alice.chapters[0].href)
    }

    @Test fun aliceChapterTitleIsAHeading() {
        val first = alice.blocks[0] as Block.Paragraph
        assertEquals("Chapter I", first.text)
        assertEquals(1, first.style.heading)
    }

    @Test fun aliceParagraphsCarryTheText() {
        val body = alice.paragraphs.filter { it.style.heading == 0 }
        assertEquals(120, body.size)
        assertTrue(body[0].text.startsWith("Alice was beginning to get very tired"))
        assertTrue(body.any { "rabbit-hole" in it.text })
        assertTrue(body.any { "White Rabbit" in it.text })
    }

    @Test fun aliceContentsListTheChapter() {
        assertEquals(1, alice.toc.size)
        val e = alice.toc[0]
        assertEquals("Chapter I", e.title)
        assertEquals(0, e.depth)
        assertEquals(0, e.target!!.chapter)
        assertNotNull(e.target!!.fragment)
        assertEquals(e.target!!.fragment, alice.blocks[0].id)
    }

    // ------------------------------------------------------------------ structure

    @Test fun nestedSectionsGiveDepthsAndHeadingLevels() {
        val d = book("<section id=\"part1\"><title><p>Part One</p></title>" +
            "<section><title><p>Chapter 1</p><p>The Start</p></title><p>One.</p></section>" +
            "<section><title><p>Chapter 2</p></title><p>Two.</p></section></section>")
        assertEquals(listOf("Part One", "Chapter 1 The Start", "Chapter 2"), d.toc.map { it.title })
        assertEquals(listOf(0, 1, 1), d.toc.map { it.depth })
        assertEquals("part1", d.toc[0].target!!.fragment)
        val headings = d.paragraphs.filter { it.style.heading > 0 }
        assertEquals(listOf(1, 2, 2, 2), headings.map { it.style.heading })
        // every contents entry lands on a block that carries its id
        for (e in d.toc) assertTrue(e.title, d.blocks.any { it.id == e.target!!.fragment })
    }

    @Test fun bodyTitleIsAHeadingButNotInTheContents() {
        val d = book("<title><p>The Book</p></title><section><title><p>One</p></title><p>x</p></section>")
        assertEquals(1, (d.blocks[0] as Block.Paragraph).style.heading)
        assertEquals(listOf("One"), d.toc.map { it.title })
    }

    @Test fun epigraphAndCiteAreQuotes() {
        val d = book("<section><epigraph><p>Old words.</p><text-author>Someone</text-author></epigraph>" +
            "<cite><p>Quoted.</p></cite><p>Body.</p></section>")
        val (epi, author, cite, body) = d.paragraphs
        assertTrue(epi.style.quote); assertTrue(epi.runs.all { it.style.italic })
        assertEquals(Align.END, author.style.align); assertTrue(author.style.quote)
        assertTrue(cite.style.quote); assertFalse(cite.runs[0].style.italic)
        assertFalse(body.style.quote); assertFalse(body.runs[0].style.italic)
    }

    @Test fun poemLinesAreCenteredAndStanzasSpaced() {
        val d = book("<section><poem><title><p>Song</p></title><stanza><v>Line one</v><v>Line two</v></stanza>" +
            "<stanza><v>Line three</v></stanza><text-author>Bard</text-author></poem></section>")
        val ps = d.paragraphs
        assertEquals(Align.CENTER, ps[0].style.align); assertTrue(ps[0].runs[0].style.bold); assertEquals(0, ps[0].style.heading)
        assertEquals(listOf("Line one", "Line two", "Line three"), ps.subList(1, 4).map { it.text })
        assertTrue(ps.subList(1, 4).all { it.style.align == Align.CENTER })
        assertEquals(0f, ps[2].style.marginTop); assertEquals(1f, ps[3].style.marginTop)
        assertEquals(Align.END, ps[4].style.align)
    }

    @Test fun subtitleIsACenteredHeading() {
        val d = book("<section><title><p>One</p></title><subtitle>Part a</subtitle><p>x</p></section>")
        val sub = d.paragraphs[1]
        assertEquals("Part a", sub.text)
        assertEquals(2, sub.style.heading)
        assertEquals(Align.CENTER, sub.style.align)
    }

    @Test fun emptyLinesSpaceTheNextParagraph() {
        val d = book("<section><p>a</p><empty-line/><p>b</p><empty-line/><empty-line/><p>c</p></section>")
        assertEquals(listOf(0f, 1f, 2f), d.paragraphs.map { it.style.marginTop })
    }

    // ------------------------------------------------------------------ inline

    @Test fun inlineStylesBecomeRuns() {
        val d = book("<section><p>Plain <emphasis>italic <strong>both</strong></emphasis>\n  <strikethrough>gone</strikethrough> " +
            "x<sup>2</sup> H<sub>2</sub>O <code>mono</code></p></section>")
        val p = d.paragraphs[0]
        assertEquals("Plain italic both gone x2 H2O mono", p.text)
        val by = p.runs.associateBy { it.text.trim() }
        assertTrue(by["italic"]!!.style.italic); assertFalse(by["italic"]!!.style.bold)
        assertTrue(by["both"]!!.style.italic && by["both"]!!.style.bold)
        assertTrue(by["gone"]!!.style.strike)
        assertTrue(by["2"]!!.style.superscript || p.runs.any { it.text == "2" && it.style.superscript })
        assertTrue(p.runs.any { it.text == "2" && it.style.subscript })
        assertTrue(by["mono"]!!.style.mono)
        assertFalse(p.runs[0].style.italic)
    }

    @Test fun linksResolveToTargets() {
        val d = book("<section id=\"s\"><p>See <a l:href=\"#n1\" type=\"note\">1</a> and <a l:href=\"https://example.org/x\">the site</a>.</p></section>" +
            "<section id=\"n1\"><p>The note.</p></section>")
        val p = d.paragraphs[0]
        val note = p.runs.first { it.text == "1" }.link as Target.Internal
        assertEquals(0, note.chapter); assertEquals("n1", note.fragment)
        assertEquals("https://example.org/x", (p.runs.first { it.text == "the site" }.link as Target.External).url)
        assertNull(p.runs[0].link)
        assertEquals("n1", d.paragraphs[1].id)
    }

    @Test fun picturesComeFromTheBinaries() {
        val bytes = byteArrayOf(9, 4, 7, 1, 8, 2, 6)
        val b64 = Base64.getEncoder().encodeToString(bytes)
        val d = book("<section><image l:href=\"#pic\" alt=\"A map\"/><p>text</p></section>",
            "<coverpage><image l:href=\"#pic\"/></coverpage>",
            "<binary id=\"pic\" content-type=\"image/png\">${b64.substring(0, 4)}\n${b64.substring(4)}</binary>")
        val img = d.blocks[0] as Block.Image
        assertEquals("pic", img.href); assertEquals("A map", img.alt)
        assertArrayEquals(bytes, d.resources.read("pic"))
        assertArrayEquals(bytes, d.resources.read("#pic"))
        assertNull(d.resources.read("other"))
        assertArrayEquals(bytes, d.meta.cover)
    }

    @Test fun paragraphIdsAndSectionIdsLand() {
        val d = book("<section id=\"ch\"><p id=\"p1\">first</p><p id=\"p2\">second</p></section>")
        val (a, b) = d.paragraphs
        assertEquals("ch", a.id); assertEquals("p1", a.runs[0].id)
        assertEquals("p2", b.id)
    }

    // ------------------------------------------------------------------ metadata

    @Test fun severalAuthorsAreJoinedAndANicknameStandsIn() {
        val d = book("<section><p>x</p></section>",
            "<book-title> The  Title </book-title><author><first-name>Ann</first-name><middle-name>B</middle-name><last-name>Cole</last-name></author>" +
            "<author><nickname>zed</nickname></author><translator><first-name>Not</first-name><last-name>Counted</last-name></translator>")
        assertEquals("The Title", d.meta.title)
        assertEquals("Ann B Cole, zed", d.meta.author)
    }

    // ------------------------------------------------------------------ tolerance

    @Test fun aTruncatedFileKeepsWhatWasRead() {
        val whole = "<?xml version=\"1.0\"?><FictionBook><body><section><title><p>One</p></title><p>First.</p><p>Second.</p><p>Third and then it st"
        val d = Fb2.open(whole.byteInputStream())
        assertEquals(listOf("One", "First.", "Second."), d.paragraphs.map { it.text })
        assertEquals(listOf("One"), d.toc.map { it.title })
    }

    @Test fun aFileThatIsNotXmlIsAnEmptyBook() {
        val d = Fb2.open("hello, not a book".byteInputStream())
        assertEquals(1, d.chapters.size)
        assertTrue(d.blocks.isEmpty())
        assertEquals("", d.meta.title)
        assertTrue(d.toc.isEmpty())
    }

    @Test fun anUndeclaredLinkPrefixStillParses() {
        // xmlns:l missing, as in some files in the wild: the picture and the text after it must still come through
        val xml = "<?xml version=\"1.0\"?><FictionBook><body><section><image l:href=\"#a\"/><p>after</p></section></body>" +
            "<binary id=\"a\">AQID</binary></FictionBook>"
        val d = Fb2.open(xml.byteInputStream())
        assertEquals("a", (d.blocks[0] as Block.Image).href)
        assertEquals("after", d.paragraphs[0].text)
        assertArrayEquals(byteArrayOf(1, 2, 3), d.resources.read("a"))
    }

    @Test fun theDeclaredEncodingIsHonoured() {
        val text = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><FictionBook><body><section><p>café</p></section></body></FictionBook>"
        val d = Fb2.open(text.toByteArray(Charsets.ISO_8859_1).inputStream())
        assertEquals("café", d.paragraphs[0].text)
    }

    @Test fun aWindows1251BookReadsInCyrillic() {
        // Android's parser would read these bytes as UTF-8 whatever the declaration says; the reader decodes them itself
        val text = "<?xml version=\"1.0\" encoding=\"windows-1251\"?><FictionBook><description><title-info><book-title>Алиса</book-title>" +
            "</title-info></description><body><section><p>Алиса в Стране чудес</p></section></body></FictionBook>"
        val d = Fb2.open(text.toByteArray(Charset.forName("windows-1251")).inputStream())
        assertEquals("Алиса", d.meta.title)
        assertEquals(listOf("Алиса в Стране чудес"), d.paragraphs.map { it.text })
    }

    @Test fun aByteOrderMarkNamesTheEncoding() {
        val text = "<?xml version=\"1.0\"?><FictionBook><body><section><p>Жизнь</p></section></body></FictionBook>"
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        assertEquals("Жизнь", Fb2.open(utf16.inputStream()).paragraphs[0].text)
        val utf8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
        assertEquals("Жизнь", Fb2.open(utf8.inputStream()).paragraphs[0].text)
    }

    @Test fun aStrayByteInAUtf8BookDoesNotEndTheBook() {
        // one Latin-1 byte (an e with an acute) in a UTF-8 file: the parser alone stops there and the rest of the book is lost
        val bytes = "<?xml version=\"1.0\"?><FictionBook><body><section><p>one</p><p>caf".toByteArray(Charsets.UTF_8) + byteArrayOf(0xE9.toByte()) +
            "</p><p>two</p></section></body></FictionBook>".toByteArray(Charsets.UTF_8)
        val d = Fb2.open(bytes.inputStream())
        assertEquals(listOf("one", "caf\uFFFD", "two"), d.paragraphs.map { it.text })
    }

    @Test fun aNoBreakSpaceIsKeptAndNotFolded() {
        val d = book("<section><p>a&#160;&#160;b</p><p>&#160;</p><p>c</p><p> &#160; </p></section>")
        assertEquals(listOf("a\u00A0\u00A0b", "\u00A0", "c", "\u00A0"), d.paragraphs.map { it.text })
    }

    @Test fun externalEntitiesAreNeverFetched() {
        val xml = "<?xml version=\"1.0\"?><!DOCTYPE FictionBook [<!ENTITY x SYSTEM \"file:///etc/hosts\">]>" +
            "<FictionBook><body><section><p>a&x;b</p></section></body></FictionBook>"
        val d = Fb2.open(xml.byteInputStream())
        assertTrue(d.paragraphs.isEmpty() || d.paragraphs[0].text == "ab")
    }
}
