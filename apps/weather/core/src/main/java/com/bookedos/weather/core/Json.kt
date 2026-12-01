// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

/**
 * A small JSON reader and writer, enough for the providers' answers and our own files. Objects come back as
 * Map<String, Any?> (in order), arrays as List<Any?>, numbers as Double, and null as null. Malformed input throws
 * [JsonError]; nothing half read is ever used.
 */
object Json {
    class JsonError(msg: String) : Exception(msg)

    fun parse(text: String): Any? {
        val r = Reader(text)
        r.ws()
        val v = r.value(0)
        r.ws()
        if (r.i != text.length) throw JsonError("extra text at ${r.i}")
        return v
    }

    /** [text] as an object, or a [JsonError] when it is anything else. */
    fun obj(text: String): Map<String, Any?> =
        (parse(text) as? Map<*, *>)?.let { cast(it) } ?: throw JsonError("not an object")

    @Suppress("UNCHECKED_CAST")
    private fun cast(m: Map<*, *>): Map<String, Any?> = m as Map<String, Any?>

    private class Reader(val s: String) {
        var i = 0

        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun value(depth: Int): Any? {
            if (depth > 64) throw JsonError("nested too deep")
            if (i >= s.length) throw JsonError("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw JsonError("unexpected '$c' at $i")
            }
        }

        private fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) throw JsonError("bad word at $i")
            i += w.length; return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++; ws()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') throw JsonError("expected a name at $i")
                val k = str(); ws()
                if (i >= s.length || s[i] != ':') throw JsonError("expected ':' at $i")
                i++; ws()
                m[k] = value(depth + 1); ws()
                if (i >= s.length) throw JsonError("unexpected end")
                when (s[i]) { ',' -> i++; '}' -> { i++; return m }; else -> throw JsonError("expected ',' or '}' at $i") }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            val l = ArrayList<Any?>()
            i++; ws()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                ws(); l += value(depth + 1); ws()
                if (i >= s.length) throw JsonError("unexpected end")
                when (s[i]) { ',' -> i++; ']' -> { i++; return l }; else -> throw JsonError("expected ',' or ']' at $i") }
            }
        }

        private fun str(): String {
            val b = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) throw JsonError("unterminated text")
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        if (i >= s.length) throw JsonError("unterminated escape")
                        when (val e = s[i++]) {
                            '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000C'); 'n' -> b.append('\n')
                            'r' -> b.append('\r'); 't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw JsonError("short \\u escape")
                                b.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: throw JsonError("bad \\u escape"))
                                i += 4
                            }
                            else -> throw JsonError("bad escape '$e'")
                        }
                    }
                    else -> b.append(c)
                }
            }
        }

        private fun num(): Double {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            return s.substring(start, i).toDoubleOrNull() ?: throw JsonError("bad number at $start")
        }
    }

    // ------------------------------------------------------------------ writing

    fun write(v: Any?): String = StringBuilder().also { put(it, v) }.toString()

    private fun put(b: StringBuilder, v: Any?) {
        when (v) {
            null -> b.append("null")
            is Boolean -> b.append(v)
            is Int, is Long -> b.append(v)
            is Number -> {
                val d = v.toDouble()
                if (d.isNaN() || d.isInfinite()) b.append("null")
                else if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) b.append(d.toLong()) else b.append(d)
            }
            is String -> quote(b, v)
            is Map<*, *> -> {
                b.append('{')
                var first = true
                for ((k, x) in v) { if (!first) b.append(','); first = false; quote(b, k.toString()); b.append(':'); put(b, x) }
                b.append('}')
            }
            is Iterable<*> -> {
                b.append('[')
                var first = true
                for (x in v) { if (!first) b.append(','); first = false; put(b, x) }
                b.append(']')
            }
            else -> quote(b, v.toString())
        }
    }

    private fun quote(b: StringBuilder, s: String) {
        b.append('"')
        for (c in s) when {
            c == '"' -> b.append("\\\"")
            c == '\\' -> b.append("\\\\")
            c == '\n' -> b.append("\\n")
            c == '\r' -> b.append("\\r")
            c == '\t' -> b.append("\\t")
            c < ' ' -> b.append(String.format("\\u%04x", c.code))
            else -> b.append(c)
        }
        b.append('"')
    }
}

// ---------------------------------------------------------------------- reading helpers

internal fun Map<String, Any?>.objOrNull(k: String): Map<String, Any?>? {
    @Suppress("UNCHECKED_CAST") return this[k] as? Map<String, Any?>
}
internal fun Map<String, Any?>.listOrNull(k: String): List<Any?>? = this[k] as? List<Any?>
internal fun Map<String, Any?>.str(k: String): String? = (this[k] as? String)?.takeIf { it.isNotBlank() }
internal fun Map<String, Any?>.num(k: String): Double? = (this[k] as? Number)?.toDouble()?.takeIf { !it.isNaN() }
