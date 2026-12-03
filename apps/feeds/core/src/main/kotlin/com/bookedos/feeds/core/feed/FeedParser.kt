// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

import com.bookedos.feeds.core.ParsedFeed
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/** Thrown by [FeedParser.parse] when the bytes are not a feed; [message] says what they looked like instead. */
class NotAFeed(message: String) : Exception(message)

/**
 * Reads a downloaded feed into a [ParsedFeed].
 *
 * Formats: RSS 0.91, 0.92 and 2.0, RSS 1.0 (RDF), Atom 1.0 (and 0.3, leniently) and JSON Feed 1.0 / 1.1. XML is read
 * with jsoup's forgiving XML parser, so feeds with bare ampersands, HTML entities such as `&nbsp;` or unclosed tags
 * still read. JSON Feed is recognised by a JSON content type or a leading `{`.
 *
 * The text encoding comes from a byte order mark, else the XML declaration, else the charset in [contentType], else
 * UTF-8 (falling back to windows-1252 when the bytes are not valid UTF-8).
 */
object FeedParser {
    /**
     * Parses [bytes] fetched from [baseUrl] (the address the feed came from, after redirects), with the HTTP
     * [contentType] when known. Relative links are resolved against xml:base, then the feed's own site link, then
     * [baseUrl]. Throws [NotAFeed] for anything that is not a feed, such as an HTML page.
     */
    fun parse(bytes: ByteArray, baseUrl: String, contentType: String? = null): ParsedFeed {
        val text = Decoding.decode(bytes, contentType)
        val start = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (start.isEmpty()) throw NotAFeed("The response is empty, not a feed")
        val jsonType = contentType?.lowercase()?.let { "json" in it } == true
        if (start.startsWith("{") || (jsonType && !start.startsWith("<"))) {
            return JsonFeedReader.read(start, baseUrl)
        }
        if (!start.startsWith("<")) throw NotAFeed("The response is plain text, not a feed")
        val doc: Document = Jsoup.parse(start, "", Parser.xmlParser())
        doc.outputSettings().prettyPrint(false)
        val first: Element = doc.children().firstOrNull() ?: throw NotAFeed("The response has no XML elements, not a feed")
        // A server warning printed before the feed ("<br /><b>Warning</b>: ...") leaves the feed as a later sibling.
        val root = if (first.normalName() in FEED_ROOTS || first.normalName() == "html") first
        else doc.children().firstOrNull { it.normalName() in FEED_ROOTS } ?: first
        val name = root.normalName()
        val local = name.substringAfter(':')
        return when {
            name == "rss" || name == "channel" -> XmlFeedReader.rss(root, baseUrl)
            local == "rdf" -> XmlFeedReader.rdf(root, baseUrl)
            local == "feed" -> XmlFeedReader.atom(root, baseUrl)
            name == "html" || name == "head" || name == "body" ||
                doc.documentType()?.name()?.equals("html", ignoreCase = true) == true ->
                throw NotAFeed("This is an HTML web page, not a feed")
            local == "opml" -> throw NotAFeed("This is an OPML subscription list, not a feed")
            else -> throw NotAFeed("This is an XML document <${root.tagName()}>, not a feed")
        }
    }

    private val FEED_ROOTS = setOf("rss", "channel", "feed", "rdf:rdf")

    /**
     * The id an item gets when the feed gives none and it has no link: `"h:"` plus the SHA-1 of its title and date
     * (and its text when both are empty), so the same item reads to the same id on every refresh.
     */
    fun itemId(title: String, date: String, text: String = ""): String {
        val key = if (title.isBlank() && date.isBlank()) text else "$title\n$date"
        val md = java.security.MessageDigest.getInstance("SHA-1")
        return "h:" + md.digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
