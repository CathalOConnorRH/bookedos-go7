// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import com.bookedos.reader.data.Pages
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.Book
import com.bookedos.reader.engine.Book.Layouts.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The engine's pure rules: when a layout reopens the file, how a passage splits across a page break, page numbers. */
class BookRulesTest {

    private fun key(t: Typography, w: Float = 300f, h: Float = 400f) = Book.Layouts.Key(w, h, t.fontSize, Book.Layouts.style(t))

    /** "Publisher's styles" is not in the stylesheet; compared on the stylesheet alone, its switch changed nothing. */
    @Test fun publishersStylesReopenTheFile() {
        val t = Typography(); val off = t.copy(publisherStyles = false)
        assertEquals(t.css(), off.css())
        val opened = Book.Layouts.style(t)
        assertEquals("the first layout, under the style the file was opened with", Step.LAYOUT, Book.Layouts.step(opened, null, key(t)))
        assertEquals("the same again: nothing", Step.NONE, Book.Layouts.step(opened, key(t), key(t)))
        assertEquals("the switch: the file is opened again", Step.REOPEN, Book.Layouts.step(opened, key(t), key(off)))
        assertEquals("a size is a layout argument", Step.LAYOUT, Book.Layouts.step(opened, key(t), key(t.copy(fontSize = 13f))))
        assertEquals("the viewport too", Step.LAYOUT, Book.Layouts.step(opened, key(t), key(t, h = 380f)))
        assertEquals("a family is in the stylesheet", Step.REOPEN, Book.Layouts.step(opened, key(t), key(t.copy(font = "sans-serif"))))
        assertEquals("opened under a stylesheet other than the reader's: the first layout reopens", Step.REOPEN, Book.Layouts.step(Book.Layouts.style(Typography()), null, key(t.copy(bold = true))))
    }

    @Test fun aPassageSplitsAcrossTheBreakOnWholeWords() {
        val page = "the sea was calm\nand the boy looked out at the tiger"
        val next = "who was looking back at him. Nothing moved."
        assertEquals("looked out at the tiger" to "who was looking back", Book.Anchors.splitAcross(page, next, "looked out at the\ntiger who was looking back"))
        assertEquals("case and spacing do not count", "TIGER" to "Who", Book.Anchors.splitAcross(page, next, "TIGER  Who"))
        assertNull("wholly on the page: no split", Book.Anchors.splitAcross(page, next, "the boy looked"))
        assertNull("a word alone cannot split", Book.Anchors.splitAcross(page, next, "tiger"))
        assertNull("part of a word is not the word", Book.Anchors.splitAcross("a blue-white", "sky above", "white sky"))
        assertNull("nor the start of one", Book.Anchors.splitAcross("the white", "skyline was", "white sky"))
        assertNull("nor half of a hyphenated one", Book.Anchors.splitAcross("the white", "sky-blue sea", "white sky"))
        assertNull("the rest must start the next page", Book.Anchors.splitAcross(page, next, "tiger was looking"))
        assertEquals("punctuation stays with its word", "tiger" to "who was looking back at him.", Book.Anchors.splitAcross(page, next, "tiger who was looking back at him."))
    }

    /** A highlight is found by its own words only when it has three or more in a row; "of" would find any "of". */
    @Test fun aHighlightsOwnAnchor() {
        assertEquals("looked out at the tiger", Book.Anchors.ownAnchor("looked out at the tiger"))
        assertEquals("the first run of three, at most eight", "one two three four five six seven eight", Book.Anchors.ownAnchor("Yes, one two three four five six seven eight nine"))
        assertNull(Book.Anchors.ownAnchor("of"))
        assertNull(Book.Anchors.ownAnchor("Richard Parker"))
        assertNull("no run of three between the commas", Book.Anchors.ownAnchor("yes, no, maybe so"))
    }

    /**
     * The page a highlight starts on, found among the words it was read with: wherever the new layout breaks them, and
     * never at a copy of the passage with other words around it.
     */
    @Test fun aPassageIsFoundAmongItsOwnWords() {
        val context = "the lamp was lit. In the end, it was over and done"
        val passage = "In the end, it was over"
        assertEquals("the words before it end the page before", 1, Book.Anchors.startWithin(listOf("and so the lamp was lit.", "In the end, it was over and done with."), context, passage))
        assertEquals("it starts at the foot of the page and runs on", 0, Book.Anchors.startWithin(listOf("the lamp was lit. In the end,", "it was over and done."), context, passage))
        assertEquals("the middle one of three", 1, Book.Anchors.startWithin(listOf("p9", "the lamp was lit. In the end, it was over and done", "p11"), context, passage))
        assertEquals("case and spacing do not count", 1, Book.Anchors.startWithin(listOf("x", "THE LAMP was lit.\nIn  the end,\nit was over AND done"), context, passage))
        assertEquals("a copy with other words around it is not this one", -1, Book.Anchors.startWithin(listOf("and in the end, it was over; nobody came", "p12"), context, passage))
        assertEquals("no pages, no place", -1, Book.Anchors.startWithin(emptyList(), context, passage))
        assertEquals("no words kept around it", -1, Book.Anchors.startWithin(listOf(context), "", passage))
        // "the" is also among the words before it: the passage sits AROUND characters in, as the page read when it was made
        val before = "the " + "a".repeat(Book.Anchors.AROUND - 5) + " "
        assertEquals(Book.Anchors.AROUND, before.length)
        assertEquals("the copy AROUND characters in, not the first", 1, Book.Anchors.startWithin(listOf(before.trim(), "the end of it"), before + "the end of it", "the"))
        // near the start of its page it had fewer before it, and AROUND after it
        val after = " " + "b".repeat(Book.Anchors.AROUND - 1)
        assertEquals("the copy AROUND characters from the end", 1, Book.Anchors.startWithin(listOf("the cat saw", "the$after"), "the cat saw the$after", "the"))
    }

    /** An abort reaches a render that has started, and one that starts after it. */
    @Test fun anAbortReachesTheRender() {
        var stopped = 0
        val early = Book.Abort(); early.abort(); early.bind { stopped++ }
        assertEquals("aborted before the render began: stopped as it begins", 1, stopped)
        val late = Book.Abort(); late.bind { stopped++ }; late.abort()
        assertEquals(2, stopped); assertTrue(late.aborted)
        val done = Book.Abort(); done.bind { stopped++ }; done.bind(null); done.abort()
        assertEquals("finished: nothing to stop", 2, stopped); assertTrue(done.aborted)
    }

    @Test fun pagesAsTheReaderShowsThem() {
        assertEquals("print pages once the text is counted", Pages.at(20, 28, 11), Pages.shown(20, 28, 11))
        assertEquals("the screen, from 1, before", 21, Pages.shown(20, 28, 0))
        assertEquals(10, Pages.rescale(10, 28, 28))
        assertEquals(10, Pages.rescale(10, 0, 30))
        assertEquals(21, Pages.rescale(20, 28, 30))
        assertEquals("never past the end", 29, Pages.rescale(40, 28, 30))
        // every page number a list shows is one Go to page brings back to
        for ((total, count) in listOf(11 to 28, 353 to 903, 5 to 5, 100 to 1277)) for (n in 1..total)
            assertEquals("page $n of $total in $count screens", n, Pages.shown(Pages.screenFor(n, total, count), count, total))
    }
}
