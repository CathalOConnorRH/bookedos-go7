// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

/** Thrown by [Json.parse] when the text is not JSON, with where it went wrong. */
class JsonException(message: String) : RuntimeException(message)

/**
 * A small JSON reader for JSON Feed, so the core needs no JSON library.
 *
 * Values come back as plain Kotlin types: objects as [Map] (keys in file order), arrays as [List], strings as [String],
 * whole numbers as [Long] (others as [Double]), true/false as [Boolean] and null as null.
 *
 * Strict where it matters (structure, string escapes) and forgiving where real files slip: a leading byte order mark,
 * trailing commas in objects and arrays, raw control characters inside strings, and lone surrogate escapes (kept as
 * they are) are all accepted.
 */
object Json {
    /** Reads one JSON value from [text]; anything but whitespace after it is an error. */
    fun parse(text: String): Any? {
        val r = Reader(text)
        r.skipSpace()
        if (r.pos < text.length && text[r.pos] == '\uFEFF') r.pos++
        r.skipSpace()
        val v = r.value(0)
        r.skipSpace()
        if (r.pos != text.length) throw r.fail("unexpected text after the value")
        return v
    }

    private const val MAX_DEPTH = 200

    private class Reader(val s: String) {
        var pos = 0

        fun fail(what: String) = JsonException("$what at offset $pos")

        fun skipSpace() {
            while (pos < s.length) {
                val c = s[pos]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++ else break
            }
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw fail("nested too deeply")
            skipSpace()
            if (pos >= s.length) throw fail("unexpected end")
            return when (val c = s[pos]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else throw fail("unexpected character '$c'")
            }
        }

        private fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, pos)) throw fail("expected $w")
            pos += w.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            pos++ // {
            val out = LinkedHashMap<String, Any?>()
            skipSpace()
            if (peek() == '}') { pos++; return out }
            while (true) {
                skipSpace()
                if (peek() != '"') throw fail("expected a key")
                val k = str()
                skipSpace()
                if (peek() != ':') throw fail("expected ':'")
                pos++
                out[k] = value(depth + 1)
                skipSpace()
                when (peek()) {
                    ',' -> {
                        pos++
                        skipSpace()
                        if (peek() == '}') { pos++; return out } // trailing comma
                    }
                    '}' -> { pos++; return out }
                    else -> throw fail("expected ',' or '}'")
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            pos++ // [
            val out = ArrayList<Any?>()
            skipSpace()
            if (peek() == ']') { pos++; return out }
            while (true) {
                out.add(value(depth + 1))
                skipSpace()
                when (peek()) {
                    ',' -> {
                        pos++
                        skipSpace()
                        if (peek() == ']') { pos++; return out } // trailing comma
                    }
                    ']' -> { pos++; return out }
                    else -> throw fail("expected ',' or ']'")
                }
            }
        }

        private fun peek(): Char = if (pos < s.length) s[pos] else '\u0000'

        private fun str(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (pos >= s.length) throw fail("unterminated string")
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw fail("unterminated escape")
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            // A pair of \u escapes forming a surrogate pair simply lands as two chars in order.
                            'u' -> sb.append(hex4())
                            else -> throw fail("bad escape '\\$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun hex4(): Char {
            if (pos + 4 > s.length) throw fail("short \\u escape")
            var v = 0
            for (i in 0 until 4) {
                val d = Character.digit(s[pos + i], 16)
                if (d < 0) throw fail("bad \\u escape")
                v = v * 16 + d
            }
            pos += 4
            return v.toChar()
        }

        private fun num(): Any {
            val start = pos
            if (peek() == '-') pos++
            if (peek() !in '0'..'9') throw fail("bad number")
            while (peek() in '0'..'9') pos++
            var whole = true
            if (peek() == '.') {
                whole = false
                pos++
                if (peek() !in '0'..'9') throw fail("bad number")
                while (peek() in '0'..'9') pos++
            }
            if (peek() == 'e' || peek() == 'E') {
                whole = false
                pos++
                if (peek() == '+' || peek() == '-') pos++
                if (peek() !in '0'..'9') throw fail("bad number")
                while (peek() in '0'..'9') pos++
            }
            val t = s.substring(start, pos)
            if (whole) t.toLongOrNull()?.let { return it }
            return t.toDouble()
        }
    }
}
