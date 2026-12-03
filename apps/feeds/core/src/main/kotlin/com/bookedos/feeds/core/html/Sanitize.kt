// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.html

import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.net.URI
import java.net.URL

/**
 * Cleans HTML for the page layout engine. The engine understands a small set of elements (p, h1-h6, blockquote, ul, ol,
 * li, pre, code, figure, img, figcaption, a, em, i, strong, b, sup, sub, br, hr, small and simple tables); everything
 * else is unwrapped into those, turned into a link (videos) or removed.
 */
object Sanitize {

    /**
     * Allow-list cleaning of a feed item's HTML (or of extracted webpage text). Removes scripts, styles, forms, embeds
     * and tracking pictures; turns YouTube and Vimeo players into a "Video:" link; resolves relative links and pictures
     * against [baseUrl]; keeps only http, https and mailto links (and in-page links whose target is kept); picks one
     * picture source from srcset and lazy-loading attributes; removes empty wrappers and collapses whitespace.
     *
     * @return clean HTML (no html/body wrapper), "" when nothing readable is left.
     */
    fun feedHtml(html: String, baseUrl: String): String {
        if (html.isBlank()) return ""
        val doc = Jsoup.parseBodyFragment(html, baseUrl)
        doc.outputSettings().prettyPrint(false)
        val body = doc.body()
        clean(body, baseUrl)
        return body.html().trim()
    }

    /** The readable text of [html]: no markup, entities decoded, whitespace collapsed. For summaries and search. */
    fun plainText(html: String): String {
        if (html.isBlank()) return ""
        val doc = Jsoup.parseBodyFragment(html)
        doc.select("script, style, noscript, template, svg, head").remove()
        return doc.body().text().trim()
    }

    /**
     * A short plain-text summary of [html]: whole sentences that fit in [maxChars]; when the first sentences fill less
     * than half of it, whole words of the next sentence are added and the text ends with an ellipsis (U+2026).
     */
    fun summary(html: String, maxChars: Int = 280): String {
        val text = plainText(html)
        if (text.length <= maxChars) return text
        val sentences = SENTENCE_END.split(text)
        val out = StringBuilder()
        for (s in sentences) {
            val extra = if (out.isEmpty()) s.length else s.length + 1
            if (out.length + extra > maxChars) break
            if (out.isNotEmpty()) out.append(' ')
            out.append(s)
        }
        if (out.length >= maxChars / 2) return out.toString()
        // Fill with whole words, leaving room for the ellipsis.
        val budget = maxChars - 1
        val words = text.substring(out.length).trim().split(WHITESPACE)
        for (w in words) {
            val extra = if (out.isEmpty()) w.length else w.length + 1
            if (out.length + extra > budget) break
            if (out.isNotEmpty()) out.append(' ')
            out.append(w)
        }
        if (out.isEmpty()) out.append(text, 0, budget) // one giant word
        return out.toString().trimEnd(',', ';', ':', ' ', '-') + ELLIPSIS
    }

    // ---- the cleaning passes -------------------------------------------------------------------------------------

    internal fun clean(body: Element, baseUrl: String) {
        removeComments(body)
        for (frame in body.select("iframe, embed[src], object[data]").toList()) replaceEmbed(frame, baseUrl)
        for (media in body.select("video, audio").toList()) replaceMedia(media, baseUrl)
        for (picture in body.select("picture").toList()) flattenPicture(picture)
        body.select(REMOVE_WITH_CONTENT).remove()
        body.select("[hidden]").remove()
        // aria-hidden often marks decorative copies; only the empty ones (icons) are dropped.
        body.select("[aria-hidden=true]:not(img)").filter { it.text().isBlank() }.forEach { it.remove() }
        body.select("[style]").filter { HIDDEN_STYLE.containsMatchIn(it.attr("style")) }.forEach { it.remove() }
        for (img in body.select("img").toList()) fixImage(img, baseUrl)
        for (a in body.select("a").toList()) fixLink(a, baseUrl)

        // Children before parents: nested wrappers are flattened first.
        val all = body.allElements.drop(1).asReversed()
        for (el in all) {
            if (el.parent() == null) continue
            val tag = el.normalName()
            when {
                tag in ALLOWED -> keepAllowedAttributes(el)
                tag in RENAME -> {
                    el.tagName(RENAME.getValue(tag))
                    keepAllowedAttributes(el)
                }
                tag in BLOCK_CONTAINERS -> blockify(el)
                else -> el.unwrap()
            }
        }
        wrapLoosePhrasing(body)
        fixInternalLinks(body, baseUrl)
        removeEmpty(body)
        normalizeWhitespace(body)
    }

    private fun removeComments(root: Node) {
        val doomed = mutableListOf<Node>()
        root.forEachNode { if (it is Comment) doomed += it }
        doomed.forEach { it.remove() }
    }

    /** Players from YouTube or Vimeo become "Video: link"; every other embed is dropped. */
    private fun replaceEmbed(frame: Element, baseUrl: String) {
        // Lazy players keep the real address in data-src and a blank page in src.
        val raw = listOf("data-src", "data-lazy-src", "src", "data").map { frame.attr(it).trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("about:") }
        val watch = raw?.let { Urls.resolve(baseUrl, it) }?.let { videoWatchUrl(it) }
        if (watch == null) {
            frame.remove()
            return
        }
        val label = frame.attr("title").trim().ifEmpty { watch }
        insertLinkLine(frame, "Video: ", watch, label)
    }

    private fun replaceMedia(media: Element, baseUrl: String) {
        val raw = media.attr("src").ifBlank { media.selectFirst("source[src]")?.attr("src").orEmpty() }
        val url = if (raw.isBlank()) "" else Urls.resolve(baseUrl, raw)
        if (!Urls.isHttp(url)) {
            media.remove()
            return
        }
        val label = media.attr("title").trim().ifEmpty { url }
        insertLinkLine(media, if (media.normalName() == "audio") "Audio: " else "Video: ", url, label)
    }

    private fun insertLinkLine(replaced: Element, prefix: String, href: String, label: String) {
        val link = Element("a").attr("href", href).text(label)
        val parentTag = replaced.parent()?.normalName().orEmpty()
        if (parentTag in INLINE_CONTEXT) {
            replaced.before(TextNode(prefix))
            replaced.replaceWith(link)
        } else {
            val p = Element("p").appendText(prefix).appendChild(link)
            replaced.replaceWith(p)
        }
    }

    /**
     * The watch page for a YouTube or Vimeo player address (embed, nocookie, player URLs), or null when [url] is not a
     * known video player.
     */
    internal fun videoWatchUrl(url: String): String? {
        val uri = Urls.parse(url) ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
        val path = uri.rawPath.orEmpty()
        val query = Urls.query(uri)
        if (host == "youtube.com" || host == "youtube-nocookie.com") {
            val embed = Regex("^/(?:embed|v|shorts|live)/([A-Za-z0-9_-]+)").find(path)?.groupValues?.get(1)
            if (embed == "videoseries" || (embed == null && path.startsWith("/embed") && query["list"] != null)) {
                val list = query["list"] ?: return null
                return "https://www.youtube.com/playlist?list=$list"
            }
            if (embed != null) return "https://www.youtube.com/watch?v=$embed"
            if (path == "/watch") query["v"]?.let { return "https://www.youtube.com/watch?v=$it" }
            return null
        }
        if (host == "youtu.be") {
            val id = path.trim('/').takeIf { it.isNotEmpty() } ?: return null
            return "https://www.youtube.com/watch?v=$id"
        }
        if (host == "player.vimeo.com") {
            val id = Regex("^/video/(\\d+)").find(path)?.groupValues?.get(1) ?: return null
            return "https://vimeo.com/$id"
        }
        if (host == "vimeo.com") {
            val id = Regex("^/(\\d+)").find(path)?.groupValues?.get(1) ?: return null
            return "https://vimeo.com/$id"
        }
        return null
    }

    /** <picture>: the img keeps its own source, else takes the best <source srcset>; the wrapper goes. */
    private fun flattenPicture(picture: Element) {
        val img = picture.selectFirst("img")
        if (img == null) {
            picture.remove()
            return
        }
        if (Images.usableSrc(img) == null && img.attr("srcset").isBlank() && img.attr("data-srcset").isBlank()) {
            val source = picture.select("source").firstOrNull {
                (it.attr("srcset").isNotBlank() || it.attr("data-srcset").isNotBlank()) &&
                    !it.attr("type").contains("svg")
            }
            if (source != null) img.attr("srcset", source.attr("srcset").ifBlank { source.attr("data-srcset") })
        }
        picture.select("source").remove()
        picture.unwrap()
    }

    private fun fixImage(img: Element, baseUrl: String) {
        val src = Images.bestSource(img)?.let { Urls.resolve(baseUrl, it) }
        if (src == null || !Urls.isHttp(src) || Images.isTracker(img, src)) {
            img.remove()
            return
        }
        img.attr("src", src)
    }

    private fun fixLink(a: Element, baseUrl: String) {
        val href = a.attr("href").trim()
        if (href.isEmpty()) {
            a.removeAttr("href")
            return
        }
        if (href.startsWith("#")) return // decided once the kept ids are known (fixInternalLinks)
        val abs = Urls.resolve(baseUrl, href)
        if (Urls.isHttp(abs) || abs.startsWith("mailto:", ignoreCase = true)) a.attr("href", abs) else a.removeAttr("href")
    }

    private fun fixInternalLinks(body: Element, baseUrl: String) {
        val ids = body.select("[id]").map { it.id() }.toSet()
        val referenced = mutableSetOf<String>()
        for (a in body.select("a[href^=#]")) {
            val target = a.attr("href").substring(1)
            if (target.isNotEmpty() && target in ids) {
                referenced += target
            } else {
                val abs = Urls.resolve(baseUrl, a.attr("href"))
                if (Urls.isHttp(abs)) a.attr("href", abs) else a.removeAttr("href")
            }
        }
        for (el in body.select("[id]")) if (el.id() !in referenced) el.removeAttr("id")
        // Links without a target keep their text only.
        for (a in body.select("a").toList()) {
            if (!a.hasAttr("href") && !a.hasAttr("id")) a.unwrap()
        }
    }

    private fun keepAllowedAttributes(el: Element) {
        val keep = ATTRIBUTES[el.normalName()].orEmpty()
        for (attr in el.attributes().asList()) {
            val name = attr.key.lowercase()
            val ok = name in keep || name == "id"
            if (!ok) el.removeAttr(attr.key)
            else if ((name == "width" || name == "height" || name == "colspan" || name == "rowspan" || name == "start") &&
                !attr.value.trim().matches(Regex("\\d{1,5}"))
            ) {
                el.removeAttr(attr.key)
            }
        }
    }

    /**
     * A layout wrapper (div, section, article ...) goes away; runs of text and inline elements directly inside it
     * become paragraphs, unless it sits where inline content is fine (a list item, a cell, a caption).
     */
    private fun blockify(container: Element) {
        val parentTag = container.parent()?.normalName().orEmpty()
        if (parentTag !in INLINE_OK_PARENTS || hasBlockChild(container)) wrapLoosePhrasing(container)
        container.unwrap()
    }

    private fun hasBlockChild(el: Element): Boolean = el.children().any { it.normalName() in BLOCKS }

    /** Wraps runs of phrasing content (text, inline elements) that are direct children of [parent] in paragraphs. */
    private fun wrapLoosePhrasing(parent: Element) {
        if (parent.normalName() in setOf("p", "pre") || parent.normalName() in PHRASING) return
        val nodes = parent.childNodes().toList()
        var run = mutableListOf<Node>()
        fun flush() {
            if (run.isEmpty()) return
            val meaningful = run.any { n ->
                (n is TextNode && !n.isBlank) || (n is Element && (n.text().isNotBlank() || n.selectFirst("img") != null || n.normalName() == "img"))
            }
            if (meaningful) {
                val p = Element("p")
                run.first().before(p)
                run.forEach { p.appendChild(it) }
            }
            run = mutableListOf()
        }
        for (n in nodes) {
            val phrasing = n is TextNode || (n is Element && n.normalName() in PHRASING) || n is DataNode
            if (phrasing) run += n else flush()
        }
        flush()
    }

    private fun removeEmpty(body: Element) {
        for (el in body.allElements.drop(1).asReversed()) {
            if (el.parent() == null) continue
            val tag = el.normalName()
            if (tag in KEEP_EMPTY) continue
            if (el.text().isNotBlank() || el.selectFirst("img, hr") != null) continue
            if (tag == "pre" || tag == "code") {
                if (el.wholeText().isNotBlank()) continue
            }
            if (el.id().isNotEmpty()) {
                // An empty footnote target: move its id to the parent so in-page links still land.
                val parent = el.parent()
                if (parent != null && parent !== body && parent.id().isEmpty()) parent.attr("id", el.id())
            }
            el.remove()
        }
        // Leading and trailing <br> inside blocks are noise.
        for (block in body.select("p, li, h1, h2, h3, h4, h5, h6, figcaption, blockquote, td, th")) {
            while (true) {
                val first = block.childNodes().firstOrNull { !(it is TextNode && it.isBlank) } ?: break
                if (first is Element && first.normalName() == "br") first.remove() else break
            }
            while (true) {
                val last = block.childNodes().lastOrNull { !(it is TextNode && it.isBlank) } ?: break
                if (last is Element && last.normalName() == "br") last.remove() else break
            }
        }
        for (br in body.children().filter { it.normalName() == "br" }) br.remove()
    }

    private fun normalizeWhitespace(body: Element) {
        val texts = mutableListOf<TextNode>()
        body.forEachNode { if (it is TextNode) texts += it }
        for (t in texts) {
            if (t.parent() == null || insidePre(t)) continue
            val collapsed = t.wholeText.replace(WHITESPACE, " ")
            if (collapsed.isBlank()) {
                val prev = t.previousSibling()
                val next = t.nextSibling()
                val prevBlock = prev == null || (prev is Element && prev.normalName() in BLOCKS)
                val nextBlock = next == null || (next is Element && next.normalName() in BLOCKS)
                if (prevBlock || nextBlock || (t.parent() as? Element)?.normalName() in STRUCTURE_ONLY) {
                    t.remove()
                    continue
                }
            }
            t.text(collapsed)
        }
        // Trim at the start and end of each block.
        for (block in body.select(TRIMMED_BLOCKS)) {
            trimEdge(block, start = true)
            trimEdge(block, start = false)
        }
    }

    private fun trimEdge(block: Element, start: Boolean) {
        var node: Node? = if (start) block.childNodes().firstOrNull() else block.childNodes().lastOrNull()
        while (node != null) {
            when {
                node is TextNode -> {
                    val trimmed = if (start) node.wholeText.trimStart() else node.wholeText.trimEnd()
                    if (trimmed.isEmpty()) {
                        val next = if (start) node.nextSibling() else node.previousSibling()
                        node.remove()
                        node = next
                        continue
                    }
                    node.text(trimmed)
                    return
                }
                node is Element && node.normalName() in PHRASING && node.normalName() != "img" && node.normalName() != "br" ->
                    node = if (start) node.childNodes().firstOrNull() else node.childNodes().lastOrNull()
                else -> return
            }
        }
    }

    private fun insidePre(node: Node): Boolean {
        var p = node.parent()
        while (p != null) {
            if (p is Element && p.normalName() == "pre") return true
            p = p.parent()
        }
        return false
    }

    // ---- tables of elements and patterns ----------------------------------------------------------------------------

    private const val ELLIPSIS = "\u2026"
    private val WHITESPACE = Regex("\\s+")
    private val SENTENCE_END = Regex("(?<=[.!?\u2026])[\"'\u201D\u2019)]?\\s+")
    private val HIDDEN_STYLE = Regex("display\\s*:\\s*none|visibility\\s*:\\s*hidden", RegexOption.IGNORE_CASE)

    /** Elements the layout engine understands. */
    internal val ALLOWED = setOf(
        "p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "ul", "ol", "li", "pre", "code", "figure", "img",
        "figcaption", "a", "em", "i", "strong", "b", "sup", "sub", "br", "hr", "small",
        "table", "caption", "thead", "tbody", "tfoot", "tr", "th", "td",
    )

    /** Close cousins renamed to an allowed element. */
    private val RENAME = mapOf(
        "tt" to "code", "kbd" to "code", "samp" to "code", "var" to "em", "cite" to "em", "dfn" to "em",
        "big" to "strong", "dt" to "p", "dd" to "p", "summary" to "p", "listing" to "pre", "xmp" to "pre",
        "plaintext" to "pre",
    )

    /** Layout wrappers: unwrapped, their loose text made into paragraphs. */
    private val BLOCK_CONTAINERS = setOf(
        "div", "section", "article", "main", "header", "footer", "aside", "center", "address", "details", "hgroup",
        "dl", "body", "fieldset", "nav", "menu", "dir", "search",
    )

    /** Removed with everything inside. */
    private const val REMOVE_WITH_CONTENT =
        "script, style, noscript, template, form, input, button, select, textarea, option, optgroup, label[for], " +
            "svg, math, canvas, object, embed, applet, param, source, track, map, area, link, meta, title, head, " +
            "dialog, colgroup, col, frame, frameset, portal"

    internal val PHRASING = setOf(
        "a", "em", "i", "strong", "b", "sup", "sub", "br", "small", "code", "img", "span", "font", "u", "abbr",
        "cite", "q", "time", "mark", "del", "ins", "s", "strike", "kbd", "var", "samp", "tt", "label", "dfn", "bdi",
        "bdo", "wbr", "big", "data", "ruby", "rt", "rp", "acronym", "nobr",
    )

    private val BLOCKS = setOf(
        "p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "ul", "ol", "li", "pre", "figure", "figcaption", "hr",
        "table", "caption", "thead", "tbody", "tfoot", "tr", "th", "td", "div", "section", "article", "main",
        "header", "footer", "aside", "dl", "dt", "dd", "nav", "address", "details", "summary", "center", "hgroup",
    )

    /** Parents where a wrapper's text can stay inline without a paragraph. */
    private val INLINE_OK_PARENTS = setOf("li", "td", "th", "figure", "figcaption", "caption", "dd", "dt", "p") + PHRASING
    private val INLINE_CONTEXT = setOf("p", "li", "td", "th", "figcaption", "caption", "h1", "h2", "h3", "h4", "h5", "h6") + PHRASING

    /** Containers whose whitespace-only text is never meaningful. */
    private val STRUCTURE_ONLY = setOf("ul", "ol", "table", "thead", "tbody", "tfoot", "tr", "figure", "blockquote", "body")

    private val KEEP_EMPTY = setOf("img", "br", "hr", "td", "th", "tr", "thead", "tbody", "tfoot", "table")
    private const val TRIMMED_BLOCKS = "p, li, h1, h2, h3, h4, h5, h6, figcaption, td, th, caption, blockquote"

    private val ATTRIBUTES = mapOf(
        "a" to setOf("href"),
        "img" to setOf("src", "alt", "width", "height"),
        "td" to setOf("colspan", "rowspan"),
        "th" to setOf("colspan", "rowspan"),
        "ol" to setOf("start"),
    )
}

/**
 * Address helpers shared by the sanitizer, extraction and discovery. Resolution uses java.net.URL(context, spec), the
 * same lenient, browser-like resolution jsoup uses (deprecated on new JDKs in favour of URI, which rejects many real
 * page addresses; still supported on Android).
 */
@Suppress("DEPRECATION")
internal object Urls {
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

    /** [relative] resolved against [base]; an absolute address is returned as is; "" when it cannot be made sense of. */
    fun resolve(base: String, relative: String): String {
        val rel = relative.replace(Regex("[\\t\\n\\r]"), "").trim()
        if (rel.isEmpty()) return ""
        if (SCHEME.containsMatchIn(rel) && !rel.startsWith("//")) {
            val scheme = rel.substringBefore(':').lowercase()
            return if (scheme == "http" || scheme == "https") normalizeHttp(rel) else rel
        }
        if (base.isBlank()) return if (rel.startsWith("//")) "https:$rel" else rel
        return try {
            val baseUrl = URL(base)
            val spec = if (rel.startsWith("?")) baseUrl.path + rel else rel
            normalizeHttp(URL(baseUrl, spec).toExternalForm())
        } catch (_: Exception) {
            ""
        }
    }

    private fun normalizeHttp(url: String): String = try {
        val u = URL(url)
        // Lower-case scheme and host; keep the rest as written.
        val host = u.host.lowercase()
        val port = if (u.port == -1) "" else ":${u.port}"
        val path = u.path.ifEmpty { "/" }
        val query = if (u.query != null) "?${u.query}" else ""
        val ref = if (u.ref != null) "#${u.ref}" else ""
        "${u.protocol.lowercase()}://$host$port$path$query$ref"
    } catch (_: Exception) {
        url
    }

    fun isHttp(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    /** A lenient parse: spaces and other stray characters are encoded first; null when it is not an address. */
    fun parse(url: String): URI? = try {
        URI(url.trim().replace(" ", "%20").replace("|", "%7C"))
    } catch (_: Exception) {
        try {
            URL(url.trim()).let { URI(it.protocol, it.userInfo, it.host, it.port, it.path, it.query, it.ref) }
        } catch (_: Exception) {
            null
        }
    }

    /** Query parameters (first value wins), not decoded beyond %-escapes. */
    fun query(uri: URI): Map<String, String> {
        val q = uri.rawQuery ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in q.split('&')) {
            if (part.isEmpty()) continue
            val k = part.substringBefore('=')
            val v = if ('=' in part) part.substringAfter('=') else ""
            if (k !in out) out[k] = v
        }
        return out
    }
}

/** Picture source choice: srcset, lazy-loading attributes, placeholders and tracking pixels. */
internal object Images {
    /** The width the layout aims for when a srcset offers several (the Go 7's screen is 1264 by 1680). */
    const val TARGET_WIDTH = 1200

    private val LAZY_SRC = listOf("data-src", "data-lazy-src", "data-original", "data-actualsrc", "data-hi-res-src", "data-url")
    private val LAZY_SRCSET = listOf("data-srcset", "data-lazy-srcset")
    private val PLACEHOLDER = Regex("^data:|blank\\.(gif|png)|spacer\\.gif|placeholder|transparent\\.(gif|png)|lazy[-_]?load|1x1\\.", RegexOption.IGNORE_CASE)

    /** The img's own src unless it is a placeholder, else null. */
    fun usableSrc(img: Element): String? = img.attr("src").trim().takeIf { it.isNotEmpty() && !PLACEHOLDER.containsMatchIn(it) }

    /** The best single source for [img] (not yet resolved), or null when it has none. */
    fun bestSource(img: Element): String? {
        val srcset = LAZY_SRCSET.map { img.attr(it) }.firstOrNull { it.isNotBlank() } ?: img.attr("srcset")
        pickFromSrcset(srcset)?.let { return it }
        LAZY_SRC.map { img.attr(it).trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("data:") }?.let { return it }
        return usableSrc(img)
    }

    /**
     * One URL from a srcset: with width descriptors the smallest at least [target] pixels wide (else the widest);
     * with density descriptors the highest up to 2x; null when the srcset is empty.
     */
    fun pickFromSrcset(srcset: String, target: Int = TARGET_WIDTH): String? {
        val candidates = parseSrcset(srcset).filter { !it.url.startsWith("data:") }
        if (candidates.isEmpty()) return null
        val widths = candidates.filter { it.width != null }
        if (widths.isNotEmpty()) {
            return (widths.filter { it.width!! >= target }.minByOrNull { it.width!! } ?: widths.maxBy { it.width!! }).url
        }
        val dens = candidates.map { it to (it.density ?: 1.0) }
        return (dens.filter { it.second <= 2.0 }.maxByOrNull { it.second } ?: dens.minBy { it.second }).first.url
    }

    data class Candidate(val url: String, val width: Int?, val density: Double?)

    /** Parses a srcset the way browsers do: URLs may contain commas, candidates are separated by ", ". */
    fun parseSrcset(srcset: String): List<Candidate> {
        val out = mutableListOf<Candidate>()
        var i = 0
        val s = srcset
        while (i < s.length) {
            while (i < s.length && (s[i].isWhitespace() || s[i] == ',')) i++
            if (i >= s.length) break
            val start = i
            while (i < s.length && !s[i].isWhitespace()) i++
            var url = s.substring(start, i)
            var descriptor = ""
            if (url.endsWith(",")) {
                url = url.trimEnd(',')
            } else {
                val dStart = i
                var depth = 0
                while (i < s.length && !(s[i] == ',' && depth == 0)) {
                    if (s[i] == '(') depth++ else if (s[i] == ')') depth--
                    i++
                }
                descriptor = s.substring(dStart, i).trim()
            }
            if (url.isEmpty()) continue
            var width: Int? = null
            var density: Double? = null
            for (d in descriptor.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
                when {
                    d.endsWith("w") -> width = d.dropLast(1).toDoubleOrNull()?.toInt()
                    d.endsWith("x") -> density = d.dropLast(1).toDoubleOrNull()
                }
            }
            out += Candidate(url, width, density)
        }
        return out
    }

    private val TRACKER_HOSTS = listOf(
        "feeds.feedburner.com", "feedproxy.google.com", "pixel.wp.com", "stats.wordpress.com", "feedsportal.com",
        "doubleclick.net", "google-analytics.com", "googletagmanager.com", "pixel.quantserve.com", "scorecardresearch.com",
        "facebook.com", "pixel.facebook.com", "analytics.twitter.com", "t.co", "bat.bing.com", "counter.yadro.ru",
        "pixel.mathtag.com", "ads.pinterest.com", "track.hubspot.com", "list-manage.com", "mailchimp.com",
        "pixel.substack.com", "eotrx.substackcdn.com", "feeds.wordpress.com", "piwik.", "matomo.",
    )
    private val TRACKER_PATH = Regex("/(~r|~ff|~a)/|/pixel(\\.gif|\\.png)?(\\?|$)|/track(ing)?/(open|pixel)|/_/stat\\b|/beacon\\b|/open\\.(gif|php)", RegexOption.IGNORE_CASE)
    private val ONE_PX = Regex("^\\s*[01](px)?\\s*$")
    private val STYLE_ONE_PX = Regex("(^|;)\\s*(width|height)\\s*:\\s*[01]px", RegexOption.IGNORE_CASE)

    /** True for 1x1 pixels and pictures served by known tracking hosts. */
    fun isTracker(img: Element, resolvedSrc: String): Boolean {
        if (ONE_PX.matches(img.attr("width")) && img.hasAttr("width")) return true
        if (ONE_PX.matches(img.attr("height")) && img.hasAttr("height")) return true
        if (STYLE_ONE_PX.containsMatchIn(img.attr("style"))) return true
        val uri = Urls.parse(resolvedSrc) ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (TRACKER_HOSTS.any { t -> if (t.endsWith(".")) host.startsWith(t) else host == t || host.endsWith(".$t") }) return true
        return TRACKER_PATH.containsMatchIn(uri.rawPath.orEmpty() + (uri.rawQuery?.let { "?$it" } ?: ""))
    }
}
