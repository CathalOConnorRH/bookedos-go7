// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.suggest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** The next-word table's format and lookups, against the word list as it ships. */
class NextWordsTest {

    private val words = WordListTest.words

    /** An en.ng in memory: each key (a word's group, or a special key) with the words after it, likeliest first, and
     *  each pair of keys with the words after the two. */
    private fun table(entries: Map<Int, List<String>>, size: Int = words.size, chars: Int = words.characters,
                      pairs: Map<Pair<Int, Int>, List<String>> = emptyMap()): ByteArray {
        val out = ByteArrayOutputStream()
        fun u32(v: Int) { out.write(v ushr 24); out.write(v ushr 16 and 0xFF); out.write(v ushr 8 and 0xFF); out.write(v and 0xFF) }
        fun u24(v: Int) { out.write(v ushr 16 and 0xFF); out.write(v ushr 8 and 0xFF); out.write(v and 0xFF) }
        out.write("BKNG".toByteArray()); out.write(2); u32(size); u32(chars); u32(entries.size)
        for ((k, next) in entries.toSortedMap()) {
            u24(k); out.write(next.size)
            for (w in next) u24(words.find(w).also { require(it >= 0) { "$w is not in the list" } })
        }
        u32(pairs.size)
        for ((k, next) in pairs.entries.sortedWith(compareBy({ it.key.first }, { it.key.second }))) {
            u24(k.first); u24(k.second); out.write(next.size)
            for (w in next) u24(words.find(w).also { require(it >= 0) { "$w is not in the list" } })
        }
        return out.toByteArray()
    }

    private fun key(w: String) = words.groupStart(words.find(w))
    private fun load(b: ByteArray) = NextWords.load(ByteArrayInputStream(b), words)

    @Test fun theWordsAfterAWordInAnyCase() {
        val n = load(table(mapOf(key("good") to listOf("morning", "night", "luck"))))
        assertEquals(listOf("morning", "night", "luck"), n.after("good", false, false, 3))
        assertEquals(listOf("morning", "night", "luck"), n.after("Good", false, false, 3))
        assertEquals(listOf("morning", "night"), n.after("GOOD", false, false, 2))
    }

    @Test fun sentenceStartsCommasAndAnyWord() {
        val n = load(table(mapOf(
            key("good") to listOf("morning"),
            NextWords.START to listOf("I", "the"),
            NextWords.COMMA to listOf("and", "but"),
            NextWords.ANY to listOf("the", "to"),
        )))
        assertEquals(listOf("I", "the"), n.after(null, true, false, 3))
        assertEquals("after a comma, filled up from any word", listOf("and", "but", "the"), n.after(null, false, true, 3))
        assertEquals("a word with nothing of its own gets the words after any word", listOf("the", "to"), n.after("keyboard", false, false, 3))
        assertEquals("not a word at all: the same", listOf("the", "to"), n.after("qzxv", false, false, 3))
        assertEquals(emptyList<String>(), n.after(null, false, false, 3))
    }

    @Test fun noStartListMeansNothingAtAStart() {
        val n = load(table(mapOf(NextWords.ANY to listOf("the"))))
        assertEquals(emptyList<String>(), n.after(null, true, false, 3))
    }

    @Test fun aWordMarkedOffensiveIsNeverOffered() {
        var marked = -1
        for (i in 0 until words.size) if (words.offensiveAt(i) && words.wordAt(i).all { it.isLetter() }) { marked = i; break }
        assumeTrue(marked >= 0)
        val bad = words.wordAt(marked)
        val n = load(table(mapOf(key("good") to listOf(bad, "morning"))))
        assertEquals(listOf("morning"), n.after("good", false, false, 3))
    }

    @Test fun aTableForAnotherWordListIsRefused() {
        try { load(table(mapOf(key("good") to listOf("morning")), size = words.size - 1)); fail() } catch (_: IllegalArgumentException) {}
        try { load(table(mapOf(key("good") to listOf("morning")), chars = words.characters + 1)); fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun aDamagedTableIsRefused() {
        val b = table(mapOf(key("good") to listOf("morning", "night")))
        try { load(b.copyOf(b.size - 2)); fail() } catch (_: IllegalArgumentException) {}
        try { load(byteArrayOf(1, 2, 3)); fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun twoWordsBeforeComeFirstThenTheOneThenAnyWord() {
        val n = load(table(
            mapOf(key("you") to listOf("have", "know", "think"), NextWords.ANY to listOf("the", "to")),
            pairs = mapOf((key("see") to key("you")) to listOf("later", "tomorrow"),
                          (NextWords.START to key("thank")) to listOf("God")),
        ))
        assertEquals(listOf("later", "tomorrow", "have"), n.after("you", false, false, 3, before = "see"))
        assertEquals("in any case", listOf("later", "tomorrow", "have"), n.after("You", false, false, 3, before = "See"))
        assertEquals("another word before: the one word alone", listOf("have", "know", "think"), n.after("you", false, false, 3, before = "do"))
        assertEquals("no word before", listOf("have", "know", "think"), n.after("you", false, false, 3))
        assertEquals("the pair with the sentence's start", listOf("God", "the", "to"), n.after("Thank", false, false, 3, previousOpensSentence = true))
    }

    @Test fun aShortListIsFilledUpFromTheWordsAfterAnyWord() {
        val n = load(table(mapOf(key("me") to listOf("too"), NextWords.ANY to listOf("the", "too", "to"))))
        assertEquals("no word twice", listOf("too", "the", "to"), n.after("me", false, false, 3))
    }

    /** The table as it ships, when it does: it loads against the shipped list and answers the common cases. */
    @Test fun theShippedTable() {
        val f = File("src/main/assets/dict/en.ng")
        assumeTrue(f.exists())
        val n = f.inputStream().use { NextWords.load(it, words) }
        assertTrue(n.size > 1000)
        assertTrue(n.after(null, true, false, 3).isNotEmpty())
        assertTrue(n.after("the", false, false, 3).size == 3)
        assertTrue(n.after("I", false, false, 3).isNotEmpty())
    }

    /** What the strip offers in common places, with the shipped table (printed for the record; checked loosely). */
    @Test fun theShippedTableInCommonPlaces() {
        val f = File("src/main/assets/dict/en.ng")
        assumeTrue(f.exists())
        val n = f.inputStream().use { NextWords.load(it, words) }
        val ctx = com.bookedos.keyboard.input.TextOps::nextContext
        for (typed in listOf("", "Thank ", "I ", "Good ", "How are ", "I'm going ", "See you ", "Hello, ", "It works. ", "What do you ", "I want ", "Good morning ")) {
            val c = ctx(typed)!!
            val got = n.after(c.previous, c.sentenceStart, c.afterComma, 3, c.before, c.previousOpensSentence)
            println("\"$typed\" -> $got")
            assertEquals(3, got.size)
        }
        assertTrue("you" in n.after("thank", false, false, 3))
        assertTrue("to" in n.after("going", false, false, 3))
        assertTrue(n.pairs > 1000)
    }
}
