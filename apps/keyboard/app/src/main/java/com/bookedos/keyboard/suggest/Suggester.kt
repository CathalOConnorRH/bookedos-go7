// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.suggest

import com.bookedos.keyboard.suggest.Suggestion.Kind

/**
 * Suggestions and autocorrection for the word being typed, from the word list alone: nothing learnt, nothing kept.
 * Pure functions of their input, so any number of threads may call them at once.
 *
 * Score: the word's frequency (0 to 255; about 9 steps make a word twice as common) less the cost of the edit that
 * reaches it, each cost roughly how much rarer that slip is than typing the word right. At the same frequency the
 * typed word comes before a completion, and a completion before a correction.
 *   typed word, when it is a word   frequency + 256 (always first)
 *   completion                      frequency (a longer word that starts with what was typed, in any case)
 *   correction, one edit away       frequency less the edit's cost:
 *      4  an apostrophe or hyphen put in (dont: don't), the plain letter for an accented one (cafe: café)
 *     32  a doubled letter typed once, or a letter typed twice (occured: occurred, untill: until)
 *     48  two letters swapped (teh: the), a neighbouring key (thw: the)
 *     64  an extra letter beside one of its neighbouring keys (thge: the), a letter left out (goverment: government),
 *         a typed apostrophe or hyphen taken out (it was typed on purpose: you'r stays nearer you're than your)
 *     88  a wrong letter, or an extra one
 *    +40  when a letter edit changes the first letter: a word is seldom begun on the wrong key
 *   ties: completion before correction, then the more frequent word, then the first in the list
 *
 * Autocorrection, in this order:
 *  - an apostrophe or hyphen put in that makes a word wins when that word's frequency is at least [MARK_FREQUENCY]:
 *    leaving it out is the usual way to type it, and the list (made from written text) rates contractions low
 *    ("where's" 56, "where" 170);
 *  - else the best correction (never a completion), when its frequency is at least [AUTOCORRECT_FREQUENCY] and its
 *    score at least [AUTOCORRECT_MARGIN] above the next correction, offensive ones counted there (a slip on an
 *    offensive word is not turned into some other word). On a three-letter word only a slip of the finger counts
 *    (neighbouring key, swap, doubled letter, apostrophe, accent): three letters are as often an abbreviation.
 *  Never to an offensive word, never for a word of the list in any case, all caps or under three letters ("i" and
 *  "im" aside).
 *
 * The search walks the sorted list as a trie: the words starting with each prefix of the typed word are one run of
 * the list, and every edit is looked for only inside the run of the prefix it keeps.
 */
class Suggester(private val words: WordList) {

    /** Up to [limit] suggestions for the word being typed, best first, distinct (case-insensitively), never an
     *  offensive word. [typed] is exactly as typed. Best first is: the typed word when it is a word, then the word
     *  [autocorrection] would put in (so the strip shows what a space will do), then the others by score. */
    fun suggest(typed: String, limit: Int = 3): List<Suggestion> {
        if (typed.isEmpty() || limit <= 0) return emptyList()
        val exact = words.find(typed)
        val out = ArrayList<Suggestion>(limit)
        if (exact >= 0 && words.clean(typed)) {
            out.add(Suggestion(typed, Kind.TYPED, words.freqAt(exact) + TYPED_BONUS))
        }
        val letters = letters(typed, hyphen = true)
        // Digits or symbols: only the typed word itself. Longer than any word: nothing starts with it or is near it.
        if (letters < 0 || out.size == limit || typed.length > words.maxLength + 1) return out

        val case = caseOf(typed)
        val search = Search(typed)
        val auto = if (exact < 0) pick(typed, case, search) else null
        if (auto != null) out.add(Suggestion(auto.text, Kind.CORRECTION, auto.score))
        if (out.size == limit) return out

        // A few spare places, for a word the typed case would turn into an offensive spelling.
        val top = Top(limit - out.size + 2, if (auto == null) -1 else words.groupStart(auto.entry))
        search.completions(top)
        if (letters >= 2) search.corrections(top, offensiveToo = false)
        for (k in top.ranked()) {
            val text = withCase(words.wordAt(top.entry[k]), case)
            if (out.size == limit || !words.clean(text)) continue
            out.add(Suggestion(text, if (top.edit[k] == null) Kind.COMPLETION else Kind.CORRECTION, top.score[k]))
        }
        return out
    }

    /** The word to put in place of [typed] when a space or punctuation ends it, or null to keep what was typed. */
    fun autocorrection(typed: String): String? {
        if (typed == "i") return "I"
        if (typed.isEmpty() || typed.length > words.maxLength + 1) return null
        return pick(typed, caseOf(typed), Search(typed))?.text
    }

    /** An autocorrection: the word in the typed case, its entry in the list and its score. */
    private class Pick(val text: String, val entry: Int, val score: Int)

    // The autocorrection, by the rules of the class comment; "i" is left to the caller.
    private fun pick(typed: String, case: Int, search: Search): Pick? {
        if (typed == "im" || typed == "Im") {
            val e = words.find("I'm")
            return if (e < 0) null else pickOf(e, words.freqAt(e) - Edit.MARK.cost, case)
        }
        val letters = letters(typed, hyphen = false)
        if (letters < 3 || case == ALL_CAPS || words.find(typed) >= 0) return null

        val m = search.markPutIn()
        if (m >= 0 && words.freqAt(m) >= MARK_FREQUENCY) return pickOf(m, words.freqAt(m) - Edit.MARK.cost, case)
        val top = Top(2, -1)
        search.corrections(top, offensiveToo = true)
        if (top.count == 0) return null
        val order = top.ranked()
        val best = order[0]
        val edit = top.edit[best] ?: return null
        if (top.freq[best] < AUTOCORRECT_FREQUENCY) return null
        if (letters == 3 && !edit.slip) return null
        if (order.size > 1 && top.score[best] - top.score[order[1]] < AUTOCORRECT_MARGIN) return null
        return pickOf(top.entry[best], top.score[best], case)
    }

    // Never an offensive word, nor its spelling made by the typed case.
    private fun pickOf(entry: Int, score: Int, case: Int): Pick? {
        if (entry < 0 || words.offensiveAt(entry)) return null
        val text = withCase(words.wordAt(entry), case)
        return if (words.clean(text)) Pick(text, entry, score) else null
    }

    // Letters in [typed] when it holds only letters, apostrophes (and hyphens) with at least one letter; else -1.
    private fun letters(typed: String, hyphen: Boolean): Int {
        var n = 0
        for (ch in typed) when {
            ch.isLetter() -> n++
            ch == '\'' || ch == '\u2019' || (hyphen && ch == '-') -> {}
            else -> return -1
        }
        return if (n == 0) -1 else n
    }

    // How the typed word is capitalized: the suggestions follow it.
    private fun caseOf(typed: String): Int {
        var letters = 0
        var upper = 0
        var firstUpper = false
        for (ch in typed) {
            if (!ch.isLetter()) continue
            if (ch.isUpperCase()) {
                if (letters == 0) firstUpper = true
                upper++
            }
            letters++
        }
        return when {
            letters >= 2 && upper == letters -> ALL_CAPS
            firstUpper -> CAPITALIZED
            else -> AS_LISTED
        }
    }

    // All caps stays all caps; a capitalized word capitalizes a lowercase one; a word with capitals of its own
    // ("London", "I'm") keeps them.
    private fun withCase(word: String, case: Int): String = when (case) {
        ALL_CAPS -> String(CharArray(word.length) { word[it].uppercaseChar() })
        CAPITALIZED -> {
            val i = word.indexOfFirst { it.isLetter() }
            if (i < 0 || word.any { it.isUpperCase() }) word
            else word.substring(0, i) + word[i].uppercaseChar() + word.substring(i + 1)
        }
        else -> word
    }

    /** One search for [typed]: its folded letters and the runs of the list that start with each of its prefixes. */
    private inner class Search(typed: String) {
        private val n = typed.length
        private val key = CharArray(n) { fold(typed[it]) }

        // lo[i] until hi[i]: the words whose folded form starts with key[0 until i], for i up to depth (the longest
        // prefix that starts any word; -1 for an empty list).
        private val lo = IntArray(n + 1)
        private val hi = IntArray(n + 1)
        private val depth: Int

        init {
            hi[0] = words.size
            var i = 0
            while (i < n && lo[i] < hi[i]) {
                val c = key[i].code
                lo[i + 1] = words.firstAtLeast(lo[i], hi[i], i, c)
                hi[i + 1] = words.firstAbove(lo[i + 1], hi[i], i, c)
                i++
            }
            depth = if (lo[i] < hi[i]) i else i - 1
        }

        /** The words that start with the typed word and are longer, by frequency. */
        fun completions(top: Top) {
            if (depth < n) return
            val end = hi[n]
            for (e in words.firstAtLeast(lo[n], end, n, 0) until end) {   // past the typed word itself
                val f = words.freqAt(e)
                // Ties go to the word met first, so a word no better than the worst kept is skipped unread.
                if (f > top.floor && !words.offensiveAt(e)) top.offer(words.groupStart(e), e, f, null, f)
            }
        }

        /** Every word one edit from the typed word: a letter left out, added, changed, or two letters swapped. */
        fun corrections(top: Top, offensiveToo: Boolean) {
            val cand = CharArray(n + 1)   // holds key[0 until i] at the top of each round
            for (i in 0..minOf(depth, n)) {
                val a = lo[i]
                val b = hi[i]
                if (i < n) {
                    val x = key[i]
                    if (i == 0 || key[i - 1] != x) {   // a run of one letter loses a letter once
                        key.copyInto(cand, i, i + 1, n)
                        look(cand, n - 1, i, a, b, extra(i), i, top, offensiveToo)
                    }
                    if (i + 1 < n && key[i + 1] != x) {
                        cand[i] = key[i + 1]
                        cand[i + 1] = x
                        key.copyInto(cand, i + 2, i + 2, n)
                        look(cand, n, i, a, b, Edit.SWAP, i, top, offensiveToo)
                    }
                }
                // Each character some word has after key[0 until i]: in place of key[i], or put in before it.
                var p = words.firstAtLeast(a, b, i, 0)
                while (p < b) {
                    val c = words.foldedAt(p, i).toChar()
                    val q = words.firstAbove(p, b, i, c.code)
                    if (i < n && c != key[i]) {
                        cand[i] = c
                        key.copyInto(cand, i + 1, i + 1, n)
                        look(cand, n, i + 1, p, q, wrong(key[i], c), i, top, offensiveToo)
                    }
                    if (i == 0 || key[i - 1] != c) {   // after the same letter, it was put in one place back
                        cand[i] = c
                        key.copyInto(cand, i + 1, i, n)
                        look(cand, n + 1, i + 1, p, q, missing(i, c), i, top, offensiveToo)
                    }
                    p = q
                }
                if (i < n) cand[i] = key[i]
            }
        }

        /** The most frequent word that is the typed word with one apostrophe or hyphen put in (offensive ones too),
         *  or -1. */
        fun markPutIn(): Int {
            val cand = CharArray(n + 1)
            var best = -1
            for (i in 0..minOf(depth, n)) {
                if (i > 0) cand[i - 1] = key[i - 1]
                key.copyInto(cand, i + 1, i, n)
                for (mark in MARKS) {
                    cand[i] = mark
                    var e = words.lowerBound(cand, n + 1, i, lo[i], hi[i])
                    while (e < hi[i] && words.compare(e, cand, n + 1, i) == 0) {
                        if (best < 0 || words.freqAt(e) > words.freqAt(best)) best = e
                        e++
                    }
                }
            }
            return best
        }

        // Offers the group of words spelt cand[0 until len] (folded), looked for in [from, to) of the list, whose
        // words all agree with cand before [at]. [edit] was made at position [pos] of the typed word.
        private fun look(cand: CharArray, len: Int, at: Int, from: Int, to: Int, edit: Edit, pos: Int, top: Top,
                         offensiveToo: Boolean) {
            if (len == 0 || len > words.maxLength) return
            val g = words.lowerBound(cand, len, at, from, to)
            var best = -1
            var i = g
            while (i < to && words.compare(i, cand, len, at) == 0) {
                val usable = offensiveToo || !words.offensiveAt(i)
                if (usable && (best < 0 || words.freqAt(i) > words.freqAt(best))) best = i
                i++
            }
            if (best < 0) return
            val f = words.freqAt(best)
            val cost = edit.cost + if (pos == 0 && edit != Edit.MARK && edit != Edit.ACCENT) FIRST_LETTER else 0
            top.offer(g, best, f - cost, edit, f)
        }

        // key[i] is one letter too many.
        private fun extra(i: Int): Edit {
            val x = key[i]
            return when {
                x == '\'' || x == '-' -> Edit.UNMARK
                i + 1 < n && key[i + 1] == x -> Edit.DOUBLE
                (i > 0 && Proximity.near(x, key[i - 1])) || (i + 1 < n && Proximity.near(x, key[i + 1])) ->
                    Edit.NEAR_EXTRA
                else -> Edit.EXTRA
            }
        }

        // [c] put in before key[i] (or at the end).
        private fun missing(i: Int, c: Char): Edit = when {
            c == '\'' || c == '-' -> Edit.MARK
            i < n && key[i] == c -> Edit.DOUBLE
            else -> Edit.MISSING
        }

        // [c] in place of the typed [x].
        private fun wrong(x: Char, c: Char): Edit = when {
            Proximity.plain(x) == Proximity.plain(c) -> Edit.ACCENT
            Proximity.near(x, c) -> Edit.NEAR
            else -> Edit.WRONG
        }
    }

    /** What one edit costs, in frequency steps, and whether it is a slip of the finger (see the class comment). */
    private enum class Edit(val cost: Int, val slip: Boolean) {
        MARK(4, true),         // an apostrophe or hyphen put in
        ACCENT(4, true),
        DOUBLE(32, true),
        SWAP(48, true),
        NEAR(48, true),
        NEAR_EXTRA(64, true),
        MISSING(64, false),
        UNMARK(64, false),     // a typed apostrophe or hyphen taken out: it was typed on purpose
        WRONG(88, false),
        EXTRA(88, false),
    }

    /** The best few candidates found so far, one per group of case forms of a word; never group [skip]. */
    private class Top(private val capacity: Int, private val skip: Int) {
        val group = IntArray(capacity)
        val entry = IntArray(capacity)
        val score = IntArray(capacity)
        val freq = IntArray(capacity)
        val edit = arrayOfNulls<Edit>(capacity)   // null: a completion
        var count = 0
            private set
        var floor = Int.MIN_VALUE                 // the worst score kept, once full
            private set

        fun offer(g: Int, e: Int, s: Int, ed: Edit?, f: Int) {
            if (g == skip) return
            var k = 0
            while (k < count && group[k] != g) k++
            when {
                k < count -> if (!ahead(s, ed, f, e, k)) return   // the same word in another case or by another edit
                count < capacity -> count++
                else -> {
                    k = worst()
                    if (!ahead(s, ed, f, e, k)) return
                }
            }
            group[k] = g; entry[k] = e; score[k] = s; freq[k] = f; edit[k] = ed
            if (count == capacity) floor = score[worst()]
        }

        /** Indexes of the kept candidates, best first. */
        fun ranked(): IntArray {
            val order = IntArray(count) { it }
            for (a in 1 until count) {
                var b = a
                while (b > 0 && ahead(score[order[b]], edit[order[b]], freq[order[b]], entry[order[b]], order[b - 1])) {
                    val t = order[b]; order[b] = order[b - 1]; order[b - 1] = t
                    b--
                }
            }
            return order
        }

        // Whether a candidate ranks before the one kept at [k].
        private fun ahead(s: Int, ed: Edit?, f: Int, e: Int, k: Int): Boolean = when {
            s != score[k] -> s > score[k]
            (ed == null) != (edit[k] == null) -> ed == null
            f != freq[k] -> f > freq[k]
            else -> e < entry[k]
        }

        private fun worst(): Int {
            var w = 0
            for (k in 1 until count) if (ahead(score[w], edit[w], freq[w], entry[w], k)) w = k
            return w
        }
    }

    private companion object {
        const val TYPED_BONUS = 256
        /** Added to an edit of the first letter (other than an apostrophe or accent): a word is seldom begun on the
         *  wrong key. */
        const val FIRST_LETTER = 40
        /** An autocorrection's word is at least this frequent: about the 4,400 most common words of the list. */
        const val AUTOCORRECT_FREQUENCY = 120
        /** and scores at least this much above the next correction (that one about a fifth as likely, or less). */
        const val AUTOCORRECT_MARGIN = 20
        /** A word made by putting in an apostrophe or hyphen needs only this: contractions in use have it (must've
         *  48, where's 56), the rare ones not (where'd 23). */
        const val MARK_FREQUENCY = 40
        const val MARKS = "'-"

        const val AS_LISTED = 0
        const val CAPITALIZED = 1
        const val ALL_CAPS = 2
    }
}
