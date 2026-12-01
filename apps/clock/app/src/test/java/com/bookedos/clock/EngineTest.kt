// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import android.provider.AlarmClock
import androidx.test.core.app.ApplicationProvider
import com.bookedos.clock.engine.Boot
import com.bookedos.clock.engine.RingService
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.engine.Timers
import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.Now
import com.bookedos.clock.model.Ringing
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.ApiActivity
import com.bookedos.clock.ui.RingActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.Duration
import java.util.TimeZone

/**
 * The alarm engine on a real (Robolectric) platform: what AlarmManager is handed, what ringing, snoozing and stopping
 * do to an alarm, what a restart does with one that came due while the device was off, and the AlarmClock intents.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EngineTest {

    companion object { const val ALIAS = "com.bookedos.clock.HandleSetAlarm" }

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

    private fun scheduled() = shadowOf(am).scheduledAlarms
    /** The wake-ups alone: rings and the timer's end, without the non-waking look-agains for notices and the timer's chip. */
    private fun wakeups() = scheduled().filter { it.type == AlarmManager.RTC_WAKEUP || it.type == AlarmManager.ELAPSED_REALTIME_WAKEUP }

    /** [a] as it stands when its wake-up is delivered: scheduled for this moment. */
    private fun due(a: Alarm) = store.put(a.copy(pendingAt = System.currentTimeMillis()))
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun service(action: String?, id: Long? = null): RingService {
        val i = Intent(app, RingService::class.java).setAction(action)
        if (id != null) i.putExtra(RingService.EXTRA_ID, id)
        return Robolectric.buildService(RingService::class.java, i).create().startCommand(0, 1).get()
    }

    private fun missedCount() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        .count { it.extras.getString("android.title")?.startsWith("Missed alarm") == true }

    // ------------------------------------------------------------------ scheduling

    @Test fun savingAnAlarmHandsAnAlarmClockToAlarmManager() {
        Scheduler.save(app, Alarm(1, 8, 30, Days.WEEKDAYS))
        val s = wakeups()
        assertEquals(1, s.size)
        assertNotNull("an alarm clock, so it wakes from idle and shows in the status bar", s[0].alarmClockInfo)
        val stored = store.alarm(1)!!
        assertEquals(stored.pendingAt, s[0].triggerAtMs)
        assertTrue(stored.pendingAt > System.currentTimeMillis())
    }

    @Test fun switchingOffCancelsIt() {
        Scheduler.save(app, Alarm(1, 8, 30))
        Scheduler.save(app, store.alarm(1)!!.copy(enabled = false))
        assertEquals(0, scheduled().size)
        assertEquals(0L, store.alarm(1)!!.pendingAt)
    }

    @Test fun eachAlarmHasItsOwnWakeUp() {
        Scheduler.save(app, Alarm(1, 8, 30)); Scheduler.save(app, Alarm(2, 9, 0)); Scheduler.save(app, Alarm(3, 6, 0))
        assertEquals(3, wakeups().size)
        Scheduler.delete(app, 2)
        assertEquals(2, wakeups().size)
        assertEquals(listOf(1L, 3L), store.alarms.map { it.id })
    }

    // ------------------------------------------------------------------ ringing

    @Test fun ringingShowsTheRingScreenAndMarksItRinging() {
        due(Alarm(5, 7, 0))
        val svc = service(RingService.ACTION_RING, 5)
        assertEquals(listOf(5L), RingService.ringingIds)
        assertEquals(listOf(5L), store.ringing.ids)
        val started = shadowOf(svc).nextStartedActivity
        assertEquals(RingActivity::class.java.name, started.component?.className)
        assertNotNull("in the foreground with its notification", shadowOf(svc).lastForegroundNotification)
    }

    @Test fun snoozeRingsAgainInTheSnoozeLength() {
        due(Alarm(5, 7, 0, Days.ALL))
        service(RingService.ACTION_RING, 5)
        val before = System.currentTimeMillis()
        service(RingService.ACTION_SNOOZE)
        assertTrue(RingService.ringingIds.isEmpty())
        assertTrue(store.ringing.ids.isEmpty())
        val a = store.alarm(5)!!
        val expect = before + store.settings.snoozeMin * 60_000L
        assertTrue("snoozed ~10 min out", a.snoozedUntil in expect - 2_000..expect + 2_000)
        assertEquals("the snooze is what is scheduled", a.snoozedUntil, wakeups().single().triggerAtMs)
    }

    @Test fun stopTurnsAOneTimeAlarmOff() {
        due(Alarm(5, 7, 0))
        service(RingService.ACTION_RING, 5)
        service(RingService.ACTION_DISMISS)
        assertFalse(store.alarm(5)!!.enabled)
        assertEquals(0, scheduled().size)
    }

    @Test fun stopLeavesARepeatingAlarmOnForNextTime() {
        due(Alarm(5, 7, 0, Days.ALL))
        service(RingService.ACTION_RING, 5)
        service(RingService.ACTION_DISMISS)
        val a = store.alarm(5)!!
        assertTrue(a.enabled)
        assertEquals(0L, a.snoozedUntil)
        assertEquals(a.pendingAt, wakeups().single().triggerAtMs)
        assertTrue(a.pendingAt > System.currentTimeMillis())
    }

    @Test fun aWakeUpForAnAlarmSwitchedOffSinceRingsNothing() {
        due(Alarm(5, 7, 0, enabled = false))
        service(RingService.ACTION_RING, 5)
        assertTrue(RingService.ringingIds.isEmpty())
    }

    @Test fun aWakeUpForAnAlarmMovedLaterRingsNothing() {
        // set for 7:00, then moved to tomorrow evening before the old wake-up was replaced
        store.put(Alarm(5, 7, 0, pendingAt = System.currentTimeMillis() + 36 * 3_600_000L))
        service(RingService.ACTION_RING, 5)
        assertTrue(RingService.ringingIds.isEmpty())
    }

    @Test fun twoAlarmsAtOnceRingAsOneAndStopTogether() {
        due(Alarm(1, 7, 0)); due(Alarm(2, 7, 0, Days.ALL))
        service(RingService.ACTION_RING, 1)
        service(RingService.ACTION_RING, 2)
        assertEquals(listOf(1L, 2L), RingService.ringingIds)
        service(RingService.ACTION_DISMISS)
        assertFalse(store.alarm(1)!!.enabled)
        assertTrue(store.alarm(2)!!.enabled)
        assertTrue(RingService.ringingIds.isEmpty())
    }

    @Test fun unansweredItStopsAndIsReportedMissed() {
        due(Alarm(5, 7, 0, label = "Train"))
        service(RingService.ACTION_RING, 5)
        idle(store.settings.silenceMin * 60_000L + 1_000L)
        assertTrue(RingService.ringingIds.isEmpty())
        assertFalse("a one-time alarm is spent", store.alarm(5)!!.enabled)
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertTrue(nm.allNotifications.any { it.extras.getString("android.title")?.startsWith("Missed alarm") == true })
    }

    // ------------------------------------------------------------------ timer

    @Test fun timerRingsOnlyWhenItHasRunOut() {
        Timers.start(app, 60_000L)
        service(RingService.ACTION_RING, Ringing.TIMER_ID)
        assertTrue("a minute early is a stale wake-up", RingService.ringingIds.isEmpty())
        Timers.start(app, 1L); Thread.sleep(5)
        service(RingService.ACTION_RING, Ringing.TIMER_ID)
        assertEquals(listOf(Ringing.TIMER_ID), RingService.ringingIds)
        // R2 (2026-11-15): finished, "Time is up" until acknowledged, no longer straight back to idle
        assertTrue("finished until acknowledged", store.timer.finished)
        service(RingService.ACTION_DISMISS)
        assertTrue("Stop acknowledges it: idle, keeping its length", store.timer.idle)
        assertEquals(1L, store.timer.durationMs)
    }

    @Test fun plusOneMinuteOnARungTimerRunsAFreshMinute() {
        Timers.start(app, 1L); Thread.sleep(5)
        service(RingService.ACTION_RING, Ringing.TIMER_ID)
        val before = System.currentTimeMillis()
        service(RingService.ACTION_ADD_MINUTE)
        assertTrue(RingService.ringingIds.isEmpty())
        assertTrue(store.timer.running)
        assertTrue(store.timer.endAt in before + 59_000..before + 61_000)
    }

    @Test fun timerPauseResumeAndAddMinute() {
        val t0 = 1_000_000L
        fun at(ms: Long) = Now(t0 + ms, 50_000L + ms, 3)
        Timers.start(app, 300_000L, now = at(0))
        Timers.pause(app, now = at(100_000L))
        assertTrue(store.timer.paused)
        assertEquals(200_000L, store.timer.remainingMs)
        Timers.addMinute(app, now = at(200_000L))
        assertEquals(260_000L, store.timer.remainingMs)
        Timers.resume(app, now = at(500_000L))
        assertEquals(t0 + 760_000L, store.timer.endAt)
        assertEquals(50_000L + 760_000L, store.timer.endElapsed)
        Timers.reset(app)
        assertTrue(store.timer.idle)
        assertEquals(300_000L, store.timer.durationMs)
    }

    // ------------------------------------------------------------------ restart

    @Test fun anAlarmThatCameDueMinutesAgoRingsAfterTheRestart() {
        val now = System.currentTimeMillis()
        store.put(Alarm(5, 7, 0, Days.ALL, pendingAt = now - 3 * 60_000L))
        Boot.afterRestart(app, now)
        val a = store.alarm(5)!!
        assertTrue("rings a moment from now", a.snoozedUntil in now..now + 5_000L)
        assertEquals(a.snoozedUntil, wakeups().single().triggerAtMs)
    }

    @Test fun oneFromLongAgoIsReportedMissedAndAOneTimeOneTurnedOff() {
        val now = System.currentTimeMillis()
        store.put(Alarm(5, 7, 0, pendingAt = now - 3 * 3_600_000L))
        store.put(Alarm(6, 7, 0, Days.ALL, pendingAt = now - 3 * 3_600_000L))
        Boot.afterRestart(app, now)
        assertFalse(store.alarm(5)!!.enabled)
        assertTrue(store.alarm(6)!!.enabled)
        assertEquals("only the repeating one is scheduled", 1, wakeups().size)
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertEquals(2, nm.allNotifications.count { it.extras.getString("android.title")?.startsWith("Missed alarm") == true })
    }

    @Test fun theSecondBootBroadcastFindsNothingMore() {
        val now = System.currentTimeMillis()
        store.put(Alarm(6, 7, 0, Days.ALL, pendingAt = now - 3 * 3_600_000L))
        Boot.afterRestart(app, now)
        Boot.afterRestart(app, now + 20_000L)
        assertEquals(1, missedCount())
    }

    @Test fun aRingCutShortByTheRestartIsMissed() {
        val now = System.currentTimeMillis()
        store.put(Alarm(5, 7, 0, pendingAt = now + 86_400_000L))
        store.setRinging(Ringing(listOf(5L), now - 60_000L))
        Boot.afterRestart(app, now)
        assertTrue(store.ringing.ids.isEmpty())
        assertFalse(store.alarm(5)!!.enabled)
    }

    // ------------------------------------------------------------------ AlarmClock intents

    @Test fun setAlarmIntentMakesTheAlarmAndOffWhenAsked() {
        val i = Intent(AlarmClock.ACTION_SET_ALARM).setClassName(app.packageName, ALIAS)
            .putExtra(AlarmClock.EXTRA_HOUR, 8).putExtra(AlarmClock.EXTRA_MINUTES, 30)
            .putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, arrayListOf(2, 3, 4, 5, 6))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true).putExtra(ApiActivity.EXTRA_ENABLED, false)
        Robolectric.buildActivity(ApiActivity::class.java, i).setup()
        val a = store.alarms.single()
        assertEquals(8, a.hour); assertEquals(30, a.minute); assertEquals(Days.WEEKDAYS, a.days); assertFalse(a.enabled)
        // the same again is the same alarm, not a second one
        Robolectric.buildActivity(ApiActivity::class.java, i.putExtra(ApiActivity.EXTRA_ENABLED, true)).setup()
        assertEquals(1, store.alarms.size)
        assertTrue(store.alarms.single().enabled)
    }

    @Test fun setTimerIntentStartsTheTimer() {
        val i = Intent(AlarmClock.ACTION_SET_TIMER).setClassName(app.packageName, ALIAS).putExtra(AlarmClock.EXTRA_LENGTH, 90)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Tea").putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        Robolectric.buildActivity(ApiActivity::class.java, i).setup()
        assertTrue(store.timer.running)
        assertEquals(90_000L, store.timer.durationMs)
        assertEquals("Tea", store.timer.label)
    }

    // ------------------------------------------------------------------ from the adversarial review

    @Test fun aFullDiskCannotStopAnAlarmRinging() {
        val blocker = File(tmp.root, "full"); blocker.writeText("a file where the store's folder should be")
        store = Store.forTest(File(blocker, "clock.json"))          // every write now fails
        store.put(Alarm(5, 7, 0, pendingAt = System.currentTimeMillis()))   // does not throw
        service(RingService.ACTION_RING, 5)
        assertEquals("rings from memory even though nothing can be saved", listOf(5L), RingService.ringingIds)
    }

    @Test fun aClockJumpPastAnAlarmRingsItInsteadOfSkippingIt() {
        val now = System.currentTimeMillis()
        // 7:00 was due, the clock was set forward to 7:01 before the wake-up was delivered
        store.put(Alarm(5, 7, 0, Days.ALL, pendingAt = now - 60_000L))
        Boot.clockChanged(app, now)
        val a = store.alarm(5)!!
        assertTrue(a.snoozedUntil in now..now + 5_000L)
        assertEquals(a.snoozedUntil, wakeups().single().triggerAtMs)
    }

    @Test fun aClockJumpFarPastAnAlarmReportsItMissed() {
        val now = System.currentTimeMillis()
        store.put(Alarm(5, 7, 0, pendingAt = now - 5 * 3_600_000L))
        Boot.clockChanged(app, now)
        assertEquals(1, missedCount())
        assertFalse(store.alarm(5)!!.enabled)
    }

    @Test fun aRingThatLostItsProcessIsPickedUpAgain() {
        val now = System.currentTimeMillis()
        store.put(Alarm(5, 7, 0, pendingAt = now + 86_400_000L))
        store.setRinging(Ringing(listOf(5L), now - 60_000L))     // rang a minute ago, then the process died
        service(null)                                              // the system restarts the sticky service with no intent
        assertEquals(listOf(5L), RingService.ringingIds)
        idle(store.settings.silenceMin * 60_000L - 60_000L + 1_000L)
        assertTrue("its ring time counts from when it began, not from the restart", RingService.ringingIds.isEmpty())
        assertFalse(store.alarm(5)!!.enabled)
        assertEquals(1, missedCount())
    }

    @Test fun aRingWhoseTimeIsOverWhenPickedUpIsReportedMissed() {
        val now = System.currentTimeMillis()
        store.put(Alarm(5, 7, 0, pendingAt = now + 86_400_000L))
        store.setRinging(Ringing(listOf(5L), now - 3_600_000L))
        service(null)
        assertTrue(RingService.ringingIds.isEmpty())
        assertFalse(store.alarm(5)!!.enabled)
        assertEquals(1, missedCount())
    }

    @Test fun theTimerRunningOutDuringAnAlarmLeavesSnoozeAndTheAlarm() {
        due(Alarm(5, 7, 0))
        service(RingService.ACTION_RING, 5)
        Timers.start(app, 1L); Thread.sleep(5)
        val svc = service(RingService.ACTION_RING, Ringing.TIMER_ID)
        assertEquals(listOf(5L, Ringing.TIMER_ID), RingService.ringingIds)
        val actions = shadowOf(svc).lastForegroundNotification.actions.map { it.title.toString() }
        assertTrue("snooze still offered: $actions", actions.any { it.startsWith("Snooze") })
        service(RingService.ACTION_STOP_TIMER)
        assertEquals("stopping the timer leaves the alarm ringing", listOf(5L), RingService.ringingIds)
    }

    @Test fun theSecondBootBroadcastLeavesALiveRingAlone() {
        due(Alarm(5, 7, 0))
        service(RingService.ACTION_RING, 5)
        Boot.afterRestart(app)
        assertEquals(listOf(5L), RingService.ringingIds)
        assertTrue(store.alarm(5)!!.enabled)
        assertEquals(0, missedCount())
    }

    @Test fun aRunningTimerFollowsRealTimeWhenTheClockIsSet() {
        val start = Now(1_000_000L, 70_000L, 3)
        Timers.start(app, 20 * 60_000L, now = start)
        val t = store.timer
        // five minutes later by the since-boot clock, the wall clock is set an hour forward
        val later = Now(start.wall + 5 * 60_000L + 3_600_000L, start.elapsed + 5 * 60_000L, 3)
        Timers.settle(app, later)
        assertEquals("only Ends moves", t.endAt + 3_600_000L, store.timer.endAt)
        assertEquals(15 * 60_000L, store.timer.left(later))
        // R2 (2026-11-15): the wake-up is on the since-boot clock, which no clock change moves
        val w = wakeups().single()
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, w.type)
        assertEquals("still rings when its 20 minutes are up", start.elapsed + 20 * 60_000L, w.triggerAtMs)
    }

    @Test fun anExplicitLaunchCannotSkipTheSetAlarmPermission() {
        val i = Intent(AlarmClock.ACTION_SET_ALARM).setClass(app, ApiActivity::class.java)
            .putExtra(AlarmClock.EXTRA_HOUR, 8).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        Robolectric.buildActivity(ApiActivity::class.java, i).setup()
        assertTrue(store.alarms.isEmpty())
    }

    @Test fun alarmJsonRoundTrip() {
        val a = Alarm(7, 6, 45, Days.WEEKDAYS, enabled = false, label = "Gym", sound = "/product/media/audio/alarms/Argon.ogg",
            snoozedUntil = 123L, pendingAt = 456L)
        assertEquals(a, Alarm.fromJson(a.toJson()))
    }

    @Test fun storeSurvivesAReload() {
        Scheduler.save(app, Alarm(9, 6, 15, Days.WEEKEND, label = "Run"))
        store.setCities(listOf("Asia/Tokyo", "Europe/London"))
        val again = Store.forTest(File(tmp.root, "clock.json"))
        assertEquals(store.alarm(9), again.alarm(9))
        assertEquals(listOf("Asia/Tokyo", "Europe/London"), again.cities)
        assertEquals("ids keep counting past the highest", 10L, again.newAlarm(7, 0).id)
    }
}
