// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.Schedule
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Regression lock on alarm timing (2026-11-15, written before the layout and timer/stopwatch rework, from the code as it
 * was then). Every alarm kind (once, weekdays, weekend, the clocks-forward gap, the clocks-back overlap, off, skipped,
 * snoozed) at six moments, two of them on the nights the clocks change, against the wake-up the schedule handed to
 * AlarmManager. A change to any of these is a change to when an alarm rings: if this fails, it is on purpose or a bug.
 */
class AlarmTimingGoldenTest {

    private val ny = ZoneId.of("America/New_York")

    private val alarms = listOf(
        Alarm(1, 7, 0), Alarm(2, 6, 30, Days.WEEKDAYS), Alarm(3, 9, 15, Days.WEEKEND), Alarm(4, 2, 30, Days.ALL),
        Alarm(5, 1, 30, Days.bit(DayOfWeek.SUNDAY)), Alarm(6, 7, 0, Days.ALL, enabled = false),
        Alarm(7, 7, 0, Days.ALL, skipDay = LocalDate.parse("2026-11-16").toEpochDay()),
        Alarm(8, 23, 59, Days.ALL, snoozedUntil = LocalDateTime.parse("2026-11-15T13:06").atZone(ny).toInstant().toEpochMilli()))

    private val nows = listOf("2026-03-07T23:00", "2026-03-08T01:59", "2026-10-31T23:30", "2026-11-01T01:15",
        "2026-11-14T06:59:59", "2026-11-15T12:56")

    /** "<now> <alarm id> <wake-up>", from the code of 2026-11-15. */
    private val golden = listOf(
        "2026-03-07T23:00 1 2026-03-08T07:00-04:00",
        "2026-03-07T23:00 2 2026-03-09T06:30-04:00",
        "2026-03-07T23:00 3 2026-03-08T09:15-04:00",
        "2026-03-07T23:00 4 2026-03-08T03:30-04:00",
        "2026-03-07T23:00 5 2026-03-08T01:30-05:00",
        "2026-03-07T23:00 6 -",
        "2026-03-07T23:00 7 2026-03-08T07:00-04:00",
        "2026-03-07T23:00 8 2026-03-07T23:59-05:00",
        "2026-03-08T01:59 1 2026-03-08T07:00-04:00",
        "2026-03-08T01:59 2 2026-03-09T06:30-04:00",
        "2026-03-08T01:59 3 2026-03-08T09:15-04:00",
        "2026-03-08T01:59 4 2026-03-08T03:30-04:00",
        "2026-03-08T01:59 5 2026-03-15T01:30-04:00",
        "2026-03-08T01:59 6 -",
        "2026-03-08T01:59 7 2026-03-08T07:00-04:00",
        "2026-03-08T01:59 8 2026-03-08T23:59-04:00",
        "2026-10-31T23:30 1 2026-11-01T07:00-05:00",
        "2026-10-31T23:30 2 2026-11-02T06:30-05:00",
        "2026-10-31T23:30 3 2026-11-01T09:15-05:00",
        "2026-10-31T23:30 4 2026-11-01T02:30-05:00",
        "2026-10-31T23:30 5 2026-11-01T01:30-04:00",
        "2026-10-31T23:30 6 -",
        "2026-10-31T23:30 7 2026-11-01T07:00-05:00",
        "2026-10-31T23:30 8 2026-10-31T23:59-04:00",
        "2026-11-01T01:15 1 2026-11-01T07:00-05:00",
        "2026-11-01T01:15 2 2026-11-02T06:30-05:00",
        "2026-11-01T01:15 3 2026-11-01T09:15-05:00",
        "2026-11-01T01:15 4 2026-11-01T02:30-05:00",
        "2026-11-01T01:15 5 2026-11-01T01:30-04:00",
        "2026-11-01T01:15 6 -",
        "2026-11-01T01:15 7 2026-11-01T07:00-05:00",
        "2026-11-01T01:15 8 2026-11-01T23:59-05:00",
        "2026-11-14T06:59:59 1 2026-11-14T07:00-05:00",
        "2026-11-14T06:59:59 2 2026-11-16T06:30-05:00",
        "2026-11-14T06:59:59 3 2026-11-14T09:15-05:00",
        "2026-11-14T06:59:59 4 2026-11-15T02:30-05:00",
        "2026-11-14T06:59:59 5 2026-11-15T01:30-05:00",
        "2026-11-14T06:59:59 6 -",
        "2026-11-14T06:59:59 7 2026-11-14T07:00-05:00",
        "2026-11-14T06:59:59 8 2026-11-14T23:59-05:00",
        "2026-11-15T12:56 1 2026-11-16T07:00-05:00",
        "2026-11-15T12:56 2 2026-11-16T06:30-05:00",
        "2026-11-15T12:56 3 2026-11-21T09:15-05:00",
        "2026-11-15T12:56 4 2026-11-16T02:30-05:00",
        "2026-11-15T12:56 5 2026-11-22T01:30-05:00",
        "2026-11-15T12:56 6 -",
        "2026-11-15T12:56 7 2026-11-17T07:00-05:00",
        "2026-11-15T12:56 8 2026-11-15T13:06-05:00",
    )

    @Test fun everyAlarmKindWakesWhenItDidBefore() {
        val got = nows.flatMap { n ->
            val now = LocalDateTime.parse(n).atZone(ny).toInstant()
            alarms.map { a -> "$n ${a.id} ${Schedule.trigger(a, now, ny)?.atZone(ny)?.toOffsetDateTime() ?: "-"}" }
        }
        assertEquals(golden.joinToString("\n"), got.joinToString("\n"))
    }

    @Test fun lateRestartRulesAreUnchanged() {
        val a = Alarm(1, 7, 0, pendingAt = 1_000_000L)
        assertEquals(Schedule.Late.NONE, Schedule.missedOnBoot(a, 999_999L, 600_000L))
        assertEquals(Schedule.Late.RING, Schedule.missedOnBoot(a, 1_000_000L + 600_000L, 600_000L))
        assertEquals(Schedule.Late.MISSED, Schedule.missedOnBoot(a, 1_000_000L + 600_001L, 600_000L))
        assertEquals(Schedule.Late.NONE, Schedule.missedOnBoot(a.copy(pendingAt = 0L), 5_000_000L, 600_000L))
    }
}
