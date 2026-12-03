// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class DatesTest {
    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    /** Real-world date strings as feeds write them, with the instant each one names. */
    private val table = listOf(
        // RFC 822 / 1123, correct
        "Wed, 02 Dec 2026 14:05:09 GMT" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 14:05:09 +0000" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 09:05:09 -0500" to "2026-12-02T14:05:09Z",
        "Wed, 2 Dec 2026 14:05:09 UT" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 14:05:09 Z" to "2026-12-02T14:05:09Z",
        // named zones
        "Wed, 02 Dec 2026 09:05:09 EST" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 10:05:09 EDT" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 06:05:09 PST" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 07:05:09 PDT" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 08:05:09 CST" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 15:05:09 CET" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 14:05:09 UTC" to "2026-12-02T14:05:09Z",
        // numeric offsets with a colon, short, odd
        "Wed, 02 Dec 2026 15:05:09 +01:00" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 19:35:09 +0530" to "2026-12-02T14:05:09Z",
        "Wed, 02 Dec 2026 16:05:09 GMT+0200" to "2026-12-02T14:05:09Z",
        // mistakes
        "Wed, 02 Dec 2026 14:05 GMT" to "2026-12-02T14:05:00Z", // no seconds
        "02 Dec 2026 14:05:09 GMT" to "2026-12-02T14:05:09Z", // no weekday
        "Mon, 02 Dec 2026 14:05:09 GMT" to "2026-12-02T14:05:09Z", // wrong weekday
        "Wed, 02 Dec 26 14:05:09 GMT" to "2026-12-02T14:05:09Z", // two-digit year
        "Wed, 02 Dec 99 14:05:09 GMT" to "1999-12-02T14:05:09Z", // two-digit year, last century
        "Wed,  2  Dec  2026   14:05:09   GMT" to "2026-12-02T14:05:09Z", // extra spaces
        "Wed, 02 Sept 2026 14:05:09 GMT" to "2026-09-02T14:05:09Z", // Sept
        "Wednesday, 02 December 2026 14:05:09 GMT" to "2026-12-02T14:05:09Z", // full names
        "Wed, 02 Dec 2026 14:05:09" to "2026-12-02T14:05:09Z", // no zone
        "Wed, 2 Dec 2026 9:05:09 GMT" to "2026-12-02T09:05:09Z", // one-digit hour
        "Wed 02 Dec 2026 14:05:09 GMT" to "2026-12-02T14:05:09Z", // no comma
        "Wed, 02-Dec-2026 14:05:09 GMT" to "2026-12-02T14:05:09Z", // cookie style
        "Wed, 02 Dec 2026 14:05:09 +0000 (UTC)" to "2026-12-02T14:05:09Z", // trailing comment
        "\n   Wed, 02 Dec 2026 14:05:09 GMT \n" to "2026-12-02T14:05:09Z", // surrounding whitespace
        // RFC 3339 / ISO 8601
        "2026-12-02T14:05:09Z" to "2026-12-02T14:05:09Z",
        "2026-12-02T14:05:09.123Z" to "2026-12-02T14:05:09.123Z",
        "2026-12-02T14:05:09.123456789+00:00" to "2026-12-02T14:05:09.123Z",
        "2026-12-02T09:05:09-05:00" to "2026-12-02T14:05:09Z",
        "2026-12-02T15:05:09+0100" to "2026-12-02T14:05:09Z",
        "2026-12-02T14:05Z" to "2026-12-02T14:05:00Z",
        "2026-12-02T14:05:09" to "2026-12-02T14:05:09Z",
        "2026-12-02t14:05:09z" to "2026-12-02T14:05:09Z",
        "2026-12-02" to "2026-12-02T00:00:00Z",
        "20261202T140509Z" to "2026-12-02T14:05:09Z",
        // common others
        "2026-12-02 14:05:00" to "2026-12-02T14:05:00Z",
        "2026-12-02 15:05:00 +01:00" to "2026-12-02T14:05:00Z",
        "2026/12/02 14:05:00" to "2026-12-02T14:05:00Z",
        "Wed Dec 02 14:05:09 UTC 2026" to "2026-12-02T14:05:09Z",
        "Wed Dec  2 14:05:09 2026" to "2026-12-02T14:05:09Z",
        "December 2, 2026 2:05 PM" to "2026-12-02T14:05:00Z",
        "Dec 2, 2026" to "2026-12-02T00:00:00Z",
        "2 December 2026" to "2026-12-02T00:00:00Z",
        "Wed, 02 Dec 2026 12:05:09 AM GMT" to "2026-12-02T00:05:09Z",
        "Thu, 31 Dec 2026 24:00:00 GMT" to "2027-01-01T00:00:00Z",
    )

    @Test fun readsRealWorldDates() {
        val failures = table.filter { (s, iso) -> Dates.parse(s) != at(iso) }
            .map { (s, iso) -> "'$s' -> ${Dates.parse(s)?.let { Instant.ofEpochMilli(it) }}, wanted $iso" }
        assertEquals(failures.joinToString("\n"), 0, failures.size)
        assert(table.size >= 30)
    }

    @Test fun rejectsWhatIsNotADate() {
        for (s in listOf(null, "", "   ", "yesterday", "soon", "Wed, 32 Dec 2026 10:00:00 GMT", "2026-13-01",
            "Wed, 02 Foo 2026 10:00:00 GMT", "2026-02-30T10:00:00Z", "12345", "Wed, 02 Dec 2026 10:00:00 XYZT")) {
            assertNull("'$s'", Dates.parse(s))
        }
    }
}
