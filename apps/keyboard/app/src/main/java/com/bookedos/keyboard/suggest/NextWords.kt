// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.suggest

import java.io.InputStream

/**
 * The words likely to come next: after the two words before the cursor, after the one word before it, at the start of
 * a sentence, after a comma, and (to fill up) after any word at all. Each is a short list of word list entries,
 * likeliest first; a lookup takes the two words first and falls back. Nothing is learned: the table is fixed, built
 * offline, and read only, so any thread may use it.
 *
 * The file, assets/dict/en.ng, is written by tools/keyboard/build_ngrams.py from a corpus of English sentences (see
 * the NOTICE beside it), against en.wl: its entries are word list positions, so the two files go together, and the
 * header carries the word list's size and character count to prove it. Numbers are big-endian.
 *   header   "BKNG", format byte 2, u32 words in the en.wl it was built against, u32 characters in that en.wl,
 *            u32 key count
 *   keys     sorted by key: u24 key, byte n, then n times u24 the word list position of a word that comes next. A key
 *            is the position of the first entry of the word before (the first of its forms in any case); or one of
 *            [START], [COMMA], [ANY].
 *   pairs    u32 pair count, then sorted by (first, second): u24 first, u24 second, byte n, n times u24 a word that
 *            comes next. first and second are keys as above for the two words before the cursor; first is [START]
 *            when the second word opened its sentence.
 */
class NextWords private constructor(
    private val keys: IntArray,
    private val firsts: IntArray,
    private val next: IntArray,
    private val pairKeys: LongArray,
    private val pairFirsts: IntArray,
    private val pairNext: IntArray,
    private val words: WordList,
) {
    val size: Int get() = keys.size
    val pairs: Int get() = pairKeys.size

    /**
     * Up to [max] words likely to come next: at a sentence's start ([sentenceStart]) or after a comma ([afterComma]),
     * those; else after [previous] (a word as typed, any case), the ones that follow [before] and [previous] together
     * first ([previousOpensSentence]: [previous] began its sentence), then those after [previous] alone, then the
     * commonest after any word. Possibly offensive words are never offered, nor one twice in another case.
     */
    fun after(previous: String?, sentenceStart: Boolean, afterComma: Boolean, max: Int, before: String? = null,
              previousOpensSentence: Boolean = false): List<String> {
        if (max <= 0) return emptyList()
        val out = ArrayList<String>(max)
        when {
            sentenceStart -> add(START, out, max)
            afterComma -> { add(COMMA, out, max); add(ANY, out, max) }
            previous.isNullOrEmpty() -> {}
            else -> {
                val p = group(previous)
                if (p >= 0) {
                    val first = if (previousOpensSentence) START else before?.let(::group) ?: -1
                    if (first >= 0) addPair(first, p, out, max)
                    add(p, out, max)
                }
                add(ANY, out, max)
            }
        }
        return out
    }

    private fun group(word: String): Int = words.find(word).let { if (it < 0) -1 else words.groupStart(it) }

    private fun add(key: Int, out: MutableList<String>, max: Int) {
        val at = keys.binarySearch(key)
        if (at >= 0) take(next, firsts[at], firsts[at + 1], out, max)
    }

    private fun addPair(first: Int, second: Int, out: MutableList<String>, max: Int) {
        val at = pairKeys.binarySearch(pair(first, second))
        if (at >= 0) take(pairNext, pairFirsts[at], pairFirsts[at + 1], out, max)
    }

    private fun take(from: IntArray, start: Int, end: Int, out: MutableList<String>, max: Int) {
        for (j in start until end) {
            if (out.size >= max) return
            val w = from[j]
            if (words.offensiveAt(w)) continue
            val text = words.wordAt(w)
            if (out.none { it.equals(text, ignoreCase = true) }) out += text
        }
    }

    companion object {
        private const val FORMAT = 2
        private const val HEADER = 17
        /** The key for the start of a sentence (or of the text). */
        const val START = 0xFFFFFF
        /** The key for after a comma, semicolon or colon. */
        const val COMMA = 0xFFFFFE
        /** The key for after a word the table has nothing for: the commonest words to come next after any word. */
        const val ANY = 0xFFFFFD

        private fun pair(first: Int, second: Int): Long = (first.toLong() shl 24) or second.toLong()

        /** Reads a whole en.ng from [input] (the caller closes it), built against [words]. Throws
         *  IllegalArgumentException on a file that is not one, is cut short, or was built against another word list. */
        fun load(input: InputStream, words: WordList): NextWords {
            val b = input.readBytes()
            require(b.size >= HEADER && b[0] == 'B'.code.toByte() && b[1] == 'K'.code.toByte() &&
                b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()) { "not a next-word table" }
            require(b[4].toInt() == FORMAT) { "next-word table format ${b[4]}, this build reads $FORMAT" }
            require(u32(b, 5) == words.size && u32(b, 9) == words.characters) { "next-word table built against another word list" }
            val count = u32(b, 13)
            require(count >= 0) { "next-word table header out of range" }
            val keys = IntArray(count)
            val firsts = IntArray(count + 1)
            // every entry takes 3 bytes of the file: arrays that size, cut to length at the end (no boxed integers)
            val next = IntArray(b.size / 3); var nextLen = 0
            var p = HEADER
            try {
                for (i in 0 until count) {
                    val k = u24(b, p)
                    require(i == 0 || k > keys[i - 1]) { "next-word table keys out of order at $i" }
                    keys[i] = k
                    val n = b[p + 3].toInt() and 0xFF
                    p += 4
                    firsts[i] = nextLen
                    for (j in 0 until n) {
                        val w = u24(b, p)
                        require(w < words.size) { "next-word table entry $i points past the word list" }
                        next[nextLen++] = w
                        p += 3
                    }
                }
                firsts[count] = nextLen
                val pairCount = u32(b, p)
                p += 4
                require(pairCount >= 0) { "next-word table pair count out of range" }
                val pairKeys = LongArray(pairCount)
                val pairFirsts = IntArray(pairCount + 1)
                val pairNext = IntArray(b.size / 3); var pairLen = 0
                for (i in 0 until pairCount) {
                    val k = pair(u24(b, p), u24(b, p + 3))
                    require(i == 0 || k > pairKeys[i - 1]) { "next-word table pairs out of order at $i" }
                    pairKeys[i] = k
                    val n = b[p + 6].toInt() and 0xFF
                    p += 7
                    pairFirsts[i] = pairLen
                    for (j in 0 until n) {
                        val w = u24(b, p)
                        require(w < words.size) { "next-word table pair $i points past the word list" }
                        pairNext[pairLen++] = w
                        p += 3
                    }
                }
                pairFirsts[pairCount] = pairLen
                require(p == b.size) { "next-word table length does not match its header" }
                return NextWords(keys, firsts, next.copyOf(nextLen), pairKeys, pairFirsts, pairNext.copyOf(pairLen), words)
            } catch (e: IndexOutOfBoundsException) {
                throw IllegalArgumentException("next-word table cut short or damaged", e)
            }
        }

        private fun u24(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xFF) shl 16) or
            ((b[at + 1].toInt() and 0xFF) shl 8) or (b[at + 2].toInt() and 0xFF)

        private fun u32(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xFF) shl 24) or
            ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or
            (b[at + 3].toInt() and 0xFF)
    }
}
