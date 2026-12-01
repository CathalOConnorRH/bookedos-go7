// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId

/** Units, freshness, the request rules, places and the cache file. */
class RulesTest {
    private fun res(name: String) = javaClass.classLoader.getResource(name)!!.readText()
    private val ny = ZoneId.of("America/New_York")
    private val now = 1795029300000L          // Wed Nov 18 2026, 2:15 PM in Springfield
    private val H = 3_600_000L
    private val f by lazy { OpenMeteo.parseForecast(res("forecast_springfield.json")) }

    // ------------------------------------------------------------------ units

    @Test fun usUnitsByDefault() {
        val u = Units()
        assertEquals(Units.US, u); assertEquals("US", u.preset)
        assertEquals("31°", u.t(-0.7)); assertEquals("31°F", u.tFull(-0.7))
        assertEquals("0°", u.t(-17.8))                 // never "-0°"
        assertEquals("NW 12 mph", u.wind(19.3, 315.0))
        assertEquals("Gusts 25 mph", u.gusts(40.2, 19.3))
        assertEquals("", u.gusts(21.0, 19.3))
        assertEquals("Calm", u.wind(0.5, 10.0))
        assertEquals("0.25 in", u.rain(6.35))
        assertEquals("2.5 in", u.snow(6.35))
        assertEquals("29.90 inHg", u.pressure(1012.5))
        assertEquals("10+ mi", u.visibility(24140.0)); assertEquals("1.1 mi", u.visibility(1800.0)); assertEquals("4 mi", u.visibility(6400.0))
    }

    @Test fun metricAndCustom() {
        val m = Units.METRIC
        assertEquals("Metric", m.preset)
        assertEquals("-1°", m.t(-0.7)); assertEquals("-1°C", m.tFull(-0.7))
        assertEquals("NW 19 km/h", m.wind(19.3, 315.0))
        assertEquals("6.2 mm", m.rain(6.2)); assertEquals("12 mm", m.rain(12.2))
        assertEquals("1013 hPa", m.pressure(1012.5))
        assertEquals("1.8 km", m.visibility(1800.0)); assertEquals("20+ km", m.visibility(24140.0))
        val c = Units(Units.Temp.C, Units.Wind.MPH, Units.Rain.IN, Units.Pressure.HPA)
        assertEquals("Custom", c.preset)
        assertEquals(c, Units.decode(c.encode()))
        assertEquals(Units.US, Units.decode("junk")); assertEquals(Units.US, Units.decode(null))
    }

    @Test fun wordsAndIcons() {
        assertEquals("Heavy snow", Wmo.words(75)); assertEquals("Thunderstorm", Wmo.words(95)); assertEquals("Not available", Wmo.words(42))
        assertEquals(Wmo.Icon.CLEAR_NIGHT, Wmo.icon(0, day = false)); assertEquals(Wmo.Icon.PARTLY_DAY, Wmo.icon(2))
        assertEquals(Wmo.Icon.SLEET, Wmo.icon(67)); assertEquals(Wmo.Icon.OVERCAST, Wmo.icon(3)); assertEquals(Wmo.Icon.NONE, Wmo.icon(42)); assertEquals(Wmo.Icon.NONE, Wmo.icon(null)); assertEquals(Wmo.Icon.HEAVY_RAIN, Wmo.icon(65)); assertEquals(Wmo.Icon.FOG, Wmo.icon(48))
        assertEquals("NW", Units.compass(315.0)); assertEquals("N", Units.compass(359.0)); assertEquals("S", Units.compass(-180.0))
        assertEquals("3 Moderate", Units.uv(3.2)); assertEquals("Not available", Units.uv(null))
        assertEquals("40%", Units.percent(40.0)); assertEquals("--", Units.percent(null))
    }

    // ------------------------------------------------------------------ freshness

    @Test fun nowUsesTheValidPeriodNeverArrayPosition() {
        val h = Present.of(f, now - 10 * 60_000, now)
        assertEquals(Present.Kind.CURRENT, h.kind); assertFalse(h.fromHour)
        val c = h.conditions!!
        assertEquals(now, c.validAt)                    // the current block
        assertEquals(-0.7, c.temp!!, 1e-9)
        assertNotNull(c.uv); assertNotNull(c.visibility)
        // three hours later the current block no longer holds: the hour that holds the time does, and says so
        val later = now + 3 * H
        val h2 = Present.of(f, now, later)
        assertTrue(h2.fromHour)
        assertEquals("5 PM", Times.hour(h2.conditions!!.validAt, ny))
        assertEquals(f.hourAt(later)!!.temp, h2.temp)
        assertEquals("Forecast for 5 PM", Present.forLabel(h2, ny))
    }

    @Test fun anOldForecastIsALabelledEstimateNotABlank() {
        assertEquals(Present.Kind.OLDER, Present.of(f, now - 23 * H, now).kind)
        val est = Present.of(f, now - 25 * H, now)
        assertEquals(Present.Kind.ESTIMATE, est.kind)
        assertTrue(est.hasNumber && est.fromHour)
        assertEquals("Forecast for 2 PM", Present.forLabel(est, ny))
        assertEquals("Saved Tue 1:15 PM", Present.savedLabel(est, ny, now))
        assertEquals(Freshness.Age.FRESH, Freshness.age(now - 5 * H, now))
        assertEquals(Freshness.Age.OLDER, Freshness.age(now - 7 * H, now))
        assertEquals(Freshness.Age.STALE, Freshness.age(now - 25 * H, now))
        // the future it still covers stays
        assertEquals(6, Freshness.nextHours(f, now + 30 * H, 6, 2).size)
        // past the forecast's end there is nothing to call now
        assertEquals(Present.Kind.ENDED, Present.of(f, f.end + H, f.end + 2 * H).kind)
    }

    @Test fun pastHoursAreNeverNow() {
        val next = Freshness.nextHours(f, now, 6, 2)
        assertEquals(listOf("3 PM", "5 PM", "7 PM", "9 PM", "11 PM", "1 AM"), next.map { Times.hour(it.time, ny) })
        assertTrue(next.all { it.time > now })
        val table = Freshness.hoursFrom(f, now, 48)
        assertEquals("2 PM", Times.hour(table[0].time, ny))  // the present hour, by its time
        assertEquals(48, table.size)
        // a day later "Today" is the next day: yesterday is not shown
        val days = Freshness.days(f, now + 24 * H)
        assertEquals("Today", Times.dayLabel(days[0].date, Freshness.today(f, now + 24 * H)))
        assertEquals(9, days.size)
    }

    @Test fun statusLines() {
        val s = Snapshot(forecast = "x", forecastAt = now - 5 * 60_000)
        fun st(x: Snapshot?, updating: Boolean = false, waiting: Boolean = false, shown: Boolean = false, attempt: Long? = null) =
            Present.status(x, now, ny, updating, waiting, shown, attempt)
        assertEquals("As of 2:10 PM", st(s))
        assertEquals("Updating", st(s, updating = true))
        val y = Snapshot(forecast = "x", forecastAt = now - 24 * H, failedAt = now, offline = true)
        // a failure from this screen's attempt is said
        assertEquals("No internet. Showing the forecast from Tue 2:15 PM.", st(y, attempt = now - 1000))
        assertEquals("Update failed. Showing the forecast from Tue 2:15 PM.", st(y.copy(offline = false), attempt = now))
        // an old failure found on waking is not: the page waits for the network instead
        assertEquals("Waiting for Wi-Fi. Showing the forecast from Tue 2:15 PM.", st(y, waiting = true))
        assertEquals("Older forecast, from Tue 2:15 PM.", st(y))
        assertEquals("Older forecast, from 7:15 AM.", st(Snapshot(forecast = "x", forecastAt = now - 7 * H)))
        assertEquals("No forecast saved yet.", st(null))
        assertEquals("Waiting for Wi-Fi", st(null, waiting = true))
        // an estimate carries its saved time itself: the line says only what is happening
        assertEquals("", st(y, shown = true))
        assertEquals("Waiting for Wi-Fi", st(y, waiting = true, shown = true))
        assertEquals("No internet", st(y, shown = true, attempt = now))
        // a failure before the last good forecast is old news
        assertEquals("As of 2:10 PM", st(s.copy(failedAt = now - H, offline = true), attempt = now - 2 * H))
    }

    @Test fun alertStatesNeverClaimNoneWithoutAFreshCheck() {
        val pa = Place.of(OpenMeteo.parseGeocode(res("geocode_springfield.json"))[0])
        val storm = Snapshot(alerts = res("alerts_winter_storm.json"), alertsAt = now - 10 * 60_000)
        val a = storm.alertState(pa, now) as AlertState.Active
        assertEquals(1, a.alerts.size)
        val calm = Snapshot(alerts = res("alerts_empty.json"), alertsAt = now - 10 * 60_000)
        assertTrue(calm.alertState(pa, now) is AlertState.None)
        assertTrue(calm.alertState(pa, now + 2 * H) is AlertState.NotChecked)                       // over an hour old
        assertTrue(calm.copy(alertsFailedAt = now - 60_000).alertState(pa, now) is AlertState.NotChecked)  // failed since
        assertTrue(Snapshot().alertState(pa, now) is AlertState.NotChecked)
        assertTrue(calm.copy(covered = false).alertState(pa, now) is AlertState.Unavailable)
        val london = pa.copy(id = "p:51.51,-0.13", countryCode = "GB")
        assertTrue(calm.alertState(london, now) is AlertState.Unavailable)
        // the storm ends Thursday 7 AM: after that, nothing active
        assertTrue(storm.copy(alertsAt = now + 18 * H).alertState(pa, now + 18 * H) is AlertState.None)
    }

    // ------------------------------------------------------------------ requests

    @Test fun requestRules() {
        assertEquals("39.92", Policy.coord(39.9242)); assertEquals("-83.81", Policy.coord(-83.8088)); assertEquals("0.00", Policy.coord(-0.001))
        val u = OpenMeteo.forecastUrl(39.9242, -83.8088)
        assertTrue(u.startsWith("https://api.open-meteo.com/v1/forecast?latitude=39.92&longitude=-83.81&"))
        assertTrue(u.contains("forecast_days=10") && u.contains("timeformat=unixtime") && u.contains("timezone=auto"))
        assertTrue(u.contains("hourly=temperature_2m,") && u.contains("daily=weather_code,"))
        assertTrue(OpenMeteo.airUrl(39.9242, -83.8088).contains("latitude=39.92&longitude=-83.81&current=us_aqi"))
        assertTrue(Policy.dueOnOpen(null, now))
        assertFalse(Policy.dueOnOpen(now - 29 * 60_000, now))
        assertTrue(Policy.dueOnOpen(now - 31 * 60_000, now))
        assertTrue(Policy.dueOnOpen(now + 10 * 60_000, now))          // the clock went back
        assertTrue(Policy.pointsDue(null, now)); assertFalse(Policy.pointsDue(now - 29 * 24 * H, now)); assertTrue(Policy.pointsDue(now - 31 * 24 * H, now))
    }

    @Test fun updateCooldown() {
        val c = Policy.Cooldown()
        assertTrue(c.tap("a", now))
        assertFalse(c.tap("a", now + 30_000))
        assertFalse(c.tap("a", now + 59_999))
        assertTrue(c.tap("b", now + 1_000))             // another place is its own
        assertTrue(c.tap("a", now + 60_000))
    }

    @Test fun retryAfter() {
        assertEquals(now + 120_000, Policy.retryAfter("120", now))
        assertEquals(1795032000000L, Policy.retryAfter("Wed, 18 Nov 2026 20:00:00 GMT", now))
        assertNull(Policy.retryAfter(null, now)); assertNull(Policy.retryAfter("soon", now))
        assertEquals(now + 24 * H, Policy.retryAfter("999999", now))
    }

    @Test fun widgetPassesFetchEachPlaceOnce() {
        val pa = Place("p:39.92,-83.81", "Springfield", "Ohio", "United States", "US", 39.92, -83.81)
        val de = Place("p:39.74,-75.55", "Wilmington", "Delaware", "United States", "US", 39.74, -75.55)
        val gb = Place("p:51.51,-0.13", "London", "England", "United Kingdom", "GB", 51.51, -0.13)
        val list = PlaceList(listOf(pa, de, gb), pa.id)
        val b = listOf(WidgetBinding(1, null), WidgetBinding(2, pa.id), WidgetBinding(3, pa.id), WidgetBinding(4, gb.id), WidgetBinding(5, "gone"))
        assertEquals(listOf(pa, gb), Policy.widgetPlaces(b, list))
        assertEquals(72, Policy.dailyRequests(listOf(pa), 1))
        assertEquals(24 * 3 + 24 * 2, Policy.dailyRequests(listOf(pa, gb), 1))
        assertEquals(24, Policy.dailyRequests(listOf(pa), 3))
        assertEquals(0, Policy.dailyRequests(listOf(pa), 0))
        val ten = (0 until 10).map { pa.copy(id = "p:$it") }
        assertEquals(720, Policy.dailyRequests(ten, 1))
        assertEquals(288, Policy.dailyRequests(ten.take(4), 1))
    }

    // ------------------------------------------------------------------ places

    @Test fun placesAddDefaultOrderRemove() {
        val found = OpenMeteo.parseGeocode(res("geocode_springfield.json")).map(Place::of)
        var l = PlaceList()
        l = l.add(found[0]).first
        assertEquals(found[0].id, l.default!!.id)                   // the first place is the default
        assertEquals(PlaceList.Added.ALREADY_THERE, l.add(found[0]).second)
        l = l.add(found[1]).first.add(found[2]).first
        assertEquals(found[0].id, l.default!!.id)
        l = l.makeDefault(found[2].id); assertEquals(found[2].id, l.defaultId)
        l = l.moveUp(found[2].id); assertEquals(listOf(found[0], found[2], found[1]).map { it.id }, l.places.map { it.id })
        assertFalse(l.canMoveUp(found[0].id)); assertFalse(l.canMoveDown(found[1].id))
        // Here goes first, and saved places never move above it
        val g = IpApi.parse(res("ipapi_ok.json"))!!
        l = l.setHere(Place.here(g)).first
        assertEquals(Place.HERE_ID, l.places[0].id)
        assertFalse(l.canMoveUp(found[0].id))
        assertEquals(l, l.moveDown(Place.HERE_ID))
        // removing the default passes it on
        l = l.remove(found[2].id)
        assertEquals(Place.HERE_ID, l.defaultId)
        assertEquals(l, PlaceList.decode(l.encode()))
        // ten at most
        var full = PlaceList()
        repeat(12) { i -> full = full.add(found[0].copy(id = "p:$i")).first }
        assertEquals(10, full.places.size)
        assertEquals(PlaceList.Added.FULL, full.add(found[1]).second)
        assertEquals(PlaceList(), PlaceList.decode("{broken"))
    }

    @Test fun removingAWidgetsPlaceNamesTheWidgets() {
        val a = Place("p:1", "A", "", "", "US", 1.0, 1.0); val b = Place("p:2", "B", "", "", "US", 2.0, 2.0)
        val l = PlaceList(listOf(a, b), a.id)
        val ws = listOf(WidgetBinding(1, null), WidgetBinding(2, b.id), WidgetBinding(3, a.id))
        assertEquals(listOf(3), l.affected(a.id, ws).map { it.widgetId })      // widget 1 follows the default on to B
        assertEquals(listOf(2), l.affected(b.id, ws).map { it.widgetId })
        val one = PlaceList(listOf(a), a.id)
        assertEquals(listOf(1, 3), one.affected(a.id, ws).map { it.widgetId }) // nothing left to follow
        assertNull(l.remove(a.id).resolve(WidgetBinding(3, a.id)))             // it then says "Choose a place"
        assertEquals(ws, PlaceList.decodeBindings(PlaceList.encodeBindings(ws)))
    }

    // ------------------------------------------------------------------ cache

    @Test fun cacheFileIsWholeOrOld() {
        val dir = Files.createTempDirectory("wx").toFile()
        val file = File(dir, "place.json")
        val s = Snapshot(forecast = res("forecast_springfield.json"), forecastAt = now, alerts = res("alerts_empty.json"), alertsAt = now, covered = true, coveredAt = now)
        AtomicFiles.write(file, s.encode())
        assertEquals(s, Snapshot.decode(AtomicFiles.read(file)))
        assertNotNull(Snapshot.decode(AtomicFiles.read(file))!!.forecastOrNull())
        // a write that died half way leaves a temporary file: the kept snapshot is still the old one
        File(dir, "place.json.tmp").writeText("{\"forecast\":\"trunc")
        assertEquals(s, Snapshot.decode(AtomicFiles.read(file)))
        assertNull(Snapshot.decode("{\"forecast\":\"trunc"))
        assertNull(AtomicFiles.read(File(dir, "missing.json")))
        dir.deleteRecursively()
    }
}
