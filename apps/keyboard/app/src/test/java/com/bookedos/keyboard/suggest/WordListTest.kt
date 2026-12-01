// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.suggest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class WordListTest {

    companion object {
        // The list as it ships; tests run in the module's directory.
        val FILE = File("src/main/assets/dict/en.wl")
        val words: WordList by lazy { FILE.inputStream().use { WordList.load(it) } }
    }

    @Test fun theWholeListLoads() {
        assertEquals(165_498, words.size)
        assertEquals("antidisestablishmentarianism".length, words.maxLength)
    }

    @Test fun frequencies() {
        assertEquals(222, words.frequency("the"))
        assertEquals(120, words.frequency("hello"))
        assertEquals(118, words.frequency("keyboard"))
        assertEquals(185, words.frequency("don't"))
        assertEquals(116, words.frequency("I'm"))
        assertEquals(142, words.frequency("London"))
        assertEquals("accents read back", 103, words.frequency("café"))
        assertEquals(87, words.frequency("naïve"))
        assertEquals(108, words.frequency("e-mail"))
        assertEquals("a word with a digit", 25, words.frequency("1Weather"))
    }

    @Test fun notWords() {
        assertEquals(-1, words.frequency("teh"))
        assertEquals("a not-a-word entry of the source is left out", -1, words.frequency("im"))
        assertEquals(-1, words.frequency(""))
        assertEquals(-1, words.frequency("x".repeat(40)))
        assertFalse(words.contains("Londn"))
    }

    @Test fun exactCaseFirstThenAnyCase() {
        assertEquals("typed lowercase finds the capitalized word", 142, words.frequency("london"))
        assertEquals(142, words.frequency("LONDON"))
        assertEquals("capitalized finds the lowercase word", 222, words.frequency("The"))
        assertEquals(222, words.frequency("THE"))
        // Both "us" (160) and "US" (0) are words: each as written reads its own, another case the more frequent.
        assertEquals(160, words.frequency("us"))
        assertEquals(0, words.frequency("US"))
        assertEquals(160, words.frequency("Us"))
        assertEquals(0, words.frequency("i"))
        assertEquals(196, words.frequency("I"))
        assertTrue(words.contains("london") && words.contains("London") && words.contains("lONDON"))
    }

    @Test fun aTypedRightQuoteIsAnApostrophe() {
        assertEquals(185, words.frequency("don\u2019t"))
        assertTrue(words.contains("I\u2019m"))
    }

    @Test fun offensiveMarks() {
        var marked = 0
        var first = -1
        for (i in 0 until words.size) if (words.offensiveAt(i)) { marked++; if (first < 0) first = i }
        assertEquals(1352, marked)
        assertTrue(words.isOffensive(words.wordAt(first)))
        assertTrue("a marked word is still a word", words.contains(words.wordAt(first)))
        assertFalse(words.isOffensive("hello"))
        assertFalse(words.isOffensive("not a word"))
    }

    @Test fun sortedByTheAppsOwnFold() {
        // Every lookup is a binary search: the script's order has to be the order fold() gives.
        for (i in 1 until words.size) {
            val prev = words.wordAt(i - 1)
            val key = CharArray(prev.length) { fold(prev[it]) }
            if (words.compare(i, key, key.size, 0) < 0) fail("${words.wordAt(i)} sorts before $prev")
        }
    }

    @Test fun everyWordFindsItself() {
        for (i in 0 until words.size step 7) {
            val w = words.wordAt(i)
            assertEquals(w, words.freqAt(i), words.frequency(w))
        }
    }

    @Test fun refusesWhatIsNotAWordList() {
        for (bytes in listOf("hello world, not a list".toByteArray(), FILE.readBytes().copyOf(5000), ByteArray(0))) {
            try {
                WordList.load(ByteArrayInputStream(bytes))
                fail("loaded ${bytes.size} bytes")
            } catch (expected: IllegalArgumentException) {
            }
        }
    }

    @Test fun loadTimeAndHeap() {
        val bytes = FILE.readBytes()
        val times = LongArray(6) {
            val t = System.nanoTime()
            WordList.load(ByteArrayInputStream(bytes))
            System.nanoTime() - t
        }
        val rt = Runtime.getRuntime()
        fun used(): Long {
            repeat(3) { System.gc(); Thread.sleep(50) }
            return rt.totalMemory() - rt.freeMemory()
        }
        val before = used()
        val held = WordList.load(ByteArrayInputStream(bytes))
        val heap = used() - before
        println("word list: ${bytes.size} bytes, ${held.size} words; load ${times[0] / 1_000_000} ms cold, " +
            "${times.min() / 1_000_000} ms warm; heap ${heap / 1024} KiB")
        assertTrue("load ${times[0] / 1_000_000} ms", times[0] < 400_000_000L)
        assertTrue("heap $heap", heap < 10L * 1024 * 1024)
        assertEquals(165_498, held.size)
    }
}
