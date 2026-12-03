// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.extract

import com.bookedos.feeds.core.Extracted
import com.bookedos.feeds.core.html.Sanitize
import com.bookedos.feeds.core.html.Urls
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Webpage Text: the article of a web page as clean HTML, by way of [Readability] (a port of Mozilla Readability) and
 * [Sanitize]. The caller keeps the feed's own text when the result is not [Extracted.usable].
 */
object Extract {

    /**
     * Fewer characters of article text than this and the result is not usable. Chosen so a short but real two-paragraph
     * post (about 400 characters) still counts, while a teaser line, a cookie notice or a "please enable scripts"
     * stub (usually under 200) does not.
     */
    const val MIN_TEXT = 250

    /** Below this length, login, paywall and error signals win over the text found. */
    private const val SHORT_TEXT = 1500

    /**
     * Extracts the article from [html], fetched from [pageUrl] (used to resolve relative links and pictures).
     * Never throws: a page it cannot read comes back with usable = false.
     */
    fun webpageText(html: String, pageUrl: String): Extracted = try {
        extract(html, pageUrl)
    } catch (_: Exception) {
        Extracted("", "", "", 0, false, "")
    } catch (_: StackOverflowError) {
        Extracted("", "", "", 0, false, "") // absurdly deep markup
    }

    private fun extract(html: String, pageUrl: String): Extracted {
        if (html.isBlank()) return Extracted("", "", "", 0, false, "")
        val doc = Jsoup.parse(html, pageUrl)
        doc.outputSettings().prettyPrint(false)

        // Signals read from the page as served, before Readability changes it.
        val signals = PageSignals.read(doc, pageUrl)

        val article = try {
            Readability(doc, pageUrl).parse()
        } catch (_: Exception) {
            null
        }
        val clean = article?.let { Sanitize.feedHtml(it.content.html(), pageUrl) }.orEmpty()
        val text = Sanitize.plainText(clean)
        val title = article?.title?.takeIf { it.isNotBlank() } ?: signals.documentTitle
        val lead = signals.metaImage.ifEmpty { firstLargeImage(clean) }
        val usable = article != null && isUsable(clean, text, title, signals)
        return Extracted(
            title = title.trim(),
            byline = article?.byline?.let(::cleanByline).orEmpty(),
            html = clean,
            textLength = text.length,
            usable = usable,
            leadImageUrl = lead,
        )
    }

    private fun cleanByline(raw: String): String =
        raw.replace(Regex("\\s+"), " ").trim().replace(BYLINE_LEAD, "").trim()

    private val BYLINE_LEAD = Regex("^(posted |written |words |story |text )?by:?\\s+", RegexOption.IGNORE_CASE)

    private fun isUsable(clean: String, text: String, title: String, s: PageSignals): Boolean {
        if (text.length < MIN_TEXT) return false
        val short = text.length < SHORT_TEXT
        val lowerText = text.lowercase()

        // Login: a password field, or sign-in words making up much of what little text there is.
        if (short && s.hasPasswordField) return false
        if (LOGIN_TITLE.containsMatchIn(title) && short) return false
        val loginHits = LOGIN_WORDS.findAll(lowerText).count()
        if (text.length < 1000 && loginHits >= 3) return false

        // Paywall stub: a teaser and an invitation to pay.
        if (short && PAYWALL_WORDS.containsMatchIn(lowerText)) return false
        if (short && s.hasPaywallBox) return false

        // Error pages.
        if (text.length < 2500 && (ERROR_TITLE.containsMatchIn(title) || ERROR_TITLE.containsMatchIn(s.firstHeading))) {
            return false
        }

        // Index pages: lists of teasers rather than one article.
        val body = Jsoup.parseBodyFragment(clean).body()
        val linkedHeadings = body.select("h1, h2, h3, h4").count { h ->
            h.select("a[href]").any { !it.attr("href").startsWith("#") }
        }
        if (linkedHeadings >= 3) return false
        val longParagraphs = body.select("p").count { p ->
            val t = p.text()
            t.length >= 200 && linkText(p) < t.length * 0.3
        }
        if (s.teaserCount >= 4 && longParagraphs < 3) return false
        if (linkText(body) > text.length * 0.5) return false
        return true
    }

    private fun linkText(e: Element): Int = e.select("a").sumOf { it.text().length }

    private fun firstLargeImage(clean: String): String {
        if (clean.isEmpty()) return ""
        for (img in Jsoup.parseBodyFragment(clean).select("img[src]")) {
            val w = img.attr("width").toIntOrNull()
            val h = img.attr("height").toIntOrNull()
            if ((w == null || w >= 300) && (h == null || h >= 150)) return img.attr("src")
        }
        return ""
    }

    /** What the raw page says about itself. */
    private class PageSignals(
        val documentTitle: String,
        val firstHeading: String,
        val hasPasswordField: Boolean,
        val hasPaywallBox: Boolean,
        val teaserCount: Int,
        val metaImage: String,
    ) {
        companion object {
            fun read(doc: Document, pageUrl: String): PageSignals {
                val body = doc.body()
                val teasers = body.select("article").count { a -> a.parents().none { it.normalName() == "article" } }
                val linkedHeadings = body.select("h2, h3, h4").count { h ->
                    h.parents().none { it.normalName() in setOf("nav", "footer", "aside", "header") } &&
                        h.select("a[href]").any { !it.attr("href").startsWith("#") }
                }
                val metaImage = listOf(
                    "meta[property=og:image]", "meta[property=og:image:url]", "meta[property=og:image:secure_url]",
                    "meta[name=og:image]", "meta[name=twitter:image]", "meta[name=twitter:image:src]",
                    "meta[property=twitter:image]",
                ).firstNotNullOfOrNull { sel -> doc.selectFirst(sel)?.attr("content")?.takeIf { it.isNotBlank() } }
                    ?: doc.selectFirst("link[rel=image_src]")?.attr("href")
                return PageSignals(
                    documentTitle = doc.title(),
                    firstHeading = body.selectFirst("h1")?.text().orEmpty(),
                    hasPasswordField = body.selectFirst("input[type=password]") != null,
                    hasPaywallBox = body.select("[class], [id]").any { el ->
                        PAYWALL_CLASS.containsMatchIn(el.className() + " " + el.id())
                    },
                    teaserCount = maxOf(teasers, linkedHeadings),
                    metaImage = metaImage?.let { Urls.resolve(pageUrl, it) }?.takeIf { Urls.isHttp(it) }.orEmpty(),
                )
            }
        }
    }

    private val LOGIN_TITLE = Regex("^\\s*(sign in|log in|login|sign up|create (an )?account|register)\\b", RegexOption.IGNORE_CASE)
    private val LOGIN_WORDS = Regex("\\b(sign in|log in|login|sign up|create an account|forgot (your )?password|remember me|password)\\b")
    private val PAYWALL_WORDS = Regex(
        "(subscribe|sign in|log in|register|become a (member|subscriber)) to (continue|keep) reading|" +
            "to continue reading|continue reading with|already a (subscriber|member)|" +
            "this (article|story|post|content) is (only )?(for|available to|reserved for) (paid )?(subscribers|members)|" +
            "subscribers only|members only|to read the full (story|article)|subscribe to (read|unlock)|" +
            "unlock this (article|story)|start your (free )?trial",
    )
    private val PAYWALL_CLASS = Regex("paywall|piano-|regwall|meter-wall|tp-modal|subscriber-only", RegexOption.IGNORE_CASE)
    private val ERROR_TITLE = Regex(
        "(^|[\\s(])(404|403|410|451|500|502|503)(\\s*(error|not found|forbidden|page|[:|-])|\\s*$)|" +
            "^\\s*error\\b|page not found|(cannot|can't|could not) be found|nothing (was )?found|access denied|" +
            "^\\s*forbidden|" +
            "server error|something went wrong|page (does not|doesn't|doesn\u2019t) exist|no longer available|" +
            "p\u00E1gina no encontrada",
        RegexOption.IGNORE_CASE,
    )
}
