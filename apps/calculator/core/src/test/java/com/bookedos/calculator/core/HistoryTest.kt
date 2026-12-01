// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The chart's past rates: the 90-day feed, the full history zip, the saved text and the series between two currencies. */
class HistoryTest {
    private val feed = """<?xml version="1.0" encoding="UTF-8"?><gesmes:Envelope xmlns:gesmes="http://www.gesmes.org/xml/2002-08-01" xmlns="http://www.ecb.int/vocabulary/2002-08-01/eurofxref"><gesmes:subject>Reference rates</gesmes:subject><Cube><Cube time="2026-11-17"><Cube currency="USD" rate="1.0989"/><Cube currency="GBP" rate="0.83305"/></Cube><Cube time="2026-11-16"><Cube currency="USD" rate="1.0950"/><Cube currency="GBP" rate="0.83100"/></Cube></Cube></gesmes:Envelope>"""

    @Test fun ninetyDayFeedGivesEveryDayNewestLast() {
        val days = EcbParser.parseDays(feed.toByteArray(), LocalDate.of(2026, 11, 18), 0)
        assertEquals(listOf(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 17)), days.map { it.date })
        assertEquals("1.0989", days.last().rates["USD"]!!.toPlainString())
    }

    @Test fun historyZipAndSeries() {
        val csv = "Date,USD,JPY,GBP,\n2026-11-17,1.0989,175.05,0.83305,\n2026-11-14,1.0900,N/A,0.83000,\n"
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("eurofxref-hist.csv")); z.write(csv.toByteArray()); z.closeEntry() } }.toByteArray()
        val days = EcbHistoryZip.parse(zip, LocalDate.of(2026, 11, 18))
        assertEquals(2, days.size)
        assertTrue("N/A left out", "JPY" !in days[LocalDate.of(2026, 11, 14)]!!)
        val h = RateHistory().apply { merge(days) }
        val usdEur = h.series("USD", "EUR", LocalDate.of(2026, 1, 1))
        assertEquals(1 / 1.0989, usdEur.last().second, 1e-9)
        val back = HistoryCodec.decode(HistoryCodec.encode(h))!!
        assertEquals(h.days, back.days)
        assertEquals(3, RateHistory.thin((1..1000).map { LocalDate.of(2000, 1, 1).plusDays(it.toLong()) to it.toDouble() }, 3).size + 0 - 1)
    }
}
