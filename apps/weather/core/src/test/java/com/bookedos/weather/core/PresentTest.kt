// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The presentation selector, the wake rule and the outlook (agreed plan 2026-11-30, delivery 1): fixed clocks at 6, 24
 * and 72 hours and one millisecond beyond each, a missing current value, both DST changes, a forecast that has not
 * begun, one that has ended and a cache that no longer reads.
 */
class PresentTest {
    private fun res(name: String) = javaClass.classLoader.getResource(name)!!.readText()
    private val ny = ZoneId.of("America/New_York")
    private val now = 1795029300000L          // Wed Nov 18 2026, 2:15 PM in Springfield
    private val H = 3_600_000L
    private val f by lazy { OpenMeteo.parseForecast(res("forecast_springfield.json")) }

    @Test fun agesAtTheEdges() {
        // the current block is valid at `now` only; later displays use the hour that holds the time
        assertEquals(Present.Kind.CURRENT, Present.of(f, now - 6 * H, now).kind)
        assertEquals(Present.Kind.OLDER, Present.of(f, now - 6 * H - 1, now).kind)
        val saved = now
        assertEquals(Present.Kind.OLDER, Present.of(f, saved, saved + 24 * H).kind)
        assertTrue(Present.of(f, saved, saved + 24 * H).fromHour)
        assertEquals(Present.Kind.ESTIMATE, Present.of(f, saved, saved + 24 * H + 1).kind)
        assertEquals(Present.Kind.ESTIMATE, Present.of(f, saved, saved + 72 * H).kind)
        val old = Present.of(f, saved, saved + 72 * H + 1)
        assertEquals(Present.Kind.TOO_OLD, old.kind)
        assertFalse(old.hasNumber)
        assertEquals("Saved forecast is 3 days old", Present.noNumber(old, saved + 72 * H + 1))
        assertEquals("Saved forecast is 4 days old", Present.noNumber(old, saved + 4 * 24 * H + 5 * H))
    }

    @Test fun aMissingCurrentValueTakesTheHour() {
        val g = f.copy(current = f.current!!.copy(temp = null))
        val h = Present.of(g, now, now)
        assertEquals(Present.Kind.CURRENT, h.kind)
        assertTrue(h.fromHour)
        assertEquals(f.hourAt(now)!!.temp, h.temp)
        // an hour with no temperature is not a number
        val holes = f.copy(current = null, hours = f.hours.map { if (it.time <= now && now < it.time + H) it.copy(temp = null) else it })
        assertEquals(Present.Kind.NO_HOUR, Present.of(holes, now, now).kind)
        assertEquals(Present.Kind.NO_HOUR, Present.of(holes, now - 30 * H, now).kind)
    }

    @Test fun notBegunEndedAndUnreadable() {
        val first = f.hours.first().time
        assertEquals(Present.Kind.NO_HOUR, Present.of(f, first, first - 2 * H).kind)       // the clock is before it
        assertEquals(Present.Kind.ENDED, Present.of(f, now, f.end).kind)
        assertEquals(Present.Kind.NONE, Present.of(Snapshot(forecast = "junk", forecastAt = now).forecastOrNull(), now, now).kind)
        assertEquals(Present.Kind.NONE, Present.of(f, null, now).kind)
        assertEquals("No saved forecast", Present.rowState(Present.of(null, null, now), ny, now))
        assertEquals("Forecast ended", Present.rowState(Present.of(f, now, f.end + H), ny, f.end + H))
    }

    @Test fun daylightSavingBothWays() {
        // November: two 1 AMs, an hour apart, each with its own value
        val back = OpenMeteo.parseForecast(res("forecast_dst_iso.json"))
        val second = back.hours[2]
        val h = Present.of(back, second.time, second.time + 30 * 60_000)
        assertEquals(9.0, h.temp!!, 1e-9)
        assertEquals("Forecast for 1 AM", Present.forLabel(h, ny))
        // March: 2 AM does not happen; the hour after 1 AM is 3 AM
        fun at(s: String) = LocalDateTime.parse(s).atZone(ny).toInstant().toEpochMilli()
        val one = at("2026-03-08T01:00")
        val hour = Hour(one, 1.0, null, 0, null, null, null, null, null, null, null, null, null, null, null, false)
        val spring = Forecast(40.0, -75.0, ny, null, listOf(hour, hour.copy(time = one + H, temp = 2.0)), emptyList())
        val s = Present.of(spring, one, one + H + 10 * 60_000)
        assertEquals(2.0, s.temp!!, 1e-9)
        assertEquals("Forecast for 3 AM", Present.forLabel(s, ny))
    }

    @Test fun alertLinesAreTextNeverAnAllClear() {
        val pa = Place.of(OpenMeteo.parseGeocode(res("geocode_springfield.json"))[0])
        val storm = Snapshot(alerts = res("alerts_winter_storm.json"), alertsAt = now - 10 * 60_000)
        assertNull(Present.alertLine(storm.alertState(pa, now), ny, now))
        // a warning still in force from a check over an hour old keeps its bar and says when it was checked
        val oldStorm = storm.copy(alertsAt = now - 3 * H)
        assertTrue(oldStorm.alertState(pa, now) is AlertState.Active)
        assertEquals("Alerts last checked 11:15 AM", Present.alertLine(oldStorm.alertState(pa, now), ny, now))
        val calm = Snapshot(alerts = res("alerts_empty.json"), alertsAt = now - 3 * H)
        assertEquals("Alerts not checked since 11:15 AM", Present.alertLine(calm.alertState(pa, now), ny, now))
        assertNull(Present.alertLine(calm.copy(alertsAt = now - 60_000).alertState(pa, now), ny, now))
    }

    // ------------------------------------------------------------------ wake

    @Test fun wakeWaitsForTheNetworkAndUpdatesOnce() {
        val w = Wake()
        // resumed before Wi-Fi is back: nothing is tried, the page waits
        assertNull(w.shown("a", due = true, network = null, usable = false))
        assertTrue(w.waiting)
        assertNull(w.network(null, false) { true })
        assertNull(w.network(7, false) { true })                // connected, not yet validated
        assertEquals("a", w.network(7, true) { true })          // validated: the one update
        assertFalse(w.waiting)
        assertNull(w.network(7, true) { true })                 // the same network again: nothing
        assertNull(w.network(8, true) { true })                 // a new network with nothing pending: nothing
    }

    @Test fun wakeAtOnceWhenOnlineAndNeverTwice() {
        val w = Wake()
        assertEquals("a", w.shown("a", due = true, network = 3, usable = true))
        assertNull(w.network(3, true) { true })                 // the callback that follows registering
        assertNull(w.shown("a", due = false, network = 3, usable = true))
        assertNull(w.network(3, true) { true })
    }

    @Test fun wakeIsClearedAndRechecked() {
        val w = Wake()
        w.shown("a", true, null, false); w.clear()              // paused or another place
        assertNull(w.network(1, true) { true })
        w.shown("a", true, null, false)
        assertNull(w.network(1, true) { false })                // updated meanwhile (a widget pass): no longer due
        assertFalse(w.waiting)
        // an attempt that found no network waits for the next network, not for repeated news of this one
        w.shown("a", true, 2, true)
        w.failedOffline("a")
        assertNull(w.network(2, true) { true })
        assertTrue(w.waiting)
        assertEquals("a", w.network(4, true) { true })
        // losing the network and getting it back is a new chance
        w.failedOffline("a")
        assertNull(w.network(null, false) { true })
        assertEquals("a", w.network(4, true) { true })
        // an Update that found no network runs when the network is back even though the forecast is recent
        // (found on the Go 7 2026-11-30: a tap with Wi-Fi off, then Wi-Fi on, updated nothing)
        w.failedOffline("a")
        assertNull(w.network(null, false) { false })
        assertEquals("a", w.network(5, true) { false })
        assertNull(w.network(6, true) { false })
    }

    // ------------------------------------------------------------------ outlook

    /** Springfield made dry and mild: every hour clear or cloudy, no chance. */
    private val dry by lazy {
        f.copy(hours = f.hours.mapIndexed { i, h -> h.copy(code = if (i % 3 == 0) 0 else 3, chance = 0.0, temp = 10.0 + 6 * kotlin.math.sin(i / 24.0 * 2 * Math.PI)) })
    }

    @Test fun nextChange() {
        val u = Units.US
        val storm = Outlook.nextChange(f, now, f.current?.code, u)
        assertEquals("Snow forecast at 4 PM, 55%", storm)
        val calm = Outlook.nextChange(dry, now, 0, u)
        assertTrue("dry: $calm", calm != null && calm.matches(Regex("(High|Low) of -?\\d+° at \\d+ (AM|PM)")))
        // an unknown code before any change: nothing is claimed
        val unknown = dry.copy(hours = dry.hours.map { if (it.time > now && it.time <= now + 2 * H) it.copy(code = 42) else it })
        assertNull(Outlook.nextChange(unknown, now, 0, u))
        // a gap in the hours: no dry-day high is claimed
        val gap = dry.copy(hours = dry.hours.filterNot { it.time > now + 3 * H && it.time <= now + 4 * H })
        assertNull(Outlook.nextChange(gap, now, 0, u))
    }

    @Test fun chanceIsAPlotOnlyWhenItSaysSomething() {
        val hrs = f.hours.take(24)
        assertEquals(Outlook.Chance.Low(0), Outlook.chance(hrs.map { it.copy(chance = 0.0) }))
        assertEquals(Outlook.Chance.Low(1), Outlook.chance(hrs.mapIndexed { i, h -> h.copy(chance = if (i == 5) 1.0 else 0.0) }))
        assertEquals("Highest chance of rain or snow 1%", Outlook.chanceWords(Outlook.Chance.Low(1), ny))
        assertEquals("Chance of rain or snow 0% throughout", Outlook.chanceWords(Outlook.Chance.Low(0), ny))
        assertEquals(Outlook.Chance.Unavailable, Outlook.chance(hrs.map { it.copy(chance = null) }))
        assertEquals("Chance unavailable", Outlook.chanceWords(Outlook.Chance.Unavailable, ny))
        val some = Outlook.chance(hrs.mapIndexed { i, h -> h.copy(chance = if (i < 3) null else 50.0) })
        assertTrue(some is Outlook.Chance.Plot && some.partial)
        assertTrue(Outlook.chanceWords(some, ny).endsWith("Some hours unavailable"))
    }

    @Test fun scaleTicks() {
        assertEquals(listOf(30, 31, 32, 33, 34), Outlook.ticks(31, 33))     // a flat day widened to 4 degrees
        assertEquals(listOf(20, 30, 40, 50, 60), Outlook.ticks(20, 57))
        assertEquals(listOf(-5, 0, 5), Outlook.ticks(-5, 3))
        assertEquals(listOf(28, 30, 32, 34), Outlook.ticks(28, 34))
        for ((a, b) in listOf(-40 to 110, 0 to 1, 55 to 56, -12 to -3)) {
            val t = Outlook.ticks(a, b)
            assertTrue("$a..$b: $t", t.size in 3..5 && t.first() <= a && t.last() >= b)
        }
    }

    @Test fun nightsAreRuns() {
        val n = Outlook.nights(f.hoursOf(Times.date(now, ny)))
        assertTrue(n.isNotEmpty())
        for ((a, b) in n) assertTrue(b > a)
    }

    @Test fun amountsSayWhatIsKnown() {
        val u = Units.US
        assertEquals("Not available", u.rainAmount(null)); assertEquals("None", u.rainAmount(0.0))
        assertEquals("Less than 0.01 in", u.rainAmount(0.1)); assertEquals("0.25 in", u.rainAmount(6.35))
        assertEquals("Not available", u.snowAmount(null)); assertEquals("None", u.snowAmount(0.0))
        assertEquals("Less than 0.1 in", u.snowAmount(0.1)); assertEquals("2.5 in", u.snowAmount(6.35))
        assertEquals("Less than 0.1 mm", Units.METRIC.rainAmount(0.05)); assertEquals("1013 hPa", Units.METRIC.pressure(1012.5))
    }
}
