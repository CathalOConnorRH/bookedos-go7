// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core

/**
 * What a feed says, as read by [com.bookedos.feeds.core.feed.FeedParser] from RSS 0.9x/2.0, RSS 1.0 (RDF), Atom 1.0 or
 * JSON Feed 1.x. Plain values only: the app stores them (the Feeds design).
 */
data class ParsedFeed(
    val title: String,
    /** the site's own page (rss channel link, atom link rel=alternate, json home_page_url), absolute, or "" */
    val siteUrl: String,
    /** the feed's own address when it states one (atom rel=self, json feed_url), absolute, or "" */
    val selfUrl: String,
    val description: String,
    /** the site's icon or logo when the feed names one, absolute, or "" */
    val iconUrl: String,
    val items: List<ParsedItem>,
    /** "rss", "rdf", "atom", "json" */
    val format: String,
)

data class ParsedItem(
    /** stable within the feed: guid / atom id / json id, else the link, else a hash of title and date (see FeedParser.itemId) */
    val id: String,
    /** the article's page, absolute, or "" */
    val url: String,
    /** a link post's target when the item points elsewhere (json external_url, a Daring Fireball style link), or "" */
    val externalUrl: String,
    /** plain text, entities decoded, whitespace collapsed; "" when the feed gave none */
    val title: String,
    val author: String,
    /** epoch milliseconds, or null when the feed gave no date it could be read from */
    val published: Long?,
    val updated: Long?,
    /** the short form (description / summary / json summary) as HTML, may be "" */
    val summaryHtml: String,
    /** the full form (content:encoded / atom content / json content_html, or content_text escaped) as HTML, may be "" */
    val contentHtml: String,
    /** a picture for lists: media:thumbnail, media:content image, an image enclosure, json image, or "" */
    val imageUrl: String,
    val enclosures: List<Enclosure>,
    val categories: List<String>,
)

data class Enclosure(val url: String, val type: String, val length: Long?)

/** One subscription in an OPML file: its folder path (outer outline titles; empty = top level). */
data class OpmlFeed(val xmlUrl: String, val title: String, val htmlUrl: String, val folders: List<String>)

/** A feed a web page or address leads to, as Discovery found it. */
data class FoundFeed(val url: String, val title: String, val type: String)

/** Webpage text as Extract made it: clean HTML of the article alone, with how sure it is. */
data class Extracted(
    val title: String,
    val byline: String,
    /** clean HTML (p, h2-h4, blockquote, ul/ol/li, pre/code, figure/img/figcaption, a, em/strong, sup/sub, hr, table basics), links absolute */
    val html: String,
    /** characters of text in [html] */
    val textLength: Int,
    /** false: the page looked like a login, paywall, error or index page, or too little article was found: keep the feed text */
    val usable: Boolean,
    /** the lead picture (og:image or the first big picture), absolute, or "" */
    val leadImageUrl: String,
)
