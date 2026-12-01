// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock.core

/** IPv4/UDP/DNS bytes for the device's local DNS filter. Pure, so it is unit tested without a tunnel. */
object DnsPacket {
    const val TYPE_A = 1
    const val RCODE_SERVFAIL = 2

    data class Query(val srcIp: ByteArray, val dstIp: ByteArray, val srcPort: Int, val dstPort: Int, val dnsOffset: Int, val dnsLength: Int, val name: String, val qtype: Int, val questionEnd: Int)

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun put16(b: ByteArray, i: Int, v: Int) { b[i] = (v shr 8).toByte(); b[i + 1] = v.toByte() }

    /** Null for anything that is not one well-formed IPv4 UDP DNS query to port 53. */
    fun parse(p: ByteArray, len: Int): Query? {
        if (len < 28 || u8(p, 0) shr 4 != 4 || u8(p, 9) != 17) return null
        if (u16(p, 6) and 0x3FFF != 0) return null // fragments
        val ihl = (u8(p, 0) and 0xF) * 4
        if (ihl < 20 || len < ihl + 8 + 12) return null
        if (u16(p, ihl + 2) != 53) return null
        val d = ihl + 8
        if (u8(p, d + 2) and 0x80 != 0 || u16(p, d + 4) != 1) return null
        val name = StringBuilder(); var i = d + 12
        while (true) {
            if (i >= len) return null
            val l = u8(p, i)
            if (l == 0) { i++; break }
            if (l and 0xC0 != 0 || i + 1 + l > len || name.length + l > 253) return null
            if (name.isNotEmpty()) name.append('.')
            for (k in 1..l) name.append(u8(p, i + k).toChar())
            i += l + 1
        }
        if (i + 4 > len) return null
        return Query(p.copyOfRange(12, 16), p.copyOfRange(16, 20), u16(p, ihl), 53, d, len - d, name.toString(), u16(p, i), i + 4)
    }

    /** Same answer the firmware gives a blocked name: A gets 0.0.0.0 (TTL 60), every other type empty NOERROR. */
    fun blockedReply(p: ByteArray, q: Query): ByteArray {
        val qEnd = q.questionEnd - q.dnsOffset
        val isA = q.qtype == TYPE_A
        val d = ByteArray(qEnd + if (isA) 16 else 0)
        System.arraycopy(p, q.dnsOffset, d, 0, qEnd)
        d[2] = (0x80 or (u8(p, q.dnsOffset + 2) and 0x01)).toByte(); d[3] = 0x80.toByte() // QR, RD echoed, RA
        put16(d, 6, if (isA) 1 else 0); put16(d, 8, 0); put16(d, 10, 0)
        if (isA) {
            var o = qEnd
            for (v in intArrayOf(0xC0, 0x0C, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 0, 0, 0, 0)) d[o++] = v.toByte()
        }
        return d
    }

    /** Fails a query fast when no upstream answers, instead of leaving the app to time out. */
    fun failReply(p: ByteArray, q: Query): ByteArray {
        val qEnd = q.questionEnd - q.dnsOffset
        val d = ByteArray(qEnd); System.arraycopy(p, q.dnsOffset, d, 0, qEnd)
        d[2] = (0x80 or (u8(p, q.dnsOffset + 2) and 0x01)).toByte(); d[3] = (0x80 or RCODE_SERVFAIL).toByte()
        put16(d, 6, 0); put16(d, 8, 0); put16(d, 10, 0)
        return d
    }

    /** Wraps a DNS reply in the IPv4/UDP packet going back to the asking app. */
    fun wrap(q: Query, dns: ByteArray): ByteArray {
        val total = 28 + dns.size
        val o = ByteArray(total)
        o[0] = 0x45; put16(o, 2, total); o[6] = 0x40; o[8] = 64; o[9] = 17
        System.arraycopy(q.dstIp, 0, o, 12, 4); System.arraycopy(q.srcIp, 0, o, 16, 4)
        put16(o, 10, sum(o, 0, 20, 0))
        put16(o, 20, q.dstPort); put16(o, 22, q.srcPort); put16(o, 24, 8 + dns.size)
        System.arraycopy(dns, 0, o, 28, dns.size)
        val pseudo = (u16(o, 12) + u16(o, 14) + u16(o, 16) + u16(o, 18) + 17 + 8 + dns.size)
        put16(o, 26, sum(o, 20, 8 + dns.size, pseudo).let { if (it == 0) 0xFFFF else it })
        return o
    }

    private fun sum(b: ByteArray, off: Int, len: Int, seed: Int): Int {
        var s = seed.toLong(); var i = off
        while (i + 1 < off + len) { s += u16(b, i); i += 2 }
        if (i < off + len) s += u8(b, i) shl 8
        while (s shr 16 != 0L) s = (s and 0xFFFF) + (s shr 16)
        return (s.inv() and 0xFFFF).toInt()
    }
}
