// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

/**
 * A small strict JSON reader for the update feed, the key list and the bundle's file list. Strict on purpose: these
 * files are signed, and a parser that guesses could read a signed file differently from the tool that wrote it. (A
 * reader may still leave a field it does not know alone: that is the caller's choice, Fields.only makes it refuse.)
 * Objects become Map<String, Any?>, arrays List<Any?>, whole numbers Long, plus String, Boolean and null.
 * Refused: a key given twice, fractions and exponents, anything after the value, nesting deeper than 32.
 */
class JsonException(message: String) : Exception(message)

object Json {
    fun parse(text: String): Any? {
        val p = Reader(text)
        p.space()
        val v = p.value(0)
        p.space()
        if (p.i != text.length) throw JsonException("text after the value at ${p.i}")
        return v
    }

    /**
     * Text for a value made of Map (text keys), List, String, Long or Int, Boolean and null: the engine's status and its
     * own state files. Keys keep their order, so the same value always gives the same text. parse() reads it back.
     */
    fun write(v: Any?): String = StringBuilder().also { put(it, v, 0) }.toString()

    private fun put(b: StringBuilder, v: Any?, depth: Int) {
        if (depth > 32) throw JsonException("nested too deep")
        when (v) {
            null -> b.append("null")
            is Boolean -> b.append(v)
            is Long -> b.append(v)
            is Int -> b.append(v)
            is String -> quote(b, v)
            is Map<*, *> -> {
                b.append('{')
                var first = true
                for ((k, x) in v) {
                    if (!first) b.append(',')
                    first = false
                    quote(b, k as? String ?: throw JsonException("a key that is not text"))
                    b.append(':')
                    put(b, x, depth + 1)
                }
                b.append('}')
            }
            is List<*> -> {
                b.append('[')
                for ((n, x) in v.withIndex()) { if (n > 0) b.append(','); put(b, x, depth + 1) }
                b.append(']')
            }
            else -> throw JsonException("a ${v.javaClass.simpleName} cannot be written")
        }
    }

    private fun quote(b: StringBuilder, s: String) {
        b.append('"')
        for (c in s) when {
            c == '"' -> b.append('\\').append('"')
            c == '\\' -> b.append('\\').append('\\')
            c == '\n' -> b.append("\\n")
            c == '\r' -> b.append("\\r")
            c == '\t' -> b.append("\\t")
            c < ' ' -> b.append("\\u").append(String.format("%04x", c.code))
            else -> b.append(c)
        }
        b.append('"')
    }

    private class Reader(val s: String) {
        var i = 0

        fun space() { while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++ }

        fun value(depth: Int): Any? {
            if (depth > 32) throw JsonException("nested too deep")
            if (i >= s.length) throw JsonException("ended early")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else throw JsonException("unexpected '$c' at $i")
            }
        }

        private fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) throw JsonException("unexpected text at $i")
            i += w.length
            return v
        }

        private fun num(): Long {
            val start = i
            if (s[i] == '-') i++
            val digits = i
            while (i < s.length && s[i] in '0'..'9') i++
            if (i == digits) throw JsonException("number without digits at $start")
            if (s[digits] == '0' && i - digits > 1) throw JsonException("number with a leading zero at $start")
            if (i < s.length && (s[i] == '.' || s[i] == 'e' || s[i] == 'E')) throw JsonException("only whole numbers are allowed (at $start)")
            return s.substring(start, i).toLongOrNull() ?: throw JsonException("number out of range at $start")
        }

        private fun str(): String {
            i++
            val b = StringBuilder()
            while (true) {
                if (i >= s.length) throw JsonException("string never ends")
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        if (i >= s.length) throw JsonException("string never ends")
                        when (val e = s[i++]) {
                            '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000C'); 'n' -> b.append('\n')
                            'r' -> b.append('\r'); 't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw JsonException("short \\u escape")
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: throw JsonException("bad \\u escape at $i")
                                b.append(code.toChar()); i += 4
                            }
                            else -> throw JsonException("bad escape \\$e")
                        }
                    }
                    c < ' ' -> throw JsonException("raw control character in a string at ${i - 1}")
                    else -> b.append(c)
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            space()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                space(); out.add(value(depth + 1)); space()
                if (i >= s.length) throw JsonException("array never ends")
                when (s[i++]) { ',' -> {} ; ']' -> return out; else -> throw JsonException("expected , or ] at ${i - 1}") }
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            space()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                space()
                if (i >= s.length || s[i] != '"') throw JsonException("expected a key at $i")
                val k = str()
                space()
                if (i >= s.length || s[i] != ':') throw JsonException("expected : at $i")
                i++; space()
                if (out.containsKey(k)) throw JsonException("key \"$k\" given twice")
                out[k] = value(depth + 1)
                space()
                if (i >= s.length) throw JsonException("object never ends")
                when (s[i++]) { ',' -> {} ; '}' -> return out; else -> throw JsonException("expected , or } at ${i - 1}") }
            }
        }
    }
}

/** Typed reads from a parsed object: each throws with the field's name when it is missing or of the wrong kind. */
internal class Fields(private val m: Map<String, Any?>, private val where: String) {
    fun string(k: String): String = m[k] as? String ?: throw JsonException("$where: \"$k\" must be text")
    fun stringOr(k: String, d: String): String = if (m.containsKey(k)) string(k) else d
    fun stringOrNull(k: String): String? = if (m.containsKey(k)) string(k) else null
    fun has(k: String): Boolean = m.containsKey(k)
    fun long(k: String): Long = m[k] as? Long ?: throw JsonException("$where: \"$k\" must be a whole number")
    fun longOr(k: String, d: Long): Long = if (m.containsKey(k)) long(k) else d
    fun list(k: String): List<Any?> = m[k] as? List<Any?> ?: throw JsonException("$where: \"$k\" must be a list")
    fun listOr(k: String): List<Any?> = if (m.containsKey(k)) list(k) else emptyList()
    fun only(vararg known: String) { for (k in m.keys) if (k !in known) throw JsonException("$where: unknown field \"$k\"") }

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun of(v: Any?, where: String): Fields = Fields(v as? Map<String, Any?> ?: throw JsonException("$where must be an object"), where)
    }
}
