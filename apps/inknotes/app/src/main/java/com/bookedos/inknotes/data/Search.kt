// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.data

import android.graphics.RectF

/**
 * Finding writing again.
 *
 * Searching reads the per-page index files rather than opening pages, so it does not have to load
 * a single stroke. A page with no index is a page that has not been read yet, and it is reported
 * as such instead of silently counting as empty, because "no results" and "not looked at yet" are
 * very different answers and conflating them is how a search feature loses someone's trust.
 */
object Search {

    /** Where a hit came from. TITLE is the notebook's own name, which belongs to no page. */
    enum class Kind { HANDWRITING, TYPED, TITLE }

    class Hit(
        val notebook: Library.Notebook,
        val pageNumber: Int,
        val pageIndexInNotebook: Int,
        val lineText: String,
        val bounds: RectF,
        val kind: Kind = Kind.HANDWRITING,
    )

    class Result(val hits: List<Hit>, val pagesSearched: Int, val pagesNotYetRead: Int, val titlesSearched: Int = 0)

    /**
     * [kinds] narrows the search: handwriting comes from the saved recognition index, typed text
     * from the text boxes on each page, which are read from the page log itself so they need no
     * index and no model, and titles are the notebook names themselves.
     */
    fun find(library: Library, query: String, limit: Int = 200, kinds: Set<Kind> = Kind.values().toSet()): Result {
        val q = query.trim()
        if (q.isEmpty()) return Result(emptyList(), 0, 0, 0)
        val hits = ArrayList<Hit>()
        var searched = 0
        var unread = 0
        var titles = 0

        for (nb in library.all()) {
            if (Kind.TITLE in kinds) {
                titles++
                if (nb.name.contains(q, ignoreCase = true)) {
                    // a name belongs to the notebook, not to a spot on a page: no bounds to mark, and
                    // the first page is only what the row shows as its picture
                    hits.add(Hit(nb, nb.pages.firstOrNull() ?: 1, 0, nb.name, RectF(), Kind.TITLE))
                    if (hits.size >= limit) return Result(hits, searched, unread, titles)
                }
            }
            for ((i, pageNumber) in nb.pages.withIndex()) {
                var read = false   // this page was actually looked at, by whichever kind could read it
                if (Kind.TYPED in kinds) {
                    val pageFile0 = nb.pageFile(pageNumber)
                    if (pageFile0.exists() && pageFile0.length() > PageLog.HEADER_BYTES) {
                        val p = Page(pageFile0, template = nb.template)
                        try {
                            p.load()
                            read = true
                            for (t in p.texts) if (t.text.contains(q, ignoreCase = true)) {
                                hits.add(Hit(nb, pageNumber, i, t.text.lineSequence().firstOrNull { it.contains(q, true) } ?: t.text, t.bounds(), Kind.TYPED))
                                if (hits.size >= limit) return Result(hits, searched + 1, unread, titles)
                            }
                        } catch (_: Exception) {} finally { p.close() }
                    }
                }
                if (Kind.HANDWRITING in kinds) {
                    val idx = PageIndex(nb.indexFile(pageNumber)).load()
                    val pageFile = nb.pageFile(pageNumber)
                    if (idx.lines.isEmpty()) {
                        // an empty page is read, just blank; a written one with no index is not
                        if (pageFile.exists() && pageFile.length() > PageLog.HEADER_BYTES) unread++
                    } else {
                        read = true
                        for (line in idx.lines) {
                            if (line.text.contains(q, ignoreCase = true)) {
                                hits.add(Hit(nb, pageNumber, i, line.text, RectF(line.bounds)))
                                if (hits.size >= limit) return Result(hits, searched + 1, unread, titles)
                            }
                        }
                    }
                }
                if (read) searched++
            }
        }
        return Result(hits, searched, unread, titles)
    }
}
