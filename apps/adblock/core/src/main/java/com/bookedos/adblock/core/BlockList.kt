// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock.core

import java.io.BufferedReader

/**
 * The block list on this device, matched the way the ESP32 AdBlocker's firmware matches: lowercase, a listing covers its subdomains, and
 * an exception covers its own subdomains and beats any listing above it. Names are kept as sorted 64-bit hashes,
 * so about 270k domains cost about 2 MB, not 30 MB, and a lookup takes microseconds.
 */
class BlockList(val hashes: LongArray, val exceptions: LongArray = LongArray(0)) {
    val size get() = hashes.size
    fun contains(name: String): Boolean {
        var n = normalize(name)
        while (true) {
            val h = hash(n)
            if (exceptions.isNotEmpty() && java.util.Arrays.binarySearch(exceptions, h) >= 0) return false
            if (java.util.Arrays.binarySearch(hashes, h) >= 0) return true
            val dot = n.indexOf('.')
            if (dot < 0 || n.indexOf('.', dot + 1) < 0) return false // a bare TLD is never matched
            n = n.substring(dot + 1)
        }
    }

    companion object {
        val EMPTY = BlockList(LongArray(0))

        /** The firmware's normName (listCore.h): trim, lowercase, drop one trailing dot, drop "www." when a name remains. */
        fun normalize(raw: String): String {
            var s = raw.trim().lowercase(java.util.Locale.ROOT)
            if (s.endsWith(".")) s = s.dropLast(1)
            if (s.length > 4 && s.startsWith("www.") && s.indexOf('.', 4) > 0) s = s.substring(4)
            return s
        }

        /** Valid like the firmware: letters, digits, '-', '_', labels 1..63, at least two labels, <= 253 chars. */
        fun valid(n: String): Boolean {
            if (n.isEmpty() || n.length > 253 || !n.contains('.')) return false
            return n.split('.').all { l -> l.isNotEmpty() && l.length <= 63 && l.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' } }
        }

        /** FNV-1a 64 with a final mix. */
        fun hash(s: String): Long {
            var h = -3750763034362895579L
            for (c in s) { h = h xor c.code.toLong(); h *= 1099511628211L }
            h = (h xor (h ushr 33)) * -49064778989728563L
            return h xor (h ushr 33)
        }

        /** The firmware's lineCandidate + normName (listCore.h; shared cases in tests/fixtures/match_cases.tsv). */
        fun parseLine(line: String): String? {
            val p = line.trim()
            if (p.isEmpty() || p[0] == '#' || p[0] == '!' || p[0] == '[') return null
            val cand = when {
                p.startsWith("0.0.0.0") || p.startsWith("127.0.0.1") -> {
                    val t = p.split(' ', '\t').filter { it.isNotEmpty() }.getOrNull(1)?.substringBefore('#') ?: return null
                    if (t.isEmpty() || t == "0.0.0.0" || t.startsWith("localhost") || t == "local" || t == "broadcasthost") return null
                    t
                }
                p.startsWith("||") -> {
                    val e = p.indexOf('^', 2); if (e < 0) return null
                    val after = p.getOrNull(e + 1)
                    val body = p.substring(2, e)
                    if (after == '$' || after == '|' || body.contains('*') || body.contains('/')) return null
                    body
                }
                p.any { it == ' ' || it == '\t' || it == '/' || it == '*' || it == '$' || it == '|' } -> return null
                else -> p
            }
            val n = normalize(cand)
            return if (valid(n)) n else null
        }
    }

    class Builder {
        private var a = LongArray(1 shl 19); private var n = 0
        val count get() = n
        fun add(name: String) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = hash(name) }
        fun addFrom(r: BufferedReader) { while (true) { val l = r.readLine() ?: break; parseLine(l)?.let { add(it) } } }
        /** Custom list as the blocker stores it, in time order: "name" adds, "#name" is an exception, the later one wins. */
        fun build(custom: List<String> = emptyList()): BlockList {
            val exc = LinkedHashSet<Long>()
            for (c in custom) {
                if (c.startsWith("#")) exc += hash(normalize(c.substring(1)))
                else { val d = normalize(c); if (d.isNotEmpty()) { exc -= hash(d); add(d) } }
            }
            val sorted = a.copyOf(n); sorted.sort()
            val out = LongArray(n); var m = 0
            for (v in sorted) if (m == 0 || out[m - 1] != v) out[m++] = v
            return BlockList(out.copyOf(m), exc.toLongArray().also { it.sort() })
        }
    }
}
