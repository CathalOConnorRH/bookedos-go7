// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.css

/**
 * Selectors, from CSS 2.1 section 5 (type, universal, class and id selectors; descendant and child combinators)
 * and the specificity rule of section 6.4.3: count ids, then classes, then type names. Anything richer (attribute
 * selectors, pseudo-classes, pseudo-elements, sibling combinators) is parsed past but never matches, so a rule
 * for `a:hover` cannot leak onto every link.
 */
class Selector private constructor(
    private val parts: List<Compound>,       // left to right, as written
    private val joins: List<Char>,           // joins[i] sits between parts[i] and parts[i + 1]: ' ' or '>'
    val specificity: Int,
    private val supported: Boolean,
) {
    /** [chain] is the element first, then its parent, and so on outward. */
    fun matches(chain: List<ElementRef>): Boolean = supported && chain.isNotEmpty() && matchFrom(parts.size - 1, chain, 0)

    private fun matchFrom(part: Int, chain: List<ElementRef>, at: Int): Boolean {
        if (!parts[part].matches(chain[at])) return false
        if (part == 0) return true
        if (joins[part - 1] == '>') return at + 1 < chain.size && matchFrom(part - 1, chain, at + 1)
        // descendant: any ancestor may carry the part to the left; try each, nearest first
        for (up in at + 1 until chain.size) if (matchFrom(part - 1, chain, up)) return true
        return false
    }

    /** One simple-selector sequence: an optional type name plus any number of `.class` and `#id` conditions. */
    private class Compound(val tag: String?, val id: String?, val classes: List<String>) {
        fun matches(e: ElementRef): Boolean {
            if (tag != null && tag != e.tag) return false
            if (id != null && id != e.id) return false
            for (c in classes) if (c !in e.classes) return false
            return true
        }
    }

    companion object {
        /** Parses one selector (no commas). Returns null when there is nothing to match at all. */
        fun parse(text: String): Selector? {
            val parts = ArrayList<Compound>()
            val joins = ArrayList<Char>()
            var ids = 0; var classes = 0; var tags = 0
            var supported = true
            var i = 0
            val s = text.trim()
            if (s.isEmpty()) return null
            var pendingJoin: Char? = null
            while (i < s.length) {
                val c = s[i]
                if (c.isWhitespace()) { if (parts.isNotEmpty() && pendingJoin == null) pendingJoin = ' '; i++; continue }
                if (c == '>' || c == '+' || c == '~') {
                    if (c != '>') supported = false
                    pendingJoin = c; i++; continue
                }
                // a compound starts here
                var tag: String? = null
                var id: String? = null
                val cls = ArrayList<String>()
                var any = false
                while (i < s.length) {
                    val ch = s[i]
                    when {
                        ch == '*' -> { i++; any = true }
                        ch == '.' -> { val (name, next) = ident(s, i + 1); i = next; if (name.isEmpty()) supported = false else { cls.add(name); classes++ }; any = true }
                        ch == '#' -> { val (name, next) = ident(s, i + 1); i = next; if (name.isEmpty()) supported = false else { id = name; ids++ }; any = true }
                        ch == '[' -> { supported = false; val close = s.indexOf(']', i); i = if (close < 0) s.length else close + 1; any = true }
                        ch == ':' -> { supported = false; var j = i + 1; while (j < s.length && s[j] == ':') j++; val (_, next) = ident(s, j); i = next
                            if (i < s.length && s[i] == '(') { val close = s.indexOf(')', i); i = if (close < 0) s.length else close + 1 }; any = true }
                        ch.isLetter() || ch == '_' || ch == '-' || ch == '|' -> { val (name, next) = ident(s, i); i = next; if (tag == null && !any) { tag = name.lowercase(); tags++ } else supported = false; any = true }
                        else -> break
                    }
                }
                if (!any) { i++; supported = false; continue }   // stray character: keep going so the rest of the sheet is not lost
                if (parts.isNotEmpty()) joins.add(pendingJoin ?: ' ')
                pendingJoin = null
                parts.add(Compound(tag, id, cls))
            }
            if (parts.isEmpty()) return null
            val specificity = ids * 10_000 + classes * 100 + tags
            return Selector(parts, joins, specificity, supported)
        }

        /** An identifier per CSS 2.1 section 4.1.3: letters, digits, hyphens, underscores and non-ASCII. Namespace bars are swallowed. */
        private fun ident(s: String, from: Int): Pair<String, Int> {
            var j = from
            while (j < s.length) {
                val ch = s[j]
                if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '|' || ch.code > 127 || ch == '\\') j++ else break
            }
            return s.substring(from, j).replace("\\", "").substringAfterLast('|') to j
        }
    }
}
