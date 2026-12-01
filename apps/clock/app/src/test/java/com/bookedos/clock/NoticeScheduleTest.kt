// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.Schedule
import com.bookedos.clock.model.Schedule.Notice
import com.bookedos.clock.model.TimerState
import com.bookedos.clock.ui.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Skipping one occurrence, the notice before an alarm, and the timer chip's text. Pure java.time, in a zone with
 * daylight saving. 2026-09-23 is a Wednesday.
 */
class NoticeScheduleTest {

    private val ny = ZoneId.of("America/New_York")
    private val chicago = ZoneId.of("America/Chicago")
    private val hour = 3_600_000L
    private fun at(s: String): ZonedDateTime = LocalDateTime.parse(s).atZone(ny)
    private fun ms(s: String) = at(s).toInstant().toEpochMilli()
    private fun inst(s: String): Instant = at(s).toInstant()
    private fun day(s: String) = LocalDate.parse(s).toEpochDay()
    private val daily = Alarm(1, 7, 0, Days.ALL)

    // ------------------------------------------------------------------ skipping

    @Test fun skipPassesOverOnlyTheNextOccurrence() {
        val a = daily.copy(skipDay = day("2026-09-24"))
        assertEquals(at("2026-09-25T07:00"), Schedule.nextRing(a, inst("2026-09-23T22:00"), ny))
        assertEquals(inst("2026-09-25T07:00"), Schedule.trigger(a, inst("2026-09-23T22:00"), ny))
        assertEquals(at("2026-09-24T07:00"), Schedule.skipped(a, inst("2026-09-23T22:00"), ny))
    }

    @Test fun aSkipIsSpentOnceItsTimePasses() {
        val a = daily.copy(skipDay = day("2026-09-24"))
        assertEquals(at("2026-09-25T07:00"), Schedule.nextRing(a, inst("2026-09-24T07:00:30"), ny))
        assertEquals(0L, Schedule.liveSkip(a, inst("2026-09-24T07:00:30"), ny))
        assertEquals("a minute before, it still holds", day("2026-09-24"), Schedule.liveSkip(a, inst("2026-09-24T06:59"), ny))
    }

    @Test fun aSkipBeyondTheNextOccurrenceWaits() {
        // the clock was set back a day after the skip: Thursday rings, Friday stays skipped
        val a = daily.copy(skipDay = day("2026-09-25"))
        assertEquals(at("2026-09-24T07:00"), Schedule.nextRing(a, inst("2026-09-23T22:00"), ny))
        assertEquals(day("2026-09-25"), Schedule.liveSkip(a, inst("2026-09-23T22:00"), ny))
    }

    @Test fun aSkipMeansNothingForAOneTimeAlarmOrOneThatIsOff() {
        val once = Alarm(1, 7, 0, 0, skipDay = day("2026-09-24"))
        assertEquals(at("2026-09-24T07:00"), Schedule.nextRing(once, inst("2026-09-23T22:00"), ny))
        assertEquals(0L, Schedule.liveSkip(once, inst("2026-09-23T22:00"), ny))
        val off = daily.copy(enabled = false, skipDay = day("2026-09-24"))
        assertNull(Schedule.nextRing(off, inst("2026-09-23T22:00"), ny))
        assertEquals("switched off, the skip goes: on again, it rings the next time", 0L, Schedule.liveSkip(off, inst("2026-09-23T22:00"), ny))
    }

    @Test fun aSkipSurvivesAZoneChange() {
        // the reason it is a date: Thursday's 7:00 is a different instant in Chicago, and still skipped there
        val a = daily.copy(skipDay = day("2026-09-24"))
        val now = inst("2026-09-23T22:00")
        assertEquals(LocalDateTime.parse("2026-09-25T07:00").atZone(chicago), Schedule.nextRing(a, now, chicago))
    }

    @Test fun aFridaySkipOnWeekdaysJumpsTheWeekend() {
        val a = Alarm(1, 7, 0, Days.WEEKDAYS, skipDay = day("2026-09-25"))
        assertEquals(at("2026-09-28T07:00"), Schedule.nextRing(a, inst("2026-09-24T22:00"), ny))
    }

    @Test fun skippingOnBothClockChangeNights() {
        val fallBack = Alarm(1, 1, 30, Days.ALL, skipDay = day("2026-11-01"))
        val r = Schedule.nextRing(fallBack, inst("2026-10-31T23:00"), ny)!!
        assertEquals(LocalDateTime.parse("2026-11-02T01:30"), r.toLocalDateTime())
        assertEquals("EST, the day after", -5 * 3600, r.offset.totalSeconds)
        val spring = Alarm(1, 2, 30, Days.ALL, skipDay = day("2026-03-08"))
        assertEquals(LocalDateTime.parse("2026-03-09T02:30"), Schedule.nextRing(spring, inst("2026-03-07T23:00"), ny)!!.toLocalDateTime())
    }

    // ------------------------------------------------------------------ the notice

    @Test fun beforeTheWindowNothingShowsAndItLooksAgainAtTheLead() {
        val p = Schedule.notice(daily, ms("2026-09-23T05:00"), ny, hour)
        assertNull(p.show)
        assertEquals(ms("2026-09-23T06:00"), p.lookAgainAt)
    }

    @Test fun theWindowOpensExactlyAtTheLead() {
        assertEquals(Notice.Upcoming(ms("2026-09-23T07:00")), Schedule.notice(daily, ms("2026-09-23T06:00"), ny, hour).show)
        val before = Schedule.notice(daily, ms("2026-09-23T06:00") - 1, ny, hour)
        assertNull(before.show)
        assertEquals(ms("2026-09-23T06:00"), before.lookAgainAt)
    }

    @Test fun savedInsideTheWindowItShowsAtOnceWithNothingMoreToWaitFor() {
        val p = Schedule.notice(daily, ms("2026-09-23T06:59:30"), ny, hour)
        assertEquals(Notice.Upcoming(ms("2026-09-23T07:00")), p.show)
        assertNull("the ring itself recomputes", p.lookAgainAt)
    }

    @Test fun leadOffShowsOnlyASnooze() {
        assertEquals(Schedule.NoticePlan(null, null), Schedule.notice(daily, ms("2026-09-23T06:30"), ny, 0L))
        val now = ms("2026-09-23T07:00")
        val snoozed = daily.copy(snoozedUntil = now + 10 * 60_000L)
        assertEquals(Schedule.NoticePlan(Notice.Snoozed(now + 10 * 60_000L), null), Schedule.notice(snoozed, now, ny, 0L))
    }

    @Test fun aSnoozeWinsAndLooksAgainForTomorrow() {
        val once = Alarm(1, 7, 0, 0, snoozedUntil = ms("2026-09-23T07:10"))
        val p = Schedule.notice(once, ms("2026-09-23T07:01"), ny, hour)
        assertEquals(Notice.Snoozed(ms("2026-09-23T07:10")), p.show)
        assertEquals(ms("2026-09-24T06:00"), p.lookAgainAt)
    }

    @Test fun theRestartsRingNowIsNotASnooze() {
        val now = ms("2026-09-23T07:03")
        val p = Schedule.notice(daily.copy(snoozedUntil = now + 1_500L), now, ny, hour)
        assertTrue(p.show !is Notice.Snoozed)
    }

    @Test fun aSkippedOccurrenceShowsSkippedInItsWindow() {
        val a = daily.copy(skipDay = day("2026-09-23"))
        val p = Schedule.notice(a, ms("2026-09-23T06:30"), ny, hour)
        assertEquals(Notice.Skipped(ms("2026-09-23T07:00"), ms("2026-09-24T07:00")), p.show)
        assertEquals(ms("2026-09-24T06:00"), p.lookAgainAt)
        val early = Schedule.notice(a, ms("2026-09-23T05:00"), ny, hour)
        assertNull(early.show)
        assertEquals(ms("2026-09-23T06:00"), early.lookAgainAt)
    }

    @Test fun offHasNoNotice() = assertEquals(Schedule.NoticePlan(null, null), Schedule.notice(daily.copy(enabled = false), ms("2026-09-23T06:30"), ny, hour))

    @Test fun theLeadIsRealTimeAcrossClockChanges() {
        // spring forward: a one-time 2:30 rings at 3:30 EDT (07:30Z); its notice comes a real hour before, 1:30 EST
        val spring = Alarm(1, 2, 30, 0)
        assertEquals(Instant.parse("2026-03-08T06:30:00Z").toEpochMilli(),
            Schedule.notice(spring, Instant.parse("2026-03-08T05:00:00Z").toEpochMilli(), ny, hour).lookAgainAt)
        // fall back: a daily 1:30 rings at the first 1:30 (EDT, 05:30Z); an hour before is 04:30Z
        val fall = Alarm(1, 1, 30, Days.ALL)
        assertEquals(Instant.parse("2026-11-01T04:30:00Z").toEpochMilli(),
            Schedule.notice(fall, Instant.parse("2026-11-01T03:00:00Z").toEpochMilli(), ny, hour).lookAgainAt)
    }

    // ------------------------------------------------------------------ the timer chip

    @Test fun theRunningChipSaysUnderHowManyMinutes() {
        val now = 1_000_000_000L
        val t = TimerState(endAt = now + 3 * 60_000L + 22_000L)
        assertEquals("<4m", Format.chip(t.minutesLeft(now)))
        assertEquals("it becomes <3m the moment 3:00 is left", now + 22_000L, t.nextMinute(now))
        assertEquals("<3m", Format.chip(t.minutesLeft(now + 22_000L + 1)))
        assertEquals(now + 82_000L, t.nextMinute(now + 22_000L))
        val last = TimerState(endAt = now + 45_000L)
        assertEquals("the last minute reads <1m, never <0m", "<1m", Format.chip(last.minutesLeft(now)))
        assertNull("nothing after it but the ring", last.nextMinute(now))
        assertNull("paused, it does not change", TimerState(remainingMs = 5 * 60_000L).nextMinute(now))
        assertEquals("<1h", Format.chip(60))
        assertEquals("<1h 5m", Format.chip(65))
        assertEquals("<24h", Format.chip(24 * 60))
    }


    @Test fun aPausedChipReadsAsTheRunningOneDid() {
        // SystemUI's countdown chip uses DateUtils.formatElapsedTime: two-digit minutes under an hour
        assertEquals("03:42", Format.elapsed(222_000))
        assertEquals("rounded up, as the page's countdown is", "03:42", Format.elapsed(221_100))
        assertEquals("00:01", Format.elapsed(1))
        assertEquals("1:02:09", Format.elapsed(3_729_000))
        assertEquals("99:59:59", Format.elapsed((99 * 3600 + 59 * 60 + 59) * 1000L))
    }
}
