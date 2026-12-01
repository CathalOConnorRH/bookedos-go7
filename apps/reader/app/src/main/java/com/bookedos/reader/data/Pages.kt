// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.data

import kotlin.math.roundToInt

/**
 * Pages a reader can relate to.
 *
 * The engine counts screens at the current font size (903 for Life of Pi at 12 pt on this panel), and a
 * screen count changes with every font, margin and spacing choice. A book's visible text does not,
 * so the reader counts it once and shows it at [CHARS_PER_PAGE] characters a page, a paperback's
 * density: the same number at every size, and close to the print edition (Life of Pi: 353 against
 * the Mariner paperback's 356). A publisher's page list would be exact; that EPUB has none, and most
 * do not. The position is mapped in proportion, which is within a page or two of the truth.
 */
object Pages {
    const val CHARS_PER_PAGE = 1600

    fun total(textChars: Int): Int = (textChars / CHARS_PER_PAGE.toFloat()).roundToInt().coerceAtLeast(1)

    /** The page for screen [idx] of [count] in a book of [total] pages, 1-based. */
    fun at(idx: Int, count: Int, total: Int): Int =
        if (count > 1) 1 + (idx.toFloat() / (count - 1) * (total - 1)).roundToInt().coerceIn(0, total - 1) else 1

    /** The screen (0-based) that page [page] of [total] starts on, in a book laid out as [count] screens. */
    fun screenFor(page: Int, total: Int, count: Int): Int =
        if (total > 1) ((page - 1).coerceIn(0, total - 1).toFloat() / (total - 1) * (count - 1)).roundToInt().coerceIn(0, (count - 1).coerceAtLeast(0)) else 0

    /**
     * The number a reader sees for screen [idx] of [count]: the page of [total] once the book's pages are known
     * ([total] > 0), else the screen itself, from 1. Every list in the reader (contents, bookmarks, notes, search, the
     * jumps in More, the exported notes) uses it, so a number read in one of them is one "Go to page" takes back there.
     */
    fun shown(idx: Int, count: Int, total: Int): Int = if (total > 0) at(idx, count, total) else idx + 1

    /**
     * Screen [idx] of a layout of [pages] screens, carried over to one of [count]: in proportion, the guess a relayout
     * starts from. Unchanged when either is unknown (0) or they agree.
     */
    fun rescale(idx: Int, pages: Int, count: Int): Int =
        if (pages <= 0 || count <= 0 || pages == count) idx else (idx.toLong() * count / pages).toInt().coerceIn(0, count - 1)
}
