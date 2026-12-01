// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import com.bookedos.reader.data.Chapters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The status line's chapter: the entry a page is in, found from the cached starts, with the gaps handled. */
class ChaptersTest {

    // a part and its first chapter start on one page; an untitled entry and one that did not resolve
    private val book = Chapters.of(listOf(
        "Contents" to 2,
        "Part One" to 5, "Chapter 1\n  The Beginning" to 5, "Chapter 2" to 20,
        "" to 30,
        "Broken link" to -1,
        "Part Two" to 40, "Chapter 3" to 40,
    ))

    @Test fun `nothing before the first entry`() {
        assertEquals("", book.titleAt(0)); assertEquals("", book.titleAt(1))
    }

    @Test fun `the page an entry starts on and the pages after it`() {
        assertEquals("Contents", book.titleAt(2)); assertEquals("Contents", book.titleAt(4))
        assertEquals("Chapter 2", book.titleAt(20)); assertEquals("Chapter 2", book.titleAt(39))
    }

    @Test fun `several on one page, the last in contents order wins, the most specific`() {
        assertEquals("Chapter 1 The Beginning", book.titleAt(5))   // whitespace folded to one line
        assertEquals("Chapter 3", book.titleAt(40)); assertEquals("Chapter 3", book.titleAt(900))
    }

    @Test fun `an untitled entry keeps the chapter before it, an unresolved one is ignored`() {
        assertEquals("Chapter 2", book.titleAt(30)); assertEquals("Chapter 2", book.titleAt(35))
    }

    @Test fun `contents out of reading order are read by page`() {
        val c = Chapters.of(listOf("Epilogue" to 90, "Prologue" to 1, "Middle" to 50))
        assertEquals("Prologue", c.titleAt(10)); assertEquals("Middle", c.titleAt(60)); assertEquals("Epilogue", c.titleAt(95))
        assertEquals(50, c.endOf(10, 100)); assertEquals(100, c.endOf(95, 100))
    }

    @Test fun `the next start, untitled entries included, as time left in chapter had it`() {
        assertEquals(2, book.endOf(0, 100)); assertEquals(5, book.endOf(2, 100)); assertEquals(20, book.endOf(5, 100))
        assertEquals(30, book.endOf(20, 100)); assertEquals(40, book.endOf(30, 100)); assertEquals(100, book.endOf(40, 100))
    }

    @Test fun `no contents, no chapter, the book is one chapter`() {
        val none = Chapters.of(emptyList())
        assertTrue(none.isEmpty); assertEquals("", none.titleAt(3)); assertEquals(77, none.endOf(3, 77))
        val unresolved = Chapters.of(listOf("x" to -1))
        assertTrue(unresolved.isEmpty); assertEquals("", unresolved.titleAt(0))
    }

    /** The owner, 2026-09-23: Life of Pi's status line said only "1". */
    @Test fun aNumberOnlyTitleReadsAsAChapter() {
        for ((given, shown) in listOf("1" to "Chapter 1", " 12 " to "Chapter 12", "12." to "Chapter 12", "IV" to "Chapter IV", "XIX" to "Chapter XIX",
                "Toronto and Pondicherry" to "Toronto and Pondicherry", "Chapter 3" to "Chapter 3", "1984" to "1984", "I, Robot" to "I, Robot",
                "iv" to "iv", "CIVIL" to "CIVIL", "" to "", "12345" to "12345"))
            org.junit.Assert.assertEquals(given, shown, com.bookedos.reader.data.Chapters.displayName(given))
    }
}
