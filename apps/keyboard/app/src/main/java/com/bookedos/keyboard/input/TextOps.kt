// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

import android.icu.text.BreakIterator

/**
 * Where the cursor stands for the words that may come next (TextOps.nextContext): after the word [previous] as typed,
 * at the start of a sentence, or after a comma, semicolon or colon ([previous] null in those two). With a [previous]:
 * [before], the word before it when only spaces part them, and [previousOpensSentence] when [previous] began its
 * sentence (the start of the text, of a line, or after a sentence's end).
 */
data class NextContext(
    val previous: String?,
    val sentenceStart: Boolean,
    val afterComma: Boolean,
    val before: String? = null,
    val previousOpensSentence: Boolean = false,
)

/**
 * Deletion by what a reader sees as one character (a grapheme cluster), never by UTF-16 unit: a surrogate pair, a
 * letter with combining marks, a flag, a keycap or a joined emoji sequence goes in one Backspace and never half.
 * The platform's ICU character iterator knows the clusters of the Unicode version the device runs.
 */
object TextOps {

    /** How much text before the cursor is looked at: longer than any cluster in use (a family emoji is 11 units). */
    const val LOOK_BEHIND = 64

    /** UTF-16 length of the last cluster of [before] (the text just before the cursor); 0 when it is empty. */
    fun lastClusterLength(before: CharSequence): Int {
        val n = before.length
        if (n == 0) return 0
        val it = BreakIterator.getCharacterInstance()
        it.setText(before.toString())
        val start = it.preceding(n)
        return if (start == BreakIterator.DONE || start < 0) n else n - start
    }

    /** [s] without its last cluster. */
    fun dropLastCluster(s: String): String = s.substring(0, s.length - lastClusterLength(s))

    /** A character that belongs inside a word being composed (letters, marks, an apostrophe between letters). */
    fun isWordChar(s: String): Boolean = s.isNotEmpty() && s.all { Character.isLetter(it) || Character.getType(it) == Character.NON_SPACING_MARK.toInt() || it == '\'' || it == '’' }

    /** Punctuation that ends a word, after which the next character is spaced from it. */
    fun isEndingPunctuation(s: String): Boolean = s.length == 1 && s[0] in ".,!?;:"

    /** How much text before the cursor the next-word suggestions read: the word before, its ending and a little more. */
    const val CONTEXT = 48

    /** Short words a full stop follows without ending the sentence ("Mr. Smith"): the word itself is the context then. */
    private val ABBREVIATIONS = setOf("mr", "mrs", "ms", "dr", "st", "jr", "sr", "vs", "prof", "mt", "ft")

    /**
     * The context for the next word from [before], the text before the cursor; null unless a new word starts here: the
     * text is empty, ends a line, or ends with a space after a word, a sentence's end or a comma. Closing quotes and
     * brackets before the space are looked through.
     */
    fun nextContext(before: CharSequence): NextContext? {
        var n = before.length
        if (n == 0) return NextContext(null, true, false)
        val last = before[n - 1]
        if (last == '\n') return NextContext(null, true, false)
        if (last != ' ' && last != '\t') return null
        while (n > 0 && (before[n - 1] == ' ' || before[n - 1] == '\t')) n--
        if (n == 0 || before[n - 1] == '\n') return NextContext(null, true, false)
        var e = n
        while (e > 0 && before[e - 1] in "\"'”’)]") e--
        if (e == 0) return null
        return when (before[e - 1]) {
            ',', ';', ':' -> NextContext(null, false, true)
            '!', '?' -> NextContext(null, true, false)
            '.' -> trailingWord(before, e - 1)?.takeIf { it.lowercase() in ABBREVIATIONS }?.let { NextContext(it, false, false) }
                ?: NextContext(null, true, false)
            else -> {
                val w = trailingWord(before, e) ?: return null
                val a = wordStart(before, e)
                // what stands before that word: the start of the text or of a line, a sentence's end, or another word
                // with only spaces between
                var q = a
                while (q > 0 && (before[q - 1] == ' ' || before[q - 1] == '\t')) q--
                var r = q
                while (r > 0 && before[r - 1] in "\"'”’)]") r--
                val opens = when {
                    q == 0 || before[q - 1] == '\n' -> true
                    q < a && r > 0 && before[r - 1] in "!?" -> true
                    q < a && r > 0 && before[r - 1] == '.' -> trailingWord(before, r - 1)?.lowercase() !in ABBREVIATIONS
                    else -> false
                }
                val prior = if (!opens && q < a && isWordEnd(before[q - 1])) trailingWord(before, q) else null
                NextContext(w, false, false, before = prior, previousOpensSentence = opens)
            }
        }
    }

    private fun isWordEnd(c: Char) = Character.isLetterOrDigit(c) || Character.getType(c) == Character.NON_SPACING_MARK.toInt()

    /** Where the word that ends at [end] in [s] starts (letters, digits, marks, apostrophes); [end] when none does. */
    private fun wordStart(s: CharSequence, end: Int): Int {
        var a = end
        while (a > 0) {
            val c = s[a - 1]
            if (isWordEnd(c) || c == '\'' || c == '’') a-- else break
        }
        return a
    }

    /** The word that ends at [end] in [s] (letters, digits, marks, apostrophes inside it), or null when none does. */
    private fun trailingWord(s: CharSequence, end: Int): String? {
        var a = wordStart(s, end)
        while (a < end && (s[a] == '\'' || s[a] == '’')) a++   // a quote that opens, not an apostrophe
        return if (a < end) s.substring(a, end).trimEnd('\'', '’').ifEmpty { null } else null
    }

    /** The word character ends a sentence and the next letter should be a capital (used for double space). */
    fun endsWithWordAndSpace(before: CharSequence): Boolean {
        val n = before.length
        if (n < 2 || before[n - 1] != ' ') return false
        val c = before[n - 2]
        return Character.isLetterOrDigit(c) || c == '"' || c == '\'' || c == ')' || c == ']' || c == '”' || c == '’'
    }
}
