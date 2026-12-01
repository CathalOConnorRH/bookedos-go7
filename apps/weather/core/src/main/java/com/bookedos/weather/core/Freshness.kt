// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import java.time.LocalDate

/**
 * How old a forecast is, and which of its periods stand for "now" (design.md, "Offline and stale data"):
 * - periods are chosen by their valid time, never by their place in an array;
 * - a past hour is never shown as now: the next hours start after the present hour;
 * - what Now, Places and the widgets show for a saved forecast of any age is Present.of (the labelled estimate, up to
 *   72 hours); this file says how old it is and which periods are still ahead.
 */
object Freshness {
    enum class Age { FRESH, OLDER, STALE }

    const val OLDER_MS = 6 * 3_600_000L
    const val STALE_MS = 24 * 3_600_000L

    fun age(fetchedAt: Long, now: Long): Age = when {
        now - fetchedAt > STALE_MS -> Age.STALE
        now - fetchedAt > OLDER_MS -> Age.OLDER
        else -> Age.FRESH
    }

    /** The conditions Now shows big, with the instant they are valid for. */
    data class Conditions(
        val validAt: Long, val temp: Double?, val feels: Double?, val code: Int?, val isDay: Boolean,
        val humidity: Double?, val windSpeed: Double?, val windDir: Double?, val gusts: Double?, val pressure: Double?,
        val uv: Double?, val visibility: Double?, val dewPoint: Double?,
    )

    /** The provider's current block when it is valid now (within its hour) and has a temperature, filled from the hour. */
    fun current(f: Forecast, now: Long): Conditions? {
        val c = f.current?.takeIf { now - it.time in -15 * 60_000L..Forecast.HOUR_MS && it.temp != null } ?: return null
        val hour = f.hourAt(now)
        return Conditions(c.time, c.temp, c.feels ?: hour?.feels, c.code ?: hour?.code, c.isDay ?: hour?.isDay ?: true, c.humidity ?: hour?.humidity,
            c.windSpeed ?: hour?.windSpeed, c.windDir ?: hour?.windDir, c.gusts ?: hour?.gusts, c.pressure ?: hour?.pressure,
            hour?.uv, hour?.visibility, hour?.dewPoint)
    }

    /** An hour's values as the conditions shown for it. */
    fun ofHour(h: Hour): Conditions = Conditions(h.time, h.temp, h.feels, h.code, h.isDay ?: true, h.humidity, h.windSpeed, h.windDir,
        h.gusts, h.pressure, h.uv, h.visibility, h.dewPoint)

    /** The hours after the present one, every [step] hours, [count] of them: never a past hour. */
    fun nextHours(f: Forecast, now: Long, count: Int, step: Int = 1): List<Hour> {
        val s = maxOf(1, step)
        return f.hours.filter { it.time > now }.filterIndexed { i, _ -> i % s == 0 }.take(count)
    }

    /** The hours from the one holding [now] on, [count] of them (the Hours page: the present hour first, by its time). */
    fun hoursFrom(f: Forecast, now: Long, count: Int): List<Hour> =
        f.hours.filter { it.time + Forecast.HOUR_MS > now }.take(count)

    fun today(f: Forecast, now: Long): LocalDate = Times.date(now, f.zone)

    /** The days from today on, in the place's time zone (a past day is never "Today"). */
    fun days(f: Forecast, now: Long): List<Day> { val t = today(f, now); return f.days.filter { !it.date.isBefore(t) } }
}
