// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** alice.mobi: a KF7 file (version 6, PalmDOC compression, UTF-8, an NCX index, a cover and a thumbnail). */
class MobiKf7Test {

    private val book by lazy { Mobi.open(TestDocs.file("alice.mobi")) }

    @Test fun isReadAsKf7WithItsMetadata() {
        assertFalse(book.kf8)
        assertEquals("Alice's Adventures in Wonderland", book.meta.title)
        assertEquals("Lewis Carroll", book.meta.author)
    }

    @Test fun theWholeTextComesOut() {
        val html = book.html
        assertTrue(html.contains("Down the Rabbit-Hole"))
        assertTrue(html.contains("CHAPTER XII"))
        assertTrue(html.contains("THE END"))
        // The last thing in the file is the Gutenberg licence, after the story.
        assertTrue(html.lastIndexOf("THE FULL PROJECT GUTENBERG") > html.indexOf("THE END"))
        assertTrue(html.length > 200_000)
        // Curly quotes are UTF-8 in this file: decoding must keep them as one character each.
        assertTrue(html.contains("Alice’s Adventures in Wonderland"))
    }

    @Test fun fileposLinksBecomeHrefsToAnchorsAtTheOffset() {
        val html = book.html
        assertFalse(html.contains("filepos="))
        assertTrue(html.contains("href=\"#pos4363\""))
        val anchor = html.indexOf("<a id=\"pos4363\"></a>")
        assertTrue(anchor >= 0)
        // Named by a link and by the contents index alike, but there is one anchor for it.
        assertEquals(anchor, html.lastIndexOf("<a id=\"pos4363\"></a>"))
        // Chapter I's offset points at the paragraph that follows a page break: the anchor lands in front of it.
        assertTrue(html.startsWith("<p ", anchor + "<a id=\"pos4363\"></a>".length))
        assertTrue(html.startsWith("CHAPTER I.", html.indexOf("CHAPTER I.", anchor)))
    }

    @Test fun contentsComeFromTheIndex() {
        assertEquals(16, book.toc.size)
        val chapterOne = book.toc.first { it.first.startsWith("CHAPTER I.") }
        assertEquals("CHAPTER I. Down the Rabbit-Hole", chapterOne.first)
        assertEquals("pos4363", chapterOne.second)
        for ((_, id) in book.toc) assertTrue(id, book.html.contains("<a id=\"$id\"></a>"))
    }

    @Test fun pageBreaksAreKept() {
        assertTrue(book.html.contains("<mbp:pagebreak"))
    }

    @Test fun coverAndImagesComeFromTheImageRecords() {
        val cover = book.meta.cover
        assertNotNull(cover)
        assertEquals(0xFF, cover!![0].toInt() and 0xFF)
        assertEquals(0xD8, cover[1].toInt() and 0xFF)
        // EXTH 201 is 0 here: the cover is the first image record, which "img1" also names.
        assertTrue(cover.contentEquals(book.resources.read("img1")))
        assertNotNull(book.resources.read("img2"))
        assertNull(book.resources.read("img3"))
        assertNull(book.resources.read("img0"))
        assertNull(book.resources.read("cover.jpg"))
    }
}
