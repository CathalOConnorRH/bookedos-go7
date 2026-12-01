// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock.core

import org.junit.Assert.*
import org.junit.Test

/** The ESP32 AdBlocker app's AwayTest, as it is: the matcher and the packets carried over unchanged. */
class FilterTest {
    /** IPv4 + UDP + DNS question, the way an app's query arrives from the tunnel. */
    private fun query(name: String, qtype: Int = 1): ByteArray {
        val q = ArrayList<Byte>()
        name.split('.').forEach { l -> q += l.length.toByte(); l.forEach { q += it.code.toByte() } }
        q += 0; q += 0; q += qtype.toByte(); q += 0; q += 1
        val dns = byteArrayOf(0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0) + q.toByteArray()
        val p = ByteArray(28 + dns.size)
        p[0] = 0x45; p[2] = (p.size shr 8).toByte(); p[3] = p.size.toByte(); p[9] = 17
        byteArrayOf(10, 215.toByte(), 173.toByte(), 1).copyInto(p, 12); byteArrayOf(10, 215.toByte(), 173.toByte(), 2).copyInto(p, 16)
        p[20] = 0xC3.toByte(); p[21] = 0x50; p[23] = 53; p[25] = (8 + dns.size).toByte()
        dns.copyInto(p, 28)
        return p
    }
    private fun ipSum(b: ByteArray): Int { var s = 0; for (i in 0 until 20 step 2) s += ((b[i].toInt() and 255) shl 8) + (b[i + 1].toInt() and 255); while (s shr 16 != 0) s = (s and 0xFFFF) + (s shr 16); return s }

    @Test fun sharedConformanceCasesMatchTheFirmware() {
        // the same file the firmware's host tests run (tests/list): parsing, normalising and the match decision
        val lines = javaClass.getResource("/match_cases.tsv")!!.readText().lines()
        val list = BlockList.Builder(); val custom = mutableListOf<String>(); var bl: BlockList? = null; var cases = 0
        for (raw in lines) {
            if (raw.isEmpty() || raw.startsWith("#")) continue
            val c = raw.split('\t')
            when (c[0]) {
                "line" -> { val input = c.subList(1, c.size - 1).joinToString("\t"); assertEquals("line: $input", c.last().takeIf { it != "-" }, BlockList.parseLine(input)); cases++ }
                "norm" -> { assertEquals(c[2], BlockList.normalize(c[1])); cases++ }
                "list" -> list.add(BlockList.normalize(c[1]))
                "custom" -> custom += c[1]
                "q" -> { val b = bl ?: list.build(custom).also { bl = it }; assertEquals("query ${c[1]}", c[2] == "block", b.contains(c[1])); cases++ }
            }
        }
        assertTrue("cases run: $cases", cases > 40)
    }
    @Test fun matchesNameAndSubdomains() {
        val b = BlockList.Builder(); b.add("ads.example.com")
        val l = b.build()
        assertTrue(l.contains("ads.example.com")); assertTrue(l.contains("WWW.Ads.Example.COM.")); assertTrue(l.contains("x.y.ads.example.com"))
        assertFalse(l.contains("example.com")); assertFalse(l.contains("notads.example.com")); assertFalse(l.contains("com")); assertFalse(l.contains("localhost"))
    }
    @Test fun customAddsAndExceptions() {
        val b = BlockList.Builder(); b.add("segment.com"); b.add("doubleclick.net"); b.add("doubleclick.net")
        val l = b.build(listOf("ironsrc.com", "#cdn.segment.com", "#re.example.org", "re.example.org"))
        assertTrue(l.contains("ironsrc.com")); assertTrue(l.contains("x.segment.com")); assertTrue(l.contains("segment.com"))
        assertFalse(l.contains("cdn.segment.com")); assertFalse(l.contains("a.cdn.segment.com"))
        assertTrue(l.contains("re.example.org")); assertEquals(4, l.size)
    }
    @Test fun parsesAQuery() {
        val q = DnsPacket.parse(query("Ads.Example.com"), query("Ads.Example.com").size)!!
        assertEquals("Ads.Example.com", q.name); assertEquals(1, q.qtype); assertEquals(0xC350, q.srcPort)
        val tcp = query("a.com"); tcp[9] = 6; assertNull(DnsPacket.parse(tcp, tcp.size))
        val notDns = query("a.com"); notDns[23] = 80; assertNull(DnsPacket.parse(notDns, notDns.size))
        assertNull(DnsPacket.parse(query("a.com"), 20))
    }
    @Test fun blockedAIsZeroAddress() {
        val p = query("ads.example.com"); val q = DnsPacket.parse(p, p.size)!!
        val out = DnsPacket.wrap(q, DnsPacket.blockedReply(p, q))
        assertEquals(0xFFFF, ipSum(out))
        assertArrayEquals(p.copyOfRange(12, 16), out.copyOfRange(16, 20)); assertArrayEquals(p.copyOfRange(16, 20), out.copyOfRange(12, 16)) // reply heads back to the app
        assertEquals(0x12, out[28].toInt()); assertEquals(0x34, out[29].toInt())
        assertEquals(0x81.toByte(), out[30]); assertEquals(1, out[35].toInt())
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), out.copyOfRange(out.size - 4, out.size))
    }
    @Test fun blockedOtherTypesAreEmpty() {
        val p = query("ads.example.com", 28); val q = DnsPacket.parse(p, p.size)!!
        val d = DnsPacket.blockedReply(p, q)
        assertEquals(0, d[7].toInt()); assertEquals(p.size - 28, d.size)
    }
    @Test fun failureIsServfail() {
        val p = query("a.com"); val q = DnsPacket.parse(p, p.size)!!
        assertEquals(2, DnsPacket.failReply(p, q)[3].toInt() and 0xF)
    }
}
