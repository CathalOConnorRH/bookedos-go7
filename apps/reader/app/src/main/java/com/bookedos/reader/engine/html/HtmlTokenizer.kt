// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.html

/**
 * Splits markup into start tags, end tags and text, after the HTML Living Standard's tokenization section (13.2.5)
 * reduced to what a book needs: comments, doctypes, CDATA sections and processing instructions are recognised and
 * dropped; `script` and `style` bodies are raw text; `title` and `textarea` bodies are text with character
 * references only. Nothing here can fail on bad input: an unfinished construct simply ends the input or
 * becomes literal text, as the standard's own error rules say.
 */
internal class HtmlTokenizer(private val src: String, private val sink: Sink) {

    interface Sink {
        fun start(name: String, attrs: Map<String, String>, selfClosing: Boolean)
        fun end(name: String)
        fun text(text: String)
    }

    fun run() {
        val n = src.length
        val text = StringBuilder()
        var i = 0
        while (i < n) {
            val lt = src.indexOf('<', i)
            if (lt < 0) { text.append(src, i, n); break }
            text.append(src, i, lt)
            val next = if (lt + 1 < n) src[lt + 1] else ' '
            when {
                next == '!' -> { flush(text); i = declaration(lt) }
                next == '?' -> { flush(text); i = skipTo(">", lt + 2) }
                next == '/' -> {
                    flush(text)   // before the end tag is announced, so the text stays inside the element it belongs to
                    val close = endTag(lt)
                    if (close < 0) { text.append('<'); i = lt + 1 } else i = close
                }
                next.isLetter() -> { flush(text); i = startTag(lt) }
                else -> { text.append('<'); i = lt + 1 }
            }
        }
        flush(text)
    }

    private fun flush(text: StringBuilder) {
        if (text.isEmpty()) return
        sink.text(Entities.decode(text.toString()))
        text.setLength(0)
    }

    /** Index just past the closing marker of [needle], or the end of input when it never comes. */
    private fun skipTo(needle: String, from: Int): Int {
        val at = src.indexOf(needle, from)
        return if (at < 0) src.length else at + needle.length
    }

    /** `<!-- -->`, `<![CDATA[ ]]>` (whose body is literal text) and `<!DOCTYPE>` or any other bang construct. */
    private fun declaration(lt: Int): Int {
        if (src.startsWith("<!--", lt)) {
            // `<!-->` and `<!--->` are whole (empty) comments in the standard's comment start states, not openers
            if (src.startsWith(">", lt + 4)) return lt + 5
            if (src.startsWith("->", lt + 4)) return lt + 6
            return skipTo("-->", lt + 4)
        }
        if (src.startsWith("<![CDATA[", lt)) {
            val end = src.indexOf("]]>", lt + 9)
            val body = if (end < 0) src.substring(lt + 9) else src.substring(lt + 9, end)
            if (body.isNotEmpty()) sink.text(body)
            return if (end < 0) src.length else end + 3
        }
        return skipTo(">", lt + 2)
    }

    /** Emits the end tag at [lt] and returns the index after it, or -1 when what follows `</` is not a tag name. */
    private fun endTag(lt: Int): Int {
        var i = lt + 2
        val nameStart = i
        while (i < src.length && !src[i].isWhitespace() && src[i] != '>' && src[i] != '/') i++
        if (i == nameStart) return -1
        val name = src.substring(nameStart, i).lowercase()
        val gt = src.indexOf('>', i)
        sink.end(name)
        return if (gt < 0) src.length else gt + 1
    }

    private fun startTag(lt: Int): Int {
        var i = lt + 1
        val nameStart = i
        while (i < src.length && !src[i].isWhitespace() && src[i] != '>' && src[i] != '/') i++
        val name = src.substring(nameStart, i).lowercase()
        val attrs = LinkedHashMap<String, String>()
        var selfClosing = false
        var closed = false
        while (i < src.length) {
            val c = src[i]
            if (c.isWhitespace()) { i++; continue }
            if (c == '>') { closed = true; i++; break }
            if (c == '/') {
                // a slash only means "self-closing" right before the closing bracket; elsewhere it is noise
                if (i + 1 < src.length && src[i + 1] == '>') { selfClosing = true; closed = true; i += 2; break }
                i++; continue
            }
            val attrStart = i
            while (i < src.length && !src[i].isWhitespace() && src[i] != '=' && src[i] != '>' && !(src[i] == '/' && i + 1 < src.length && src[i + 1] == '>')) i++
            val attrName = src.substring(attrStart, i).lowercase()
            while (i < src.length && src[i].isWhitespace()) i++
            var value = ""
            if (i < src.length && src[i] == '=') {
                i++
                while (i < src.length && src[i].isWhitespace()) i++
                if (i < src.length && (src[i] == '"' || src[i] == '\'')) {
                    val quote = src[i]
                    val end = src.indexOf(quote, i + 1)
                    value = if (end < 0) src.substring(i + 1) else src.substring(i + 1, end)
                    i = if (end < 0) src.length else end + 1
                } else {
                    val valueStart = i
                    while (i < src.length && !src[i].isWhitespace() && src[i] != '>') i++
                    value = src.substring(valueStart, i)
                }
            }
            if (attrName.isNotEmpty() && attrName !in attrs) attrs[attrName] = Entities.decode(value)
        }
        if (!closed) return src.length   // input ended inside the tag: the standard emits nothing for it
        sink.start(name, attrs, selfClosing)
        if (selfClosing) return i
        return when (name) {
            "script", "style" -> rawBody(name, i, decode = false)
            "title", "textarea" -> rawBody(name, i, decode = true)
            else -> i
        }
    }

    /** The body of a raw-text element runs to its own end tag; when that tag never comes, the rest of the input is the body. */
    private fun rawBody(name: String, from: Int, decode: Boolean): Int {
        var at = from
        var close = -1
        while (at < src.length) {
            val hit = src.indexOf("</", at)
            if (hit < 0) break
            if (src.regionMatches(hit + 2, name, 0, name.length, ignoreCase = true)) {
                val after = hit + 2 + name.length
                if (after >= src.length || src[after].isWhitespace() || src[after] == '>' || src[after] == '/') { close = hit; break }
            }
            at = hit + 2
        }
        if (close < 0 && decode) return from   // an unfinished title would swallow the book: treat it as an ordinary element instead
        val body = if (close < 0) src.substring(from) else src.substring(from, close)
        if (body.isNotEmpty()) sink.text(if (decode) Entities.decode(body) else body)
        sink.end(name)
        if (close < 0) return src.length
        val gt = src.indexOf('>', close)
        return if (gt < 0) src.length else gt + 1
    }
}
