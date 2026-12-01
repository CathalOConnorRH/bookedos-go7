// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** When alarms ring. Pure java.time, in a zone with daylight saving so the two awkward nights are covered. */
class ScheduleTest {

    private val ny = ZoneId.of("America/New_York")
    private fun at(s: String): ZonedDateTime = LocalDateTime.parse(s).atZone(ny)

    @Test fun onceRingsTodayIfStillAheadElseTomorrow() {
        assertEquals(at("2026-09-23T08:30"), Schedule.nextFire(8, 30, 0, at("2026-09-23T07:00")))
        assertEquals(at("2026-09-24T08:30"), Schedule.nextFire(8, 30, 0, at("2026-09-23T09:00")))
    }

    @Test fun theMinuteItRingsInIsAlreadyPast() {
        // an alarm answered at 8:30:20 must schedule tomorrow's, not ring again today
        assertEquals(at("2026-09-24T08:30"), Schedule.nextFire(8, 30, 0, at("2026-09-23T08:30:00.050")))
        assertEquals(at("2026-09-24T08:30"), Schedule.nextFire(8, 30, 0, at("2026-09-23T08:30")))
    }

    @Test fun weekdaysSkipTheWeekend() {
        // 2026-09-25 is a Friday
        assertEquals(DayOfWeek.FRIDAY, at("2026-09-25T00:00").dayOfWeek)
        assertEquals(at("2026-09-28T08:30"), Schedule.nextFire(8, 30, Days.WEEKDAYS, at("2026-09-25T09:00")))
        assertEquals(at("2026-09-26T09:00"), Schedule.nextFire(9, 0, Days.WEEKEND, at("2026-09-25T09:00")))
    }

    @Test fun aSingleDayWaitsAWholeWeekOnceItHasRung() {
        val mon = Days.bit(DayOfWeek.MONDAY)
        assertEquals(at("2026-10-05T07:00"), Schedule.nextFire(7, 0, mon, at("2026-09-28T07:00:01")))
    }

    @Test fun springForwardGapRingsAnHourLaterByTheWall() {
        // 2026-03-08: 2:00 jumps to 3:00 in New York. 2:30 does not exist; the alarm rings at 3:30 EDT.
        val r = Schedule.nextFire(2, 30, 0, at("2026-03-08T01:00"))
        assertEquals(LocalDateTime.parse("2026-03-08T03:30"), r.toLocalDateTime())
        assertEquals(-4 * 3600, r.offset.totalSeconds)
    }

    @Test fun fallBackOverlapRingsOnceNotTwice() {
        // 2026-11-01: 1:59 EDT is followed by 1:00 EST, so 1:30 happens twice. It rings at the first ...
        val first = Schedule.nextFire(1, 30, Days.ALL, at("2026-11-01T00:00"))
        assertEquals(-4 * 3600, first.offset.totalSeconds)
        // ... and answering it (a minute later, still EDT) schedules tomorrow, not the second 1:30 an hour on
        val next = Schedule.nextFire(1, 30, Days.ALL, first.plusMinutes(1))
        assertEquals(LocalDateTime.parse("2026-11-02T01:30"), next.toLocalDateTime())
    }

    @Test fun triggerIsTheSoonerOfSnoozeAndNextRing() {
        val now = at("2026-09-23T08:31").toInstant()
        val a = Alarm(1, 8, 30, Days.ALL, enabled = true, snoozedUntil = now.toEpochMilli() + 9 * 60_000L)
        assertEquals(now.plusSeconds(9 * 60L), Schedule.trigger(a, now, ny))
        // a spent snooze no longer counts
        val spent = a.copy(snoozedUntil = now.toEpochMilli() - 1)
        assertEquals(at("2026-09-24T08:30").toInstant(), Schedule.trigger(spent, now, ny))
    }

    @Test fun offWithNoSnoozeIsNotScheduled() {
        assertNull(Schedule.trigger(Alarm(1, 8, 30, enabled = false), Instant.parse("2026-09-23T12:00:00Z"), ny))
    }

    @Test fun offButSnoozedStillRingsTheSnooze() {
        val now = Instant.parse("2026-09-23T12:00:00Z")
        val a = Alarm(1, 8, 30, enabled = false, snoozedUntil = now.toEpochMilli() + 60_000L)
        assertEquals(now.plusSeconds(60), Schedule.trigger(a, now, ny))
    }

    @Test fun lateOnBootRingsWithinGraceElseIsMissed() {
        val now = 1_000_000_000L
        val grace = 10 * 60_000L
        assertEquals(Schedule.Late.NONE, Schedule.missedOnBoot(Alarm(1, 8, 0, pendingAt = now + 5), now, grace))
        assertEquals(Schedule.Late.NONE, Schedule.missedOnBoot(Alarm(1, 8, 0, pendingAt = 0L), now, grace))
        assertEquals(Schedule.Late.RING, Schedule.missedOnBoot(Alarm(1, 8, 0, pendingAt = now - 3 * 60_000L), now, grace))
        assertEquals(Schedule.Late.MISSED, Schedule.missedOnBoot(Alarm(1, 8, 0, pendingAt = now - 11 * 60_000L), now, grace))
    }

    @Test fun untilReadsLikeAClock() {
        val now = 0L
        assertEquals("in less than a minute", Schedule.untilText(now, 30_000L))
        assertEquals("in 1 min", Schedule.untilText(now, 60_000L))
        assertEquals("in 7 h 12 min", Schedule.untilText(now, (7 * 60 + 11) * 60_000L + 20_000L))
        assertEquals("in 2 h", Schedule.untilText(now, 120 * 60_000L))
        assertEquals("in 1 day 3 h", Schedule.untilText(now, (27 * 60 + 5) * 60_000L))
    }

    @Test fun googleClocksDayMaskReadsTheSame() {
        // its two first-run alarms: Mon-Fri is 31 and the weekend 96
        assertEquals(Days.WEEKDAYS, 31)
        assertEquals(Days.WEEKEND, 96)
        assertEquals("Weekdays", Days.summary(31))
        assertEquals("Weekends", Days.summary(96))
        assertEquals("Once", Days.summary(0))
        assertEquals("Every day", Days.summary(Days.ALL))
        assertEquals("Tuesdays", Days.summary(Days.bit(DayOfWeek.TUESDAY)))
        val mwf = Days.bit(DayOfWeek.MONDAY) or Days.bit(DayOfWeek.WEDNESDAY) or Days.bit(DayOfWeek.FRIDAY)
        assertEquals("Mon, Wed, Fri", Days.summary(mwf))
        val sunMon = Days.bit(DayOfWeek.SUNDAY) or Days.bit(DayOfWeek.MONDAY)
        assertEquals("Sun, Mon", Days.summary(sunMon, DayOfWeek.SUNDAY))
        assertEquals("Mon, Sun", Days.summary(sunMon, DayOfWeek.MONDAY))
    }

    @Test fun alarmClockApiDaysCountFromSunday() {
        // Calendar.SUNDAY = 1 ... SATURDAY = 7
        assertEquals(Days.WEEKDAYS, Days.fromCalendarDays(listOf(2, 3, 4, 5, 6)))
        assertEquals(Days.WEEKEND, Days.fromCalendarDays(listOf(1, 7)))
        assertEquals(0, Days.fromCalendarDays(listOf(0, 8)))
    }
}
