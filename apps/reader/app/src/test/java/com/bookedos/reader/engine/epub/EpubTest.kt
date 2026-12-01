// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.epub

import com.bookedos.reader.engine.TestDocs
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** The EPUB reader on the sample books: a Gutenberg EPUB 2 (alice), an EPUB 3 with pictures (harbour, made by
 * tools/reader/make_test_epub.py) and a damaged file. */
class EpubTest {

    private val alice: Doc by lazy { Epub.open(TestDocs.file("alice.epub"), publisherStyles = true) }
    private val harbour: Doc by lazy { Epub.open(TestDocs.file("harbour.epub"), publisherStyles = true) }

    private fun text(doc: Doc, chapter: Int) = doc.chapters[chapter].blocks.filterIsInstance<Block.Paragraph>().joinToString("\n") { it.text }

    @Test fun `alice has a title, an author and a cover`() {
        assertEquals("Alice's Adventures in Wonderland", alice.meta.title)
        assertEquals("Lewis Carroll", alice.meta.author)
        assertNotNull(alice.meta.cover)
        assertTrue(alice.meta.cover!!.size > 10_000)
    }

    @Test fun `alice has twelve chapters plus front matter, in spine order`() {
        assertEquals(14, alice.chapters.size)
        assertEquals("OEBPS/wrap0000.html", alice.chapters[0].href)
        assertTrue(alice.chapters[2].href.endsWith("11-h-1.htm.html"))
        assertTrue(alice.chapters.drop(1).all { it.blocks.isNotEmpty() })
    }

    @Test fun `alice contents come from the ncx with chapter titles and resolved targets`() {
        val titles = alice.toc.map { it.title }
        assertTrue(titles.toString(), titles.any { it.contains("Down the Rabbit-Hole") })
        assertTrue(titles.any { it.contains("A Mad Tea-Party") })
        assertTrue(alice.toc.size >= 12)
        val first = alice.toc.first { it.title.contains("Down the Rabbit-Hole") }
        assertEquals(2, first.target!!.chapter)
        assertEquals("pgepubid00003", first.target!!.fragment)
        assertTrue(alice.toc.all { it.depth == 0 })
    }

    @Test fun `alice's first chapter reads down the rabbit hole`() {
        val t = text(alice, 2)
        assertTrue(t.contains("Down the Rabbit-Hole"))
        assertTrue(t.contains("Alice was beginning to get very tired of sitting by her sister on the bank"))
        val heading = alice.chapters[2].blocks.filterIsInstance<Block.Paragraph>().first()
        assertEquals(2, heading.style.heading)
        assertEquals("pgepubid00003", heading.id)                       // the div.chapter id, on the first block it produced
        assertTrue(heading.runs.any { it.id == "chap01" })              // the empty anchor inside the heading
    }

    @Test fun `alice's contents targets point at blocks that carry those ids`() {
        for (entry in alice.toc) {
            val target = entry.target ?: continue
            val fragment = target.fragment ?: continue
            val blocks = alice.chapters[target.chapter].blocks
            val hit = blocks.any { b -> b.id == fragment || (b is Block.Paragraph && b.runs.any { it.id == fragment }) }
            assertTrue("${entry.title} -> $fragment not found in chapter ${target.chapter}", hit)
        }
    }

    @Test fun `alice's cover page is an image that resolves through resources`() {
        val image = alice.chapters[0].blocks.filterIsInstance<Block.Image>().single()
        assertEquals("3809243430796983855_cover.jpg", image.href)
        val bytes = alice.resources.read(image.href)
        assertNotNull(bytes)
        assertEquals(53578, bytes!!.size)
        assertNull(alice.resources.read("missing.png"))
    }

    @Test fun `alice's internal links resolve to chapter indexes, external ones to urls`() {
        val links = alice.chapters.flatMap { c -> c.blocks.filterIsInstance<Block.Paragraph>().flatMap { it.runs } }.mapNotNull { it.link }
        val internal = links.filterIsInstance<Target.Internal>()
        val external = links.filterIsInstance<Target.External>()
        assertTrue(internal.isNotEmpty())
        assertTrue(internal.any { it.chapter == 2 && it.fragment == "chap01" })
        assertTrue(external.any { it.url.startsWith("https://www.gutenberg.org") })
    }

    @Test fun `alice's publisher css applies, centered headings and indented paragraphs, and is dropped when off`() {
        val blocks = alice.chapters[3].blocks
        val heading = blocks.filterIsInstance<Block.Paragraph>().first { it.style.heading == 2 }
        assertEquals(com.bookedos.reader.engine.model.Align.CENTER, heading.style.align)
        assertEquals(1.75f, heading.runs.first { it.text.isNotEmpty() }.style.size, 0.001f)
        val body = blocks.filterIsInstance<Block.Paragraph>().first { it.style.heading == 0 && it.text.length > 40 }
        assertEquals(1f, body.style.indent, 0.001f)
        assertEquals(com.bookedos.reader.engine.model.Align.JUSTIFY, body.style.align)
        val plain = Epub.open(TestDocs.file("alice.epub"), publisherStyles = false)
        val plainHeading = plain.chapters[3].blocks.filterIsInstance<Block.Paragraph>().first { it.style.heading == 2 }
        assertNull(plainHeading.style.align)
        assertEquals(1f, plainHeading.runs.first { it.text.isNotEmpty() }.style.size, 0.001f)
    }

    @Test fun `harbour has metadata, a nav contents list and nine spine items`() {
        assertEquals("The Quiet Harbour", harbour.meta.title)
        assertEquals("BookedOS Sample Text", harbour.meta.author)
        assertNotNull(harbour.meta.cover)
        assertEquals(9, harbour.chapters.size)               // cover page, six parts, colophon, the contents page (linear="no")
        assertEquals(61, harbour.toc.size)
        assertEquals("The Quiet Harbour", harbour.toc[0].title)
        assertEquals(1, harbour.toc[0].target!!.chapter)    // the first part, after the cover page
        val eleven = harbour.toc.first { it.title.contains("Chapter XI.") }
        assertEquals(2, eleven.target!!.chapter)
    }

    @Test fun `every image in harbour resolves to bytes`() {
        val images = harbour.chapters.flatMap { it.blocks.filterIsInstance<Block.Image>() }
        assertTrue("expected many images, got ${images.size}", images.size > 40)
        for (image in images) {
            val bytes = harbour.resources.read(image.href)
            assertNotNull("no bytes for ${image.href}", bytes)
            assertTrue(image.href, bytes!!.size > 100)
        }
    }

    @Test fun `harbour's drop caps read as whole words`() {
        assertTrue(text(harbour, 1).contains("IT is a rule of the harbour"))           // a letter in a span
        assertTrue(text(harbour, 2).contains("WHEN the boats came home after dark"))   // a picture with alt text in a span
    }

    @Test fun `a truncated epub throws one readable exception`() {
        try {
            Epub.open(TestDocs.file("broken.epub"), publisherStyles = true)
            fail("expected EngineException")
        } catch (e: EngineException) {
            assertTrue(e.message!!, e.message!!.startsWith("not an EPUB"))
        }
    }

    @Test fun `a file that is not a zip, and a zip without container or spine, all throw the same type`() {
        val notZip = TestDocs.file("alice.html")
        try { Epub.open(notZip, true); fail() } catch (e: EngineException) { assertTrue(e.message!!.contains("zip")) }
        try { Epub.open(File("/nonexistent/none.epub"), true); fail() } catch (e: EngineException) { assertTrue(e.message!!.contains("missing")) }
        val tmp = File.createTempFile("engine", ".epub")
        try {
            java.util.zip.ZipOutputStream(tmp.outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("mimetype")); z.write("application/epub+zip".toByteArray()); z.closeEntry() }
            try { Epub.open(tmp, true); fail() } catch (e: EngineException) { assertEquals("not an EPUB: no container.xml", e.message) }
            java.util.zip.ZipOutputStream(tmp.outputStream()).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml")); z.write("<container><rootfiles><rootfile full-path=\"book.opf\"/></rootfiles></container>".toByteArray()); z.closeEntry()
                z.putNextEntry(java.util.zip.ZipEntry("book.opf")); z.write("<package><manifest><item id=\"a\" href=\"a.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine></spine></package>".toByteArray()); z.closeEntry()
            }
            try { Epub.open(tmp, true); fail() } catch (e: EngineException) { assertTrue(e.message!!, e.message!!.contains("reading order")) }
        } finally { tmp.delete() }
    }

    @Test fun `hrefs resolve relative to the package with dot-dot and percent escapes`() {
        assertEquals("OEBPS/images/a b.jpg", ZipPaths.resolve("OEBPS/text/ch1.xhtml", "../images/a%20b.jpg"))
        assertEquals("images/x.png", ZipPaths.resolve("ch1.xhtml", "./images/x.png"))
        assertEquals("x.png", ZipPaths.resolve("OEBPS/ch1.xhtml", "/x.png"))
        assertEquals("a.jpg", ZipPaths.resolve("ch1.xhtml", "../../a.jpg"))
        assertEquals("images/a.jpg", ZipPaths.relative("OEBPS", "OEBPS/images/a.jpg"))
        assertEquals("../a.jpg", ZipPaths.relative("OEBPS", "a.jpg"))
        assertEquals("a.jpg", ZipPaths.relative("", "a.jpg"))
    }

    @Test fun `a minimal epub 3 with a nested nav and a stylesheet reads end to end`() {
        val tmp = File.createTempFile("engine", ".epub")
        try {
            java.util.zip.ZipOutputStream(tmp.outputStream()).use { z ->
                fun put(name: String, body: String) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry() }
                put("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"book/pkg.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>")
                put("book/pkg.opf", "<package version=\"3.0\"><metadata><dc:title>Tiny</dc:title><dc:creator>Me</dc:creator></metadata>" +
                    "<manifest><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/><item id=\"c1\" href=\"text/one.xhtml\" media-type=\"application/xhtml+xml\"/>" +
                    "<item id=\"c2\" href=\"text/two.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"css\" href=\"style/s.css\" media-type=\"text/css\"/><item id=\"pic\" href=\"img/p.png\" media-type=\"image/png\" properties=\"cover-image\"/></manifest>" +
                    "<spine><itemref idref=\"c1\"/><itemref idref=\"c2\"/></spine></package>")
                put("book/nav.xhtml", "<html><body><nav epub:type=\"toc\"><ol><li><a href=\"text/one.xhtml\">One</a><ol><li><a href=\"text/one.xhtml#s1\">One point one</a></li></ol></li><li><a href=\"text/two.xhtml\">Two</a></li></ol></nav></body></html>")
                put("book/text/one.xhtml", "<html><head><link rel=\"stylesheet\" href=\"../style/s.css\"/></head><body><h1>One</h1><p class=\"big\" id=\"s1\">Section <a href=\"two.xhtml#top\">go</a></p><img src=\"../img/p.png\"/></body></html>")
                put("book/text/two.xhtml", "<html><body><p id=\"top\">Two</p></body></html>")
                put("book/style/s.css", ".big { font-size: 200% }")
                put("book/img/p.png", "PNGBYTES")
            }
            val doc = Epub.open(tmp, publisherStyles = true)
            assertEquals("Tiny", doc.meta.title); assertEquals("Me", doc.meta.author)
            assertEquals("PNGBYTES", String(doc.meta.cover!!))
            assertEquals(listOf("One", "One point one", "Two"), doc.toc.map { it.title })
            assertEquals(listOf(0, 1, 0), doc.toc.map { it.depth })
            assertEquals("s1", doc.toc[1].target!!.fragment); assertEquals(0, doc.toc[1].target!!.chapter); assertEquals(1, doc.toc[2].target!!.chapter)
            val one = doc.chapters[0].blocks
            val section = one.filterIsInstance<Block.Paragraph>().first { it.id == "s1" }
            assertEquals(2f, section.runs[0].style.size, 0.001f)
            val go = section.runs.first { it.text == "go" }.link as Target.Internal
            assertEquals(1, go.chapter); assertEquals("top", go.fragment)
            val image = one.filterIsInstance<Block.Image>().single()
            assertEquals("img/p.png", image.href)
            assertEquals("PNGBYTES", String(doc.resources.read(image.href)!!))
        } finally { tmp.delete() }
    }
}
