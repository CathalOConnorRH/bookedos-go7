// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.data

/**
 * Time left to read, from the pace each book learns as its pages are turned (ReaderActivity.notePace: seconds for
 * the whole book, from forward turns 3 s to 3 min apart). One wording for the reading screen's status line and the
 * shelf, so a book says the same thing in both places.
 */
object ReadingTime {

    /** Forward turns before a pace is trusted. */
    const val MIN_SAMPLES = 5

    /** Seconds left for the [fractionLeft] of a book still to read, or null while its pace is still being learned. */
    fun secondsLeft(secondsPerBook: Float, samples: Int, fractionLeft: Float): Float? =
        if (samples < MIN_SAMPLES || secondsPerBook <= 0f) null else secondsPerBook * fractionLeft.coerceIn(0f, 1f)

    /** "3 h 40 min left", "12 min left", "<1 min left" (2026-09-27: minutes as "min", under a minute as "<1 min"). */
    fun left(seconds: Float): String {
        val min = (seconds / 60f).toInt()
        return when { min < 1 -> "<1 min left"; min < 60 -> "$min min left"; else -> "${min / 60} h ${min % 60} min left" }
    }

    /**
     * Percent read: where the reader is in the book, counted as the reading screen's status line counts it (screen index
     * times 100 over the last index), so the two never disagree; the saved fraction for a book not laid out yet. Not the
     * book's "finished" mark, which sticks once the last page has been reached: Life of Pi, marked finished and read
     * again from page 219 of 903, is 24% completed (2026-09-23).
     */
    fun percent(page: Int, pageCount: Int, progress: Float): Int = when {
        pageCount > 1 -> (page * 100 / (pageCount - 1)).coerceIn(0, 100)
        else -> (progress.coerceIn(0f, 1f) * 100).toInt()
    }

    /** The share still to read from where the reader is, as the reading screen's "left in book" counts it. */
    fun fractionLeft(page: Int, pageCount: Int, progress: Float): Float = when {
        pageCount > 0 -> ((pageCount - page).toFloat() / pageCount).coerceIn(0f, 1f)
        else -> 1f - progress.coerceIn(0f, 1f)
    }

    /**
     * The line under a book's author on the shelf (2026-09-23): file type, how much is read, and how long the
     * rest takes, "EPUB  ·  24% completed  ·  6 h 35 min left". The time is left off while the pace is being learned
     * and once the book is read (100%).
     */
    fun shelfLine(format: String, percent: Int, secondsLeft: Float?): String {
        val parts = mutableListOf(format.uppercase(), "$percent% completed")
        if (secondsLeft != null && percent < 100) parts += left(secondsLeft)
        return parts.joinToString("  ·  ")
    }
}
