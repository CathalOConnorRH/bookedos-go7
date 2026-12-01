// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.suggest

import com.bookedos.keyboard.suggest.Suggestion.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SuggesterTest {

    private val words = WordListTest.words
    private val s = Suggester(words)

    private fun texts(typed: String, limit: Int = 3) = s.suggest(typed, limit).map { it.text }
    private fun first(typed: String) = s.suggest(typed).first()

    // The offensive words as listed, and the spellings that may be shown: checked with plain sets, not the list's own
    // search.
    private val offensive: List<String> by lazy {
        (0 until words.size).filter { words.offensiveAt(it) }.map { words.wordAt(it) }
    }
    private val offensiveLower: Set<String> by lazy { offensive.map { it.lowercase() }.toHashSet() }
    private val unmarked: Set<String> by lazy {
        (0 until words.size).filter { !words.offensiveAt(it) }.map { words.wordAt(it) }.toHashSet()
    }

    // Shown text is fine as an unmarked word as listed, or when no offensive word is it in some case.
    private fun showable(text: String) = text in unmarked || text.lowercase() !in offensiveLower

    @Test fun theTypedWordComesFirstWhenItIsAWord() {
        assertEquals(Suggestion("the", Kind.TYPED, 222 + 256), first("the"))
        assertEquals("as typed, not as listed", Suggestion("london", Kind.TYPED, 142 + 256), first("london"))
        assertTrue(s.suggest("teh", 10).none { it.kind == Kind.TYPED })
    }

    @Test fun completions() {
        assertTrue(texts("hel", 8).contains("hello"))
        assertEquals(Suggestion("keyboard", Kind.COMPLETION, 118), first("keyb"))
        assertEquals(listOf("hel", "held", "help"), texts("hel"))
        assertEquals("most frequent first", listOf("the", "to", "this"), texts("t"))
    }

    @Test fun corrections() {
        assertEquals(Suggestion("the", Kind.CORRECTION, 222 - 48), first("teh"))
        assertEquals(Suggestion("don't", Kind.CORRECTION, 185 - 4), first("dont"))
        assertEquals("receive", first("recieve").text)
        assertEquals("I'm", first("im").text)
        assertEquals("an apostrophe offered for a word that is one too", listOf("its", "it's"), texts("its", 2))
        assertEquals("a doubled letter", "occurred", first("occured").text)
        assertEquals("a letter left out", "government", first("goverment").text)
        assertEquals("a neighbouring key", "the", first("thw").text)
        assertEquals("an accent", listOf("naive", "naïve"), texts("naive", 2))
    }

    @Test fun theStripShowsWhatASpaceWillDo() {
        for (typed in listOf("im", "dont", "wheres", "theyre", "recieve", "teh", "hes")) {
            val auto = s.autocorrection(typed)
            assertEquals(typed, auto, s.suggest(typed).first { it.kind != Kind.TYPED }.text)
        }
    }

    @Test fun scores() {
        // Typed word: frequency + 256. Completion: frequency. Correction: frequency less the edit's cost.
        assertEquals(222 + 256, first("the").score)
        assertEquals(words.frequency("keyboards"), s.suggest("keyb", 2)[1].score)
        assertEquals("a swap", 222 - 48, first("teh").score)
        assertEquals("a swap of the first letter", 222 - 48 - 40, first("hte").score)
        assertEquals("a doubled letter", words.frequency("occurred") - 32, first("occured").score)
        val list = s.suggest("hel", 10)
        assertEquals("after the typed word, by score", list.drop(1).sortedByDescending { it.score }, list.drop(1))
        assertTrue(list.first().score > list[1].score)
    }

    @Test fun typedCase() {
        assertTrue(texts("Hel", 8).contains("Hello"))
        assertTrue(texts("HEL", 8).contains("HELLO"))
        assertEquals("The", first("Teh").text)
        assertEquals("THE", first("TEH").text)
        assertEquals("Keyboard", first("Keyb").text)
        assertTrue("a capitalized word keeps its capital", texts("lon", 5).contains("London"))
        assertTrue(texts("Lon", 5).contains("London"))
        assertTrue(texts("LON", 5).contains("LONDON"))
        assertEquals("I'm", first("im").text)
        assertEquals("I've", first("ive").text)
        assertEquals("one capital is not all caps", "To", texts("T")[1])
    }

    @Test fun distinctIgnoringCase() {
        for (typed in listOf("us", "Us", "polish", "pol", "i", "I", "lon", "may", "the", "hel", "a", "s")) {
            val list = texts(typed, 10)
            assertEquals(typed, list.map { it.lowercase() }.distinct().size, list.size)
        }
    }

    @Test fun oneLetterOnlyCompletes() {
        for (typed in listOf("t", "x", "q", "a", "I", "i")) {
            assertTrue(typed, s.suggest(typed, 10).none { it.kind == Kind.CORRECTION })
        }
        assertEquals(Kind.TYPED, first("a").kind)
        val q = s.suggest("q", 10)
        assertTrue("capitalized words keep their capital", q.all { it.text.startsWith("q", ignoreCase = true) })
    }

    @Test fun digitsAndSymbols() {
        assertEquals(listOf(Suggestion("1Weather", Kind.TYPED, 25 + 256)), s.suggest("1Weather"))
        assertEquals(listOf("MP3"), texts("MP3"))
        assertTrue(s.suggest("abc1").isEmpty())
        assertTrue(s.suggest("hel1o").isEmpty())
        assertTrue(s.suggest("he@").isEmpty())
        assertTrue(s.suggest("'").isEmpty())
        assertTrue(s.suggest("-").isEmpty())
        assertTrue("apostrophe and hyphen are part of words", texts("e-ma").contains("e-mail"))
    }

    @Test fun emptyAndLimits() {
        assertTrue(s.suggest("").isEmpty())
        assertTrue(s.suggest("hel", 0).isEmpty())
        assertEquals(listOf("hel"), texts("hel", 1))
        assertEquals(listOf("the"), texts("teh", 1))
        assertEquals(5, s.suggest("s", 5).size)
        assertEquals(3, s.suggest("s").size)
        assertTrue(s.suggest("x".repeat(500)).isEmpty())
    }

    @Test fun offensiveWordsAreNeverSuggested() {
        assertEquals(1352, offensive.size)
        for (w in offensive) {
            val swapped = if (w.length > 3) w.dropLast(2) + w.last() + w[w.length - 2] else w + w.last()
            for (typed in listOf(w, w.dropLast(1), w.dropLast(2), w.lowercase(), w.uppercase(), swapped)) {
                if (typed.isEmpty()) continue
                for (sug in s.suggest(typed, 10)) assertTrue("$typed offered ${sug.text}", showable(sug.text))
                val auto = s.autocorrection(typed)
                assertTrue("$typed corrected to $auto", auto == null || showable(auto))
            }
            assertTrue("a typed offensive word is not shown as valid", s.suggest(w, 10).none { it.kind == Kind.TYPED })
            assertNull("but it is a word, so it is not corrected away", s.autocorrection(w))
        }
    }

    @Test fun theTypedCaseDoesNotRebuildAnOffensiveSpelling() {
        // Some words are marked only when capitalized: a capital typed first must not make that spelling from the
        // unmarked lowercase word.
        val pairs = offensive.filter { it[0].isUpperCase() && it.lowercase() in unmarked }
        assertTrue(pairs.isNotEmpty())
        for (w in pairs) {
            for (typed in listOf(w.dropLast(1), w.lowercase().replaceFirstChar { it.uppercaseChar() })) {
                assertTrue(typed, s.suggest(typed, 10).none { it.text == w })
            }
            assertTrue(w.lowercase(), s.suggest(w.lowercase(), 10).first().kind == Kind.TYPED)
        }
    }

    @Test fun autocorrectsTypos() {
        assertEquals("the", s.autocorrection("teh"))
        assertEquals("don't", s.autocorrection("dont"))
        assertEquals("receive", s.autocorrection("recieve"))
        assertEquals("because", s.autocorrection("becuase"))
        assertEquals("until", s.autocorrection("untill"))
        assertEquals("government", s.autocorrection("goverment"))
        assertEquals("I've", s.autocorrection("ive"))
        assertEquals("you're", s.autocorrection("youre"))
        assertEquals("they're", s.autocorrection("theyre"))
        assertEquals("where's", s.autocorrection("wheres"))
        assertEquals("well-known", s.autocorrection("wellknown"))
        assertEquals("London", s.autocorrection("lodnon"))
    }

    @Test fun autocorrectionKeepsTheTypedCase() {
        assertEquals("The", s.autocorrection("Teh"))
        assertEquals("Don't", s.autocorrection("Dont"))
        assertEquals("Receive", s.autocorrection("Recieve"))
        assertEquals("I've", s.autocorrection("Ive"))
    }

    @Test fun iAndIm() {
        assertEquals("I", s.autocorrection("i"))
        assertEquals("I'm", s.autocorrection("im"))
        assertEquals("I'm", s.autocorrection("Im"))
        assertNull(s.autocorrection("I"))
        assertNull(s.autocorrection("IM"))
    }

    @Test fun autocorrectionLeavesAlone() {
        val keep = listOf(
            "the", "hello", "London", "london", "don't", "cant", "ill", "its", "well",   // words, in any case
            "th", "ot", "u", "fo", "id",                                               // under three letters
            "TEH", "DONT", "RECIEVE",                                                  // all caps
            "te-h", "teh1", "re@d", "",                                                // not just letters
            "helo", "wierd", "waht", "hwo",                                            // two words about as near
            "hellow",                                     // yellow by a first-letter slip, hello by a misspelling
            "alot", "keybaord",                                                        // the word is not common enough
            "tbh", "thx", "idk", "smh",                                                // three letters, no slip
            "you'r",                                      // the apostrophe was typed: not "your"
        )
        for (typed in keep) assertNull(typed, s.autocorrection(typed))
    }

    @Test fun safeFromManyThreads() {
        val inputs = listOf("hel", "teh", "dont", "recieve", "lon", "s", "keyb", "wheres", "Teh", "HEL",
            "internationally")
        val expected = inputs.associateWith { s.suggest(it, 5) to s.autocorrection(it) }
        val pool = Executors.newFixedThreadPool(8)
        val jobs = (0 until 400).map { n ->
            val typed = inputs[n % inputs.size]
            pool.submit<Boolean> { (s.suggest(typed, 5) to s.autocorrection(typed)) == expected[typed] }
        }
        assertTrue(jobs.all { it.get() })
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
    }

    @Test fun fastEnough() {
        // Up to 15 letters: one letter has the longest run to scan, long words the most edits to try.
        val inputs = listOf("t", "s", "a", "th", "hel", "teh", "dont", "keyb", "recieve", "goverment",
            "internationally", "intrnationally", "responsibilityy", "xqzvbnmlkjhgfds", "abcdefghijklmno", "wheres",
            "Hel", "HELLO")
        repeat(30) { for (w in inputs) { s.suggest(w); s.autocorrection(w) } }   // warm up the JIT
        var slowest = 0L
        var worst = ""
        for (w in inputs) {
            val sug = (0 until 5).minOf { val t = System.nanoTime(); s.suggest(w); System.nanoTime() - t }
            val auto = (0 until 5).minOf { val t = System.nanoTime(); s.autocorrection(w); System.nanoTime() - t }
            if (maxOf(sug, auto) > slowest) { slowest = maxOf(sug, auto); worst = w }
        }
        println("suggester: slowest call ${slowest / 1000} us ($worst)")
        assertTrue("$worst took ${slowest / 1000} us", slowest < 5_000_000L)
    }
}
