// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where a new word starts, and what came before it (TextOps.nextContext). */
class NextContextTest {

    private fun ctx(s: String) = TextOps.nextContext(s)
    private val start = NextContext(null, true, false)
    private val comma = NextContext(null, false, true)
    private fun after(w: String, before: String? = null, opens: Boolean = false) = NextContext(w, false, false, before, opens)

    @Test fun anEmptyFieldAndANewLineStartASentence() {
        assertEquals(start, ctx(""))
        assertEquals(start, ctx("Dear Sam,\n"))
        assertEquals(start, ctx("   "))
    }

    @Test fun aWordAndASpace() {
        assertEquals(after("good", before = "a"), ctx("Have a good "))
        assertEquals(after("good", before = "a"), ctx("Have a good  "))
        assertEquals(after("5", before = "at"), ctx("at 5 "))
    }

    @Test fun insideAWordOrRightAfterPunctuationNothing() {
        assertNull(ctx("Have a goo"))
        assertNull(ctx("the end."))
        assertNull(ctx("Well,"))
        assertNull(ctx("a - "))
    }

    @Test fun theEndOfASentence() {
        assertEquals(start, ctx("It works. "))
        assertEquals(start, ctx("Really? "))
        assertEquals(start, ctx("Wow! "))
        assertEquals(start, ctx("He said \"yes.\" "))
        assertEquals(start, ctx("(It works.) "))
    }

    @Test fun anAbbreviationKeepsItsWord() {
        assertEquals(after("Mr"), ctx("Mr. "))
        assertEquals(after("Dr"), ctx("I met Dr. "))
        assertEquals("after an abbreviation the sentence goes on", after("Smith"), ctx("Mr. Smith "))
    }

    @Test fun commasSemicolonsAndColons() {
        assertEquals(comma, ctx("Well, "))
        assertEquals(comma, ctx("first; "))
        assertEquals(comma, ctx("Note: "))
    }

    @Test fun apostrophesAndQuotes() {
        assertEquals(after("don't", before = "I"), ctx("I don't "))
        assertEquals(after("don’t", before = "I"), ctx("I don’t "))
        assertEquals(after("dogs", before = "the"), ctx("the dogs' "))
        assertEquals(after("hello", opens = true), ctx("'hello' "))
        assertEquals("a quote before the word parts it from the one before", after("hello"), ctx("he said \"hello\" "))
    }

    @Test fun theWordBeforeAndTheSentenceItOpens() {
        assertEquals(after("Hello", opens = true), ctx("Hello "))
        assertEquals(after("See", opens = true), ctx("It works. See "))
        assertEquals(after("you", before = "See"), ctx("It works. See you "))
        assertEquals(after("Why", opens = true), ctx("Fine! Why "))
        assertEquals(after("Thanks", opens = true), ctx("Dear Sam,\nThanks "))
        assertEquals("a comma parts the two words", after("but"), ctx("Fine, but "))
        assertEquals(after("are", before = "How"), ctx("How are "))
    }
}
