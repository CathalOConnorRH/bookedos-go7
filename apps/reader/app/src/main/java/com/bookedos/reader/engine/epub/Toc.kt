// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.epub

import com.bookedos.reader.engine.html.Element
import com.bookedos.reader.engine.html.Html
import com.bookedos.reader.engine.model.Target
import com.bookedos.reader.engine.model.TocEntry

/**
 * The contents list, from the EPUB 3 navigation document (EPUB Packages 3.x, section 5: a `nav` of `epub:type`
 * `toc` holding nested `ol`/`li`/`a`) or the EPUB 2 NCX (OPF 2.0.1 section 2.4.1 and the DAISY NCX: `navMap` of
 * nested `navPoint`s with a `navLabel/text` and a `content src`). Hrefs resolve against the file that holds them.
 */
internal object Toc {

    fun fromNav(text: String, navPath: String, chapterAt: (String) -> Int?): List<TocEntry> {
        val root = Html.parse(text)
        val navs = root.all("nav")
        val toc = navs.firstOrNull { "toc" in (it.attr("epub:type") ?: "").split(' ') }
            ?: navs.firstOrNull { it.attr("role") == "doc-toc" }
            ?: navs.firstOrNull()
            ?: return emptyList()
        val list = toc.elements.firstOrNull { it.name == "ol" || it.name == "ul" } ?: toc.first("ol") ?: return emptyList()
        val out = ArrayList<TocEntry>()
        fun walk(ol: Element, depth: Int) {
            for (li in ol.elements) {
                if (li.name != "li") continue
                val label = li.elements.firstOrNull { it.name == "a" || it.name == "span" } ?: li.first("a")
                val title = label?.text() ?: ""
                val href = label?.attr("href")
                if (title.isNotEmpty()) out.add(TocEntry(title, href?.let { target(it, navPath, chapterAt) }, depth))
                for (nested in li.elements) if (nested.name == "ol" || nested.name == "ul") walk(nested, depth + 1)
            }
        }
        walk(list, 0)
        return out
    }

    fun fromNcx(text: String, ncxPath: String, chapterAt: (String) -> Int?): List<TocEntry> {
        val root = Html.parse(text)
        val map = root.first("navmap") ?: return emptyList()
        val out = ArrayList<TocEntry>()
        fun walk(parent: Element, depth: Int) {
            for (point in parent.elements) {
                if (point.local != "navpoint") continue
                val title = point.elements.firstOrNull { it.local == "navlabel" }?.first("text")?.text() ?: ""
                val src = point.elements.firstOrNull { it.local == "content" }?.attr("src")
                if (title.isNotEmpty()) out.add(TocEntry(title, src?.let { target(it, ncxPath, chapterAt) }, depth))
                walk(point, depth + 1)
            }
        }
        walk(map, 0)
        return out
    }

    /** The chapter and fragment an href points at, or null when it names no chapter of the reading order. */
    fun target(href: String, fromPath: String, chapterAt: (String) -> Int?): Target.Internal? {
        val h = href.trim()
        if (h.isEmpty() || Html.hasScheme(h)) return null
        val hash = h.indexOf('#')
        val file = if (hash < 0) h else h.substring(0, hash)
        val fragment = if (hash < 0) null else h.substring(hash + 1).takeIf { it.isNotEmpty() }
        val path = if (file.isEmpty()) fromPath else ZipPaths.resolve(fromPath, file)
        val chapter = chapterAt(path) ?: return null
        return Target.Internal(chapter, fragment)
    }
}
