// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** The providers' answers, read from fixtures written to their documented shapes. */
class ParseTest {
    private fun res(name: String) = javaClass.classLoader.getResource(name)!!.readText()
    private val ny = ZoneId.of("America/New_York")
    /** 2026-11-18 2:15 PM in Springfield. */
    private val now = 1795029300000L

    @Test fun forecastHasTenDaysOfHoursAndDays() {
        val f = OpenMeteo.parseForecast(res("forecast_springfield.json"))
        assertEquals(ny, f.zone)
        assertEquals(240, f.hours.size)
        assertEquals(10, f.days.size)
        assertEquals(LocalDate.of(2026, 11, 18), f.days[0].date)
        assertEquals(LocalDate.of(2026, 11, 27), f.days[9].date)
        val c = f.current!!
        assertEquals(now, c.time)
        assertEquals(-0.7, c.temp!!, 1e-9)
        assertEquals(3, c.code)
        assertEquals(40.2, c.gusts!!, 1e-9)
        // every field of an hour is read
        val h = f.hourAt(now)!!
        assertEquals("2 PM", Times.hour(h.time, ny))
        listOf(h.temp, h.feels, h.humidity, h.dewPoint, h.pressure, h.visibility, h.chance, h.precip, h.snow, h.windSpeed,
            h.windDir, h.gusts, h.uv).forEach { assertNotNull(it) }
        assertEquals(true, h.isDay)
        val d = f.days[0]
        assertEquals("6:58 AM", Times.clock(d.sunrise!!, ny))
        assertEquals("4:42 PM", Times.clock(d.sunset!!, ny))
        listOf(d.high, d.low, d.uvMax, d.precipSum, d.snowSum, d.chanceMax, d.windMax, d.gustMax, d.windDir).forEach { assertNotNull(it) }
        // the day's 24 hours, by local date
        assertEquals(24, f.hoursOf(d.date).size)
    }

    @Test fun missingValuesStayMissing() {
        val f = OpenMeteo.parseForecast(res("forecast_missing.json"))
        assertEquals(6, f.hours.size)
        assertNull(f.hours[1].temp)                  // null in the array
        assertNull(f.hours[5].temp)                  // array shorter than the times
        assertNull(f.hours[2].code)
        assertNull(f.hours[0].chance)
        assertNull(f.hours[0].humidity)              // field not asked for at all
        assertNull(f.current!!.temp)                 // never zero
        assertNull(f.days[1].high)
        assertEquals("Not available", Wmo.words(f.hours[2].code))
        assertEquals("--", Units.US.t(f.hours[1].temp))
        assertEquals("Not available", Units.US.tFull(null))
    }

    @Test fun repeatedHourAtTheEndOfDaylightSavingIsTwoInstants() {
        val f = OpenMeteo.parseForecast(res("forecast_dst_iso.json"))
        assertEquals(5, f.hours.size)
        val t = f.hours.map { it.time }
        assertEquals(t.sorted(), t)
        for (i in 1 until t.size) assertEquals(3_600_000L, t[i] - t[i - 1])
        // the two 1 AM hours are an hour apart and keep their own values
        assertEquals(9.5, f.hours[1].temp!!, 1e-9)
        assertEquals(9.0, f.hours[2].temp!!, 1e-9)
        assertEquals("1 AM", Times.hour(t[1], ny)); assertEquals("1 AM", Times.hour(t[2], ny))
        assertEquals("6:31 AM", Times.clock(f.days[0].sunrise!!, ny))
    }

    @Test fun providerErrorsAndJunkAreRefused() {
        for (body in listOf(res("forecast_error.json"), "", "<html>Bad gateway</html>", "{\"hourly\":{}}", "[1,2]")) {
            try { OpenMeteo.parseForecast(body); fail("accepted: $body") } catch (_: ForecastError) {}
        }
    }

    @Test fun geocodingResults() {
        val r = OpenMeteo.parseGeocode(res("geocode_springfield.json"))
        assertEquals(3, r.size)                       // the one with a latitude of 91 is dropped
        assertEquals("Springfield", r[0].name)
        assertEquals("Ohio", r[0].region)
        assertEquals("United States", r[0].country)
        assertEquals("US", r[0].countryCode)
        assertEquals("America/New_York", r[0].zone)
        assertEquals(39.9242, r[0].lat, 1e-9)
        assertEquals("Ohio, United States", Place.of(r[0]).subtitle)
        assertTrue(OpenMeteo.parseGeocode(res("geocode_empty.json")).isEmpty())
        assertEquals(1, OpenMeteo.parseGeocode(res("geocode_45502.json")).size)
    }

    @Test fun zipCodesAreTriedInTheUsFirst() {
        assertTrue(Search.isZip("45502")); assertTrue(Search.isZip(" 45502 "))
        assertFalse(Search.isZip("4550")); assertFalse(Search.isZip("455021")); assertFalse(Search.isZip("Paris"))
        val u = Search.urls("45502")
        assertEquals(2, u.size)
        assertTrue(u[0].contains("name=45502") && u[0].endsWith("&countryCode=US"))
        assertFalse(u[1].contains("countryCode"))
        assertEquals(1, Search.urls("Springfield").size)
        assertTrue(Search.urls("St. Louis")[0].contains("name=St.+Louis"))
        assertFalse(Search.usable(" a "))
    }

    @Test fun airQualityByValidTime() {
        val a = OpenMeteo.parseAir(res("air_quality.json"), now)!!
        assertEquals(42, a.usAqi)
        assertEquals("42 Good", Units.aqi(a.usAqi))
        // hours later, the current block is too old: the hour holding the time is used, and it is missing
        assertNull(OpenMeteo.parseAir(res("air_quality.json"), now + 4 * 3_600_000L))
    }

    @Test fun nwsAlerts() {
        val l = Nws.parseAlerts(res("alerts_winter_storm.json"))
        assertEquals(2, l.size)                       // the test message is dropped
        val w = l[0]
        assertEquals("Winter Storm Warning", w.event)
        assertEquals("Severe", w.severity)
        assertTrue(w.headline.startsWith("Winter Storm Warning issued"))
        assertTrue(w.description.contains("6 to 9 inches"))
        assertTrue(w.instruction.contains("flashlight"))
        assertEquals("Thu 7 AM", Times.until(w.until!!, ny, now))
        assertNotNull(w.effective); assertNotNull(w.expires)
        assertTrue(w.activeAt(now))
        assertFalse(l[1].activeAt(now))               // the wind advisory expired yesterday
        assertTrue(Nws.parseAlerts(res("alerts_empty.json")).isEmpty())
        try { Nws.parseAlerts(res("alerts_problem.json")); fail("a problem answer read as no alerts") } catch (_: ForecastError) {}
        assertEquals("https://api.weather.gov/alerts/active?point=39.92,-83.81", Nws.alertsUrl(39.9242, -83.8088))
    }

    @Test fun nwsPoints() {
        assertTrue(Nws.parsePoints(res("points_ok.json")))
        assertFalse(Nws.parsePoints(res("points_outside.json")))
    }

    @Test fun ipLookup() {
        val g = IpApi.parse(res("ipapi_ok.json"))!!
        assertEquals("Springfield, Ohio, US. Use it?", g.question)
        val p = Place.here(g)
        assertTrue(p.here); assertEquals("Approximate", p.subtitle); assertTrue(p.us)
        // the address is not part of what is kept
        assertFalse(p.toMap().values.any { it == "203.0.113.7" })
        assertNull(IpApi.parse(res("ipapi_error.json")))
        assertNull(IpApi.parse("{\"city\":\"X\",\"latitude\":0,\"longitude\":0}"))
        assertNull(IpApi.parse("not json"))
    }

    @Test fun jsonRoundTrip() {
        val m = linkedMapOf("a" to "x\"y\n\u0001", "b" to listOf(1, 2.5, null, true), "c" to mapOf("d" to -0.25))
        val back = Json.parse(Json.write(m)) as Map<*, *>
        assertEquals("x\"y\n\u0001", back["a"])
        assertEquals(listOf(1.0, 2.5, null, true), back["b"])
        assertEquals(-0.25, (back["c"] as Map<*, *>)["d"])
        assertEquals("\u00b0C", Json.parse("\"\\u00b0C\""))
        for (bad in listOf("{", "[1,", "{\"a\" 1}", "tru", "\"open", "{} x")) {
            try { Json.parse(bad); fail("accepted $bad") } catch (_: Json.JsonError) {}
        }
    }
}
