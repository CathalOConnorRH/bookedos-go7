// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.model

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * One alarm: a wall-clock time, the days it repeats on, and what it is called.
 *
 * [days] is a bit mask, Monday in bit 0 through Sunday in bit 6, the same layout Google Clock keeps
 * (its Mon-Fri alarm is 31, its weekend one 96), so an alarm carried across reads the same. No days
 * means once: it rings at the next [hour]:[minute] and then turns itself off.
 *
 * [snoozedUntil] is an instant, not a wall time: a snooze is "ten minutes from now" and must not move
 * when the clock or the zone does. 0 is no snooze.
 *
 * [pendingAt] is what was last handed to AlarmManager for this alarm, kept so a restart can tell an
 * alarm that came due while the device was off (see [Schedule.missedOnBoot]). 0 is nothing pending.
 *
 * [skipDay] is the local date (epoch day) of the one occurrence of a repeating alarm that is not to ring, set
 * from its upcoming notice's Skip. A date, not an instant, the other way round from a snooze: a skip means "not
 * on Thursday", which belongs to the wall-clock schedule like the hour and the days, and must still mean
 * Thursday's 7:00 after the zone changes. 0 is none. Spent once that day's time has passed.
 */
data class Alarm(
    val id: Long,
    val hour: Int,
    val minute: Int,
    val days: Int = 0,
    val enabled: Boolean = true,
    val label: String = "",
    /** A sound file's path, or "" for the device's alarm sound. */
    val sound: String = "",
    val snoozedUntil: Long = 0L,
    val pendingAt: Long = 0L,
    val skipDay: Long = 0L,
) {
    val repeats: Boolean get() = days and Days.ALL != 0

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("hour", hour).put("minute", minute).put("days", days)
        .put("enabled", enabled).put("label", label).put("sound", sound)
        .put("snoozedUntil", snoozedUntil).put("pendingAt", pendingAt).put("skipDay", skipDay)

    companion object {
        fun fromJson(o: JSONObject) = Alarm(
            id = o.getLong("id"),
            hour = o.getInt("hour").coerceIn(0, 23),
            minute = o.getInt("minute").coerceIn(0, 59),
            days = o.optInt("days", 0) and Days.ALL,
            enabled = o.optBoolean("enabled", true),
            label = o.optString("label", ""),
            sound = o.optString("sound", ""),
            snoozedUntil = o.optLong("snoozedUntil", 0L),
            pendingAt = o.optLong("pendingAt", 0L),
            skipDay = o.optLong("skipDay", 0L),
        )
    }
}

/** The day mask: Monday is bit 0, Sunday bit 6. */
object Days {
    const val ALL = 0x7F
    const val WEEKDAYS = 0x1F
    const val WEEKEND = 0x60

    fun bit(d: DayOfWeek): Int = 1 shl (d.value - 1)
    fun has(mask: Int, d: DayOfWeek): Boolean = mask and bit(d) != 0
    fun toggle(mask: Int, d: DayOfWeek): Int = mask xor bit(d)

    /** The seven days in the order the week is shown, starting from [first]. */
    fun week(first: DayOfWeek): List<DayOfWeek> = (0L until 7L).map { first.plus(it) }

    /**
     * How a repeat reads in a list: "Every day", "Weekdays", "Weekends", "Once", or the days in the week's
     * order, "Mon, Wed, Fri". A single day is spelled out, "Tuesdays".
     */
    fun summary(mask: Int, first: DayOfWeek = DayOfWeek.MONDAY): String {
        val m = mask and ALL
        return when {
            m == 0 -> "Once"
            m == ALL -> "Every day"
            m == WEEKDAYS -> "Weekdays"
            m == WEEKEND -> "Weekends"
            Integer.bitCount(m) == 1 -> week(first).first { has(m, it) }.let { plural(it) }
            else -> week(first).filter { has(m, it) }.joinToString(", ") { short(it) }
        }
    }

    fun short(d: DayOfWeek): String = when (d) {
        DayOfWeek.MONDAY -> "Mon"; DayOfWeek.TUESDAY -> "Tue"; DayOfWeek.WEDNESDAY -> "Wed"
        DayOfWeek.THURSDAY -> "Thu"; DayOfWeek.FRIDAY -> "Fri"; DayOfWeek.SATURDAY -> "Sat"
        DayOfWeek.SUNDAY -> "Sun"
    }

    /** The one-letter heads of the day toggles. */
    fun letter(d: DayOfWeek): String = short(d).substring(0, 1)

    private fun plural(d: DayOfWeek): String = when (d) {
        DayOfWeek.MONDAY -> "Mondays"; DayOfWeek.TUESDAY -> "Tuesdays"; DayOfWeek.WEDNESDAY -> "Wednesdays"
        DayOfWeek.THURSDAY -> "Thursdays"; DayOfWeek.FRIDAY -> "Fridays"; DayOfWeek.SATURDAY -> "Saturdays"
        DayOfWeek.SUNDAY -> "Sundays"
    }

    /** From the AlarmClock API's day list, which counts Calendar.SUNDAY = 1 through Calendar.SATURDAY = 7. */
    fun fromCalendarDays(days: Collection<Int>): Int = days.fold(0) { m, c ->
        if (c in 1..7) m or bit(DayOfWeek.SUNDAY.plus((c - 1).toLong())) else m
    }
}

/**
 * When alarms ring. Pure java.time, so every rule here is tested on the build machine.
 */
object Schedule {

    /**
     * The first time strictly after [after] that an alarm set for [hour]:[minute] on [days] rings.
     *
     * The time is a wall time in [after]'s zone. On the morning the clocks go forward a time can fall in the
     * gap (2:30 when 2:00 jumps to 3:00); it rings an hour later by the wall, 3:30, which is the moment the
     * same amount of sleep has passed. On the night they go back a time can happen twice; it rings at the
     * first and not again, because the second is found to be before the first on the next look.
     */
    fun nextFire(hour: Int, minute: Int, days: Int, after: ZonedDateTime): ZonedDateTime {
        val zone = after.zone
        val time = LocalTime.of(hour, minute)
        val start: LocalDate = after.toLocalDate()
        val mask = days and Days.ALL
        for (i in 0L..8L) {
            val d = start.plusDays(i)
            if (mask != 0 && !Days.has(mask, d.dayOfWeek)) continue
            val at = ZonedDateTime.of(d, time, zone)
            if (at.isAfter(after)) return at
        }
        error("unreachable: every week has each day in it")
    }

    private fun first(a: Alarm, now: Instant, zone: ZoneId): ZonedDateTime = nextFire(a.hour, a.minute, a.days, now.atZone(zone))

    /** The occurrence of [a] being skipped, or null. Only a repeating alarm that is on, and only its very next occurrence. */
    fun skipped(a: Alarm, now: Instant, zone: ZoneId): ZonedDateTime? =
        if (!a.enabled || !a.repeats || a.skipDay == 0L) null
        else first(a, now, zone).takeIf { it.toLocalDate().toEpochDay() == a.skipDay }

    /** The next ring by the schedule (not the snooze), passing over a skipped occurrence. Null when [a] is off. */
    fun nextRing(a: Alarm, now: Instant, zone: ZoneId): ZonedDateTime? {
        if (!a.enabled) return null
        val s = skipped(a, now, zone)
        return if (s != null) nextFire(a.hour, a.minute, a.days, s) else first(a, now, zone)
    }

    /**
     * [a]'s skip if it still names an occurrence to come, else 0: once that day's time has passed, or when the alarm
     * is off or rings once. A skip further off than the next occurrence waits (the clock was set back).
     */
    fun liveSkip(a: Alarm, now: Instant, zone: ZoneId): Long =
        if (a.enabled && a.repeats && a.skipDay != 0L && a.skipDay >= first(a, now, zone).toLocalDate().toEpochDay()) a.skipDay else 0L

    /**
     * The instant AlarmManager should wake for [a]: its snooze if one is pending, else its next ring, or null
     * when it is off with nothing snoozed. A snooze that has already passed does not count (it is handled as
     * a ring or a miss by whoever noticed).
     */
    fun trigger(a: Alarm, now: Instant, zone: ZoneId): Instant? {
        val snooze = a.snoozedUntil.takeIf { it > now.toEpochMilli() }?.let { Instant.ofEpochMilli(it) }
        return listOfNotNull(snooze, nextRing(a, now, zone)?.toInstant()).minOrNull()
    }

    /** What an alarm's notice in the shade says, when there is one. All three are instants in epoch ms. */
    sealed interface Notice {
        /** It rings at [ringAt], soon: with Skip (or Turn off for a one-time alarm). */
        data class Upcoming(val ringAt: Long) : Notice
        /** The occurrence at [skippedAt] will not ring; the next one is [nextAt]. With Undo. */
        data class Skipped(val skippedAt: Long, val nextAt: Long) : Notice
        /** Snoozed: rings again at [until]. With Dismiss. */
        data class Snoozed(val until: Long) : Notice
    }

    /** The notice to show now ([show], or none), and when to look again ([lookAgainAt], or never until something changes). */
    data class NoticePlan(val show: Notice?, val lookAgainAt: Long?)

    /**
     * [a]'s notice at [nowMs], shown [leadMs] before it rings. A snooze always shows (its notice is the one way to call
     * it off outside the app) unless it is under a minute away, which is a restart's "ring now" and not anyone's
     * snooze. The lead is taken off real instants, so on both clock-change nights the notice still comes a real hour
     * before. [leadMs] 0 turns the upcoming and skipped notices off.
     */
    fun notice(a: Alarm, nowMs: Long, zone: ZoneId, leadMs: Long): NoticePlan {
        val now = Instant.ofEpochMilli(nowMs)
        val snoozed = a.snoozedUntil > nowMs + 60_000L
        if (!a.enabled || leadMs <= 0L) return NoticePlan(if (snoozed) Notice.Snoozed(a.snoozedUntil) else null, null)
        val skip = skipped(a, now, zone)
        val firstAt = (skip ?: first(a, now, zone)).toInstant().toEpochMilli()
        val ringAt = nextRing(a, now, zone)!!.toInstant().toEpochMilli()
        val show = when {
            snoozed -> Notice.Snoozed(a.snoozedUntil)
            nowMs < firstAt - leadMs -> null
            skip != null -> Notice.Skipped(firstAt, ringAt)
            else -> Notice.Upcoming(ringAt)
        }
        return NoticePlan(show, listOf(firstAt - leadMs, ringAt - leadMs).filter { it > nowMs }.minOrNull())
    }

    /**
     * What a restart does with an alarm that was due while the device was off: [RING] it now if it is less
     * than [graceMs] late (the length a ring would have lasted anyway), or report it [MISSED].
     */
    enum class Late { NONE, RING, MISSED }

    fun missedOnBoot(a: Alarm, nowMs: Long, graceMs: Long): Late {
        val due = a.pendingAt
        if (due <= 0L || due > nowMs) return Late.NONE
        return if (nowMs - due <= graceMs) Late.RING else Late.MISSED
    }

    /** "in 7 h 12 min", "in 25 min", "in less than a minute": how far off [at] is from [nowMs]. */
    fun untilText(nowMs: Long, at: Long): String {
        val diff = at - nowMs
        if (diff < 60_000L) return "in less than a minute"
        val mins = (diff + 59_999L) / 60_000L      // rounded up: an alarm 7 h 11 min 20 s off reads "7 h 12 min", as the clock face would
        val d = mins / (24 * 60); val h = (mins % (24 * 60)) / 60; val m = mins % 60
        val parts = buildList {
            if (d > 0) add(if (d == 1L) "1 day" else "$d days")
            if (h > 0) add("$h h")
            if (m > 0 && d == 0L) add("$m min")
        }
        return "in " + parts.joinToString(" ")
    }
}
