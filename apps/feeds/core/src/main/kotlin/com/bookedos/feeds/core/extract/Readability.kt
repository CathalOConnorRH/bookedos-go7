// SPDX-License-Identifier: AGPL-3.0-only AND Apache-2.0
//
// A Kotlin port, on jsoup, of Mozilla Readability (readability.js, the algorithm behind Firefox Reader View):
// https://github.com/mozilla/readability
//
// Copyright (c) 2010 Arc90 Inc
// Copyright (c) Mozilla contributors
//
// Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
// the License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
// an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
// specific language governing permissions and limitations under the License.
//
// Changes from readability.js (all marked "Feeds:" below) are licensed under AGPL-3.0-only as part of Feeds. See
// core/NOTICE.md.
package com.bookedos.feeds.core.extract

import com.bookedos.feeds.core.html.Urls
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.util.IdentityHashMap
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the article in a web page. [parse] changes [doc] in place (as readability.js does) and returns the article's
 * content element with its title, byline and metadata, or null when nothing article-like was found.
 */
internal class Readability(private val doc: Document, private val pageUrl: String) {

    /** What [parse] found. [content] is a detached element: `<div><div id="readability-page-1" class="page">...` */
    class Article(
        val title: String,
        val byline: String?,
        val content: Element,
        val textLength: Int,
        val excerpt: String?,
        val siteName: String?,
        val publishedTime: String?,
    )

    private class Metadata(
        var title: String? = null,
        var byline: String? = null,
        var excerpt: String? = null,
        var siteName: String? = null,
        var publishedTime: String? = null,
    )

    private var articleTitle: String = ""
    private var articleByline: String? = null
    private var metadata = Metadata()
    private var flags = FLAG_STRIP_UNLIKELYS or FLAG_WEIGHT_CLASSES or FLAG_CLEAN_CONDITIONALLY
    private val attempts = mutableListOf<Pair<Element, Int>>()

    // readability.js keeps these on the nodes themselves (node.readability, table._readabilityDataTable).
    private val scores = IdentityHashMap<Element, Double>()
    private val dataTables = IdentityHashMap<Element, Boolean>()

    private val nbTopCandidates = DEFAULT_N_TOP_CANDIDATES
    private val charThreshold = DEFAULT_CHAR_THRESHOLD

    fun parse(): Article? {
        doc.outputSettings().prettyPrint(false)
        removeComments(doc) // Feeds: jsoup keeps comments as nodes; readability.js never meets them in practice.
        fixAmpImages() // Feeds
        unwrapNoscriptImages(doc)
        val jsonLd = getJsonLd()
        removeScripts()
        prepDocument()
        metadata = getArticleMetadata(jsonLd)
        articleTitle = metadata.title.orEmpty()
        // Feeds: kept aside before grabArticle, which may drop them as unlikely or unscored.
        val noteSections = footnoteSections()
        val bylineFallback = findBylineAnywhere()

        val articleContent = grabArticle() ?: return null
        appendFootnotes(articleContent, noteSections)
        postProcessContent(articleContent)

        if (metadata.excerpt.isNullOrEmpty()) {
            metadata.excerpt = articleContent.getElementsByTag("p").firstOrNull()?.text()?.trim()
        }
        return Article(
            title = articleTitle,
            byline = metadata.byline?.takeIf { it.isNotBlank() } ?: articleByline ?: bylineFallback,
            content = articleContent,
            textLength = articleContent.text().length,
            excerpt = metadata.excerpt,
            siteName = metadata.siteName,
            publishedTime = metadata.publishedTime,
        )
    }

    // ---- post-processing ------------------------------------------------------------------------------------------

    private fun postProcessContent(articleContent: Element) {
        fixRelativeUris(articleContent)
        simplifyNestedElements(articleContent)
        cleanClasses(articleContent)
    }

    private fun cleanClasses(node: Element) {
        val kept = node.className().split(WHITESPACE).filter { it in CLASSES_TO_PRESERVE }.joinToString(" ")
        if (kept.isNotEmpty()) node.attr("class", kept) else node.removeAttr("class")
        for (child in node.children()) cleanClasses(child)
    }

    private fun toAbsolute(uri: String): String {
        if (uri.startsWith("#")) return uri
        // doc.baseUri() follows a <base href>, like the document's baseURI in readability.js.
        return Urls.resolve(doc.baseUri().ifEmpty { pageUrl }, uri).ifEmpty { uri }
    }

    private fun fixRelativeUris(articleContent: Element) {
        for (link in descendants(articleContent, "a")) {
            val href = link.attr("href")
            if (href.isEmpty()) continue
            if (href.startsWith("javascript:")) {
                if (link.childNodeSize() == 1 && link.childNode(0) is TextNode) {
                    link.replaceWith(TextNode(link.text()))
                } else {
                    val container = Element("span")
                    for (child in link.childNodes().toList()) container.appendChild(child)
                    link.replaceWith(container)
                }
            } else {
                link.attr("href", toAbsolute(href))
            }
        }
        for (media in descendants(articleContent, "img", "picture", "figure", "video", "audio", "source")) {
            val src = media.attr("src")
            val poster = media.attr("poster")
            val srcset = media.attr("srcset")
            if (src.isNotEmpty()) media.attr("src", toAbsolute(src))
            if (poster.isNotEmpty()) media.attr("poster", toAbsolute(poster))
            if (srcset.isNotEmpty()) {
                media.attr("srcset", SRCSET_URL.replace(srcset) { m ->
                    toAbsolute(m.groupValues[1]) + m.groupValues[2] + m.groupValues[3]
                })
            }
        }
    }

    private fun simplifyNestedElements(articleContent: Element) {
        var node: Element? = articleContent
        while (node != null) {
            val n = node
            if (n.parent() != null && n.normalName() in setOf("div", "section") && !n.id().startsWith("readability")) {
                if (isElementWithoutContent(n)) {
                    node = removeAndGetNext(n)
                    continue
                } else if (hasSingleTagInsideElement(n, "div") || hasSingleTagInsideElement(n, "section")) {
                    val child = n.child(0)
                    for (attr in n.attributes()) child.attr(attr.key, attr.value)
                    n.replaceWith(child)
                    node = child
                    continue
                }
            }
            node = getNextNode(n)
        }
    }

    // ---- title ----------------------------------------------------------------------------------------------------

    private fun getArticleTitle(): String {
        val origTitle = doc.title().trim()
        var curTitle = origTitle
        var titleHadHierarchicalSeparators = false

        val separatorRun = Regex("\\s[$TITLE_SEPARATORS]\\s")
        if (separatorRun.containsMatchIn(curTitle)) {
            titleHadHierarchicalSeparators = Regex("\\s[\\\\/>\u00BB]\\s").containsMatchIn(curTitle)
            val all = separatorRun.findAll(origTitle).toList()
            curTitle = origTitle.substring(0, all.last().range.first)
            if (wordCount(curTitle) < 3) {
                curTitle = origTitle.replace(Regex("^[^$TITLE_SEPARATORS]*[$TITLE_SEPARATORS]", RegexOption.IGNORE_CASE), "")
            }
        } else if (curTitle.contains(": ")) {
            val trimmed = curTitle.trim()
            val match = doc.select("h1, h2").any { it.text().trim() == trimmed }
            if (!match) {
                curTitle = origTitle.substring(origTitle.lastIndexOf(':') + 1)
                if (wordCount(curTitle) < 3) {
                    curTitle = origTitle.substring(origTitle.indexOf(':') + 1)
                } else if (wordCount(origTitle.substring(0, origTitle.indexOf(':'))) > 5) {
                    curTitle = origTitle
                }
            }
        } else if (curTitle.length > 150 || curTitle.length < 15) {
            val hOnes = doc.getElementsByTag("h1")
            if (hOnes.size == 1) curTitle = innerText(hOnes[0])
        }

        curTitle = curTitle.trim().replace(NORMALIZE, " ")
        val curTitleWordCount = wordCount(curTitle)
        if (curTitleWordCount <= 4 &&
            (!titleHadHierarchicalSeparators ||
                curTitleWordCount != wordCount(origTitle.replace(separatorRun, "")) - 1)
        ) {
            curTitle = origTitle
        }
        return curTitle
    }

    private fun wordCount(s: String) = s.split(WHITESPACE).size

    // ---- document preparation -------------------------------------------------------------------------------------

    private fun removeComments(root: Node) {
        val doomed = mutableListOf<Node>()
        root.forEachNode { if (it is Comment) doomed += it }
        doomed.forEach { it.remove() }
    }

    private fun prepDocument() {
        doc.getElementsByTag("style").remove()
        replaceBrs(doc.body())
        for (font in doc.getElementsByTag("font")) setNodeTag(font, "span")
    }

    /** Skips whitespace-only text from [start]; an element is returned as is. */
    private fun nextNonWhitespace(start: Node?): Node? {
        var next = start
        while (next != null && next !is Element && textOf(next).isBlank()) next = next.nextSibling()
        return next
    }

    private fun textOf(n: Node): String = when (n) {
        is TextNode -> n.wholeText
        is Element -> n.wholeText()
        else -> ""
    }

    /** Two or more <br> in a row become a paragraph break. */
    private fun replaceBrs(elem: Element) {
        for (br in elem.getElementsByTag("br").toList()) {
            if (br.parent() == null) continue
            var next: Node? = br.nextSibling()
            var replaced = false
            while (true) {
                next = nextNonWhitespace(next)
                if (next is Element && next.normalName() == "br") {
                    replaced = true
                    val sibling = next.nextSibling()
                    next.remove()
                    next = sibling
                } else {
                    break
                }
            }
            if (!replaced) continue
            val p = Element("p")
            br.replaceWith(p)
            next = p.nextSibling()
            while (next != null) {
                if (next is Element && next.normalName() == "br") {
                    val nextElem = nextNonWhitespace(next.nextSibling())
                    if (nextElem is Element && nextElem.normalName() == "br") break
                }
                if (!isPhrasingContent(next)) break
                val sibling = next.nextSibling()
                p.appendChild(next)
                next = sibling
            }
            while (p.childNodeSize() > 0 && isWhitespace(p.childNode(p.childNodeSize() - 1))) {
                p.childNode(p.childNodeSize() - 1).remove()
            }
            val parent = p.parent()
            if (parent != null && parent.normalName() == "p") setNodeTag(parent, "div")
        }
    }

    /** jsoup can rename in place, so scores and data-table marks stay with the element. */
    private fun setNodeTag(node: Element, tag: String): Element = node.tagName(tag)

    private fun unwrapNoscriptImages(doc: Document) {
        for (img in doc.getElementsByTag("img").toList()) {
            val keep = img.attributes().any { a ->
                a.key in setOf("src", "srcset", "data-src", "data-srcset") || IMAGE_EXT.containsMatchIn(a.value)
            } || pictureHasSources(img) // Feeds: <picture> whose <source>s carry the image (Medium, Substack)
            if (!keep) img.remove()
        }
        // jsoup parses <noscript> in the body as elements (scripting off), like JSDOM does.
        for (noscript in doc.getElementsByTag("noscript").toList()) {
            if (!isSingleImage(noscript)) continue
            val prevElement = noscript.previousElementSibling() ?: continue
            if (!isSingleImage(prevElement)) continue
            val prevImg = if (prevElement.normalName() == "img") prevElement else prevElement.getElementsByTag("img").firstOrNull() ?: continue
            val replacement = noscript.child(0).clone()
            val newImg = if (replacement.normalName() == "img") replacement else replacement.getElementsByTag("img").firstOrNull() ?: continue
            for (attr in prevImg.attributes()) {
                if (attr.value.isEmpty()) continue
                if (attr.key == "src" || attr.key == "srcset" || IMAGE_EXT.containsMatchIn(attr.value)) {
                    if (newImg.attr(attr.key) == attr.value) continue
                    val name = if (newImg.hasAttr(attr.key)) "data-old-${attr.key}" else attr.key
                    newImg.attr(name, attr.value)
                }
            }
            prevElement.replaceWith(replacement)
        }
    }

    private fun pictureHasSources(img: Element): Boolean {
        val parent = img.parent() ?: return false
        return parent.normalName() == "picture" && parent.select("source[srcset], source[data-srcset]").isNotEmpty()
    }

    // ---- Feeds additions ------------------------------------------------------------------------------------------

    /** AMP pages: amp-img becomes a plain img; ad, analytics and pixel elements go. */
    private fun fixAmpImages() {
        for (amp in doc.select("amp-img, amp-anim").toList()) {
            val img = Element("img")
            for (key in listOf("src", "srcset", "alt", "width", "height")) {
                if (amp.hasAttr(key)) img.attr(key, amp.attr(key))
            }
            if (!img.hasAttr("src") && !img.hasAttr("srcset")) {
                amp.selectFirst("img[src]")?.let { img.attr("src", it.attr("src")) }
            }
            amp.replaceWith(img)
        }
        doc.select("amp-ad, amp-sticky-ad, amp-analytics, amp-pixel, amp-auto-ads, amp-consent, amp-social-share").remove()
    }

    /** Footnote and endnote sections, copied before grabArticle so a dropped section can be put back. */
    private fun footnoteSections(): List<Element> =
        doc.select(FOOTNOTE_SECTIONS).filter { el -> el.parents().none { it.`is`(FOOTNOTE_SECTIONS) } }.map { it.clone() }

    /**
     * When the article links to notes (href="#...") that did not make it in, the section holding them is added at the
     * end, so footnote marks keep working.
     */
    private fun appendFootnotes(articleContent: Element, sections: List<Element>) {
        if (sections.isEmpty()) return
        val ids = articleContent.select("[id]").map { it.id() }.toSet()
        val missing = articleContent.select("a[href^=#]").map { it.attr("href").substring(1) }
            .filter { it.isNotEmpty() && it !in ids }.toSet()
        if (missing.isEmpty()) return
        val page = articleContent.getElementById("readability-page-1") ?: articleContent
        for (section in sections) {
            if (section.select("[id]").none { it.id() in missing } && section.id() !in missing) continue
            cleanStyles(section)
            section.select("script, style, form, button, input").remove()
            page.appendChild(section)
        }
    }

    /**
     * readability.js finds the byline while walking the page, but only in nodes that survive the unlikely-candidate
     * pass, so a byline inside a header or footer is missed. This looks for the first valid byline anywhere outside
     * comments.
     */
    private fun findBylineAnywhere(): String? {
        val body = doc.body() ?: return null
        for (el in body.allElements) {
            if (el === body) continue
            val matchString = el.className() + " " + el.id()
            if (!isValidByline(el, matchString)) continue
            if ((listOf(el) + el.parents()).any { COMMENTISH.containsMatchIn(it.className() + " " + it.id()) }) continue
            val name = el.select("[itemprop~=name]").firstOrNull { it !== el }
            return (name ?: el).text().trim().takeIf { it.isNotEmpty() }
        }
        return null
    }

    private fun isSingleImage(start: Element): Boolean {
        var node: Element? = start
        while (node != null) {
            if (node.normalName() == "img") return true
            if (node.childrenSize() != 1 || node.text().trim().isNotEmpty()) return false
            node = node.child(0)
        }
        return false
    }

    private fun removeScripts() {
        doc.select("script, noscript").remove()
    }

    // ---- metadata -------------------------------------------------------------------------------------------------

    private fun getJsonLd(): Metadata {
        val out = Metadata()
        for (script in doc.select("script[type=application/ld+json]")) {
            val content = script.data().replace(Regex("^\\s*<!\\[CDATA\\[|\\]\\]>\\s*$"), "")
            var parsed: Any? = LdJson.parse(content) ?: continue
            if (parsed is List<*>) {
                parsed = parsed.firstOrNull { it is Map<*, *> && typeMatches(it["@type"]) } ?: continue
            }
            if (parsed !is Map<*, *>) continue
            val context = parsed["@context"]
            val matches = (context is String && SCHEMA_ORG.matches(context)) ||
                (context is Map<*, *> && (context["@vocab"] as? String)?.let { SCHEMA_ORG.matches(it) } == true)
            if (!matches) continue
            if (parsed["@type"] == null && parsed["@graph"] is List<*>) {
                parsed = (parsed["@graph"] as List<*>).firstOrNull { it is Map<*, *> && typeMatches(it["@type"]) }
            }
            if (parsed !is Map<*, *> || !typeMatches(parsed["@type"])) continue

            val name = parsed["name"] as? String
            val headline = parsed["headline"] as? String
            if (name != null && headline != null && name != headline) {
                val title = getArticleTitle()
                val nameMatches = textSimilarity(name, title) > 0.75
                val headlineMatches = textSimilarity(headline, title) > 0.75
                out.title = if (headlineMatches && !nameMatches) headline else name
            } else if (name != null) {
                out.title = name.trim()
            } else if (headline != null) {
                out.title = headline.trim()
            }
            when (val author = parsed["author"]) {
                is Map<*, *> -> (author["name"] as? String)?.let { out.byline = it.trim() }
                is List<*> -> {
                    val names = author.mapNotNull { (it as? Map<*, *>)?.get("name") as? String }.map { it.trim() }
                    if ((author.firstOrNull() as? Map<*, *>)?.get("name") is String) out.byline = names.joinToString(", ")
                }
            }
            (parsed["description"] as? String)?.let { out.excerpt = it.trim() }
            ((parsed["publisher"] as? Map<*, *>)?.get("name") as? String)?.let { out.siteName = it.trim() }
            (parsed["datePublished"] as? String)?.let { out.publishedTime = it.trim() }
            break
        }
        return out
    }

    private fun typeMatches(type: Any?): Boolean = when (type) {
        is String -> JSON_LD_ARTICLE_TYPES.containsMatchIn(type)
        is List<*> -> JSON_LD_ARTICLE_TYPES.containsMatchIn(type.joinToString(","))
        else -> false
    }

    private fun getArticleMetadata(jsonLd: Metadata): Metadata {
        val values = HashMap<String, String>()
        for (element in doc.getElementsByTag("meta")) {
            val elementName = element.attr("name")
            val elementProperty = element.attr("property")
            val content = element.attr("content")
            if (content.isEmpty()) continue
            var matched = false
            if (elementProperty.isNotEmpty()) {
                val m = PROPERTY_PATTERN.find(elementProperty)
                if (m != null) {
                    matched = true
                    values[m.value.lowercase().replace(WHITESPACE, "")] = content.trim()
                }
            }
            if (!matched && elementName.isNotEmpty() && NAME_PATTERN.matches(elementName)) {
                values[elementName.lowercase().replace(WHITESPACE, "").replace('.', ':')] = content.trim()
            }
        }
        val md = Metadata()
        md.title = jsonLd.title ?: values["dc:title"] ?: values["dcterm:title"] ?: values["og:title"]
            ?: values["weibo:article:title"] ?: values["weibo:webpage:title"] ?: values["title"]
            ?: values["twitter:title"] ?: values["parsely-title"]
        if (md.title.isNullOrEmpty()) md.title = getArticleTitle()

        val articleAuthor = values["article:author"]?.takeIf { !Urls.isHttp(it) }
        md.byline = jsonLd.byline ?: values["dc:creator"] ?: values["dcterm:creator"] ?: values["author"]
            ?: values["parsely-author"] ?: articleAuthor
        md.excerpt = jsonLd.excerpt ?: values["dc:description"] ?: values["dcterm:description"]
            ?: values["og:description"] ?: values["weibo:article:description"] ?: values["weibo:webpage:description"]
            ?: values["description"] ?: values["twitter:description"]
        md.siteName = jsonLd.siteName ?: values["og:site_name"]
        md.publishedTime = jsonLd.publishedTime ?: values["article:published_time"] ?: values["parsely-pub-date"]

        md.title = md.title?.let(::unescape)
        md.byline = md.byline?.let(::unescape)
        md.excerpt = md.excerpt?.let(::unescape)
        md.siteName = md.siteName?.let(::unescape)
        md.publishedTime = md.publishedTime?.let(::unescape)
        return md
    }

    /** Meta values are sometimes escaped twice; jsoup already undid the first layer. */
    private fun unescape(s: String): String = if ('&' in s) Parser.unescapeEntities(s, false) else s

    // ---- the core: grabArticle ------------------------------------------------------------------------------------

    private fun flagIsActive(flag: Int) = (flags and flag) > 0
    private fun removeFlag(flag: Int) {
        flags = flags and flag.inv()
    }

    private fun grabArticle(): Element? {
        val page = doc.body() ?: return null
        val pageCacheHtml = page.html()

        while (true) {
            scores.clear()
            dataTables.clear()
            val stripUnlikelyCandidates = flagIsActive(FLAG_STRIP_UNLIKELYS)
            val elementsToScore = mutableListOf<Element>()
            var node: Element? = doc.firstElementChild() // <html>
            var shouldRemoveTitleHeader = true

            while (node != null) {
                val tag = node.normalName()
                val matchString = node.className() + " " + node.id()

                if (!isProbablyVisible(node)) {
                    node = removeAndGetNext(node)
                    continue
                }
                if (node.attr("aria-modal") == "true" && node.attr("role") == "dialog") {
                    node = removeAndGetNext(node)
                    continue
                }
                if (articleByline == null && metadata.byline.isNullOrEmpty() && isValidByline(node, matchString)) {
                    val end = getNextNode(node, true)
                    var next = getNextNode(node)
                    var itemPropName: Element? = null
                    while (next != null && next !== end) {
                        if (next.attr("itemprop").contains("name")) {
                            itemPropName = next
                            break
                        }
                        next = getNextNode(next)
                    }
                    articleByline = (itemPropName ?: node).text().trim()
                    node = removeAndGetNext(node)
                    continue
                }
                if (shouldRemoveTitleHeader && headerDuplicatesTitle(node)) {
                    shouldRemoveTitleHeader = false
                    node = removeAndGetNext(node)
                    continue
                }

                if (stripUnlikelyCandidates) {
                    val exempt = hasAncestorTag(node, "table") || hasAncestorTag(node, "code") ||
                        tag == "body" || tag == "a"
                    if (UNLIKELY_CANDIDATES.containsMatchIn(matchString) &&
                        !OK_MAYBE_ITS_A_CANDIDATE.containsMatchIn(matchString) && !exempt
                    ) {
                        node = removeAndGetNext(node)
                        continue
                    }
                    if (node.attr("role") in UNLIKELY_ROLES) {
                        node = removeAndGetNext(node)
                        continue
                    }
                    // Feeds: newsletter boxes, share bars, cookie banners and site navigation, which readability.js
                    // leaves to scoring, are removed with the other unlikely candidates.
                    if ((tag == "nav" || EXTRA_UNLIKELY.containsMatchIn(matchString)) &&
                        !OK_MAYBE_ITS_A_CANDIDATE.containsMatchIn(matchString) && !exempt
                    ) {
                        node = removeAndGetNext(node)
                        continue
                    }
                    // Feeds: small junk blocks (reading time, post meta, tags) go now, before a div of inline content
                    // turns into a bare paragraph and loses the class that gives it away.
                    if (JUNK_BLOCKS.containsMatchIn(matchString) && !OK_MAYBE_ITS_A_CANDIDATE.containsMatchIn(matchString) &&
                        !exempt && tag !in setOf("html", "article", "main") && innerText(node).length < DEFAULT_CHAR_THRESHOLD
                    ) {
                        node = removeAndGetNext(node)
                        continue
                    }
                }

                if (tag in setOf("div", "section", "header", "h1", "h2", "h3", "h4", "h5", "h6") &&
                    isElementWithoutContent(node)
                ) {
                    node = removeAndGetNext(node)
                    continue
                }

                if (tag in DEFAULT_TAGS_TO_SCORE) elementsToScore += node

                if (tag == "div") {
                    wrapPhrasingRuns(node)
                    if (hasSingleTagInsideElement(node, "p") && getLinkDensity(node) < 0.25) {
                        val newNode = node.child(0)
                        node.replaceWith(newNode)
                        node = newNode
                        elementsToScore += newNode
                    } else if (!hasChildBlockElement(node)) {
                        setNodeTag(node, "p")
                        elementsToScore += node
                    }
                }
                node = getNextNode(node)
            }

            // Score paragraphs and give their parents (and grandparents, less) a share.
            val candidates = mutableListOf<Element>()
            for (elementToScore in elementsToScore) {
                val parent = elementToScore.parent()
                if (parent == null || parent is Document) continue
                val innerText = innerText(elementToScore)
                if (innerText.length < 25) continue
                val ancestors = getNodeAncestors(elementToScore, 5)
                if (ancestors.isEmpty()) continue

                var contentScore = 1.0
                contentScore += innerText.split(COMMAS).size
                contentScore += min(floor(innerText.length / 100.0), 3.0)

                ancestors.forEachIndexed { level, ancestor ->
                    val ap = ancestor.parent()
                    if (ancestor is Document || ap == null || ap is Document) return@forEachIndexed
                    if (!scores.containsKey(ancestor)) {
                        initializeNode(ancestor)
                        candidates += ancestor
                    }
                    val divider = when (level) {
                        0 -> 1.0
                        1 -> 2.0
                        else -> level * 3.0
                    }
                    scores[ancestor] = scores.getValue(ancestor) + contentScore / divider
                }
            }

            val topCandidates = mutableListOf<Element>()
            for (candidate in candidates) {
                val candidateScore = scores.getValue(candidate) * (1 - getLinkDensity(candidate))
                scores[candidate] = candidateScore
                for (t in 0 until nbTopCandidates) {
                    val aTop = topCandidates.getOrNull(t)
                    if (aTop == null || candidateScore > scores.getValue(aTop)) {
                        topCandidates.add(t, candidate)
                        if (topCandidates.size > nbTopCandidates) topCandidates.removeAt(topCandidates.size - 1)
                        break
                    }
                }
            }

            var topCandidate: Element? = topCandidates.firstOrNull()
            var neededToCreateTopCandidate = false
            var parentOfTopCandidate: Element?

            if (topCandidate == null || topCandidate.normalName() == "body") {
                topCandidate = Element("div")
                neededToCreateTopCandidate = true
                for (child in page.childNodes().toList()) topCandidate.appendChild(child)
                page.appendChild(topCandidate)
                initializeNode(topCandidate)
            } else {
                val alternativeCandidateAncestors = mutableListOf<List<Element>>()
                for (i in 1 until topCandidates.size) {
                    if (scores.getValue(topCandidates[i]) / scores.getValue(topCandidate) >= 0.75) {
                        alternativeCandidateAncestors += getNodeAncestors(topCandidates[i], 0)
                    }
                }
                val minimumTopCandidates = 3
                if (alternativeCandidateAncestors.size >= minimumTopCandidates) {
                    parentOfTopCandidate = topCandidate.parent()
                    while (parentOfTopCandidate != null && parentOfTopCandidate !is Document &&
                        parentOfTopCandidate.normalName() != "body"
                    ) {
                        var lists = 0
                        var ai = 0
                        while (ai < alternativeCandidateAncestors.size && lists < minimumTopCandidates) {
                            if (alternativeCandidateAncestors[ai].any { it === parentOfTopCandidate }) lists++
                            ai++
                        }
                        if (lists >= minimumTopCandidates) {
                            topCandidate = parentOfTopCandidate
                            break
                        }
                        parentOfTopCandidate = parentOfTopCandidate.parent()
                    }
                }
                if (!scores.containsKey(topCandidate!!)) initializeNode(topCandidate)

                // Climb while the parents' scores keep rising: more of the article may live up there.
                parentOfTopCandidate = topCandidate.parent()
                var lastScore = scores.getValue(topCandidate)
                val scoreThreshold = lastScore / 3
                while (parentOfTopCandidate != null && parentOfTopCandidate !is Document &&
                    parentOfTopCandidate.normalName() != "body"
                ) {
                    val parentScore = scores[parentOfTopCandidate]
                    if (parentScore == null) {
                        parentOfTopCandidate = parentOfTopCandidate.parent()
                        continue
                    }
                    if (parentScore < scoreThreshold) break
                    if (parentScore > lastScore) {
                        topCandidate = parentOfTopCandidate
                        break
                    }
                    lastScore = parentScore
                    parentOfTopCandidate = parentOfTopCandidate.parent()
                }

                // An only child: use the parent, so sibling joining can see its neighbours.
                parentOfTopCandidate = topCandidate!!.parent()
                while (parentOfTopCandidate != null && parentOfTopCandidate !is Document &&
                    parentOfTopCandidate.normalName() != "body" && parentOfTopCandidate.childrenSize() == 1
                ) {
                    topCandidate = parentOfTopCandidate
                    parentOfTopCandidate = topCandidate.parent()
                }
                if (!scores.containsKey(topCandidate!!)) initializeNode(topCandidate)
            }
            val top = topCandidate!!

            // Join siblings that look like part of the article (preambles, content split by ads).
            val articleContent = Element("div")
            val topScore = scores.getValue(top)
            val siblingScoreThreshold = max(10.0, topScore * 0.2)
            parentOfTopCandidate = top.parent()!!
            var s = 0
            while (s < parentOfTopCandidate.childrenSize()) {
                val sibling = parentOfTopCandidate.child(s)
                var append = false
                if (sibling === top) {
                    append = true
                } else {
                    var contentBonus = 0.0
                    if (sibling.className() == top.className() && top.className() != "") contentBonus += topScore * 0.2
                    val siblingScore = scores[sibling]
                    if (siblingScore != null && siblingScore + contentBonus >= siblingScoreThreshold) {
                        append = true
                    } else if (isLoneFigure(sibling)) {
                        append = true // Feeds: a lead picture beside the article body belongs to it
                    } else if (sibling.normalName() == "p") {
                        val linkDensity = getLinkDensity(sibling)
                        val nodeContent = innerText(sibling)
                        val nodeLength = nodeContent.length
                        if (nodeLength > 80 && linkDensity < 0.25) {
                            append = true
                        } else if (nodeLength in 1..79 && linkDensity == 0.0 && SENTENCE_END.containsMatchIn(nodeContent)) {
                            append = true
                        }
                    }
                }
                if (append) {
                    if (sibling.normalName() !in ALTER_TO_DIV_EXCEPTIONS) setNodeTag(sibling, "div")
                    articleContent.appendChild(sibling) // moves it: stay on the same index
                } else {
                    s++
                }
            }

            prepArticle(articleContent)

            if (neededToCreateTopCandidate) {
                top.id("readability-page-1")
                top.attr("class", "page")
            } else {
                val div = Element("div").id("readability-page-1").attr("class", "page")
                for (child in articleContent.childNodes().toList()) div.appendChild(child)
                articleContent.appendChild(div)
            }

            val textLength = innerText(articleContent).length
            if (textLength >= charThreshold) return articleContent

            page.html(pageCacheHtml)
            attempts += articleContent to textLength
            when {
                flagIsActive(FLAG_STRIP_UNLIKELYS) -> removeFlag(FLAG_STRIP_UNLIKELYS)
                flagIsActive(FLAG_WEIGHT_CLASSES) -> removeFlag(FLAG_WEIGHT_CLASSES)
                flagIsActive(FLAG_CLEAN_CONDITIONALLY) -> removeFlag(FLAG_CLEAN_CONDITIONALLY)
                else -> {
                    val best = attempts.maxByOrNull { it.second } ?: return null
                    if (best.second == 0) return null
                    return best.first
                }
            }
        }
    }

    /** A figure (or a wrapper holding just one) with a picture, a short caption and no text links. */
    private fun isLoneFigure(el: Element): Boolean {
        val figure = if (el.normalName() == "figure") el else el.children().singleOrNull()?.takeIf { it.normalName() == "figure" } ?: return false
        if (descendants(figure, "img", "picture").isEmpty()) return false
        if (figure.text().length > 300) return false
        return descendants(figure, "a").all { it.text().isBlank() }
    }

    /** Puts runs of phrasing content directly inside a div into paragraphs. */
    private fun wrapPhrasingRuns(div: Element) {
        var childNode: Node? = div.childNodes().firstOrNull()
        while (childNode != null) {
            var nextSibling: Node? = childNode.nextSibling()
            if (isPhrasingContent(childNode)) {
                val fragment = mutableListOf<Node>()
                var c: Node? = childNode
                do {
                    nextSibling = c!!.nextSibling()
                    fragment += c
                    c = nextSibling
                } while (c != null && isPhrasingContent(c))
                fragment.forEach { it.remove() }
                while (fragment.isNotEmpty() && isWhitespace(fragment.first())) fragment.removeAt(0)
                while (fragment.isNotEmpty() && isWhitespace(fragment.last())) fragment.removeAt(fragment.size - 1)
                if (fragment.isNotEmpty()) {
                    val p = Element("p")
                    fragment.forEach { p.appendChild(it) }
                    if (nextSibling != null) nextSibling.before(p) else div.appendChild(p)
                }
            }
            childNode = nextSibling
        }
    }

    private fun initializeNode(node: Element) {
        var score = when (node.normalName()) {
            "div" -> 5.0
            "pre", "td", "blockquote" -> 3.0
            "address", "ol", "ul", "dl", "dd", "dt", "li", "form" -> -3.0
            "h1", "h2", "h3", "h4", "h5", "h6", "th" -> -5.0
            else -> 0.0
        }
        score += getClassWeight(node)
        scores[node] = score
    }

    private fun removeAndGetNext(node: Element): Element? {
        val next = getNextNode(node, true)
        node.remove()
        return next
    }

    /** Depth-first walk over elements; with [ignoreSelfAndKids] the next element after this subtree. */
    private fun getNextNode(node: Element, ignoreSelfAndKids: Boolean = false): Element? {
        if (!ignoreSelfAndKids) node.firstElementChild()?.let { return it }
        node.nextElementSibling()?.let { return it }
        var n: Element? = node
        do {
            n = n!!.parent()
        } while (n != null && n.nextElementSibling() == null)
        return n?.nextElementSibling()
    }

    /** 1 = the same words, 0 = nothing in common (how much of [textB] is new compared with [textA]). */
    private fun textSimilarity(textA: String, textB: String): Double {
        val tokensA = textA.lowercase().split(TOKENIZE).filter { it.isNotEmpty() }
        val tokensB = textB.lowercase().split(TOKENIZE).filter { it.isNotEmpty() }
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0
        val uniqB = tokensB.filter { it !in tokensA }
        val distanceB = uniqB.joinToString(" ").length.toDouble() / tokensB.joinToString(" ").length
        return 1 - distanceB
    }

    private fun isValidByline(node: Element, matchString: String): Boolean {
        val length = node.text().trim().length
        return (node.attr("rel") == "author" || node.attr("itemprop").contains("author") ||
            BYLINE.containsMatchIn(matchString)) && length in 1..99
    }

    /** Parents of [node], nearest first, up to [maxDepth] (0 = all), including the document itself. */
    private fun getNodeAncestors(node: Element, maxDepth: Int): List<Element> {
        val out = mutableListOf<Element>()
        var n = node
        var i = 0
        while (true) {
            val p = n.parent() ?: break
            out += p
            if (maxDepth > 0 && ++i == maxDepth) break
            n = p
        }
        return out
    }

    // ---- prepArticle ----------------------------------------------------------------------------------------------

    private fun prepArticle(articleContent: Element) {
        cleanStyles(articleContent)
        markDataTables(articleContent)
        fixLazyImages(articleContent)

        cleanConditionally(articleContent, "form")
        cleanConditionally(articleContent, "fieldset")
        clean(articleContent, "object")
        clean(articleContent, "embed")
        clean(articleContent, "footer")
        clean(articleContent, "link")
        clean(articleContent, "aside")

        // Small blocks named like share bars go; the top candidates themselves stay.
        // Feeds: newsletter, subscribe, related and comment blocks are treated the same way.
        for (topCandidate in articleContent.children().toList()) {
            cleanMatchedNodes(topCandidate) { node, matchString ->
                (SHARE_ELEMENTS.containsMatchIn(matchString) || JUNK_BLOCKS.containsMatchIn(matchString)) &&
                    node.text().length < DEFAULT_CHAR_THRESHOLD
            }
        }

        clean(articleContent, "iframe")
        clean(articleContent, "input")
        clean(articleContent, "textarea")
        clean(articleContent, "select")
        clean(articleContent, "button")
        cleanHeaders(articleContent)

        cleanConditionally(articleContent, "table")
        cleanConditionally(articleContent, "ul")
        cleanConditionally(articleContent, "div")

        for (h1 in descendants(articleContent, "h1")) setNodeTag(h1, "h2")

        for (p in descendants(articleContent, "p").asReversed()) {
            val contentElements = descendants(p, "img", "embed", "object", "iframe").size
            if (contentElements == 0 && p.text().isEmpty()) p.remove()
        }

        // Feeds: leftover ad labels and loading placeholders that were paragraphs, not divs.
        for (el in descendants(articleContent, "p", "span", "div", "aside").asReversed()) {
            val t = innerText(el)
            if (t.isNotEmpty() && (AD_WORDS.matches(t) || LOADING_WORDS.matches(t)) && descendants(el, "img").isEmpty()) el.remove()
        }

        for (br in descendants(articleContent, "br")) {
            val next = nextNonWhitespace(br.nextSibling())
            if (next is Element && next.normalName() == "p") br.remove()
        }

        // Single-cell tables become their content.
        for (table in descendants(articleContent, "table")) {
            if (table.parent() == null) continue
            val tbody = if (hasSingleTagInsideElement(table, "tbody")) table.child(0) else table
            if (hasSingleTagInsideElement(tbody, "tr")) {
                val row = tbody.child(0)
                if (hasSingleTagInsideElement(row, "td")) {
                    val cell = row.child(0)
                    setNodeTag(cell, if (cell.childNodes().all { isPhrasingContent(it) }) "p" else "div")
                    table.replaceWith(cell)
                }
            }
        }
    }

    private fun cleanStyles(e: Element) {
        if (e.normalName() == "svg") return
        for (a in PRESENTATIONAL_ATTRIBUTES) e.removeAttr(a)
        if (e.normalName() in DEPRECATED_SIZE_ATTRIBUTE_ELEMS) {
            e.removeAttr("width")
            e.removeAttr("height")
        }
        for (child in e.children()) cleanStyles(child)
    }

    private fun getLinkDensity(element: Element): Double {
        val textLength = innerText(element).length
        if (textLength == 0) return 0.0
        var linkLength = 0.0
        for (link in descendants(element, "a")) {
            val href = link.attr("href")
            val coefficient = if (href.isNotEmpty() && HASH_URL.matches(href)) 0.3 else 1.0
            linkLength += innerText(link).length * coefficient
        }
        return linkLength / textLength
    }

    private fun getClassWeight(e: Element): Int {
        if (!flagIsActive(FLAG_WEIGHT_CLASSES)) return 0
        var weight = 0
        val className = e.className()
        if (className.isNotEmpty()) {
            if (NEGATIVE.containsMatchIn(className)) weight -= 25
            if (POSITIVE.containsMatchIn(className)) weight += 25
        }
        val id = e.id()
        if (id.isNotEmpty()) {
            if (NEGATIVE.containsMatchIn(id)) weight -= 25
            if (POSITIVE.containsMatchIn(id)) weight += 25
        }
        return weight
    }

    /** Removes every [tag] under [e], except embeds of the known video sites. */
    private fun clean(e: Element, tag: String) {
        val isEmbed = tag in setOf("object", "embed", "iframe")
        for (element in descendants(e, tag).asReversed()) {
            if (isEmbed && element.attributes().any { VIDEOS.containsMatchIn(it.value) }) continue
            element.remove()
        }
    }

    private fun hasAncestorTag(node: Element, tagName: String, maxDepth: Int = 3, filter: ((Element) -> Boolean)? = null): Boolean {
        var depth = 0
        var n = node
        while (true) {
            val p = n.parent() ?: return false
            if (maxDepth > 0 && depth > maxDepth) return false
            if (p.normalName() == tagName && (filter == null || filter(p))) return true
            n = p
            depth++
        }
    }

    private fun getRowAndColumnCount(table: Element): Pair<Int, Int> {
        var rows = 0
        var columns = 0
        for (tr in table.getElementsByTag("tr")) {
            rows += tr.attr("rowspan").toIntOrNull()?.takeIf { it > 0 } ?: 1
            var inRow = 0
            for (td in tr.getElementsByTag("td")) inRow += td.attr("colspan").toIntOrNull()?.takeIf { it > 0 } ?: 1
            columns = max(columns, inRow)
        }
        return rows to columns
    }

    /** Data tables (as opposed to layout tables) are kept whole by the conditional cleaning. */
    private fun markDataTables(root: Element) {
        for (table in descendants(root, "table")) {
            if (table.attr("role") == "presentation") {
                dataTables[table] = false
                continue
            }
            if (table.attr("datatable") == "0") {
                dataTables[table] = false
                continue
            }
            if (table.attr("summary").isNotEmpty()) {
                dataTables[table] = true
                continue
            }
            val caption = descendants(table, "caption").firstOrNull()
            if (caption != null && caption.childNodeSize() > 0) {
                dataTables[table] = true
                continue
            }
            if (descendants(table, "col", "colgroup", "tfoot", "thead", "th").isNotEmpty()) {
                dataTables[table] = true
                continue
            }
            if (descendants(table, "table").isNotEmpty()) {
                dataTables[table] = false
                continue
            }
            val (rows, columns) = getRowAndColumnCount(table)
            if (columns == 1 || rows == 1) {
                dataTables[table] = false
                continue
            }
            if (rows >= 10 || columns > 4) {
                dataTables[table] = true
                continue
            }
            dataTables[table] = rows * columns > 10
        }
    }

    /** Lazy-loaded pictures: copies data-src style attributes into src / srcset so they load without scripts. */
    private fun fixLazyImages(root: Element) {
        for (elem in descendants(root, "img", "picture", "figure")) {
            val tag = elem.normalName()
            val src = if (tag == "img") elem.attr("src") else ""
            if (src.isNotEmpty()) {
                val parts = B64_DATA_URL.find(src)
                if (parts != null) {
                    if (parts.groupValues[1] == "image/svg+xml") continue
                    val srcCouldBeRemoved = elem.attributes().any { it.key != "src" && IMAGE_EXT.containsMatchIn(it.value) }
                    if (srcCouldBeRemoved && src.length - parts.value.length < 133) elem.removeAttr("src")
                }
            }
            val srcNow = if (tag == "img") elem.attr("src") else ""
            val srcset = if (tag == "img") elem.attr("srcset") else ""
            if ((srcNow.isNotEmpty() || (srcset.isNotEmpty() && srcset != "null")) &&
                !elem.className().lowercase().contains("lazy")
            ) {
                continue
            }
            for (attr in elem.attributes().asList()) {
                if (attr.key == "src" || attr.key == "srcset" || attr.key == "alt") continue
                val copyTo = when {
                    LAZY_SRCSET_VALUE.containsMatchIn(attr.value) -> "srcset"
                    LAZY_SRC_VALUE.containsMatchIn(attr.value) -> "src"
                    else -> null
                } ?: continue
                if (tag == "img" || tag == "picture") {
                    elem.attr(copyTo, attr.value)
                } else if (tag == "figure" && descendants(elem, "img", "picture").isEmpty()) {
                    elem.appendChild(Element("img").attr(copyTo, attr.value))
                }
            }
        }
    }

    private fun getTextDensity(e: Element, tags: Collection<String>): Double {
        val textLength = innerText(e).length
        if (textLength == 0) return 0.0
        val childrenLength = descendants(e, *tags.toTypedArray()).sumOf { innerText(it).length }
        return childrenLength.toDouble() / textLength
    }

    /** Removes [tag] elements under [e] that look like clutter (link-heavy, image-heavy, form-like, empty). */
    private fun cleanConditionally(e: Element, tag: String) {
        if (!flagIsActive(FLAG_CLEAN_CONDITIONALLY)) return
        for (node in descendants(e, tag).asReversed()) {
            if (node.parent() == null) continue
            if (shouldCleanConditionally(node, tag)) node.remove()
        }
    }

    private fun shouldCleanConditionally(node: Element, tag: String): Boolean {
        val isDataTable = { t: Element -> dataTables[t] == true }
        var isList = tag == "ul" || tag == "ol"
        if (!isList) {
            val listLength = descendants(node, "ul", "ol").sumOf { innerText(it).length }
            isList = listLength.toDouble() / innerText(node).length > 0.9
        }
        if (tag == "table" && isDataTable(node)) return false
        if (hasAncestorTag(node, "table", -1, isDataTable)) return false
        if (hasAncestorTag(node, "code")) return false
        if (descendants(node, "table").any { dataTables[it] == true }) return false

        val weight = getClassWeight(node)
        if (weight < 0) return true

        if (innerText(node).count { it == ',' } >= 10) return false

        val p = descendants(node, "p").size
        val img = descendants(node, "img").size
        val li = descendants(node, "li").size - 100
        val input = descendants(node, "input").size
        val headingDensity = getTextDensity(node, listOf("h1", "h2", "h3", "h4", "h5", "h6"))

        var embedCount = 0
        for (embed in descendants(node, "object", "embed", "iframe")) {
            if (embed.attributes().any { VIDEOS.containsMatchIn(it.value) }) return false
            embedCount++
        }

        val innerText = innerText(node)
        if (AD_WORDS.matches(innerText) || LOADING_WORDS.matches(innerText)) return true

        val contentLength = innerText.length
        val linkDensity = getLinkDensity(node)
        val textDensity = getTextDensity(node, TEXTISH_TAGS)
        val isFigureChild = hasAncestorTag(node, "figure")

        val haveToRemove =
            (!isFigureChild && img > 1 && p.toDouble() / img < 0.5) ||
                (!isList && li > p) ||
                (input > p / 3) ||
                (!isList && !isFigureChild && headingDensity < 0.9 && contentLength < 25 && (img == 0 || img > 2) && linkDensity > 0) ||
                (!isList && weight < 25 && linkDensity > 0.2) ||
                (weight >= 25 && linkDensity > 0.5) ||
                ((embedCount == 1 && contentLength < 75) || embedCount > 1) ||
                (img == 0 && textDensity == 0.0)

        // Simple lists of pictures stay.
        if (isList && haveToRemove) {
            if (node.children().any { it.childrenSize() > 1 }) return true
            if (img == descendants(node, "li").size) return false
        }
        return haveToRemove
    }

    private fun cleanMatchedNodes(e: Element, filter: (Element, String) -> Boolean) {
        val end = getNextNode(e, true)
        var next = getNextNode(e)
        while (next != null && next !== end) {
            next = if (filter(next, next.className() + " " + next.id())) removeAndGetNext(next) else getNextNode(next)
        }
    }

    private fun cleanHeaders(e: Element) {
        for (h in descendants(e, "h1", "h2")) if (getClassWeight(h) < 0) h.remove()
    }

    private fun headerDuplicatesTitle(node: Element): Boolean {
        if (node.normalName() != "h1" && node.normalName() != "h2") return false
        return textSimilarity(articleTitle, node.text()) > 0.75
    }

    private fun isProbablyVisible(node: Element): Boolean {
        val style = node.attr("style")
        return !DISPLAY_NONE.containsMatchIn(style) && !VISIBILITY_HIDDEN.containsMatchIn(style) &&
            !node.hasAttr("hidden") &&
            (node.attr("aria-hidden") != "true" || node.className().contains("fallback-image"))
    }

    // ---- small helpers --------------------------------------------------------------------------------------------

    private fun hasSingleTagInsideElement(element: Element, tag: String): Boolean {
        if (element.childrenSize() != 1 || element.child(0).normalName() != tag) return false
        return element.textNodes().none { HAS_CONTENT.containsMatchIn(it.wholeText) }
    }

    private fun isElementWithoutContent(node: Element): Boolean =
        node.text().trim().isEmpty() &&
            (node.childrenSize() == 0 || node.childrenSize() == descendants(node, "br", "hr").size)

    private fun hasChildBlockElement(element: Element): Boolean =
        element.children().any { it.normalName() in DIV_TO_P_ELEMS || hasChildBlockElement(it) }

    private fun isPhrasingContent(node: Node): Boolean = node is TextNode ||
        (node is Element && (node.normalName() in PHRASING_ELEMS ||
            (node.normalName() in setOf("a", "del", "ins") && node.childNodes().all { isPhrasingContent(it) })))

    private fun isWhitespace(node: Node): Boolean =
        (node is TextNode && node.wholeText.trim().isEmpty()) || (node is Element && node.normalName() == "br")

    /** readability.js _getInnerText: the text, trimmed, runs of whitespace as one space. */
    private fun innerText(e: Element): String = e.text().trim().replace(NORMALIZE, " ")

    /** Elements under [e] with one of [tags], in document order, never [e] itself (like getElementsByTagName). */
    private fun descendants(e: Element, vararg tags: String): List<Element> =
        e.select(tags.joinToString(",")).filter { it !== e }

    companion object {
        const val FLAG_STRIP_UNLIKELYS = 0x1
        const val FLAG_WEIGHT_CLASSES = 0x2
        const val FLAG_CLEAN_CONDITIONALLY = 0x4
        const val DEFAULT_N_TOP_CANDIDATES = 5
        const val DEFAULT_CHAR_THRESHOLD = 500

        private val I = setOf(RegexOption.IGNORE_CASE)
        val DEFAULT_TAGS_TO_SCORE = setOf("section", "h2", "h3", "h4", "h5", "h6", "p", "td", "pre")

        val UNLIKELY_CANDIDATES = Regex(
            "-ad-|ai2html|banner|breadcrumbs|combx|comment|community|cover-wrap|disqus|extra|footer|gdpr|header|" +
                "legends|menu|related|remark|replies|rss|shoutbox|sidebar|skyscraper|social|sponsor|supplemental|" +
                "ad-break|agegate|pagination|pager|popup|yom-remote", I,
        )
        val OK_MAYBE_ITS_A_CANDIDATE = Regex("and|article|body|column|content|main|mathjax|shadow", I)
        val POSITIVE = Regex("article|body|content|entry|hentry|h-entry|main|page|pagination|post|text|blog|story", I)
        val NEGATIVE = Regex(
            "-ad-|hidden|^hid$| hid$| hid |^hid |banner|combx|comment|com-|contact|footer|gdpr|masthead|media|meta|" +
                "outbrain|promo|related|scroll|share|shoutbox|sidebar|skyscraper|sponsor|shopping|tags|widget", I,
        )
        val BYLINE = Regex("byline|author|dateline|writtenby|p-author", I)
        val NORMALIZE = Regex("\\s{2,}")
        val VIDEOS = Regex(
            "//(www\\.)?((dailymotion|youtube|youtube-nocookie|player\\.vimeo|v\\.qq|bilibili|live.bilibili)\\.com|" +
                "(archive|upload\\.wikimedia)\\.org|player\\.twitch\\.tv)", I,
        )
        val SHARE_ELEMENTS = Regex("(\\b|_)(share|sharedaddy)(\\b|_)", I)
        val TOKENIZE = Regex("\\W+")
        val HAS_CONTENT = Regex("\\S$")
        val HASH_URL = Regex("^#.+")
        val SRCSET_URL = Regex("(\\S+)(\\s+[\\d.]+[xw])?(\\s*(?:,|$))")
        val B64_DATA_URL = Regex("^data:\\s*([^\\s;,]+)\\s*;\\s*base64\\s*,", I)
        val COMMAS = Regex("[,\u060C\uFE50\uFE10\uFE11\u2E41\u2E34\u2E32\uFF0C]")
        val JSON_LD_ARTICLE_TYPES = Regex(
            "^Article|AdvertiserContentArticle|NewsArticle|AnalysisNewsArticle|AskPublicNewsArticle|" +
                "BackgroundNewsArticle|OpinionNewsArticle|ReportageNewsArticle|ReviewNewsArticle|Report|" +
                "SatiricalArticle|ScholarlyArticle|MedicalScholarlyArticle|SocialMediaPosting|BlogPosting|" +
                "LiveBlogPosting|DiscussionForumPosting|TechArticle|APIReference$",
        )
        val AD_WORDS = Regex(
            "^(ad(vertising|vertisement)?|pub(licit\u00E9)?|werb(ung)?|\u5E7F\u544A|\u0420\u0435\u043A\u043B\u0430\u043C\u0430|Anuncio)$",
            setOf(RegexOption.IGNORE_CASE),
        )
        val LOADING_WORDS = Regex(
            "^((loading|\u6B63\u5728\u52A0\u8F7D|\u0417\u0430\u0433\u0440\u0443\u0437\u043A\u0430|chargement|cargando)(\u2026|\\.\\.\\.)?)$",
            setOf(RegexOption.IGNORE_CASE),
        )
        val SCHEMA_ORG = Regex("^https?://schema\\.org/?$")
        val PROPERTY_PATTERN = Regex(
            "\\s*(article|dc|dcterm|og|twitter)\\s*:\\s*(author|creator|description|published_time|title|site_name)\\s*", I,
        )
        val NAME_PATTERN = Regex(
            "^\\s*(?:(dc|dcterm|og|twitter|parsely|weibo:(article|webpage))\\s*[-.:]\\s*)?" +
                "(author|creator|pub-date|description|title|site_name)\\s*$", I,
        )
        val IMAGE_EXT = Regex("\\.(jpg|jpeg|png|webp)", I)
        val LAZY_SRCSET_VALUE = Regex("\\.(jpg|jpeg|png|webp)\\s+\\d")
        val LAZY_SRC_VALUE = Regex("^\\s*\\S+\\.(jpg|jpeg|png|webp)\\S*\\s*$")
        val SENTENCE_END = Regex("\\.( |$)")
        val WHITESPACE = Regex("\\s+")
        val DISPLAY_NONE = Regex("display\\s*:\\s*none", I)
        val VISIBILITY_HIDDEN = Regex("visibility\\s*:\\s*hidden", I)

        /**
         * The separators readability.js looks for in a page title, as the body of a regex character class: bar, hyphen,
         * en and em dash (by code point), backslash, slash, greater-than and the right guillemet.
         */
        val TITLE_SEPARATORS = "\\|\\-" + Char(0x2013) + Char(0x2014) + "\\\\/>" + Char(0xBB)

        val UNLIKELY_ROLES = setOf("menu", "menubar", "complementary", "navigation", "alert", "alertdialog", "dialog")
        val DIV_TO_P_ELEMS = setOf("blockquote", "dl", "div", "img", "ol", "p", "pre", "table", "ul")
        /** Feeds: figure added, so a joined lead picture keeps its caption pairing. */
        val ALTER_TO_DIV_EXCEPTIONS = setOf("div", "article", "section", "p", "ol", "ul", "figure")
        val PRESENTATIONAL_ATTRIBUTES = listOf(
            "align", "background", "bgcolor", "border", "cellpadding", "cellspacing", "frame", "hspace", "rules",
            "style", "valign", "vspace",
        )
        val DEPRECATED_SIZE_ATTRIBUTE_ELEMS = setOf("table", "th", "td", "hr", "pre")
        val PHRASING_ELEMS = setOf(
            "abbr", "audio", "b", "bdo", "br", "button", "cite", "code", "data", "datalist", "dfn", "em", "embed", "i",
            "img", "input", "kbd", "label", "mark", "math", "meter", "noscript", "object", "output", "progress", "q",
            "ruby", "samp", "script", "select", "small", "span", "strong", "sub", "sup", "textarea", "time", "var",
            "wbr",
        )
        val TEXTISH_TAGS = listOf("span", "li", "td") + DIV_TO_P_ELEMS
        val CLASSES_TO_PRESERVE = setOf("page")

        // Feeds additions.
        /** Boxes readability.js leaves to scoring: newsletter sign-ups, share bars, cookie notices, more-stories rails. */
        val EXTRA_UNLIKELY = Regex(
            "newsletter-?(signup|sign-up|form|box|cta|promo|widget|block|banner|subscribe)|" +
                "(^|[\\s_-])(subscribe|subscription|signup|sign-up|share|sharing|ad|ads|advert|advertisement|adslot|" +
                "ad-slot|ad-container|ad-wrapper)([\\s_-]|$)|cookie|consent|recirc|more-stories|trending|outbrain|" +
                "taboola|paywall|promo-box|read-next|up-next", I,
        )
        /** Small blocks inside the article removed at the end, like readability.js does for share bars. */
        val JUNK_BLOCKS = Regex(
            "newsletter-?(signup|sign-up|form|box|cta|promo|widget|block|banner|subscribe)|subscribe|subscription|" +
                "signup|sign-up|related|recommend|comment|promo|social|follow-us|read-next|more-stories|author-bio|" +
                "tags|categories|breadcrumb|reading-time|read-time|readtime|post-meta|entry-meta|article-meta", I,
        )

        /** Footnote and endnote sections (kept when the article links into them). */
        const val FOOTNOTE_SECTIONS =
            ".footnotes, #footnotes, [role=doc-endnotes], .footnote-list, .endnotes, #endnotes, .footnotes-list"

        val COMMENTISH = Regex("comment|respond|reply|replies|discussion", I)
    }
}
