// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.data.Library
import com.bookedos.inknotes.data.Template
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The order the shelf lists notes in (the owner's layout, 2026-09-22): Recent, Name or Created, from
 * the Sort control beside the Notes heading. Pinned notes come first whichever is picked, because
 * that is the whole of what pinning does.
 */
class LibrarySortTest {

    private fun nb(name: String, created: Long, opened: Long, pinned: Boolean = false) =
        Library.Notebook(File("nb-$created"), name, Template.RULED, mutableListOf(1), created, opened, pinned)

    private val journal = nb("Journal", created = 100, opened = 300)
    private val apples = nb("apples", created = 200, opened = 100)
    private val zebra = nb("Zebra", created = 300, opened = 200)
    private val books = listOf(journal, apples, zebra)

    @Test fun `recent is last open first`() {
        assertEquals(listOf("Journal", "Zebra", "apples"), Library.sorted(books, 0).map { it.name })
    }

    @Test fun `name ignores case`() {
        assertEquals(listOf("apples", "Journal", "Zebra"), Library.sorted(books, 1).map { it.name })
    }

    @Test fun `created is newest made first`() {
        assertEquals(listOf("Zebra", "apples", "Journal"), Library.sorted(books, 2).map { it.name })
    }

    @Test fun `a pinned note is first in every order`() {
        val pinned = nb("zzz last by every measure", created = 1, opened = 1, pinned = true)
        for (order in 0..2) {
            assertEquals("order $order", "zzz last by every measure", Library.sorted(books + pinned, order).first().name)
        }
    }

    @Test fun `an order nobody set falls back to recent`() {
        assertEquals(Library.sorted(books, 0).map { it.name }, Library.sorted(books, 7).map { it.name })
    }

    /** The arrow in the menu: up is A first and oldest first, down is the other way round. */
    @Test fun `ascending turns each order over`() {
        assertEquals(listOf("apples", "Zebra", "Journal"), Library.sorted(books, 0, ascending = true).map { it.name })
        assertEquals(listOf("Zebra", "Journal", "apples"), Library.sorted(books, 1, ascending = false).map { it.name })
        assertEquals(listOf("Journal", "apples", "Zebra"), Library.sorted(books, 2, ascending = true).map { it.name })
    }

    @Test fun `left alone, name reads A to Z and the dates read newest first`() {
        assertEquals(Library.sorted(books, 1, ascending = true).map { it.name }, Library.sorted(books, 1).map { it.name })
        assertEquals(Library.sorted(books, 0, ascending = false).map { it.name }, Library.sorted(books, 0).map { it.name })
        assertEquals(Library.sorted(books, 2, ascending = false).map { it.name }, Library.sorted(books, 2).map { it.name })
    }

    @Test fun `a pinned note is still first when the arrow is turned over`() {
        val pinned = nb("aaa first by every measure", created = 999, opened = 999, pinned = true)
        for (order in 0..2) for (asc in listOf(true, false)) {
            assertEquals("order $order asc $asc", "aaa first by every measure",
                Library.sorted(books + pinned, order, asc).first().name)
        }
    }
}
