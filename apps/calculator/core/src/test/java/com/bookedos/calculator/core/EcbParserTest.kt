// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** ECB parsing from fixture files in src/test/resources/ecb (written for these tests, in the feed's own layout). */
class EcbParserTest {
    private val today = LocalDate.of(2026, 11, 15)
    private fun bytes(name: String) = javaClass.getResourceAsStream("/ecb/$name")!!.readBytes()
    private fun parse(name: String, on: LocalDate = today) = EcbParser.parse(bytes(name), on, 1_000L)
    private fun reason(name: String, on: LocalDate = today): String? = try { parse(name, on); null } catch (e: EcbParser.Invalid) { e.message }

    @Test fun normalFeed() {
        val s = parse("normal.xml")
        assertEquals(LocalDate.of(2026, 11, 13), s.date)
        assertEquals(29, s.rates.size)
        assertEquals(BigDecimal("1.0850"), s.rates["USD"])
        assertEquals(BigDecimal("162.40"), s.rates["JPY"])
        assertTrue(s.has("EUR")); assertEquals(BigDecimal.ONE, s.rate("EUR"))
        assertEquals(1_000L, s.fetchedAtMillis)
        assertEquals("ECB", s.source)
    }

    @Test fun holidayFeedCarriesTheLastWorkingDay() {
        // read on 26 December: no fixing on the 25th or 26th, so the feed still holds the 24th
        val s = parse("holiday.xml", LocalDate.of(2026, 12, 26))
        assertEquals(LocalDate.of(2026, 12, 24), s.date)
        assertFalse("two days is not an older rate", FxMath.isOlder(s.date, LocalDate.of(2026, 12, 26)))
    }

    @Test fun malformedFeedsAreRejected() {
        assertEquals("Malformed XML: gesmes:Envelope not closed", reason("malformed-unclosed.xml"))
        assertEquals("Bad rate for USD: 1,0850", reason("malformed-rate.xml"))
        assertEquals("No rate for GBP", reason("malformed-norate.xml"))
        assertEquals("More than one rate date in the feed", reason("two-dates.xml"))
        assertEquals("Rate for USD is not above 0", reason("zero-rate.xml"))
        assertEquals("EUR listed against itself", reason("eur-listed.xml"))
        assertEquals("DTDs are not allowed", reason("html-error.xml"))
    }

    @Test fun duplicatesRejectTheWholeSnapshot() {
        assertEquals("USD listed twice", reason("duplicate.xml"))
    }

    @Test fun futureDateIsRejected() {
        assertEquals("Rate date is in the future: 2026-11-16", reason("future.xml"))
        // the same feed is fine once that day has come in Frankfurt
        assertEquals(LocalDate.of(2026, 11, 16), parse("future.xml", LocalDate.of(2026, 11, 16)).date)
    }

    @Test fun dtdAndEntityAttemptsAreRejected() {
        assertEquals("DTDs are not allowed", reason("dtd-entity.xml"))
        assertEquals("Entities are not allowed: &xxe;", reason("entity-ref.xml"))
    }

    @Test fun otherHostileOrBrokenInput() {
        fun r(s: String): String? = try { EcbParser.parse(s.toByteArray(), today, 0); null } catch (e: EcbParser.Invalid) { e.message }
        assertEquals("Feed is not UTF-8", r("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><a/>"))
        assertEquals("Processing instructions are not allowed", r("<?xml version=\"1.0\"?><?php x ?><a/>"))
        assertEquals("CDATA is not allowed", r("<Envelope><![CDATA[x]]></Envelope>"))
        assertEquals("Not an ECB rates feed", r("<rss/>"))
        assertEquals("No rate date in the feed", r("<Envelope><Cube/></Envelope>"))
        assertEquals("Bad rate date: 2026-02-30", r("<Envelope><Cube><Cube time='2026-02-30'><Cube currency='USD' rate='1'/></Cube></Cube></Envelope>"))
        assertEquals("Bad currency code: usd", r("<Envelope><Cube><Cube time='2026-11-13'><Cube currency='usd' rate='1'/></Cube></Cube></Envelope>"))
        assertEquals("No rates in the feed", r("<Envelope><Cube><Cube time='2026-11-13'></Cube></Cube></Envelope>"))
        assertEquals("Bad rate for USD: -1", r("<Envelope><Cube><Cube time='2026-11-13'><Cube currency='USD' rate='-1'/></Cube></Cube></Envelope>"))
        assertEquals("Bad rate for USD: 1e5", r("<Envelope><Cube><Cube time='2026-11-13'><Cube currency='USD' rate='1e5'/></Cube></Cube></Envelope>"))
        assertEquals("Malformed XML: content after the root element", r("<Envelope></Envelope><x/>"))
        // a bad UTF-8 byte
        val bad = "<Envelope>".toByteArray() + byteArrayOf(0xC3.toByte(), 0x28) + "</Envelope>".toByteArray()
        assertEquals("Feed is not UTF-8", try { EcbParser.parse(bad, today, 0); null } catch (e: EcbParser.Invalid) { e.message })
    }

    @Test fun oversizedFeedIsRejectedBeforeParsing() {
        val big = ByteArray(EcbParser.MAX_BYTES + 1) { ' '.code.toByte() }
        assertEquals("Feed too large", try { EcbParser.parse(big, today, 0); null } catch (e: EcbParser.Invalid) { e.message })
    }

    @Test fun commentsAndPredefinedEntitiesAreFine() {
        val s = EcbParser.parse(("<?xml version='1.0' encoding='utf-8'?><!-- c --><Envelope><subject>A &amp; B &#65;</subject>" +
            "<Cube><Cube time=\"2026-11-13\"><!-- x --><Cube currency=\"GBP\" rate=\"0.85\"/></Cube></Cube></Envelope>").toByteArray(), today, 0)
        assertEquals(BigDecimal("0.85"), s.rates["GBP"])
    }
}
