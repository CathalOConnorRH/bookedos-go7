// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

import com.bookedos.feeds.core.Enclosure
import com.bookedos.feeds.core.ParsedFeed
import com.bookedos.feeds.core.ParsedItem
import com.bookedos.feeds.core.feed.FeedText.absolutize
import com.bookedos.feeds.core.feed.FeedText.collapse
import com.bookedos.feeds.core.feed.FeedText.html
import com.bookedos.feeds.core.feed.FeedText.htmlToPlain
import com.bookedos.feeds.core.feed.FeedText.inner
import com.bookedos.feeds.core.feed.FeedText.plain
import com.bookedos.feeds.core.feed.FeedText.resolve
import com.bookedos.feeds.core.feed.FeedText.textToHtml
import org.jsoup.nodes.Element
import java.util.Base64

/**
 * RSS 0.9x/2.0, RSS 1.0 (RDF) and Atom 1.0/0.3 from a jsoup XML tree.
 *
 * Elements are matched by name with their namespace prefix mapped to the usual one by namespace URI, so a feed that
 * calls Atom "a10" or Dublin Core "dcterms" still reads: `atom:link`, `dc:creator`, `content:encoded`, `media:group`,
 * `itunes:image`, `feedburner:origlink` (names are lowercased).
 */
internal class XmlFeedReader private constructor(root: Element, private val baseUrl: String, atomDoc: Boolean) {
    companion object {
        fun rss(root: Element, baseUrl: String): ParsedFeed = XmlFeedReader(root, baseUrl, false).readRss(root, "rss")
        fun rdf(root: Element, baseUrl: String): ParsedFeed = XmlFeedReader(root, baseUrl, false).readRss(root, "rdf")
        fun atom(root: Element, baseUrl: String): ParsedFeed = XmlFeedReader(root, baseUrl, true).readAtom(root)

        private val KNOWN_NS = mapOf(
            "http://purl.org/rss/1.0/modules/content" to "content",
            "http://purl.org/dc/elements/1.1" to "dc",
            "http://purl.org/dc/terms" to "dc",
            "http://search.yahoo.com/mrss" to "media",
            "http://www.itunes.com/dtds/podcast-1.0.dtd" to "itunes",
            "http://www.w3.org/2005/atom" to "atom",
            "http://purl.org/atom/ns" to "atom",
            "http://rssnamespace.org/feedburner/ext/1.0" to "feedburner",
            "http://www.w3.org/1999/02/22-rdf-syntax-ns" to "rdf",
            "http://www.w3.org/1999/xhtml" to "xhtml",
        )
        private const val ATOM_NS_PREFIX = "atom"
    }

    /** declared prefix (lowercase) to the prefix this reader uses; "" means "no prefix" (Atom inside an Atom feed). */
    private val prefixes = HashMap<String, String>()

    init {
        for (el in root.ownerDocument()?.allElements ?: root.allElements) {
            for (a in el.attributes()) {
                val k = a.key.lowercase()
                if (!k.startsWith("xmlns:")) continue
                val p = k.substringAfter(':')
                if (p in prefixes) continue
                val uri = a.value.trim().lowercase().trimEnd('/', '#')
                val canon = KNOWN_NS[uri] ?: continue
                prefixes[p] = if (atomDoc && canon == ATOM_NS_PREFIX) "" else canon
            }
        }
    }

    private fun n(el: Element): String {
        val name = el.normalName()
        val i = name.indexOf(':')
        if (i < 0) return name
        val p = name.substring(0, i)
        val local = name.substring(i + 1)
        val c = prefixes[p] ?: p
        return if (c.isEmpty()) local else "$c:$local"
    }

    private fun kids(el: Element, name: String): List<Element> = el.children().filter { n(it) == name }
    private fun kid(el: Element, name: String): Element? = el.children().firstOrNull { n(it) == name }
    private fun text(el: Element?): String = el?.wholeText()?.trim() ?: ""
    private fun kidText(el: Element, name: String): String = kids(el, name).map { text(it) }.firstOrNull { it.isNotEmpty() } ?: ""

    /** The base for [el]: the xml:base chain from the root down to [el], applied on top of [fallback]. */
    private fun baseOf(el: Element, fallback: String): String {
        val chain = ArrayList<String>()
        var e: Element? = el
        while (e != null) {
            val b = e.attr("xml:base").trim()
            if (b.isNotEmpty()) chain.add(b)
            e = e.parent()
        }
        var base = fallback
        for (b in chain.asReversed()) resolve(base, b).let { if (it.isNotEmpty()) base = it }
        return base
    }

    /**
     * The base for relative addresses inside an item's HTML: the xml:base in force at [el] when there is one,
     * else the item's own page, else [rootBase].
     */
    private fun contentBase(el: Element, itemUrl: String, rootBase: String): String {
        var e: Element? = el
        while (e != null) {
            if (e.attr("xml:base").isNotBlank()) return baseOf(el, rootBase)
            e = e.parent()
        }
        return itemUrl.ifEmpty { rootBase }
    }

    private fun sameSite(a: String, b: String): Boolean {
        val ha = FeedText.host(a)
        return ha.isNotEmpty() && ha == FeedText.host(b)
    }

    // RSS and RDF ---------------------------------------------------------------------------------------------------

    private fun readRss(root: Element, format: String): ParsedFeed {
        val channel = if (n(root) == "channel") root else kid(root, "channel") ?: root
        val chBase = baseOf(channel, baseUrl)
        val siteLink = kids(channel, "link").map { text(it).ifEmpty { it.attr("href").trim() } }.firstOrNull { it.isNotEmpty() }
            ?: atomLinks(channel).firstOrNull { it.rel == "alternate" }?.href ?: ""
        val siteUrl = resolve(chBase, siteLink)
        val itemBaseRoot = siteUrl.ifEmpty { baseUrl }
        val selfUrl = resolve(chBase, atomLinks(channel).firstOrNull { it.rel == "self" }?.href)
        val imageEl = kid(channel, "image") ?: kid(root, "image")
        val icon = (imageEl?.let { kidText(it, "url").ifEmpty { it.attr("rdf:resource") } } ?: "")
            .ifEmpty { kids(channel, "itunes:image").map { it.attr("href").ifBlank { text(it) } }.firstOrNull { it.isNotBlank() } ?: "" }
            .ifEmpty { kidText(channel, "atom:icon").ifEmpty { kidText(channel, "atom:logo") } }
        val feedAuthor = person(
            kidText(channel, "dc:creator").ifEmpty { kidText(channel, "itunes:author") }
                .ifEmpty { kidText(channel, "managingeditor") }.ifEmpty { kidText(channel, "author") },
        ).ifEmpty { kid(channel, "atom:author")?.let { kidText(it, "atom:name") }?.let(::plain) ?: "" }
        val itemEls = kids(channel, "item").ifEmpty { kids(root, "item") }
        val items = itemEls.map { rssItem(it, itemBaseRoot, siteUrl, feedAuthor, format) }
        return ParsedFeed(
            title = plain(kidText(channel, "title")),
            siteUrl = siteUrl,
            selfUrl = selfUrl,
            description = htmlToPlain(kid(channel, "description")?.let { html(inner(it)) }
                ?: kidText(channel, "itunes:subtitle").ifEmpty { kidText(channel, "itunes:summary") }),
            iconUrl = resolve(chBase, icon),
            items = items,
            format = format,
        )
    }

    private class Link(val rel: String, val href: String, val type: String, val length: String, val el: Element)

    private fun atomLinks(el: Element): List<Link> = kids(el, "atom:link").map {
        Link(it.attr("rel").trim().lowercase().ifEmpty { "alternate" }, it.attr("href").trim(), it.attr("type").trim(), it.attr("length").trim(), it)
    }

    private fun rssItem(el: Element, rootBase: String, siteUrl: String, feedAuthor: String, format: String): ParsedItem {
        val base = baseOf(el, rootBase)
        val title = plain(kid(el, "title")?.wholeText() ?: "")
        val origLink = kidText(el, "feedburner:origlink")
        val link = kids(el, "link").map { text(it).ifEmpty { it.attr("href").trim() } }.firstOrNull { it.isNotEmpty() }
            ?: atomLinks(el).firstOrNull { it.rel == "alternate" }?.href ?: ""
        val guidEl = kid(el, "guid")
        val guid = text(guidEl)
        val about = el.attr("rdf:about").trim()
        val linkAbs = resolve(base, origLink.ifEmpty { link })
        val guidIsLink = guid.isNotEmpty() && guidEl?.attr("ispermalink")?.trim()?.lowercase() != "false" &&
            FeedText.isHttp(guid)
        var url = linkAbs.ifEmpty { if (guidIsLink) guid else "" }.ifEmpty { resolve(base, about) }
        var external = ""
        // A link post (Daring Fireball style): the item's link goes to another site while its permalink guid is on
        // this site. Only when both are plain web addresses and the site is known, so ordinary feeds are untouched.
        if (guidIsLink && linkAbs.isNotEmpty() && siteUrl.isNotEmpty() && guid != linkAbs &&
            FeedText.isHttp(linkAbs) && sameSite(guid, siteUrl) && !sameSite(linkAbs, siteUrl)
        ) {
            external = linkAbs
            url = guid
        }
        val rawDate = kidText(el, "pubdate").ifEmpty { kidText(el, "dc:date") }
            .ifEmpty { kidText(el, "atom:published") }.ifEmpty { kidText(el, "atom:updated") }
        val rawUpdated = kidText(el, "atom:updated").ifEmpty { kidText(el, "dc:modified") }
        val summaryHtml = kid(el, "description")?.let { absolutize(html(inner(it)), contentBase(it, url, base)) }
            ?.takeIf { it.isNotEmpty() }
            ?: kidText(el, "itunes:summary").takeIf { it.isNotEmpty() }?.let { textToHtml(it) }
            ?: mediaDescription(el)
        val contentHtml = kid(el, "content:encoded")?.let { absolutize(html(inner(it)), contentBase(it, url, base)) } ?: ""
        val author = person(
            kidText(el, "dc:creator").ifEmpty { kidText(el, "author") }.ifEmpty { kidText(el, "itunes:author") },
        ).ifEmpty { kid(el, "atom:author")?.let { plain(kidText(it, "atom:name")) } ?: "" }.ifEmpty { feedAuthor }
        val enclosures = kids(el, "enclosure").mapNotNull { e ->
            val u = resolve(base, e.attr("url").ifBlank { e.attr("href") })
            if (u.isEmpty()) null else Enclosure(u, e.attr("type").trim(), e.attr("length").trim().toLongOrNull()?.takeIf { it > 0 })
        }.distinctBy { it.url }
        val categories = (kids(el, "category") + kids(el, "dc:subject")).map { plain(it.wholeText()) }
            .filter { it.isNotEmpty() }.distinct()
        val image = mediaImage(el, base)
            .ifEmpty { kids(el, "itunes:image").map { resolve(base, it.attr("href").ifBlank { text(it) }) }.firstOrNull { it.isNotEmpty() } ?: "" }
            .ifEmpty { enclosures.firstOrNull { FeedText.isImage(it.type, it.url) }?.url ?: "" }
            .ifEmpty { FeedText.firstImage(contentHtml, base) }
            .ifEmpty { FeedText.firstImage(summaryHtml, base) }
        val id = guid.ifEmpty { about }.ifEmpty { url }
            .ifEmpty { FeedParser.itemId(title, rawDate, contentHtml.ifEmpty { summaryHtml }) }
        val published = Dates.parse(rawDate)
        return ParsedItem(
            id = id,
            url = url,
            externalUrl = external,
            title = title,
            author = author,
            published = published,
            updated = Dates.parse(rawUpdated),
            summaryHtml = summaryHtml,
            contentHtml = contentHtml,
            imageUrl = image,
            enclosures = enclosures,
            categories = categories,
        )
    }

    /** A person field as a name: "x@y (Name)" and "Name <x@y>" give Name; a bare no-reply address gives "". */
    private fun person(raw: String): String {
        val s = plain(raw)
        if (s.isEmpty()) return ""
        Regex("^\\S+@\\S+\\s*\\((.+)\\)$").matchEntire(s)?.let { return collapse(it.groupValues[1]) }
        Regex("^(.+?)\\s*<\\S+@\\S+>$").matchEntire(s)?.let { return collapse(it.groupValues[1].trim('"', ' ')) }
        if (Regex("^\\S+@\\S+$").matches(s) && s.lowercase().let { it.startsWith("noreply") || it.startsWith("no-reply") }) return ""
        return s
    }

    // Media RSS: thumbnails and image content, directly in the item or in a media:group.
    private fun mediaImage(el: Element, base: String): String {
        val scopes = listOf(el) + kids(el, "media:group")
        for (s in scopes) {
            for (t in kids(s, "media:thumbnail")) resolve(base, t.attr("url")).let { if (it.isNotEmpty()) return it }
        }
        for (s in scopes) {
            for (c in kids(s, "media:content")) {
                val u = resolve(base, c.attr("url"))
                if (u.isEmpty()) continue
                kids(c, "media:thumbnail").firstOrNull()?.let { t -> resolve(base, t.attr("url")).let { if (it.isNotEmpty()) return it } }
                val medium = c.attr("medium").trim().lowercase()
                if (medium == "image" || (medium.isEmpty() && FeedText.isImage(c.attr("type").trim(), u))) return u
            }
        }
        return ""
    }

    private fun mediaDescription(el: Element): String {
        val d = (kids(el, "media:group").flatMap { kids(it, "media:description") } + kids(el, "media:description"))
            .map { text(it) }.firstOrNull { it.isNotEmpty() } ?: return ""
        return textToHtml(d)
    }

    // Atom ----------------------------------------------------------------------------------------------------------

    private fun links(el: Element): List<Link> = kids(el, "link").map {
        Link(
            rel = it.attr("rel").trim().lowercase().ifEmpty { "alternate" },
            href = it.attr("href").trim().ifEmpty { text(it) },
            type = it.attr("type").trim().lowercase(),
            length = it.attr("length").trim(),
            el = it,
        )
    }

    private fun alternate(ls: List<Link>): Link? {
        val alts = ls.filter { it.rel == "alternate" && it.href.isNotEmpty() }
        return alts.firstOrNull { it.type.isEmpty() || it.type == "text/html" || it.type == "application/xhtml+xml" } ?: alts.firstOrNull()
    }

    private fun readAtom(root: Element): ParsedFeed {
        val feedBase = baseOf(root, baseUrl)
        val ls = links(root)
        val siteUrl = alternate(ls)?.let { resolve(baseOf(it.el, baseUrl), it.href) } ?: ""
        val selfUrl = ls.firstOrNull { it.rel == "self" }?.let { resolve(feedBase, it.href) } ?: ""
        val entryRoot = siteUrl.ifEmpty { baseUrl }
        val feedAuthor = kid(root, "author")?.let { authorName(it) } ?: ""
        val icon = kidText(root, "icon").ifEmpty { kidText(root, "logo") }
        val description = (kid(root, "subtitle") ?: kid(root, "tagline"))?.let { constructPlain(it) } ?: ""
        val items = kids(root, "entry").map { atomEntry(it, entryRoot, siteUrl, feedAuthor) }
        return ParsedFeed(
            title = kid(root, "title")?.let { constructPlain(it) } ?: "",
            siteUrl = siteUrl,
            selfUrl = selfUrl,
            description = description,
            iconUrl = resolve(feedBase, icon),
            items = items,
            format = "atom",
        )
    }

    private fun authorName(a: Element): String {
        val name = plain(kidText(a, "name"))
        if (name.isNotEmpty()) return name
        return if (a.children().isEmpty()) person(a.wholeText()) else ""
    }

    private fun atomEntry(el: Element, rootBase: String, siteUrl: String, feedAuthor: String): ParsedItem {
        val base = baseOf(el, rootBase)
        val ls = links(el)
        // Each link resolves against its own xml:base chain.
        fun abs(l: Link): String = resolve(baseOf(l.el, rootBase), l.href)
        val alt = alternate(ls)?.let(::abs) ?: ""
        var url = alt
        var external = ""
        val related = ls.firstOrNull { it.rel == "related" && it.href.isNotEmpty() }?.let(::abs) ?: ""
        if (alt.isNotEmpty() && related.isNotEmpty() && siteUrl.isNotEmpty() &&
            sameSite(related, siteUrl) && !sameSite(alt, siteUrl) && FeedText.isHttp(alt)
        ) {
            url = related
            external = alt
        }
        val title = kid(el, "title")?.let { constructPlain(it) } ?: ""
        val rawPublished = kidText(el, "published").ifEmpty { kidText(el, "issued") }.ifEmpty { kidText(el, "created") }
            .ifEmpty { kidText(el, "dc:date") }
        val rawUpdated = kidText(el, "updated").ifEmpty { kidText(el, "modified") }
        val summaryHtml = kid(el, "summary")?.let { absolutize(constructHtml(it), contentBase(it, url, rootBase)) }
            ?.takeIf { it.isNotEmpty() } ?: mediaDescription(el)
        val contentHtml = kid(el, "content")?.takeIf { it.attr("src").isBlank() }
            ?.let { absolutize(constructHtml(it), contentBase(it, url, rootBase)) } ?: ""
        val author = kids(el, "author").map { authorName(it) }.firstOrNull { it.isNotEmpty() }
            ?: plain(kidText(el, "dc:creator")).ifEmpty { feedAuthor }
        val enclosures = ls.filter { it.rel == "enclosure" && it.href.isNotEmpty() }
            .map { Enclosure(abs(it), it.type, it.length.toLongOrNull()?.takeIf { n -> n > 0 }) }.distinctBy { it.url }
        val categories = kids(el, "category").map { plain(it.attr("label").ifBlank { it.attr("term") }.ifBlank { it.wholeText() }) }
            .filter { it.isNotEmpty() }.distinct()
        val image = mediaImage(el, base)
            .ifEmpty { enclosures.firstOrNull { FeedText.isImage(it.type, it.url) }?.url ?: "" }
            .ifEmpty { FeedText.firstImage(contentHtml, base) }
            .ifEmpty { FeedText.firstImage(summaryHtml, base) }
        val id = kidText(el, "id").ifEmpty { url }
            .ifEmpty { FeedParser.itemId(title, rawPublished.ifEmpty { rawUpdated }, contentHtml.ifEmpty { summaryHtml }) }
        val updated = Dates.parse(rawUpdated)
        return ParsedItem(
            id = id,
            url = url,
            externalUrl = external,
            title = title,
            author = author,
            published = Dates.parse(rawPublished) ?: updated,
            updated = updated,
            summaryHtml = summaryHtml,
            contentHtml = contentHtml,
            imageUrl = image,
            enclosures = enclosures,
            categories = categories,
        )
    }

    private enum class Kind { TEXT, HTML, XHTML }

    private fun kindOf(el: Element): Kind {
        val type = el.attr("type").trim().lowercase()
        val mode = el.attr("mode").trim().lowercase()
        return when {
            type == "xhtml" || type == "application/xhtml+xml" -> Kind.XHTML
            type == "html" || type == "text/html" -> if (mode == "xml") Kind.XHTML else Kind.HTML
            mode == "escaped" -> Kind.HTML
            type == "" || type == "text" || type == "text/plain" ->
                // Atom 0.3 content in mode="xml" with child elements is markup, not text.
                if (mode == "xml" && el.children().isNotEmpty()) Kind.XHTML else Kind.TEXT
            else -> Kind.TEXT
        }
    }

    /** The Atom text construct's raw value: base64 decoded (Atom 0.3), xhtml unwrapped from its div. */
    private fun constructRaw(el: Element, kind: Kind): String {
        if (el.attr("mode").trim().equals("base64", ignoreCase = true)) {
            return try {
                String(Base64.getMimeDecoder().decode(el.wholeText().trim()), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                ""
            }
        }
        if (kind == Kind.XHTML) {
            val only = el.children().singleOrNull()
            val wrapper = only?.takeIf { it.normalName().substringAfter(':') == "div" && el.ownText().isBlank() }
            return stripXhtmlPrefix(inner(wrapper ?: el))
        }
        return if (kind == Kind.HTML) inner(el) else el.wholeText()
    }

    private fun stripXhtmlPrefix(s: String): String = s.replace(Regex("(</?)xhtml:", RegexOption.IGNORE_CASE), "$1")

    /** An Atom text construct as HTML: text escaped into HTML, html and xhtml as they are. */
    private fun constructHtml(el: Element): String {
        val kind = kindOf(el)
        val raw = constructRaw(el, kind)
        return when (kind) {
            Kind.TEXT -> if (el.children().isNotEmpty()) html(inner(el)) else textToHtml(raw)
            else -> html(raw)
        }
    }

    /** An Atom text construct as plain text. */
    private fun constructPlain(el: Element): String {
        val kind = kindOf(el)
        val raw = constructRaw(el, kind)
        return when (kind) {
            Kind.TEXT -> plain(raw, stripTags = false)
            else -> htmlToPlain(html(raw))
        }
    }
}
