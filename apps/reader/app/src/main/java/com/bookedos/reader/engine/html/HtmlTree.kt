// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.html

/**
 * The element tree and the rules that build it from tokens, after the HTML Living Standard's tree construction
 * section (13.2.6, the "in head" and "in body" insertion modes) reduced to the recoveries that matter in books: a
 * head ends where body content starts, a paragraph closes when a block starts, a list item closes at the next one,
 * table cells and rows close at the next one, a stray end tag is ignored, void elements never take children, and
 * everything still open at the end simply ends. No foster parenting and no adoption agency: books are XHTML far
 * more often than tag soup.
 */
sealed class Node {
    var parent: Element? = null
        internal set
}

class Text internal constructor(text: String) : Node() {
    var text: String = text
        internal set
}

class Element internal constructor(val name: String, val attrs: Map<String, String>) : Node() {
    private val kids = ArrayList<Node>()
    val children: List<Node> get() = kids

    /** The name after any namespace prefix: `navpoint` for `ncx:navPoint`. Names are lower-cased by the tokenizer. */
    val local: String = name.substringAfterLast(':')

    fun attr(name: String): String? = attrs[name]
    val id: String? get() = attrs["id"]?.trim()?.takeIf { it.isNotEmpty() }

    /** Where a `#fragment` link may land on this element: its id, or for an `a` without one its `name`, as older books write it. */
    val anchor: String? get() = id ?: (if (name == "a") attrs["name"]?.trim()?.takeIf { it.isNotEmpty() } else null)

    val classes: Set<String> get() = attrs["class"]?.split(' ', '\t', '\n', '\r')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    internal fun add(node: Node) { node.parent = this; kids.add(node) }

    val elements: List<Element> get() = kids.filterIsInstance<Element>()

    /** The first descendant (depth first) whose name, or local name when [name] has no prefix, is [name]. */
    fun first(name: String): Element? {
        for (child in kids) if (child is Element) {
            if (child.named(name)) return child
            child.first(name)?.let { return it }
        }
        return null
    }

    fun all(name: String): List<Element> = ArrayList<Element>().also { collect(name, it) }

    private fun collect(name: String, into: MutableList<Element>) {
        for (child in kids) if (child is Element) { if (child.named(name)) into.add(child); child.collect(name, into) }
    }

    fun named(name: String): Boolean = this.name == name || (name.indexOf(':') < 0 && local == name)

    /** All text under this element with whitespace runs folded to one space, as a label or title wants it. */
    fun text(): String {
        val sb = StringBuilder()
        gather(sb)
        return sb.toString().split(' ', '\t', '\n', '\r', '\u000C').filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun gather(sb: StringBuilder) {
        for (child in kids) when (child) {
            is Text -> sb.append(child.text)
            is Element -> if (child.name == "br") sb.append(' ') else if (child.name != "script" && child.name != "style") child.gather(sb)
        }
    }
}

internal class TreeBuilder : HtmlTokenizer.Sink {
    val root = Element("#root", emptyMap())
    private val open = ArrayList<Element>().apply { add(root) }
    private var brJustOpened = false   // the last token was a `<br>` start tag, so a `</br>` right after it is its XHTML end tag

    fun build(text: String): Element {
        HtmlTokenizer(text, this).run()
        return root
    }

    override fun start(name: String, attrs: Map<String, String>, selfClosing: Boolean) {
        brJustOpened = name == "br" && !selfClosing
        if (name !in IN_HEAD) leaveHead()
        if (name in CLOSES_P) closeParagraph()
        when {
            name == "li" -> closeItem(setOf("li"))
            name == "dd" || name == "dt" -> closeItem(setOf("dd", "dt"))
            name == "tr" -> closeUpTo(setOf("tr"), setOf("table", "thead", "tbody", "tfoot"))
            name == "td" || name == "th" -> closeUpTo(setOf("td", "th"), setOf("tr", "table"))
            name == "thead" || name == "tbody" || name == "tfoot" -> closeUpTo(setOf("thead", "tbody", "tfoot"), setOf("table"))
            name == "option" -> closeUpTo(setOf("option"), setOf("select"))
            name == "a" -> closeUpTo(setOf("a"), BLOCKS)
            name in HEADINGS -> if (open.last().name in HEADINGS) open.removeAt(open.size - 1)
            name == "html" || name == "body" || name == "head" -> if (open.any { it.name == name } || (name == "head" && open.any { it.name == "body" })) return
        }
        val element = Element(name, attrs)
        open.last().add(element)
        if (!selfClosing && name !in VOID) open.add(element)
    }

    override fun end(name: String) {
        if (name == "br") {
            // a lone `</br>` means a line break to browsers; right after `<br>` it only closes that element, as XHTML writes it
            if (!brJustOpened) start("br", emptyMap(), true)
            brJustOpened = false
            return
        }
        brJustOpened = false
        if (name == "body" || name == "html" || name == "#root") return   // late content still belongs to the body
        // the end tag of any heading level closes whichever heading is open (the standard's "in body" rule for h1 to h6)
        val names = if (name in HEADINGS) HEADINGS else setOf(name)
        var at = open.size - 1
        while (at > 0 && open[at].name !in names) at--
        if (at == 0) return                                               // nothing open by that name: a stray end tag
        if (name in INLINE) for (above in at + 1 until open.size) if (open[above].name in BLOCKS) return
        while (open.size > at) open.removeAt(open.size - 1)
    }

    override fun text(text: String) {
        brJustOpened = false
        if (open.last().name == "head" && text.any { it !in SPACES }) leaveHead()
        val into = open.last()
        val last = into.children.lastOrNull()
        if (last is Text) last.text += text else into.add(Text(text))
    }

    /**
     * The standard's "in head" mode: a start tag for anything that does not belong in a head, or text that is not white
     * space, ends the head first. A document that never writes `</head>` keeps its body, and body content written before
     * `</head>` is not hidden in the head (a later `</head>` is then a stray end tag, and ignored).
     */
    private fun leaveHead() {
        if (open.last().name == "head") open.removeAt(open.size - 1)
    }

    /** A block start tag ends an open paragraph, unless a cell or table boundary lies between (the standard's "button scope"). */
    private fun closeParagraph() {
        var at = open.size - 1
        while (at > 0) {
            val n = open[at].name
            if (n == "p") { while (open.size > at) open.removeAt(open.size - 1); return }
            if (n in P_SCOPE) return
            at--
        }
    }

    /** The next `li` (or `dd`/`dt`) ends the open one unless a block other than address, div or p stands between. */
    private fun closeItem(names: Set<String>) {
        var at = open.size - 1
        while (at > 0) {
            val n = open[at].name
            if (n in names) { while (open.size > at) open.removeAt(open.size - 1); return }
            if (n in BLOCKS && n != "address" && n != "div" && n != "p") return
            at--
        }
    }

    private fun closeUpTo(names: Set<String>, stop: Set<String>) {
        var at = open.size - 1
        while (at > 0) {
            val n = open[at].name
            if (n in names) { while (open.size > at) open.removeAt(open.size - 1); return }
            if (n in stop) return
            at--
        }
    }

    companion object {
        val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
        /** Start tags the "in head" mode keeps in the head (html and head themselves are ignored there, so they do not end it). */
        val IN_HEAD = setOf("base", "basefont", "bgsound", "link", "meta", "title", "noscript", "noframes", "style", "script", "template", "head", "html")
        /** HTML's white space characters (the standard's ASCII whitespace), which alone do not end a head. */
        const val SPACES = " \t\n\u000C\r"
        /** The standard's void elements, and the MOBI page mark, which never has content even when written without its slash. */
        val VOID = setOf("area", "base", "basefont", "br", "col", "embed", "frame", "hr", "img", "input", "keygen", "link", "meta", "param", "source", "track", "wbr",
            BlockBuilder.PAGE_MARK)
        /** Start tags that end an open paragraph, per the standard's list for the "in body" mode. */
        val CLOSES_P = setOf("address", "article", "aside", "blockquote", "center", "details", "dialog", "dir", "div", "dl", "fieldset", "figcaption",
            "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hgroup", "hr", "main", "menu", "nav", "ol", "p", "pre",
            "section", "summary", "table", "ul", "li", "dd", "dt", "xmp", "listing", "plaintext")
        val P_SCOPE = setOf("html", "table", "td", "th", "caption", "button", "object", "marquee", "applet", "template")
        val BLOCKS = CLOSES_P + setOf("body", "html", "td", "th", "tr", "tbody", "thead", "tfoot", "caption")
        val INLINE = setOf("a", "abbr", "acronym", "b", "big", "cite", "code", "del", "dfn", "em", "font", "i", "ins", "kbd", "mark", "q",
            "s", "samp", "small", "span", "strike", "strong", "sub", "sup", "tt", "u", "var")
    }
}
