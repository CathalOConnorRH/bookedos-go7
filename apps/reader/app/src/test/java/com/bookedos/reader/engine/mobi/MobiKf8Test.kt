// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** alice.azw3: a KF8 file (version 8, 18 skeletons, 41 fragments, three flows, an NCX index, a cover). */
class MobiKf8Test {

    private val book by lazy { Mobi.open(TestDocs.file("alice.azw3")) }

    @Test fun isReadAsKf8WithItsMetadata() {
        assertTrue(book.kf8)
        assertEquals("Alice's Adventures in Wonderland", book.meta.title)
        assertEquals("Lewis Carroll", book.meta.author)
    }

    @Test fun theWholeTextComesOutOfTheSkeletonsAndFragments() {
        val html = book.html
        assertTrue(html.contains("Down the Rabbit-Hole"))
        assertTrue(html.contains("CHAPTER XII"))
        assertTrue(html.contains("THE END"))
        // The licence heading itself comes after the story (its contents entry is at the front).
        assertTrue(html.lastIndexOf("THE FULL PROJECT GUTENBERG") > html.indexOf("THE END"))
        assertTrue(html.length > 200_000)
        assertTrue(html.contains("Alice’s Adventures in Wonderland"))
        // Fragment text is inside its skeleton's body, not dangling after </html>.
        assertTrue(html.indexOf("Down the Rabbit-Hole") < html.lastIndexOf("</body>"))
        // Every heading the fragments hold is present once: the title, and 16 h2 (front matter, 12 chapters, licence).
        assertEquals(1, Regex("<h1\\b").findAll(html).count())
        assertEquals(16, Regex("<h2\\b").findAll(html).count())
        assertEquals(12, Regex("CHAPTER [IVX]+\\.").findAll(html).map { it.value }.distinct().count())
    }

    @Test fun skeletonsMergeIntoOneDocumentWithPageBreaks() {
        val html = book.html
        assertEquals(1, Regex("<html").findAll(html).count())
        assertEquals(1, Regex("<body").findAll(html).count())
        assertEquals(1, Regex("</html>").findAll(html).count())
        // 18 files become 18 divs separated by 17 page breaks; the body's class survives on the div.
        assertEquals(17, Regex("<mbp:pagebreak/>").findAll(html).count())
        assertTrue(html.contains("<div class=\"x-ebookmaker\" aid=\"1\">"))
        assertFalse(html.contains("<?xml"))
    }

    @Test fun cssFlowsBecomeStylesInTheHead() {
        val head = book.html.substringBefore("</head>")
        assertTrue(head.contains("<style"))
        assertTrue(head.contains(".calibre {"))
        assertTrue(head.contains("@page {"))
        assertFalse(book.html.contains("kindle:flow"))
    }

    @Test fun positionLinksResolveToAnchors() {
        val html = book.html
        assertFalse(html.contains("kindle:pos"))
        // fid 0004 is fragment 4 (insert position 8672) and off 1I is 50: position 8722.
        assertTrue(html.contains("href=\"#pos8722\""))
        val at = html.indexOf("<a id=\"pos8722\"></a>")
        assertTrue(at >= 0)
        assertEquals('<', html[at + "<a id=\"pos8722\"></a>".length])
        assertTrue(html.startsWith("CHAPTER I.", html.indexOf("CHAPTER I.", at)))
    }

    @Test fun contentsComeFromTheKf8Index() {
        assertEquals(16, book.toc.size)
        val chapterOne = book.toc.first { it.first.startsWith("CHAPTER I.") }
        assertEquals("CHAPTER I. Down the Rabbit-Hole", chapterOne.first)
        // Tag 6 is (fragment 4, offset 0): fragment 4's insert position, 8672, where the chapter's div begins.
        assertEquals("pos8672", chapterOne.second)
        val at = book.html.indexOf("<a id=\"pos8672\"></a>")
        assertTrue(at >= 0)
        assertEquals('<', book.html[at + "<a id=\"pos8672\"></a>".length])
        for ((_, id) in book.toc) assertTrue(id, book.html.contains("<a id=\"$id\"></a>"))
    }

    @Test fun coverAndResourcesComeFromTheResourceRecords() {
        val cover = book.meta.cover
        assertNotNull(cover)
        assertEquals(0xFF, cover!![0].toInt() and 0xFF)
        assertTrue(cover.contentEquals(book.resources.read("img1")))
        assertNotNull(book.resources.read("img2"))
        // Record 73 after the two pictures is the FDST record, not an image.
        assertEquals(null, book.resources.read("img3"))
    }

    @Test fun base32IsDigitsThenLetters() {
        assertEquals(10, Kf8.base32("000A"))
        assertEquals(50, Kf8.base32("1I"))
        assertEquals(31, Kf8.base32("V"))
        assertEquals(null, Kf8.base32("W"))
    }
}
