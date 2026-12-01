// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.css

/**
 * A CSS text parser for the subset the reader lays out. Follows the grammar of CSS 2.1 section 4 (syntax) loosely
 * and its error-recovery rules strictly in spirit: a malformed rule or declaration is dropped and parsing continues
 * at the next one, so a stylesheet can never fail as a whole. At-rules are recognised by name and skipped with
 * their block (@media, @font-face, @page, @supports) or up to the semicolon (@import, @charset, @namespace).
 */
object Css {

    fun parse(text: String): Stylesheet = try { parseRules(stripComments(text)) } catch (e: RuntimeException) { Stylesheet.EMPTY }

    /** The declarations of one block body (or a `style` attribute), shorthands already expanded. */
    fun declarations(body: String): List<Declaration> = try { parseDeclarations(stripComments(body)) } catch (e: RuntimeException) { emptyList() }

    private fun parseRules(text: String): Stylesheet {
        val rules = ArrayList<Rule>()
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (c.isWhitespace()) { i++; continue }
            // CSS 2.1 section 4.1.1 lets `<!--` and `-->` stand between rules (old pages hid their sheets in a comment);
            // an XHTML style body may also keep the XML CDATA markers an XML parser would have removed
            val marker = MARKERS.firstOrNull { text.startsWith(it, i) }
            if (marker != null) { i += marker.length; continue }
            if (c == '@') { i = skipAtRule(text, i); continue }
            if (c == '}' || c == ';') { i++; continue }
            val open = text.indexOf('{', i)
            if (open < 0) break
            val close = blockEnd(text, open)
            val selectors = text.substring(i, open).split(',').mapNotNull { Selector.parse(it) }
            if (selectors.isNotEmpty()) {
                val decls = parseDeclarations(text.substring(open + 1, close))
                if (decls.isNotEmpty()) rules.add(Rule(selectors, decls, rules.size))
            }
            i = close + 1
        }
        return Stylesheet(rules)
    }

    /** Index of the `}` matching the `{` at [open]; the end of the text when it never closes. */
    private fun blockEnd(text: String, open: Int): Int {
        var depth = 0
        var i = open
        var quote = 0.toChar()
        while (i < text.length) {
            val c = text[i]
            if (quote != 0.toChar()) { if (c == '\\') i++ else if (c == quote) quote = 0.toChar() }
            else when (c) {
                '"', '\'' -> quote = c
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return i }
            }
            i++
        }
        return text.length
    }

    /** Skips an at-rule that starts at [at]: through its block when it has one, else past its semicolon. */
    private fun skipAtRule(text: String, at: Int): Int {
        var i = at + 1
        while (i < text.length) {
            val c = text[i]
            if (c == ';') return i + 1
            if (c == '{') return blockEnd(text, i) + 1
            if (c == '}') return i     // a stray close: leave it to the caller
            i++
        }
        return text.length
    }

    private fun parseDeclarations(body: String): List<Declaration> {
        val out = ArrayList<Declaration>()
        for (piece in splitTopLevel(body, ';')) {
            val colon = piece.indexOf(':')
            if (colon <= 0) continue
            val property = piece.substring(0, colon).trim().lowercase()
            var value = piece.substring(colon + 1).trim()
            if (property.isEmpty() || value.isEmpty() || !property.all { it.isLetterOrDigit() || it == '-' || it == '_' }) continue
            var important = false
            val bang = value.lastIndexOf('!')
            if (bang >= 0 && value.substring(bang + 1).trim().equals("important", ignoreCase = true)) {
                important = true
                value = value.substring(0, bang).trim()
                if (value.isEmpty()) continue
            }
            expand(property, value, important, out)
        }
        return out
    }

    /** Shorthands the layout cares about become their longhands; everything else passes through as declared. */
    private fun expand(property: String, value: String, important: Boolean, out: MutableList<Declaration>) {
        when (property) {
            "margin" -> {
                // one value is every side; two are vertical, horizontal; three are top, horizontal, bottom; four go round from the top
                val v = splitTopLevel(value, ' ').filter { it.isNotBlank() }
                val (top, bottom) = when (v.size) {
                    1, 2 -> v[0] to v[0]
                    3, 4 -> v[0] to v[2]
                    else -> return
                }
                out.add(Declaration("margin-top", top, important)); out.add(Declaration("margin-bottom", bottom, important))
            }
            "list-style" -> {
                // the marker type is the word that is neither a position nor a picture (a "none" beside another type is the picture's)
                val words = splitTopLevel(value, ' ').map { it.trim() }
                    .filter { it.isNotEmpty() && !it.equals("inside", true) && !it.equals("outside", true) && '(' !in it }
                val type = words.firstOrNull { !it.equals("none", true) } ?: words.firstOrNull()
                if (type != null) out.add(Declaration("list-style-type", type, important))
            }
            "break-before", "break-after" -> {
                // the CSS Fragmentation names for the CSS 2.1 page-break properties
                val mapped = when (value.lowercase()) { "page", "always", "left", "right" -> "always"; "avoid", "avoid-page" -> "avoid"; else -> "auto" }
                out.add(Declaration("page-" + property, mapped, important))
            }
            else -> out.add(Declaration(property, value, important))
        }
    }

    /** Splits on [sep] outside quotes and parentheses, so `url(a;b)` and `"a;b"` stay whole. */
    private fun splitTopLevel(text: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var depth = 0
        var quote = 0.toChar()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quote != 0.toChar()) {
                cur.append(c)
                if (c == '\\' && i + 1 < text.length) { cur.append(text[i + 1]); i++ } else if (c == quote) quote = 0.toChar()
            } else when {
                c == '"' || c == '\'' -> { quote = c; cur.append(c) }
                c == '(' -> { depth++; cur.append(c) }
                c == ')' -> { if (depth > 0) depth--; cur.append(c) }
                c == sep && depth == 0 -> { out.add(cur.toString()); cur.setLength(0) }
                else -> cur.append(c)
            }
            i++
        }
        out.add(cur.toString())
        return out
    }

    private val MARKERS = listOf("<!--", "-->", "<![CDATA[", "]]>")

    /** Removes `/* ... */` comments; an unterminated one runs to the end, as CSS 2.1 section 4.2 says. */
    private fun stripComments(text: String): String {
        if (!text.contains("/*")) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            if (text.startsWith("/*", i)) {
                val end = text.indexOf("*/", i + 2)
                i = if (end < 0) text.length else end + 2
                sb.append(' ')
            } else { sb.append(text[i]); i++ }
        }
        return sb.toString()
    }
}
