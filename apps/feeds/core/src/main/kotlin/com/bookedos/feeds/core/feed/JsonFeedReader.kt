// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

import com.bookedos.feeds.core.Enclosure
import com.bookedos.feeds.core.ParsedFeed
import com.bookedos.feeds.core.ParsedItem
import com.bookedos.feeds.core.feed.FeedText.html
import com.bookedos.feeds.core.feed.FeedText.htmlToPlain
import com.bookedos.feeds.core.feed.FeedText.plain
import com.bookedos.feeds.core.feed.FeedText.resolve
import com.bookedos.feeds.core.feed.FeedText.textToHtml

/** JSON Feed 1.0 and 1.1 (https://www.jsonfeed.org/version/1.1/). */
internal object JsonFeedReader {
    fun read(text: String, baseUrl: String): ParsedFeed {
        val root = try {
            Json.parse(text)
        } catch (e: JsonException) {
            throw NotAFeed("This is not valid JSON (${e.message}), not a feed")
        } as? Map<*, *> ?: throw NotAFeed("This is JSON but not a JSON Feed")
        val version = str(root, "version")
        val items = root["items"] as? List<*>
        if (!version.contains("jsonfeed.org") && items == null) throw NotAFeed("This is JSON but not a JSON Feed")
        val home = resolve(baseUrl, str(root, "home_page_url"))
        val self = resolve(baseUrl, str(root, "feed_url"))
        val base = home.ifEmpty { baseUrl }
        val feedAuthor = author(root)
        return ParsedFeed(
            title = plain(str(root, "title")),
            siteUrl = home,
            selfUrl = self,
            description = htmlToPlain(str(root, "description")),
            iconUrl = resolve(base, str(root, "icon").ifEmpty { str(root, "favicon") }),
            items = items.orEmpty().filterIsInstance<Map<*, *>>().map { item(it, base, feedAuthor) },
            format = "json",
        )
    }

    private fun item(m: Map<*, *>, base: String, feedAuthor: String): ParsedItem {
        val url = resolve(base, str(m, "url"))
        val external = resolve(base, str(m, "external_url"))
        val title = plain(str(m, "title"))
        val contentHtml = FeedText.absolutize(html(str(m, "content_html")), url.ifEmpty { base })
            .ifEmpty { textToHtml(str(m, "content_text")) }
        val summaryHtml = textToHtml(str(m, "summary"))
        val rawPublished = str(m, "date_published")
        val rawModified = str(m, "date_modified")
        val enclosures = (m["attachments"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { a ->
            val u = resolve(base, str(a, "url"))
            if (u.isEmpty()) null else Enclosure(u, str(a, "mime_type"), (a["size_in_bytes"] as? Number)?.toLong()?.takeIf { it > 0 })
        }.distinctBy { it.url }
        val image = resolve(base, str(m, "image")).ifEmpty { resolve(base, str(m, "banner_image")) }
            .ifEmpty { enclosures.firstOrNull { FeedText.isImage(it.type, it.url) }?.url ?: "" }
            .ifEmpty { FeedText.firstImage(contentHtml, url.ifEmpty { base }) }
        val id = idOf(m["id"]).ifEmpty { url }.ifEmpty { external }
            .ifEmpty { FeedParser.itemId(title, rawPublished, contentHtml) }
        val updated = Dates.parse(rawModified)
        return ParsedItem(
            id = id,
            url = url,
            externalUrl = external,
            title = title,
            author = author(m).ifEmpty { feedAuthor },
            published = Dates.parse(rawPublished) ?: updated,
            updated = updated,
            summaryHtml = summaryHtml,
            contentHtml = contentHtml,
            imageUrl = image,
            enclosures = enclosures,
            categories = (m["tags"] as? List<*>).orEmpty().filterIsInstance<String>().map { plain(it) }
                .filter { it.isNotEmpty() }.distinct(),
        )
    }

    /** authors[0].name (1.1), else author.name (1.0). */
    private fun author(m: Map<*, *>): String {
        val authors = (m["authors"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        authors.map { plain(str(it, "name")) }.firstOrNull { it.isNotEmpty() }?.let { return it }
        return (m["author"] as? Map<*, *>)?.let { plain(str(it, "name")) } ?: ""
    }

    private fun str(m: Map<*, *>, key: String): String = (m[key] as? String)?.trim() ?: ""

    /** JSON Feed ids are strings, but some generators write numbers; 42 and 42.0 both read as "42". */
    private fun idOf(v: Any?): String = when (v) {
        is String -> v.trim()
        is Long -> v.toString()
        is Double -> if (v % 1.0 == 0.0 && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        else -> ""
    }
}
