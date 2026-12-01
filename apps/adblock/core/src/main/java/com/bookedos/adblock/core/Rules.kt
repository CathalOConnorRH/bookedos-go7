// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock.core

/**
 * Your own blocks and exceptions, kept apart from the downloaded lists so a change applies at once, without a
 * download. A name is in one set at most: blocking a name you allowed moves it, and the other way round. Matching is
 * the lists' (BlockList): a name covers its subdomains, and an exception beats any listing above it.
 */
data class Rules(val blocked: List<String> = emptyList(), val allowed: List<String> = emptyList()) {

    /** The name as it is stored, or null with the reason it cannot be one ("Not a domain name"). */
    sealed class Check { data class Ok(val name: String) : Check(); data class Bad(val why: String) : Check() }

    fun block(raw: String): Pair<Rules, Check> = put(raw, toBlocked = true)
    fun allow(raw: String): Pair<Rules, Check> = put(raw, toBlocked = false)
    fun remove(name: String): Rules = Rules(blocked - name, allowed - name)

    private fun put(raw: String, toBlocked: Boolean): Pair<Rules, Check> {
        val c = check(raw)
        if (c !is Check.Ok) return this to c
        val n = c.name
        val b = blocked - n; val a = allowed - n
        return (if (toBlocked) Rules(b + n, a) else Rules(b, a + n)) to c
    }

    /** The downloaded list with these rules on top: your blocks added, your exceptions as the list's exceptions. */
    fun applyTo(base: LongArray): BlockList {
        val add = blocked.map { BlockList.hash(it) }
        val all = LongArray(base.size + add.size); base.copyInto(all); add.forEachIndexed { i, h -> all[base.size + i] = h }
        all.sort()
        val out = LongArray(all.size); var m = 0
        for (v in all) if (m == 0 || out[m - 1] != v) out[m++] = v
        return BlockList(out.copyOf(m), allowed.map { BlockList.hash(it) }.distinct().sorted().toLongArray())
    }

    /** One line per rule: "name" blocks, "#name" allows (the blocker's own custom list form). */
    fun encode(): String = (blocked + allowed.map { "#$it" }).joinToString("\n")

    companion object {
        fun check(raw: String): Check {
            var s = raw.trim()
            // a pasted address: keep only its host
            s = s.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
            val n = BlockList.normalize(s)
            if (n.isEmpty()) return Check.Bad("Type a domain name, like ads.example.com")
            if (!BlockList.valid(n)) return Check.Bad("Not a domain name: use letters, digits, dots and dashes, like ads.example.com")
            return Check.Ok(n)
        }

        fun decode(s: String?): Rules {
            if (s.isNullOrBlank()) return Rules()
            var r = Rules()
            for (line in s.split('\n')) {
                val t = line.trim(); if (t.isEmpty()) continue
                r = if (t.startsWith("#")) r.allow(t.substring(1)).first else r.block(t).first
            }
            return r
        }
    }
}
