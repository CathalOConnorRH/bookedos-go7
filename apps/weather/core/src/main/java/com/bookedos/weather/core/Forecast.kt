// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * A forecast as the app holds it, always in the provider's base units: °C, km/h, mm (snowfall cm), hPa, metres of
 * visibility. Units.kt turns them into the person's units when shown. Every value may be missing (null): a missing
 * value reads "Not available", never zero.
 *
 * Times are instants (epoch milliseconds). The place's own time zone ([Forecast.zone]) only decides how they are
 * printed, so a repeated hour at the end of daylight saving time is two different instants, never one.
 */

data class Current(
    val time: Long,
    val temp: Double?, val feels: Double?, val code: Int?, val humidity: Double?,
    val windSpeed: Double?, val windDir: Double?, val gusts: Double?, val pressure: Double?, val isDay: Boolean?,
)

data class Hour(
    val time: Long,
    val temp: Double?, val feels: Double?, val code: Int?, val humidity: Double?, val dewPoint: Double?,
    val pressure: Double?, val visibility: Double?, val chance: Double?, val precip: Double?, val snow: Double?,
    val windSpeed: Double?, val windDir: Double?, val gusts: Double?, val uv: Double?, val isDay: Boolean?,
)

data class Day(
    val date: LocalDate,
    val code: Int?, val high: Double?, val low: Double?, val sunrise: Long?, val sunset: Long?, val uvMax: Double?,
    val precipSum: Double?, val snowSum: Double?, val chanceMax: Double?, val windMax: Double?, val gustMax: Double?,
    val windDir: Double?,
)

data class Forecast(
    val lat: Double, val lon: Double, val zone: ZoneId,
    val current: Current?, val hours: List<Hour>, val days: List<Day>,
) {
    /** The hour whose hour-long period holds [t], by its valid time, or null. */
    fun hourAt(t: Long): Hour? = hours.lastOrNull { it.time <= t && t < it.time + HOUR_MS }

    /** The day of [date] in the place's time zone, or null when the forecast does not cover it. */
    fun day(date: LocalDate): Day? = days.firstOrNull { it.date == date }

    /** The hours of [date] in the place's time zone, in order. */
    fun hoursOf(date: LocalDate): List<Hour> = hours.filter { Times.date(it.time, zone) == date }

    /** The last instant this forecast says anything about. */
    val end: Long get() = hours.lastOrNull()?.let { it.time + HOUR_MS } ?: 0L

    companion object { const val HOUR_MS = 3_600_000L }
}

class ForecastError(msg: String) : Exception(msg)

/** Open-Meteo's forecast, geocoding and air quality answers (https://open-meteo.com/en/docs). */
object OpenMeteo {
    const val FORECAST = "https://api.open-meteo.com/v1/forecast"
    const val GEOCODING = "https://geocoding-api.open-meteo.com/v1/search"
    const val AIR = "https://air-quality-api.open-meteo.com/v1/air-quality"

    val CURRENT_FIELDS = listOf("temperature_2m", "apparent_temperature", "weather_code", "relative_humidity_2m",
        "wind_speed_10m", "wind_direction_10m", "wind_gusts_10m", "pressure_msl", "is_day")
    val HOURLY_FIELDS = listOf("temperature_2m", "apparent_temperature", "weather_code", "relative_humidity_2m",
        "dew_point_2m", "pressure_msl", "visibility", "precipitation_probability", "precipitation", "snowfall",
        "wind_speed_10m", "wind_direction_10m", "wind_gusts_10m", "uv_index", "is_day")
    val DAILY_FIELDS = listOf("weather_code", "temperature_2m_max", "temperature_2m_min", "sunrise", "sunset",
        "uv_index_max", "precipitation_sum", "snowfall_sum", "precipitation_probability_max", "wind_speed_10m_max",
        "wind_gusts_10m_max", "wind_direction_10m_dominant")
    const val DAYS = 10

    /**
     * One request for a place: current, hourly for all 10 days (so every day's sheet has its chart) and daily for 10
     * days, in base units, times as instants, the place's own time zone. Coordinates rounded to 0.01°.
     */
    fun forecastUrl(lat: Double, lon: Double): String =
        "$FORECAST?latitude=${Policy.coord(lat)}&longitude=${Policy.coord(lon)}" +
            "&current=${CURRENT_FIELDS.joinToString(",")}&hourly=${HOURLY_FIELDS.joinToString(",")}" +
            "&daily=${DAILY_FIELDS.joinToString(",")}&timezone=auto&forecast_days=$DAYS&timeformat=unixtime"

    fun airUrl(lat: Double, lon: Double): String =
        "$AIR?latitude=${Policy.coord(lat)}&longitude=${Policy.coord(lon)}&current=us_aqi&hourly=us_aqi" +
            "&timezone=auto&forecast_days=1&timeformat=unixtime"

    /** A search by name, or by postal code within [country] (two letters) when given. */
    fun geocodeUrl(query: String, country: String? = null): String =
        "$GEOCODING?name=${java.net.URLEncoder.encode(query.trim(), "UTF-8")}&count=20&language=en&format=json" +
            (country?.let { "&countryCode=$it" } ?: "")

    // ------------------------------------------------------------------ forecast

    fun parseForecast(text: String): Forecast {
        val o = try { Json.obj(text) } catch (e: Json.JsonError) { throw ForecastError("not a forecast: ${e.message}") }
        o.str("error")?.let { throw ForecastError("provider error") }
        if (o["error"] == true) throw ForecastError(o.str("reason") ?: "provider error")
        val zone = o.str("timezone")?.let { runCatching { ZoneId.of(it) }.getOrNull() }
            ?: o.num("utc_offset_seconds")?.let { ZoneOffset.ofTotalSeconds(it.toInt()) }
            ?: throw ForecastError("no time zone")
        val lat = o.num("latitude") ?: throw ForecastError("no latitude")
        val lon = o.num("longitude") ?: throw ForecastError("no longitude")

        val h = o.objOrNull("hourly") ?: throw ForecastError("no hourly")
        val ht = times(h.listOrNull("time") ?: throw ForecastError("no hourly times"), zone)
        if (ht.isEmpty()) throw ForecastError("no hours")
        fun hv(k: String) = values(h.listOrNull(k), ht.size)
        val temp = hv("temperature_2m"); val feels = hv("apparent_temperature"); val code = hv("weather_code")
        val hum = hv("relative_humidity_2m"); val dew = hv("dew_point_2m"); val pres = hv("pressure_msl")
        val vis = hv("visibility"); val chance = hv("precipitation_probability"); val precip = hv("precipitation")
        val snow = hv("snowfall"); val ws = hv("wind_speed_10m"); val wd = hv("wind_direction_10m")
        val gust = hv("wind_gusts_10m"); val uv = hv("uv_index"); val day = hv("is_day")
        val hours = ht.indices.mapNotNull { i ->
            val t = ht[i] ?: return@mapNotNull null
            Hour(t, temp[i], feels[i], code[i]?.toInt(), hum[i], dew[i], pres[i], vis[i], chance[i], precip[i], snow[i],
                ws[i], wd[i], gust[i], uv[i], day[i]?.let { it >= 0.5 })
        }.sortedBy { it.time }.distinctBy { it.time }

        val d = o.objOrNull("daily") ?: throw ForecastError("no daily")
        val dl = d.listOrNull("time") ?: throw ForecastError("no daily times")
        val dates = dl.map { dateOf(it, zone) }
        fun dv(k: String) = values(d.listOrNull(k), dl.size)
        fun dt(k: String) = d.listOrNull(k).let { l -> List(dl.size) { i -> l?.getOrNull(i)?.let { instant(it, zone) } } }
        val dCode = dv("weather_code"); val hi = dv("temperature_2m_max"); val lo = dv("temperature_2m_min")
        val rise = dt("sunrise"); val set = dt("sunset"); val uvMax = dv("uv_index_max"); val pSum = dv("precipitation_sum")
        val sSum = dv("snowfall_sum"); val cMax = dv("precipitation_probability_max"); val wMax = dv("wind_speed_10m_max")
        val gMax = dv("wind_gusts_10m_max"); val wDir = dv("wind_direction_10m_dominant")
        val days = dates.indices.mapNotNull { i ->
            val date = dates[i] ?: return@mapNotNull null
            Day(date, dCode[i]?.toInt(), hi[i], lo[i], rise[i], set[i], uvMax[i], pSum[i], sSum[i], cMax[i], wMax[i], gMax[i], wDir[i])
        }.sortedBy { it.date }.distinctBy { it.date }
        if (days.isEmpty()) throw ForecastError("no days")

        val current = o.objOrNull("current")?.let { c ->
            val t = c["time"]?.let { instant(it, zone) } ?: return@let null
            Current(t, c.num("temperature_2m"), c.num("apparent_temperature"), c.num("weather_code")?.toInt(),
                c.num("relative_humidity_2m"), c.num("wind_speed_10m"), c.num("wind_direction_10m"), c.num("wind_gusts_10m"),
                c.num("pressure_msl"), c.num("is_day")?.let { it >= 0.5 })
        }
        return Forecast(lat, lon, zone, current, hours, days)
    }

    /** Values of an array, null where missing, padded with null to [n]. */
    private fun values(l: List<Any?>?, n: Int): List<Double?> =
        List(n) { i -> (l?.getOrNull(i) as? Number)?.toDouble()?.takeIf { !it.isNaN() } }

    /**
     * Times as instants. Numbers are Unix seconds. Text is a local time in [zone]; a local hour that happens twice (the
     * end of daylight saving time) is the earlier instant the first time and the later one the second time.
     */
    internal fun times(l: List<Any?>, zone: ZoneId): List<Long?> {
        var last = Long.MIN_VALUE
        return l.map { v ->
            val t = when (v) {
                is Number -> v.toLong() * 1000
                is String -> runCatching { LocalDateTime.parse(v) }.getOrNull()?.let { ldt ->
                    val offsets = zone.rules.getValidOffsets(ldt)
                    when {
                        offsets.isEmpty() -> ldt.atZone(zone).toInstant().toEpochMilli()  // a skipped hour: moved on
                        else -> offsets.map { ldt.toInstant(it).toEpochMilli() }.sorted().firstOrNull { it > last }
                            ?: ldt.toInstant(offsets.first()).toEpochMilli()
                    }
                }
                else -> null
            }
            if (t != null) last = t
            t
        }
    }

    private fun instant(v: Any, zone: ZoneId): Long? = when (v) {
        is Number -> v.toLong() * 1000
        is String -> runCatching { LocalDateTime.parse(v).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        else -> null
    }

    /** A daily time: Unix seconds of the local midnight, or "2026-11-18". */
    private fun dateOf(v: Any?, zone: ZoneId): LocalDate? = when (v) {
        is Number -> Times.date(v.toLong() * 1000, zone)
        is String -> runCatching { LocalDate.parse(v) }.getOrNull()
        else -> null
    }

    // ------------------------------------------------------------------ geocoding

    /** One search answer: a town with its region and country. */
    data class Found(val name: String, val region: String, val country: String, val countryCode: String,
                     val lat: Double, val lon: Double, val zone: String?)

    /** Search results; none (no "results" at all is Open-Meteo's empty answer). */
    fun parseGeocode(text: String): List<Found> {
        val o = Json.obj(text)
        if (o["error"] == true) throw ForecastError(o.str("reason") ?: "search error")
        return (o.listOrNull("results") ?: return emptyList()).mapNotNull { r ->
            @Suppress("UNCHECKED_CAST") val m = r as? Map<String, Any?> ?: return@mapNotNull null
            val lat = m.num("latitude") ?: return@mapNotNull null
            val lon = m.num("longitude") ?: return@mapNotNull null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
            Found(m.str("name") ?: return@mapNotNull null, m.str("admin1") ?: "", m.str("country") ?: "",
                m.str("country_code") ?: "", lat, lon, m.str("timezone"))
        }.distinctBy { listOf(it.name, it.region, it.country, Policy.coord(it.lat), Policy.coord(it.lon)) }
    }

    // ------------------------------------------------------------------ air quality

    data class Air(val time: Long, val usAqi: Int)

    /** The current US AQI (by valid time: the current block, else the hour holding [now]), or null. */
    fun parseAir(text: String, now: Long): Air? {
        val o = Json.obj(text)
        if (o["error"] == true) throw ForecastError(o.str("reason") ?: "air quality error")
        val zone = o.str("timezone")?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC
        o.objOrNull("current")?.let { c ->
            val t = c["time"]?.let { instant(it, zone) }
            val v = c.num("us_aqi")
            if (t != null && v != null && kotlin.math.abs(now - t) <= 2 * Forecast.HOUR_MS) return Air(t, v.toInt())
        }
        val h = o.objOrNull("hourly") ?: return null
        val ts = times(h.listOrNull("time") ?: return null, zone)
        val vs = values(h.listOrNull("us_aqi"), ts.size)
        for (i in ts.indices) {
            val t = ts[i] ?: continue
            if (t <= now && now < t + Forecast.HOUR_MS) return vs[i]?.let { Air(t, it.toInt()) }
        }
        return null
    }
}
