// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import com.bookedos.reader.data.BookIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ask about the book: the index of names and the answers in the book's own words (data/BookIndex). */
class BookIndexTest {
    private val pages = listOf(
        "The boat drifted all night. Richard Parker lay under the tarpaulin and did not move. In the morning Pi counted the biscuits.",
        "Pi watched the tiger. Richard Parker was hungry, and Pi knew it. The lifeboat rolled on the swell while Orange Juice slept.",
        "Mr. Kumar had taught Pi at school in Pondicherry. The lifeboat was his home now, and Parker was its master.",
        "Days later Richard Parker leapt from the lifeboat and was gone into the jungle. Pi wept. Pondicherry was a memory.")

    @Test fun namesAreFoundAndMergedWithTheirShortForms() {
        val ix = BookIndex.build(pages)
        val names = ix.people().map { it.name }
        assertTrue(names.toString(), "Richard Parker" in names)
        assertTrue(names.toString(), "Pi" in names)
        assertTrue("a title stays with the name: $names", "Mr Kumar" in names)
        assertTrue("Parker alone counts for Richard Parker", ix.people().first { it.name == "Richard Parker" }.mentions.any { it.text.contains("its master") })
        assertTrue("'Days' at a sentence start, never capitalised inside one, is no name: $names", "Days" !in names)
        assertTrue("'The' is no name", "The" !in names)
    }

    @Test fun whoIsShowsTheFirstMentionAndWhatSinceUpToThePage() {
        val ix = BookIndex.build(pages)
        val a = ix.ask("Who is Richard Parker?", upTo = 2)
        assertEquals(BookIndex.Kind.WHO, a.kind)
        assertEquals("Richard Parker", a.entity?.name)
        assertNotNull(a.intro); assertEquals(0, a.intro!!.page)
        assertTrue(a.mentions.all { it.page in 1..2 })
        assertEquals("the leap on page 3 is ahead of the reader", 1, a.ahead)
    }

    @Test fun whatHappenedListsThePassagesInOrder() {
        val ix = BookIndex.build(pages)
        val a = ix.ask("what happened with the lifeboat", upTo = 3)
        assertEquals(BookIndex.Kind.WHAT, a.kind)
        assertEquals(listOf("lifeboat"), a.terms)
        assertTrue("the lifeboat is no name, so it is a search: ${a.mentions.map { it.page }}", a.entity == null && a.mentions.map { it.page } == listOf(1, 2, 3))
        assertEquals(0, a.ahead)
    }

    @Test fun nothingAheadOfTheReaderIsShown() {
        val ix = BookIndex.build(pages)
        val a = ix.ask("Pondicherry", upTo = 1)
        assertNull("first mentioned on page 2, the reader is on 1", a.intro)
        assertTrue(a.mentions.isEmpty()); assertEquals(2, a.ahead)
    }

    @Test fun questionsAreParsedToTheirTerms() {
        assertEquals(BookIndex.Kind.WHO to listOf("richard", "parker"), BookIndex.parse("Who is Richard Parker?"))
        assertEquals(BookIndex.Kind.WHAT to listOf("tiger"), BookIndex.parse("What happened to the tiger?"))
        assertEquals(BookIndex.Kind.WHO to listOf("orange", "juice"), BookIndex.parse("tell me about Orange Juice"))
        assertEquals(BookIndex.Kind.FIND to listOf("biscuits"), BookIndex.parse("biscuits"))
        assertTrue("nothing to ask about", BookIndex.parse("what is it?").second.isEmpty())
    }
}
