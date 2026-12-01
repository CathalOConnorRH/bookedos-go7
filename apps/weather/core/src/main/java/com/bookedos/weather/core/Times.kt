// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Times as the pages print them: absolute, never "5 min ago" (a relative time would have to change by itself on the
 * panel). Clock times are 12 hour ("2:15 PM"), US English.
 */
object Times {
    private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val MONTH_DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US)

    fun date(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

    /** "2:15 PM". */
    fun clock(t: Long, zone: ZoneId): String = Instant.ofEpochMilli(t).atZone(zone).format(CLOCK)

    /** "3 PM" on the hour, else "3:30 PM". */
    fun hour(t: Long, zone: ZoneId): String {
        val z = Instant.ofEpochMilli(t).atZone(zone)
        val h = if (z.hour % 12 == 0) 12 else z.hour % 12
        val ap = if (z.hour < 12) "AM" else "PM"
        return if (z.minute == 0) "$h $ap" else "$h:${"%02d".format(z.minute)} $ap"
    }

    /** "Tue". */
    fun weekday(d: LocalDate): String = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)

    /** "Today", "Tomorrow", then "Fri 20". */
    fun dayLabel(d: LocalDate, today: LocalDate): String = when (d) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        else -> "${weekday(d)} ${d.dayOfMonth}"
    }

    /** "Friday, November 20" for a sheet's title. */
    fun dayLong(d: LocalDate): String =
        "${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)}, ${d.month.getDisplayName(TextStyle.FULL, Locale.US)} ${d.dayOfMonth}"

    /**
     * A moment printed against [now]: "2:15 PM" today, "Tue 2:15 PM" within the week, "Nov 11, 2:15 PM" before that.
     */
    fun stamp(t: Long, zone: ZoneId, now: Long): String {
        val d = date(t, zone); val today = date(now, zone)
        return when {
            d == today -> clock(t, zone)
            kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(d, today)) < 6 -> "${weekday(d)} ${clock(t, zone)}"
            else -> "${Instant.ofEpochMilli(t).atZone(zone).format(MONTH_DAY)}, ${clock(t, zone)}"
        }
    }

    /** The end of an alert: "7 AM" today, else "Wed 7 AM". */
    fun until(t: Long, zone: ZoneId, now: Long): String {
        val d = date(t, zone)
        return if (d == date(now, zone)) hour(t, zone) else "${weekday(d)} ${hour(t, zone)}"
    }
}
