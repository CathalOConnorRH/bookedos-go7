// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

import org.jsoup.Jsoup
import org.jsoup.nodes.CDataNode
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URL

/** Text, HTML and address helpers shared by the RSS, Atom and JSON Feed readers. */
internal object FeedText {
    private val WS = Regex("[\\s\\u00A0\\u2007\\u202F\\u200B]+")
    private val ENTITY = Regex("&(#\\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});")

    // Only formatting tags are stripped from titles, so a title about "<video>" (escaped once) keeps its words.
    private val INLINE_TAG = Regex(
        "</?(?:b|i|em|strong|span|a|code|br|sup|sub|small|abbr|cite|q|mark|u|s|del|ins|font|p|wbr|tt|kbd|var)" +
            "(?:\\s[^<>]*)?/?>",
        RegexOption.IGNORE_CASE,
    )

    /** Whitespace runs (including no-break spaces) to one space, trimmed. */
    fun collapse(s: String): String = s.replace(WS, " ").trim()

    /**
     * A title or name as plain text: a second layer of entities decoded (feeds that escape twice, `&amp;amp;`),
     * formatting tags removed unless [stripTags] is false (Atom type="text", where "<b>" is literal), whitespace
     * collapsed.
     */
    fun plain(raw: String, stripTags: Boolean = true): String {
        var s = raw
        if (ENTITY.containsMatchIn(s)) s = Parser.unescapeEntities(s, false)
        if (stripTags && s.indexOf('<') >= 0) s = s.replace(INLINE_TAG, "")
        return collapse(s)
    }

    /** Plain text from an HTML fragment (for descriptions and type="html" titles). */
    fun htmlToPlain(html: String): String {
        if (html.indexOf('<') < 0 && html.indexOf('&') < 0) return collapse(html)
        return collapse(Jsoup.parseBodyFragment(html).text())
    }

    /** HTML as the feed meant it; markup escaped twice (`&amp;lt;p&amp;gt;`) is unescaped once more. */
    fun html(raw: String): String {
        val s = raw.trim()
        if (s.indexOf('<') < 0 && s.contains("&lt;") && s.contains("&gt;")) return Parser.unescapeEntities(s, false).trim()
        return s
    }

    /** Plain text as HTML: escaped, blank lines to paragraphs, single line breaks to `<br>`. */
    fun textToHtml(text: String): String {
        val t = text.trim().replace("\r\n", "\n")
        if (t.isEmpty()) return ""
        return t.split(Regex("\n\\s*\n")).joinToString("") { para ->
            "<p>" + Entities.escape(para.trim()).replace("\n", "<br>") + "</p>"
        }
    }

    /**
     * The markup inside [el] as a string. With no child elements this is its text and CDATA joined (the usual escaped
     * or CDATA HTML); with child elements (unescaped HTML or XHTML in the feed) the children are written back out.
     */
    fun inner(el: Element): String {
        if (el.children().isEmpty()) return el.wholeText()
        val sb = StringBuilder()
        for (n in el.childNodes()) {
            when (n) {
                is CDataNode -> sb.append(n.wholeText)
                is TextNode -> sb.append(Entities.escape(n.wholeText))
                is Element -> sb.append(n.outerHtml())
                else -> {}
            }
        }
        return sb.toString()
    }

    private val URL_ATTRS = listOf("href", "src", "poster", "data-src")

    /**
     * [html] with relative link and picture addresses made absolute against [base], so they survive leaving the
     * feed's xml:base. Returned unchanged (not re-serialized) when nothing was relative.
     */
    fun absolutize(html: String, base: String): String {
        if (base.isBlank() || html.isEmpty()) return html
        if (!html.contains("href", true) && !html.contains("src", true) && !html.contains("poster", true)) return html
        val body = Jsoup.parseBodyFragment(html).body()
        var changed = false
        for (el in body.allElements) {
            for (a in URL_ATTRS) {
                val v = el.attr(a)
                if (v.isEmpty()) continue
                val t = v.trim()
                if (t.startsWith("#") || SCHEME.containsMatchIn(t)) continue
                val abs = resolve(base, t)
                if (abs.isNotEmpty() && abs != v) { el.attr(a, abs); changed = true }
            }
            val srcset = el.attr("srcset")
            if (srcset.isNotEmpty()) {
                val fixed = srcset.split(',').joinToString(", ") { part ->
                    val bits = part.trim().split(Regex("\\s+"), limit = 2)
                    val u = bits[0]
                    val abs = if (u.isEmpty() || SCHEME.containsMatchIn(u)) u else resolve(base, u).ifEmpty { u }
                    if (bits.size > 1) "$abs ${bits[1]}" else abs
                }
                if (fixed != srcset) { el.attr("srcset", fixed); changed = true }
            }
        }
        if (!changed) return html
        body.ownerDocument()?.outputSettings()?.prettyPrint(false)
        return body.html()
    }

    // java.net.URL(URL, String) is deprecated on newer JDKs, but it is the forgiving resolver (spaces, odd characters)
    // that jsoup itself uses; java.net.URI rejects much of what real feeds contain.

    /** [ref] made absolute against [base]; "" when [ref] is empty or cannot be made into an address. */
    @Suppress("DEPRECATION")
    fun resolve(base: String, ref: String?): String {
        val r = ref?.trim()?.replace(Regex("[\\r\\n\\t]"), "") ?: return ""
        if (r.isEmpty()) return ""
        if (SCHEME.containsMatchIn(r)) return r
        if (base.isBlank()) return ""
        return try {
            URL(URL(base), r).toExternalForm()
        } catch (_: Exception) {
            ""
        }
    }

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    /** The host of [url] without a leading "www.", lowercased, or "". */
    fun host(url: String): String = try {
        (URI(url.trim().replace(" ", "%20")).host ?: "").lowercase().removePrefix("www.")
    } catch (_: Exception) {
        ""
    }

    fun isHttp(url: String): Boolean = url.startsWith("http://", true) || url.startsWith("https://", true)

    // Images in feed HTML that are counters, share buttons or emoji, never the article's picture.
    private val TRACKER_HOSTS = listOf(
        "feeds.feedburner.com", "feedproxy.google.com", "pixel.wp.com", "stats.wordpress.com",
        "feeds.wordpress.com", "www.google-analytics.com", "google-analytics.com", "pixel.quantserve.com",
        "ad.doubleclick.net", "stats.g.doubleclick.net", "b.scorecardresearch.com", "sb.scorecardresearch.com",
        "s.w.org", "medium.com/_/stat", "feeds.feedblitz.com", "assets.feedblitz.com", "counter.theconversation.com",
    )

    private val TRACKER_PATHS = listOf("/~r/", "/~ff/", "/~a/", "/_/stat", "/pixel.gif")

    /** True when [url] is a tracking pixel, counter or share-button image. */
    fun isTracker(url: String): Boolean {
        val h = host(url)
        val l = url.lowercase()
        if (TRACKER_HOSTS.any { it.contains('/') && l.contains(it) }) return true
        if (TRACKER_HOSTS.any { !it.contains('/') && (h == it.removePrefix("www.") || h.endsWith(".$it")) }) return true
        if (h.isNotEmpty() && TRACKER_PATHS.any { l.contains(it) }) return true
        return false
    }

    /** The first real picture in an HTML fragment: skips 1x1 pixels, trackers and data: URLs; absolute, or "". */
    fun firstImage(html: String, base: String): String {
        if (!html.contains("<img", ignoreCase = true)) return ""
        val doc = Jsoup.parseBodyFragment(html)
        for (img in doc.select("img")) {
            val src = img.attr("src").ifBlank { img.attr("data-src") }.trim()
            if (src.isEmpty() || src.startsWith("data:", true)) continue
            val w = img.attr("width").trim().removeSuffix("px")
            val h = img.attr("height").trim().removeSuffix("px")
            if (w == "1" || h == "1" || w == "0" || h == "0") continue
            val abs = resolve(base, src)
            if (abs.isEmpty() || isTracker(abs)) continue
            return abs
        }
        return ""
    }

    /** Looks like a picture by its MIME type or file extension. */
    fun isImage(type: String, url: String): Boolean {
        if (type.startsWith("image/", true)) return true
        if (type.isNotBlank()) return false
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return IMAGE_EXT.any { path.endsWith(it) }
    }

    private val IMAGE_EXT = listOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".avif")
}
