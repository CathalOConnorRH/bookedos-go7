// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.suggest

import java.io.InputStream
import java.util.BitSet

/**
 * The English word list: every word of the dictionary with its frequency (0 to 255, a log scale on which "the" is
 * 222) and its "possibly offensive" mark. Immutable once loaded, so any thread may read it.
 *
 * The file, assets/dict/en.wl, is written by tools/keyboard/extract_dict.py from AOSP LatinIME's English main
 * dictionary (see the NOTICE beside it). Numbers are big-endian.
 *   header   "BKWL", format byte 1, u32 word count, u32 characters (UTF-16 units) in all words together
 *   entries  one per word, sorted by the word lowercased one character at a time (as [fold] does), then by the word:
 *              byte  low 7 bits: characters shared with the previous word; 0x80: possibly offensive
 *              byte  frequency
 *              byte  n: bytes in the rest of the word
 *              n     the rest of the word, UTF-8
 *
 * In memory the words lie end to end in one CharArray in file order, with where each starts and a byte for its
 * frequency: about 3.7 MB for the 165,498 words, read in one pass with nothing to sort or hash. Words that differ
 * only in case ("Polish", "polish") sit next to each other, and the words sharing a lowercase prefix form one run,
 * so every lookup is a binary search.
 */
class WordList private constructor(
    private val chars: CharArray,
    private val starts: IntArray,
    private val freqs: ByteArray,
    private val marked: BitSet,
    internal val maxLength: Int,
) {
    val size: Int get() = freqs.size
    /** UTF-16 units in all the words together: with [size], what a next-word table checks it was built against. */
    val characters: Int get() = chars.size

    /** 0 to 255, or -1 when not a word: the word as written, else its most frequent form in another case (typed
     *  "london" finds "London", "The" finds "the"). */
    fun frequency(word: String): Int {
        val i = find(word)
        return if (i < 0) -1 else freqAt(i)
    }

    fun contains(word: String): Boolean = find(word) >= 0

    /** The mark of the same entry [frequency] reads. A word can be marked in one case and not in another. */
    fun isOffensive(word: String): Boolean {
        val i = find(word)
        return i >= 0 && marked.get(i)
    }

    /** The entry for [word]: the word as written, else the most frequent of its other cases; -1 when none. */
    internal fun find(word: String): Int {
        val n = word.length
        if (n == 0 || n > maxLength) return -1
        val key = CharArray(n) { fold(word[it]) }
        var best = -1
        var i = lowerBound(key, n, 0, 0, size)
        while (i < size && compare(i, key, n, 0) == 0) {
            if (isExactly(i, word)) return i
            if (best < 0 || freqAt(i) > freqAt(best)) best = i
            i++
        }
        return best
    }

    /**
     * Whether [text] may be shown: it is an unmarked word as written, or no marked word is it in another case. The
     * typed case can rebuild a marked spelling from an unmarked word, and a few words are marked in one case only.
     */
    internal fun clean(text: String): Boolean {
        val n = text.length
        if (n == 0 || n > maxLength) return true
        val key = CharArray(n) { fold(text[it]) }
        var anyMarked = false
        var i = lowerBound(key, n, 0, 0, size)
        while (i < size && compare(i, key, n, 0) == 0) {
            if (marked.get(i)) anyMarked = true else if (isExactly(i, text)) return true
            i++
        }
        return !anyMarked
    }

    internal fun freqAt(i: Int): Int = freqs[i].toInt() and 0xFF
    internal fun offensiveAt(i: Int): Boolean = marked.get(i)
    internal fun wordAt(i: Int): String = String(chars, starts[i], starts[i + 1] - starts[i])

    /** Character [k] of word [i], folded, or -1 past its end (so a word sorts before the longer ones it starts). */
    internal fun foldedAt(i: Int, k: Int): Int {
        val s = starts[i] + k
        return if (s < starts[i + 1]) fold(chars[s]).code else -1
    }

    /** Word [i] folded, against key[0 until len]; the two are known to agree before [from]. */
    internal fun compare(i: Int, key: CharArray, len: Int, from: Int): Int {
        val s = starts[i]
        val n = starts[i + 1] - s
        val end = if (n < len) n else len
        var k = from
        while (k < end) {
            val d = fold(chars[s + k]) - key[k]
            if (d != 0) return d
            k++
        }
        return n - len
    }

    /** The first word in [lo, hi) not below key[0 until len]; all of [lo, hi) agree with the key before [from]. */
    internal fun lowerBound(key: CharArray, len: Int, from: Int, lo: Int, hi: Int): Int {
        var a = lo
        var b = hi
        while (a < b) {
            val m = (a + b) ushr 1
            if (compare(m, key, len, from) < 0) a = m + 1 else b = m
        }
        return a
    }

    /** In [lo, hi), words that agree before [pos]: the first whose folded character at [pos] is at least [c]. */
    internal fun firstAtLeast(lo: Int, hi: Int, pos: Int, c: Int): Int {
        var a = lo
        var b = hi
        while (a < b) {
            val m = (a + b) ushr 1
            if (foldedAt(m, pos) < c) a = m + 1 else b = m
        }
        return a
    }

    /** As [firstAtLeast], the first whose folded character at [pos] is above [c]. */
    internal fun firstAbove(lo: Int, hi: Int, pos: Int, c: Int): Int {
        var a = lo
        var b = hi
        while (a < b) {
            val m = (a + b) ushr 1
            if (foldedAt(m, pos) <= c) a = m + 1 else b = m
        }
        return a
    }

    /** The first of the words that are word [i] in some case: they sit together, the run being the word's group. */
    internal fun groupStart(i: Int): Int {
        var g = i
        while (g > 0 && sameFolded(g - 1, g)) g--
        return g
    }

    private fun sameFolded(i: Int, j: Int): Boolean {
        val a = starts[i]
        val b = starts[j]
        val n = starts[i + 1] - a
        if (starts[j + 1] - b != n) return false
        for (k in 0 until n) if (fold(chars[a + k]) != fold(chars[b + k])) return false
        return true
    }

    private fun isExactly(i: Int, word: String): Boolean {
        val s = starts[i]
        if (starts[i + 1] - s != word.length) return false
        for (k in word.indices) if (chars[s + k] != word[k]) return false
        return true
    }

    companion object {
        private const val FORMAT = 1
        private const val HEADER = 13

        /** Reads a whole en.wl from [input], which the caller closes. Throws IllegalArgumentException on a file
         *  that is not one, or is cut short. */
        fun load(input: InputStream): WordList {
            val b = input.readBytes()
            require(b.size >= HEADER && b[0] == 'B'.code.toByte() && b[1] == 'K'.code.toByte() &&
                b[2] == 'W'.code.toByte() && b[3] == 'L'.code.toByte()) { "not a word list" }
            require(b[4].toInt() == FORMAT) { "word list format ${b[4]}, this build reads $FORMAT" }
            val count = u32(b, 5)
            val total = u32(b, 9)
            require(count >= 0 && total >= 0) { "word list header out of range" }
            val chars = CharArray(total)
            val starts = IntArray(count + 1)
            val freqs = ByteArray(count)
            val marked = BitSet(count)
            var maxLength = 0
            var p = HEADER
            var c = 0
            var prev = 0
            try {
                for (i in 0 until count) {
                    val head = b[p].toInt() and 0xFF
                    val shared = head and 0x7F
                    require(shared <= c - prev) { "word list entry $i shares more than the word before it" }
                    if (head >= 0x80) marked.set(i)
                    freqs[i] = b[p + 1]
                    val end = p + 3 + (b[p + 2].toInt() and 0xFF)
                    p += 3
                    starts[i] = c
                    for (k in 0 until shared) chars[c + k] = chars[prev + k]
                    c += shared
                    // UTF-8 of the Basic Multilingual Plane only: the script writes nothing else.
                    while (p < end) {
                        val x = b[p].toInt() and 0xFF
                        if (x < 0x80) {
                            chars[c++] = x.toChar()
                            p++
                        } else if (x < 0xE0) {
                            chars[c++] = (((x and 0x1F) shl 6) or (b[p + 1].toInt() and 0x3F)).toChar()
                            p += 2
                        } else {
                            chars[c++] = (((x and 0x0F) shl 12) or ((b[p + 1].toInt() and 0x3F) shl 6) or
                                (b[p + 2].toInt() and 0x3F)).toChar()
                            p += 3
                        }
                    }
                    if (c - starts[i] > maxLength) maxLength = c - starts[i]
                    prev = starts[i]
                }
            } catch (e: IndexOutOfBoundsException) {
                throw IllegalArgumentException("word list cut short or damaged", e)
            }
            require(p == b.size && c == total) { "word list length does not match its header" }
            starts[count] = c
            return WordList(chars, starts, freqs, marked, maxLength)
        }

        private fun u32(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xFF) shl 24) or
            ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or
            (b[at + 3].toInt() and 0xFF)
    }
}

/**
 * Case folding for lookups, one character to one: the list is sorted by it. A typed right single quote (U+2019,
 * what a phone's text often carries) reads as the list's apostrophe.
 */
internal fun fold(c: Char): Char = when {
    c < '\u0080' -> if (c in 'A'..'Z') c + 32 else c
    c == '\u2019' -> '\''
    else -> c.lowercaseChar()
}
