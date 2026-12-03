// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.discover

import com.bookedos.feeds.core.FoundFeed
import com.bookedos.feeds.core.html.Urls
import org.jsoup.Jsoup
import java.net.URI

/**
 * Finding a site's feed: from the links a page declares, from addresses whose shape gives the feed away (YouTube,
 * Mastodon, Substack, Medium, GitHub), and as a last resort from common feed paths to try.
 *
 * [FoundFeed.type] is "rss", "atom", "json" or "rdf" when the page says so, "" when only the address suggests a feed.
 */
object Discovery {

    /**
     * Feeds a page links to, best first: `<link rel="alternate">` with a feed type (in page order, comment feeds
     * last), then `<a>` links whose address looks like a feed (same site first). Addresses are absolute and deduped.
     */
    fun fromHtml(html: String, pageUrl: String): List<FoundFeed> {
        val doc = Jsoup.parse(html, pageUrl)
        val pageTitle = doc.title().trim()
        val base = doc.baseUri().ifEmpty { pageUrl } // a <base href> wins, as in a browser
        val declared = mutableListOf<FoundFeed>()
        for (link in doc.select("link[rel][href]")) {
            val rels = link.attr("rel").lowercase().split(Regex("\\s+"))
            if ("alternate" !in rels) continue
            val type = FEED_TYPES[link.attr("type").substringBefore(';').trim().lowercase()] ?: continue
            val url = Urls.resolve(base, link.attr("href"))
            if (!Urls.isHttp(url) || NOT_A_FEED.containsMatchIn(url)) continue
            declared += FoundFeed(url, link.attr("title").trim().ifEmpty { pageTitle }, type)
        }
        val (comments, main) = declared.partition { isCommentFeed(it) }

        val pageHost = Urls.parse(pageUrl)?.host?.lowercase()?.removePrefix("www.")
        val linked = mutableListOf<Pair<FoundFeed, Boolean>>()
        for (a in doc.select("a[href]")) {
            val url = Urls.resolve(base, a.attr("href"))
            if (!Urls.isHttp(url)) continue
            val uri = Urls.parse(url) ?: continue
            if (!looksLikeFeed(uri)) continue
            val sameSite = uri.host?.lowercase()?.removePrefix("www.") == pageHost
            linked += FoundFeed(url, a.text().trim().ifEmpty { a.attr("title").trim() }, "") to sameSite
        }
        val anchors = linked.filter { it.second }.map { it.first } + linked.filter { !it.second }.map { it.first }

        val seen = HashSet<String>()
        return (main + comments + anchors).filter { seen.add(key(it.url)) }
    }

    /**
     * Common feed addresses to try when a page declares none: at the site root, then in the page's directory when that
     * differs. Each is absolute; none has been fetched.
     */
    fun guesses(pageUrl: String): List<String> {
        val uri = Urls.parse(pageUrl) ?: return emptyList()
        val scheme = uri.scheme?.lowercase() ?: return emptyList()
        if (scheme != "http" && scheme != "https") return emptyList()
        val host = uri.host?.lowercase() ?: return emptyList()
        val port = if (uri.port == -1) "" else ":${uri.port}"
        val root = "$scheme://$host$port/"
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        val dir = root + path.substring(1, path.lastIndexOf('/') + 1)
        val bases = if (dir == root) listOf(root) else listOf(root, dir)
        val out = LinkedHashSet<String>()
        for (base in bases) for (p in GUESS_PATHS) out += base + p
        return out.toList()
    }

    /**
     * The feed for an address whose shape gives it away, or null. YouTube handles (/@name) and custom names need the
     * page itself: use [youtubeFromHtml] on it. Reddit no longer offers feeds, so it gives null.
     */
    fun special(url: String): String? {
        val uri = Urls.parse(url.trim()) ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        val query = Urls.query(uri)
        for (rule in RULES) {
            if (rule.hosts(host)) return rule.feed(host, segments, query)
        }
        return null
    }

    /**
     * The uploads feed of the YouTube channel a channel or video page belongs to, read from the page (channel id in
     * meta tags, the canonical link or the page's data), or null when the page names none.
     */
    fun youtubeFromHtml(html: String): String? {
        val doc = Jsoup.parse(html)
        val candidates = sequenceOf(
            doc.selectFirst("meta[itemprop=channelId]")?.attr("content"),
            doc.selectFirst("meta[itemprop=identifier]")?.attr("content"),
            doc.selectFirst("link[rel=canonical]")?.attr("href")?.let { CHANNEL_IN_PATH.find(it)?.groupValues?.get(1) },
            doc.selectFirst("meta[property=og:url]")?.attr("content")?.let { CHANNEL_IN_PATH.find(it)?.groupValues?.get(1) },
            doc.select("link[rel=alternate][href*=channel_id=]").firstOrNull()?.attr("href")
                ?.let { Regex("channel_id=(UC[\\w-]{22})").find(it)?.groupValues?.get(1) },
            CHANNEL_IN_DATA.find(html)?.groupValues?.get(1),
        )
        val id = candidates.firstOrNull { it != null && CHANNEL_ID.matches(it) } ?: return null
        return youtubeChannelFeed(id)
    }

    // ---- the table of known address shapes ------------------------------------------------------------------------

    private class Rule(
        val name: String,
        val hosts: (String) -> Boolean,
        /** host (no www.), path segments (raw), query; returns the feed or null */
        val feed: (String, List<String>, Map<String, String>) -> String?,
    )

    private val RULES = listOf(
        Rule("YouTube", { it == "youtube.com" || it == "m.youtube.com" || it == "music.youtube.com" }) { _, seg, q ->
            when {
                q["list"] != null && (seg.firstOrNull() == "playlist" || seg.firstOrNull() == "watch") ->
                    "https://www.youtube.com/feeds/videos.xml?playlist_id=${q["list"]}"
                seg.size >= 2 && seg[0] == "channel" && CHANNEL_ID.matches(seg[1]) -> youtubeChannelFeed(seg[1])
                seg.size >= 2 && seg[0] == "user" -> "https://www.youtube.com/feeds/videos.xml?user=${seg[1]}"
                seg.firstOrNull() == "feeds" -> null // already a feed address; the caller fetches it as is
                else -> null // /@handle, /c/name, a video: needs the page (youtubeFromHtml)
            }
        },
        Rule("YouTube short links", { it == "youtu.be" }) { _, _, q ->
            q["list"]?.let { "https://www.youtube.com/feeds/videos.xml?playlist_id=$it" }
        },
        Rule("Reddit (feeds gone)", { it == "reddit.com" || it.endsWith(".reddit.com") || it == "redd.it" }) { _, _, _ -> null },
        Rule("Substack", { it.endsWith(".substack.com") && it != "www.substack.com" }) { host, _, _ ->
            "https://$host/feed"
        },
        Rule("Medium", { it == "medium.com" }) { _, seg, _ ->
            val first = seg.firstOrNull()
            when {
                first == null -> null
                first.startsWith("@") -> "https://medium.com/feed/$first"
                first == "feed" -> null
                first == "tag" && seg.size >= 2 -> "https://medium.com/feed/tag/${seg[1]}"
                first in MEDIUM_RESERVED -> null
                else -> "https://medium.com/feed/$first" // a publication
            }
        },
        Rule("Medium subdomain", { it.endsWith(".medium.com") && it != "www.medium.com" && it != "policy.medium.com" && it != "help.medium.com" }) { host, _, _ ->
            "https://$host/feed"
        },
        Rule("GitHub", { it == "github.com" }) { _, seg, _ ->
            if (seg.size >= 2 && seg[0].lowercase() !in GITHUB_RESERVED) {
                "https://github.com/${seg[0]}/${seg[1].removeSuffix(".git")}/releases.atom"
            } else {
                null
            }
        },
        Rule("Mastodon-style profile", { it !in NOT_MASTODON }) { host, seg, _ ->
            // https://host/@name, or one of its posts (https://host/@name/123)
            val user = seg.firstOrNull()
            val shape = seg.size == 1 || (seg.size == 2 && seg[1].all { it.isDigit() })
            if (shape && user != null && MASTODON_USER.matches(user)) "https://$host/${user.removeSuffix(".rss")}.rss" else null
        },
    )

    private fun youtubeChannelFeed(id: String) = "https://www.youtube.com/feeds/videos.xml?channel_id=$id"

    private val CHANNEL_ID = Regex("UC[\\w-]{22}")
    private val CHANNEL_IN_PATH = Regex("/channel/(UC[\\w-]{22})")
    private val CHANNEL_IN_DATA = Regex("\"(?:channelId|externalId|browseId)\"\\s*:\\s*\"(UC[\\w-]{22})\"")

    /** One path segment "@name" (letters, digits, underscores, dots, dashes), not a remote "@name@host". */
    private val MASTODON_USER = Regex("@[A-Za-z0-9_.-]+(\\.rss)?")

    /** Sites with /@name profiles that are not Mastodon-style and offer no .rss there. */
    private val NOT_MASTODON = setOf(
        "youtube.com", "m.youtube.com", "medium.com", "tiktok.com", "threads.net", "threads.com", "x.com",
        "twitter.com", "instagram.com", "substack.com", "github.com", "figma.com", "vimeo.com", "dribbble.com",
        "behance.net", "pinterest.com", "linkedin.com", "facebook.com",
    )
    private val MEDIUM_RESERVED = setOf("m", "me", "search", "about", "membership", "plans", "creators", "jobs", "policy", "topics", "tag", "p")
    private val GITHUB_RESERVED = setOf(
        "orgs", "settings", "topics", "features", "marketplace", "sponsors", "explore", "about", "login", "join",
        "pricing", "enterprise", "collections", "trending", "notifications", "pulls", "issues", "search", "apps",
        "organizations", "new", "codespaces", "security", "customer-stories", "readme", "site", "contact",
    )

    // ---- helpers --------------------------------------------------------------------------------------------------

    private val FEED_TYPES = mapOf(
        "application/rss+xml" to "rss",
        "application/atom+xml" to "atom",
        "application/feed+json" to "json",
        "application/json" to "json",
        "application/rdf+xml" to "rdf",
    )

    /** rel=alternate links with a JSON type that are not feeds (WordPress REST API, oEmbed). */
    private val NOT_A_FEED = Regex("/wp-json/|[?&]rest_route=|/oembed", RegexOption.IGNORE_CASE)

    private fun isCommentFeed(f: FoundFeed): Boolean =
        COMMENT_FEED.containsMatchIn(f.url) || f.title.contains("comments", ignoreCase = true)

    private val COMMENT_FEED = Regex("/comments/feed/?$|[?&]feed=comments", RegexOption.IGNORE_CASE)

    private val FEED_PATH = Regex(
        "(/feed/?|/rss/?|\\.rss|/atom\\.xml|/index\\.xml|/rss\\.xml|/feed\\.xml|feed\\.json|/atom/?|\\.atom)$",
        RegexOption.IGNORE_CASE,
    )

    private fun looksLikeFeed(uri: URI): Boolean {
        val path = uri.rawPath.orEmpty()
        if (path.contains("sitemap", ignoreCase = true)) return false
        if (FEED_PATH.containsMatchIn(path)) return true
        if (path.endsWith(".xml", ignoreCase = true) && path.substringAfterLast('/').length > 4) return true
        val q = Urls.query(uri)
        return q["feed"] in setOf("rss", "rss2", "atom", "rdf")
    }

    /** A comparison key: scheme and host lower-cased, no www., no trailing slash, no fragment. */
    private fun key(url: String): String {
        val u = Urls.parse(url) ?: return url
        val host = u.host?.lowercase()?.removePrefix("www.").orEmpty()
        val path = u.rawPath.orEmpty().trimEnd('/')
        val q = u.rawQuery?.let { "?$it" }.orEmpty()
        return "$host$path$q"
    }

    private val GUESS_PATHS = listOf("feed", "rss", "rss.xml", "atom.xml", "feed.xml", "index.xml", "feed.json", "?feed=rss2")
}
