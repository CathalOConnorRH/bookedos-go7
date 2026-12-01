// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.content.Context
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.bookedos.inknotes.data.Library
import com.bookedos.inknotes.data.Page
import com.bookedos.inknotes.data.PageIndex
import com.bookedos.inknotes.data.Search
import com.bookedos.inknotes.ink.TextBox
import com.bookedos.inknotes.recognize.RecognizedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Title search (2026-09-22), which took the PDF filter's place. The name of a notebook is
 * what people reach for first, and it was the one thing search could not find: it needs no
 * recognition pass, so it answers even for pages that have never been read.
 */
@RunWith(RobolectricTestRunner::class)
class SearchTitleTest {

    private lateinit var library: Library

    @Before fun fresh() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        File(ctx.filesDir, "notebooks").deleteRecursively()
        library = Library(ctx)
    }

    private fun bounds(@Suppress("UNUSED_PARAMETER") ids: List<Long>) = RectF(10f, 20f, 110f, 40f)

    /** Writes a recognition index for a page, which is what handwriting search reads. */
    private fun writeIndex(nb: Library.Notebook, page: Int, text: String) =
        PageIndex(nb.indexFile(page)).merge(listOf(RecognizedLine(text, listOf(1L), false)), ::bounds, 1, 1)

    @Test fun `the title filter finds a notebook by its name`() {
        library.create("Grocery list")
        library.create("Meeting notes")
        val r = Search.find(library, "grocery", kinds = setOf(Search.Kind.TITLE))
        assertEquals(1, r.hits.size)
        assertEquals("Grocery list", r.hits[0].notebook.name)
        assertEquals(Search.Kind.TITLE, r.hits[0].kind)
        assertEquals(2, r.titlesSearched)          // both names were looked at, and the count line says so
    }

    @Test fun `part of a name is enough, and case does not matter`() {
        library.create("09/21/2026 (2)")
        library.create("grocery")
        assertEquals(1, Search.find(library, "21/2026", kinds = setOf(Search.Kind.TITLE)).hits.size)
        assertEquals(1, Search.find(library, "GROCERY", kinds = setOf(Search.Kind.TITLE)).hits.size)
    }

    @Test fun `a title search reads no pages`() {
        val nb = library.create("Journal")
        writeIndex(nb, 1, "grocery list")
        val r = Search.find(library, "grocery", kinds = setOf(Search.Kind.TITLE))
        assertTrue(r.hits.isEmpty())
        assertEquals(0, r.pagesSearched)
    }

    @Test fun `a handwriting search does not match a name`() {
        library.create("grocery")
        val r = Search.find(library, "grocery", kinds = setOf(Search.Kind.HANDWRITING))
        assertTrue(r.hits.isEmpty())
        assertEquals(0, r.titlesSearched)          // nothing to report about titles when they were not searched
    }

    @Test fun `All finds a name and a written line in the same pass`() {
        library.create("Grocery list")
        val b = library.create("Journal")
        writeIndex(b, 1, "grocery run on Sunday")
        val r = Search.find(library, "grocery")    // the default is every kind
        assertEquals(2, r.hits.size)
        assertEquals(setOf(Search.Kind.TITLE, Search.Kind.HANDWRITING), r.hits.map { it.kind }.toSet())
        assertEquals(2, r.titlesSearched)
        assertEquals(1, r.pagesSearched)
    }

    @Test fun `a title hit has no region to mark and points at the notebook's first page`() {
        val nb = library.create("Plans")
        val hit = Search.find(library, "plans", kinds = setOf(Search.Kind.TITLE)).hits.single()
        assertTrue(hit.bounds.isEmpty)             // so the row draws the cover plain, with no box on it
        assertEquals(nb.pages.first(), hit.pageNumber)
        assertEquals(0, hit.pageIndexInNotebook)
    }

    /**
     * The count line under the filters used to say "in 0 pages" for a typed search however many it
     * had just read, because only the handwriting pass counted a page as looked at (found while
     * adding Title, 2026-09-22).
     */
    @Test fun `a typed search counts the pages it read`() {
        val nb = library.create("Journal")
        val p = Page(nb.pageFile(1), template = nb.template)
        p.load(); p.addText(TextBox(p.newStrokeId(), 100f, 200f, 300f, "grocery list for Sunday", 30f)); p.close()

        val r = Search.find(library, "grocery", kinds = setOf(Search.Kind.TYPED))
        assertEquals(1, r.hits.size)
        assertEquals(Search.Kind.TYPED, r.hits[0].kind)
        assertEquals(1, r.pagesSearched)
        assertEquals(0, r.titlesSearched)
    }

    @Test fun `a name matches even though no page has been read`() {
        library.create("Grocery list")                           // pages exist, no recognition index anywhere
        val r = Search.find(library, "grocery")
        assertEquals(1, r.hits.size)
        assertEquals(Search.Kind.TITLE, r.hits[0].kind)
        assertEquals(0, r.pagesSearched)                         // handwriting had nothing to read, the name still answered
    }
}
