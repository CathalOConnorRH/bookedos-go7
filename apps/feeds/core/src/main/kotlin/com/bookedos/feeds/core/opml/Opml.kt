// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.opml

import com.bookedos.feeds.core.OpmlFeed
import com.bookedos.feeds.core.feed.Decoding
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/**
 * OPML subscription lists, read from other feed readers and written for them.
 *
 * Reading: every outline with an xmlUrl is a feed; an outline without one is a folder, and a feed inside folders
 * inside folders keeps the whole path. Attribute names are matched case-insensitively (xmlUrl, xmlurl, XMLURL). A feed
 * listed twice is kept once, in the first folder it appears in. A feed with no title takes its text attribute, then its
 * address.
 *
 * Writing: OPML 2.0, folders as outlines holding their feeds, in the order the feeds were given; reading the result
 * gives back the same list.
 */
object Opml {
    /** The feeds in an OPML file, in file order. A file with no feed outlines gives an empty list. */
    fun read(bytes: ByteArray): List<OpmlFeed> {
        val text = Decoding.decode(bytes, null).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val doc = Jsoup.parse(text, "", Parser.xmlParser())
        val body = doc.allElements.firstOrNull { it.normalName() == "body" } ?: doc
        val out = ArrayList<OpmlFeed>()
        val seen = HashSet<String>()
        fun walk(parent: Element, path: List<String>) {
            for (o in parent.children()) {
                if (o.normalName() != "outline") continue
                val xmlUrl = attr(o, "xmlUrl")
                if (xmlUrl.isNotEmpty()) {
                    if (seen.add(xmlUrl)) {
                        val title = attr(o, "title").ifEmpty { attr(o, "text") }.ifEmpty { xmlUrl }
                        out.add(OpmlFeed(xmlUrl, title, attr(o, "htmlUrl"), path))
                    }
                    // A feed outline with children is unusual; its children are read in the same folder.
                    walk(o, path)
                } else {
                    val name = attr(o, "title").ifEmpty { attr(o, "text") }
                    walk(o, if (name.isEmpty()) path else path + name)
                }
            }
        }
        walk(body, emptyList())
        return out
    }

    private val WS = Regex("\\s+")

    private fun attr(el: Element, name: String): String =
        el.attributes().getIgnoreCase(name).replace(WS, " ").trim()

    /** [feeds] as an OPML 2.0 document titled [title], folders nested by their paths. */
    fun write(feeds: List<OpmlFeed>, title: String): String {
        val root = Folder("")
        for (f in feeds) {
            var node = root
            for (name in f.folders) node = node.folder(name)
            node.entries.add(f)
        }
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<opml version=\"2.0\">\n")
        sb.append("  <head>\n    <title>").append(escape(title)).append("</title>\n  </head>\n")
        sb.append("  <body>\n")
        writeFolder(sb, root, 2)
        sb.append("  </body>\n</opml>\n")
        return sb.toString()
    }

    private class Folder(val name: String) {
        /** feeds ([OpmlFeed]) and sub-folders ([Folder]) in order of first appearance */
        val entries = ArrayList<Any>()

        fun folder(n: String): Folder {
            entries.firstOrNull { it is Folder && it.name == n }?.let { return it as Folder }
            return Folder(n).also { entries.add(it) }
        }
    }

    private fun writeFolder(sb: StringBuilder, folder: Folder, depth: Int) {
        val pad = "  ".repeat(depth)
        for (e in folder.entries) {
            if (e is Folder) {
                val n = escape(e.name)
                sb.append(pad).append("<outline text=\"").append(n).append("\" title=\"").append(n).append("\">\n")
                writeFolder(sb, e, depth + 1)
                sb.append(pad).append("</outline>\n")
            } else {
                val f = e as OpmlFeed
                val t = escape(f.title)
                sb.append(pad).append("<outline type=\"rss\" text=\"").append(t).append("\" title=\"").append(t)
                    .append("\" xmlUrl=\"").append(escape(f.xmlUrl)).append('"')
                if (f.htmlUrl.isNotEmpty()) sb.append(" htmlUrl=\"").append(escape(f.htmlUrl)).append('"')
                sb.append("/>\n")
            }
        }
    }

    /** Escapes text for an XML attribute or element; characters XML 1.0 cannot hold are dropped. */
    private fun escape(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (c in s) {
            when {
                c == '&' -> sb.append("&amp;")
                c == '<' -> sb.append("&lt;")
                c == '>' -> sb.append("&gt;")
                c == '"' -> sb.append("&quot;")
                c == '\'' -> sb.append("&apos;")
                c == '\n' -> sb.append("&#10;")
                c == '\r' -> sb.append("&#13;")
                c == '\t' -> sb.append("&#9;")
                c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> {}
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }
}
