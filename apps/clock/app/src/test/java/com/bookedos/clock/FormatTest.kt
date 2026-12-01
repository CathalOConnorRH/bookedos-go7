// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import com.bookedos.clock.model.Cities
import com.bookedos.clock.ui.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class FormatTest {

    @Test fun stopwatchAndCountdownReadings() {
        assertEquals("0:00", Format.clock(0))
        assertEquals("4:05", Format.clock(245_370))
        assertEquals("never under a second", "4:05", Format.clock(245_999))
        assertEquals("1:02:09", Format.clock(3_729_000))
        // a countdown rounds up, so it reads 0:00 only at the moment it rings
        assertEquals("0:05", Format.countdown(4_200))
        assertEquals("0:01", Format.countdown(1))
        assertEquals("0:00", Format.countdown(0))
        assertEquals("5:00", Format.countdown(300_000))
    }

    @Test fun durationsInWords() {
        assertEquals("5 min", Format.duration(300_000))
        assertEquals("1 h 30 min", Format.duration(5_400_000))
        assertEquals("45 s", Format.duration(45_000))
        assertEquals("0 s", Format.duration(0))
    }

    @Test fun cityNamesAndSearch() {
        assertEquals("Buenos Aires", Cities.nameOf("America/Argentina/Buenos_Aires"))
        assertEquals("Argentina, America", Cities.regionOf("America/Argentina/Buenos_Aires"))
        val ny = Cities.search("new")
        assertTrue(ny.any { it.zone == "America/New_York" })
        assertEquals("names that start with the query come first", "New York", Cities.search("new york").first().name)
        assertTrue(Cities.search("tok").any { it.zone == "Asia/Tokyo" })
        assertTrue("no Etc/ or bare zones", Cities.all.none { it.zone.startsWith("Etc/") || '/' !in it.zone })
        assertTrue("no abbreviation aliases", Cities.all.none { it.name == "ACT" || it.name == "NSW" })
        assertTrue(Cities.all.any { it.name == "Sydney" })
    }

    @Test fun offsetsInWords() {
        val summer = Instant.parse("2026-07-01T12:00:00Z")
        val here = ZoneId.of("America/New_York")
        assertEquals("3 h behind", Cities.offsetText("America/Los_Angeles", summer, here))
        assertEquals("Same time", Cities.offsetText("America/Toronto", summer, here))
        assertEquals("9 h 30 min ahead", Cities.offsetText("Asia/Kolkata", summer, here))
        assertEquals("13 h ahead", Cities.offsetText("Asia/Tokyo", summer, here))
    }
}
