// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock.core

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId

class RulesTest {
    private fun base(vararg names: String) = BlockList.Builder().apply { names.forEach { add(it) } }.build().hashes

    @Test fun blockAndAllowApplyWithoutADownload() {
        var r = Rules()
        r = r.block("Tracker.Example.com").first
        r = r.allow("https://cdn.ads.net/path?q=1").first
        assertEquals(listOf("tracker.example.com"), r.blocked); assertEquals(listOf("cdn.ads.net"), r.allowed)
        val l = r.applyTo(base("ads.net", "doubleclick.net"))
        assertTrue(l.contains("tracker.example.com")); assertTrue(l.contains("x.tracker.example.com"))
        assertTrue(l.contains("ads.net")); assertFalse(l.contains("cdn.ads.net")); assertFalse(l.contains("a.cdn.ads.net"))
        assertTrue(l.contains("doubleclick.net"))
    }

    @Test fun aNameIsInOneSetOnly() {
        var r = Rules().block("a.com").first
        r = r.allow("a.com").first
        assertEquals(emptyList<String>(), r.blocked); assertEquals(listOf("a.com"), r.allowed)
        r = r.block("www.a.com").first   // www. is dropped, as the lists do
        assertEquals(listOf("a.com"), r.blocked); assertEquals(emptyList<String>(), r.allowed)
        assertEquals(Rules(), r.remove("a.com"))
    }

    @Test fun badNamesAreRefusedWithAReason() {
        for (bad in listOf("", "   ", "com", "not a domain", "a..b.com", "x".repeat(64) + ".com")) {
            val (r, c) = Rules().block(bad)
            assertTrue("$bad: $c", c is Rules.Check.Bad); assertEquals(Rules(), r)
            assertFalse((c as Rules.Check.Bad).why.contains('—'))
        }
    }

    @Test fun encodeDecodeRoundTrip() {
        val r = Rules().block("a.com").first.block("b.org").first.allow("c.net").first
        assertEquals("a.com\nb.org\n#c.net", r.encode())
        assertEquals(r, Rules.decode(r.encode())); assertEquals(Rules(), Rules.decode(null))
    }

    @Test fun duplicatesInTheListAndRulesCollapse() {
        val l = Rules(listOf("ads.net"), emptyList()).applyTo(base("ads.net", "b.com"))
        assertEquals(2, l.size)
    }

    @Test fun recentKeepsEachNameOnceNewestFirst() {
        val r = Recent(capacity = 3)
        r.add("a.com", 1); r.add("b.com", 2); r.add("A.com.", 3); r.add("c.com", 4); r.add("d.com", 5)
        assertEquals(listOf("d.com", "c.com", "a.com"), r.list().map { it.name })   // b.com, the oldest, went
        assertEquals(2, r.list().first { it.name == "a.com" }.count)
        val copy = Recent(); copy.decodeInto(r.encode()); assertEquals(r.list(), copy.list())
        r.forget("c.com"); assertEquals(2, r.size())
    }

    @Test fun countsStartAtZeroEachDay() {
        var c = DayCounts()
        c = c.block(100).block(100).allow(100)
        assertEquals(DayCounts(100, 2, 1), c)
        c = c.allow(101)
        assertEquals(DayCounts(101, 0, 1), c)
    }

    @Test fun eachStateHasItsWords() {
        val now = 1_800_000_000_000L
        assertEquals(Mode.OFF, Status.mode(false, now + 60_000, now, "dns.x", 5))
        assertEquals(Mode.PAUSED, Status.mode(true, now + 60_000, now, "dns.x", 5))
        assertEquals(Mode.LIMITED, Status.mode(true, 0, now, "dns.x", 5))
        assertEquals(Mode.NO_LIST, Status.mode(true, 0, now, null, 0))
        assertEquals(Mode.ON, Status.mode(true, now - 1, now, null, 5))
        val z = ZoneId.of("America/Denver")
        assertEquals("On" to "Blocking ads and trackers on this device.", Status.words(Mode.ON, 296412, 0, null, null, z))
        assertTrue(Status.words(Mode.LIMITED, 1, 0, "dns.adguard.com", null, z).second.contains("dns.adguard.com"))
        assertEquals("Off", Status.words(Mode.OFF, 0, 0, null, "Another VPN took over.", z).first)
        assertEquals("Another VPN took over.", Status.words(Mode.OFF, 0, 0, null, "Another VPN took over.", z).second)
        assertTrue(Status.words(Mode.PAUSED, 1, now, null, null, z).first.startsWith("Paused until "))
        for (m in Mode.values()) Status.words(m, 1, now, "d.x", null, z).toList().forEach { assertFalse("$m: $it", it.contains('—')) }
        assertTrue(Status.whenShort(now, now, z).startsWith("today "))
        assertTrue(Status.whenShort(now - 86_400_000L, now, z).startsWith("yesterday "))
    }
}
