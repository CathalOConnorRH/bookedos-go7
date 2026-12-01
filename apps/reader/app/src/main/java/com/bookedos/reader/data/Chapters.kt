// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.data

/**
 * Where each chapter starts, for the status line: the chapter a page is in, and the page the next one starts on.
 *
 * Built once per layout on the engine thread from the book's table of contents (the outline the engine reads: an
 * EPUB's nav or NCX, a PDF's bookmarks), because resolving every entry to a page walks the whole outline and
 * a page turn must not pay that. A lookup is a binary search over the starts.
 *
 * Entries are (title, page) in contents order; a page below 0 means the entry did not resolve and is ignored.
 */
class Chapters private constructor(
    /** pages where a titled entry starts, ascending; entries on one page keep their contents order */
    private val titledStarts: IntArray,
    private val titles: Array<String>,
    /** pages where any entry starts (titled or not), ascending, for "time left in chapter" */
    private val allStarts: IntArray,
) {
    val isEmpty: Boolean get() = allStarts.isEmpty()

    /**
     * The title of the chapter [page] is in: the entry that starts last on or before it. Where several start on
     * one page (a part and its first chapter), the last of them in contents order wins, which is the most
     * specific. Before the first entry (a cover, front matter) and in a book with no contents: "".
     */
    fun titleAt(page: Int): String {
        val i = lastAtOrBefore(titledStarts, page)
        return if (i >= 0) titles[i] else ""
    }

    /** The first page after [page] where an entry starts, or [pageCount] when none does. */
    fun endOf(page: Int, pageCount: Int): Int {
        val i = lastAtOrBefore(allStarts, page) + 1
        return if (i < allStarts.size) allStarts[i] else pageCount
    }

    companion object {
        val NONE = Chapters(IntArray(0), emptyArray(), IntArray(0))

        fun of(entries: List<Pair<String, Int>>): Chapters {
            val resolved = entries.filter { it.second >= 0 }
            if (resolved.isEmpty()) return NONE
            // sortedBy is stable: entries sharing a page keep their contents order
            val titled = resolved.map { clean(it.first) to it.second }.filter { it.first.isNotEmpty() }.sortedBy { it.second }
            return Chapters(
                titled.map { it.second }.toIntArray(),
                titled.map { it.first }.toTypedArray(),
                resolved.map { it.second }.sorted().toIntArray(),
            )
        }

        /**
         * A chapter's title as the status line and the lists show it. A title that is only a number, as in Life of Pi's
         * contents ("1", "2", ...), a Roman numeral ("IV") or either with a full stop ("12."), reads "Chapter 1"
         * (2026-09-23: the status line said only "1"). Four digits stay as they are (a year, "1984"), and so
         * does anything else.
         */
        fun displayName(title: String): String {
            val t = title.trim()
            return NUMBERED.matchEntire(t)?.let { "Chapter ${it.groupValues[1]}" } ?: t
        }
        private val NUMBERED = Regex("(\\d{1,3}|(?=[IVXLC])(?:C[D]|D?C{0,3})(?:X[CL]|L?X{0,3})(?:I[XV]|V?I{0,3}))\\.?")

        /** Outline titles carry the markup's line breaks, tabs and runs of spaces: one line, single spaced. */
        private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim()

        /** index of the last element <= [page], or -1 */
        private fun lastAtOrBefore(a: IntArray, page: Int): Int {
            var lo = 0; var hi = a.size - 1; var found = -1
            while (lo <= hi) { val mid = (lo + hi) ushr 1; if (a[mid] <= page) { found = mid; lo = mid + 1 } else hi = mid - 1 }
            return found
        }
    }
}
