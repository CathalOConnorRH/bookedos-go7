// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bookedos.inknotes.data.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * One rule: no two notebooks are called the same thing (2026-09-22). The name is all the
 * library shows you in Recent, in Search and in "Delete X?", so two the same means picking blind.
 * A taken name is never refused, it comes back with " (1)" on it.
 */
@RunWith(RobolectricTestRunner::class)
class LibraryNamesTest {

    private lateinit var library: Library

    @Before fun fresh() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        File(ctx.filesDir, "notebooks").deleteRecursively()
        library = Library(ctx)
    }

    // ---------------------------------------------------------------- the rule itself

    @Test fun `a free name is left exactly as typed`() {
        assertEquals("Meeting notes", Library.uniqueName("Meeting notes", setOf("something else")))
    }

    @Test fun `a taken name counts up`() {
        assertEquals("Notes (1)", Library.uniqueName("Notes", setOf("notes")))
        assertEquals("Notes (2)", Library.uniqueName("Notes", setOf("notes", "notes (1)")))
        assertEquals("Notes (3)", Library.uniqueName("Notes", setOf("notes", "notes (1)", "notes (2)")))
    }

    @Test fun `a name that already ends in a number counts on from there`() {
        assertEquals("Notes (3)", Library.uniqueName("Notes (2)", setOf("notes (2)")))
    }

    @Test fun `case does not make a name different`() {
        assertEquals("NOTES (1)", Library.uniqueName("NOTES", setOf("notes")))
    }

    @Test fun `an empty name becomes Untitled, and the next one Untitled (1)`() {
        assertEquals("Untitled", Library.uniqueName("   ", emptySet()))
        assertEquals("Untitled (1)", Library.uniqueName("", setOf("untitled")))
    }

    // ---------------------------------------------------------------- through the library

    @Test fun `the date the New note card fills in can be used every day of the week`() {
        val a = library.create("09/21/2026")
        val b = library.create("09/21/2026")
        val c = library.create("09/21/2026")
        assertEquals("09/21/2026", a.name)
        assertEquals("09/21/2026 (1)", b.name)
        assertEquals("09/21/2026 (2)", c.name)
        assertEquals(3, library.all().size)                       // three notebooks, not one written over twice
        assertEquals(3, library.all().map { it.id }.toSet().size)  // each with its own directory
    }

    @Test fun `renaming onto a name in use gets a number, keeping its own name does not`() {
        val a = library.create("Journal")
        val b = library.create("Ideas")
        assertEquals("Journal (1)", library.uniqueName("Journal", b.id))
        assertEquals("Ideas", library.uniqueName("Ideas", b.id))   // a no-op rename is not a clash with itself
        assertEquals("Journal", a.name)
    }

    @Test fun `a folder does not let the same name in by the back door`() {
        val a = library.create("Plans")
        val b = library.create("Plans")
        library.move(b, "Work")
        // Recent and Search both reach into folders, so the name has to be free across the library
        assertNotEquals(a.name, library.all().first { it.id == b.id }.name)
    }

    @Test fun `notebooks that were already sharing a name are sorted out, oldest keeps it`() {
        val all = listOf(library.create("a"), library.create("b"), library.create("c"))
        all.forEachIndexed { i, nb -> nb.name = "09/21/2026"; nb.createdAt = 1000L + i; library.write(nb) }

        val loaded = library.all()
        assertTrue(library.dedupeNames(loaded))
        assertEquals(listOf("09/21/2026", "09/21/2026 (1)", "09/21/2026 (2)"),
            loaded.sortedBy { it.createdAt }.map { it.name })

        // and it stuck: reading them back off the disk says the same, and a second pass changes nothing
        val again = library.all()
        assertEquals(listOf("09/21/2026", "09/21/2026 (1)", "09/21/2026 (2)"),
            again.sortedBy { it.createdAt }.map { it.name })
        assertTrue(!library.dedupeNames(again))
    }
}
