// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.bookedos.clock.engine.Boot
import com.bookedos.clock.engine.RingService
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.engine.Timers
import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Now
import com.bookedos.clock.model.Settings
import com.bookedos.clock.model.StopwatchState
import com.bookedos.clock.model.Store
import com.bookedos.clock.model.TimerState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.DayOfWeek
import java.util.TimeZone

/**
 * Regression lock on the clock's model as it stood on 2026-11-15, before the layout and the timer/stopwatch state
 * rework: the timer's arithmetic and moves, what a restart did with a running timer, the stopwatch's sums, and the
 * stored file of that day loading field for field. Where the rework changes a rule on purpose (section 8 R2 of
 * docs/specs/BOOKED-APPS-PLAN.md), the test is changed in the same commit and says so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelRegressionTest {

    @get:Rule val tmp = TemporaryFolder()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val am: AlarmManager get() = app.getSystemService(AlarmManager::class.java)
    private lateinit var store: Store

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        store = Store.forTest(File(tmp.root, "clock.json"))
        RingService.forgetForTest()
    }

    @After fun tearDown() { Store.reset(); RingService.forgetForTest() }

    private fun fixture(name: String): Store {
        val f = File(tmp.root, name)
        f.writeBytes(javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes())
        return Store.forTest(f)
    }

    // ------------------------------------------------------------------ the timer's arithmetic

    @Test fun timerLeftAndMinutes() {
        val t = TimerState(durationMs = 300_000L, endAt = 1_000_000L)
        assertEquals(202_000L, t.left(798_000L))
        assertEquals(0L, t.left(1_100_000L))
        assertEquals("3 min 22 s left reads 4", 4L, t.minutesLeft(1_000_000L - 202_000L))
        assertEquals("the last minute reads 1, never 0", 1L, t.minutesLeft(1_000_000L - 1_000L))
        assertEquals(1_000_000L - 180_000L, t.nextMinute(1_000_000L - 202_000L))
        assertEquals("no next minute in the last one", null, t.nextMinute(1_000_000L - 59_000L))
        assertEquals("paused keeps its remaining", 42_000L, TimerState(remainingMs = 42_000L).left(5L))
        assertEquals("idle shows its length", 300_000L, TimerState(durationMs = 300_000L).left(5L))
    }

    @Test fun timerMovesKeepTheirArithmetic() {
        val t0 = 1_000_000L
        // moves take a reading of all three clocks since R2 (2026-11-15); the arithmetic is the same
        fun at(ms: Long) = Now(t0 + ms, 9_000L + ms, 1)
        Timers.start(app, 300_000L, now = at(0))
        assertEquals(t0 + 300_000L, store.timer.endAt)
        Timers.pause(app, now = at(100_000L))
        assertEquals(200_000L, store.timer.remainingMs)
        Timers.resume(app, now = at(400_000L))
        assertEquals(t0 + 600_000L, store.timer.endAt)
        Timers.addMinute(app, now = at(400_000L))
        assertEquals(t0 + 660_000L, store.timer.endAt)
        Timers.reset(app)
        assertTrue(store.timer.idle)
        assertEquals("reset keeps the length", 300_000L, store.timer.durationMs)
    }

    @Test fun zeroOrLessDoesNotStart() {
        Timers.start(app, 0L)
        assertTrue(store.timer.idle)
    }

    // ------------------------------------------------------------------ restarts and the timer

    @Test fun aTimerThatRanOutLongBeforeTheRestartIsReportedNotRung() {
        val now = System.currentTimeMillis()
        store.setTimer(TimerState(durationMs = 300_000L, endAt = now - 3 * 3_600_000L))
        Boot.afterRestart(app, now)
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertTrue(nm.allNotifications.any { it.extras.getString("android.title")?.startsWith("Timer ended") == true })
        assertFalse(store.timer.running)
        // R2 (2026-11-15): Expired stays on the Timer page until acknowledged, where it used to go straight back to idle
        assertTrue(store.timer.finished && store.timer.expired)
    }

    // ------------------------------------------------------------------ the stopwatch's sums

    @Test fun stopwatchPausedSums() {
        val s = StopwatchState(accumulatedMs = 8_370L, laps = listOf(1_600L, 3_200L))
        assertFalse(s.running)
        assertFalse(s.zero)
        assertTrue(StopwatchState().zero)
    }

    // ------------------------------------------------------------------ the stored file of 2026-11-15

    @Test fun todaysFileLoadsFieldForField() {
        val s = fixture("clock-v1-paused.json")
        assertEquals(3, s.alarms.size)
        assertEquals(Alarm(3, 6, 45, 31, true, "Gym", "/product/media/audio/alarms/Argon.ogg", 0L, 1_794_829_500_000L, 0L), s.alarm(3))
        assertEquals(Alarm(1, 8, 30, 31, enabled = false), s.alarm(1))
        assertEquals(Alarm(2, 9, 0, 96, enabled = false), s.alarm(2))
        assertEquals(listOf("Europe/London", "Asia/Tokyo"), s.cities)
        assertEquals(Settings(5, 15, false, "", DayOfWeek.SUNDAY, Settings.BUTTONS_STOP, 30), s.settings)
        assertTrue(s.timer.paused)
        assertEquals(200_000L, s.timer.remainingMs)
        assertEquals(600_000L, s.timer.durationMs)
        assertEquals("Tea", s.timer.label)
        assertFalse(s.stopwatch.running)
        assertEquals(listOf(16_000L, 32_000L), s.stopwatch.laps)
        assertEquals("ids carry on past the highest", 4L, s.newAlarm(7, 0).id)
    }

    @Test fun savingAnAlarmFromTodaysFileSchedulesIt() {
        fixture("clock-v1-paused.json")
        Scheduler.syncAll(app)
        val wake = shadowOf(am).scheduledAlarms.filter { it.type == AlarmManager.RTC_WAKEUP && it.alarmClockInfo != null }
        assertEquals("only the alarm that is on", 1, wake.size)
    }
}
