// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.bookedos.clock.engine.ActionReceiver
import com.bookedos.clock.engine.AlarmReceiver
import com.bookedos.clock.engine.Boot
import com.bookedos.clock.engine.Notices
import com.bookedos.clock.engine.Notifier
import com.bookedos.clock.engine.RingService
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.engine.Timers
import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Now
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.Store
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/**
 * The notices on a real (Robolectric) platform: when each alarm's notice is set to appear, what it says and what its
 * buttons do, how it goes away, and the running timer's notification. Fixed times on Wednesday 2026-09-23, New York,
 * passed in as nowMs, so nothing depends on when the suite runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoticeEngineTest {

    @get:Rule val tmp = TemporaryFolder()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val am: AlarmManager get() = app.getSystemService(AlarmManager::class.java)
    private val nm: NotificationManager get() = app.getSystemService(NotificationManager::class.java)
    private val ny = ZoneId.of("America/New_York")
    private lateinit var store: Store

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        store = Store.forTest(File(tmp.root, "clock.json"))
        RingService.forgetForTest()
        Notifier.channels(app)
    }

    @After fun tearDown() { Store.reset(); RingService.forgetForTest() }

    private fun ms(s: String) = LocalDateTime.parse(s).atZone(ny).toInstant().toEpochMilli()
    private fun day(s: String) = LocalDate.parse(s).toEpochDay()
    private fun rings() = shadowOf(am).scheduledAlarms.filter { it.type == AlarmManager.RTC_WAKEUP || it.type == AlarmManager.ELAPSED_REALTIME_WAKEUP }
    private fun notices() = shadowOf(am).scheduledAlarms.filter { it.type == AlarmManager.RTC }
    private fun noticeOf(id: Long): Notification? = shadowOf(nm).getNotification(Notifier.TAG_NOTICE, id.toInt())
    private fun title(n: Notification?) = n?.extras?.getString(Notification.EXTRA_TITLE)
    private fun text(n: Notification?) = n?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private fun button(n: Notification, i: Int = 0): Intent = shadowOf(n.actions[i].actionIntent).savedIntent
    private fun press(n: Notification, nowMs: Long) {
        val i = button(n)
        val id = i.getLongExtra(ActionReceiver.EXTRA_ID, -9); val at = i.getLongExtra(ActionReceiver.EXTRA_AT, 0)
        when (i.action) {
            ActionReceiver.ALARM_SKIP -> Notices.skip(app, id, at, nowMs)
            ActionReceiver.ALARM_UNSKIP -> Notices.unskip(app, id, at, nowMs)
            ActionReceiver.ALARM_UNSNOOZE -> Notices.unsnooze(app, id, at, nowMs)
            else -> error("not a notice button: ${i.action}")
        }
    }
    private val daily = Alarm(1, 7, 0, Days.ALL)

    // ------------------------------------------------------------------ when it appears

    @Test fun aNoticeAlarmIsSetAtTheLeadAndDoesNotWakeTheDevice() {
        Scheduler.save(app, daily, ms("2026-09-23T05:00"))
        assertEquals(ms("2026-09-23T07:00"), rings().single().triggerAtMs)
        val n = notices().single()
        assertEquals(ms("2026-09-23T06:00"), n.triggerAtMs)
        val i = shadowOf(n.operation).savedIntent
        assertEquals(Scheduler.ACTION_NOTICE, i.action)
        assertEquals("clock://notice/1", i.dataString)
        assertNull("nothing yet", noticeOf(1))
    }

    @Test fun theRingAndItsNoticeAreSeparateAlarms() {
        Scheduler.save(app, daily, ms("2026-09-23T05:00"))
        am.cancel(Scheduler.firePi(app, 1))
        assertEquals("cancelling the ring leaves the notice's look-again", 1, notices().size)
        Scheduler.save(app, daily, ms("2026-09-23T06:30"))
        assertNotNull(noticeOf(1))
        Scheduler.delete(app, 1)
        assertTrue(shadowOf(am).scheduledAlarms.isEmpty())
        assertNull(noticeOf(1))
    }

    @Test fun savedInsideTheLeadItShowsAtOnce() {
        Scheduler.save(app, daily.copy(label = "Gym"), ms("2026-09-23T06:30"))
        val n = noticeOf(1)!!
        assertEquals("Alarm at 7:00 AM", title(n))
        assertEquals("Gym", text(n))
        assertEquals(ms("2026-09-23T07:00"), n.`when`)
        assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
        assertEquals("gone by itself at the ring", 30 * 60_000L, n.timeoutAfter)
        assertEquals(Notifier.CH_UPCOMING, n.channelId)
        assertEquals(0, n.flags and Notification.FLAG_ONGOING_EVENT)
        assertEquals("Skip this one", n.actions.single().title.toString())
        assertTrue("the ring itself recomputes: no look-again", notices().isEmpty())
        Scheduler.save(app, Alarm(2, 7, 0, 0), ms("2026-09-23T06:30"))
        assertEquals("a one-time alarm is turned off instead", "Turn off", noticeOf(2)!!.actions.single().title.toString())
        assertNull("no label, no text", text(noticeOf(2)))
    }

    @Test fun theLookAgainPostsIt() {
        Scheduler.save(app, daily, ms("2026-09-23T05:00"))
        Scheduler.syncNotice(app, store.alarm(1)!!, ms("2026-09-23T06:00"))
        assertEquals("Alarm at 7:00 AM", title(noticeOf(1)))
        assertTrue(notices().isEmpty())
    }

    @Test fun aLookAgainForAnAlarmThatIsGoneShowsNothing() {
        AlarmReceiver().onReceive(app, Intent(Scheduler.ACTION_NOTICE).putExtra(Scheduler.EXTRA_ID, 42L))
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
    }

    // ------------------------------------------------------------------ its buttons

    @Test fun skipFromTheNoticeSkipsOnlyThatOne() {
        Scheduler.save(app, daily, ms("2026-09-23T06:30"))
        press(noticeOf(1)!!, ms("2026-09-23T06:31"))
        val a = store.alarm(1)!!
        assertEquals(day("2026-09-23"), a.skipDay)
        assertTrue("still on", a.enabled)
        assertEquals(ms("2026-09-24T07:00"), rings().single().triggerAtMs)
        assertEquals(ms("2026-09-24T07:00"), rings().single().alarmClockInfo!!.triggerTime)
        val n = noticeOf(1)!!
        assertEquals("Skipped: alarm at 7:00 AM", title(n))
        assertEquals("Next: Tomorrow 7:00 AM", text(n))
        assertEquals("Undo", n.actions.single().title.toString())
        assertEquals(29 * 60_000L, n.timeoutAfter)
    }

    @Test fun turnOffFromTheNoticeOnAOneTimeAlarm() {
        Scheduler.save(app, Alarm(1, 7, 0, 0), ms("2026-09-23T06:30"))
        press(noticeOf(1)!!, ms("2026-09-23T06:31"))
        assertFalse(store.alarm(1)!!.enabled)
        assertTrue(shadowOf(am).scheduledAlarms.isEmpty())
        assertNull(noticeOf(1))
    }

    @Test fun anOutOfDateSkipDoesNothing() {
        Scheduler.save(app, daily, ms("2026-09-23T06:30"))
        val old = noticeOf(1)!!
        Scheduler.save(app, store.alarm(1)!!.copy(minute = 30), ms("2026-09-23T06:40"))
        press(old, ms("2026-09-23T06:41"))
        assertEquals(0L, store.alarm(1)!!.skipDay)
        assertEquals(ms("2026-09-23T07:30"), rings().single().triggerAtMs)
        assertEquals("Alarm at 7:30 AM", title(noticeOf(1)))
        // and a Skip that arrives after the ring does nothing either
        Scheduler.save(app, daily, ms("2026-09-23T06:30"))
        press(noticeOf(1)!!, ms("2026-09-23T07:00:05"))
        assertEquals(0L, store.alarm(1)!!.skipDay)
    }

    @Test fun undoBringsTheRingBack() {
        Scheduler.save(app, daily, ms("2026-09-23T06:30"))
        press(noticeOf(1)!!, ms("2026-09-23T06:31"))
        press(noticeOf(1)!!, ms("2026-09-23T06:32"))
        assertEquals(0L, store.alarm(1)!!.skipDay)
        assertEquals(ms("2026-09-23T07:00"), rings().single().triggerAtMs)
        assertEquals("Alarm at 7:00 AM", title(noticeOf(1)))
        // the Alarms page's Undo (no moment) does the same
        press(noticeOf(1)!!, ms("2026-09-23T06:33"))
        Notices.unskip(app, 1, null, ms("2026-09-23T06:34"))
        assertEquals(0L, store.alarm(1)!!.skipDay)
    }

    @Test fun aSkippedRingIsNotReportedMissedAfterARestart() {
        Scheduler.save(app, daily, ms("2026-09-23T06:30"))
        press(noticeOf(1)!!, ms("2026-09-23T06:31"))
        Boot.afterRestart(app, ms("2026-09-23T07:30"))
        val missed = shadowOf(nm).allNotifications.count { title(it)?.startsWith("Missed alarm") == true }
        assertEquals(0, missed)
        val a = store.alarm(1)!!
        assertEquals(ms("2026-09-24T07:00"), a.pendingAt)
        assertEquals("spent, and dropped", 0L, a.skipDay)
    }

    @Test fun aSkipIsKeptAcrossARestartBeforeItsTime() {
        Scheduler.save(app, daily, ms("2026-09-23T06:30"))
        press(noticeOf(1)!!, ms("2026-09-23T06:31"))
        Store.reset(); store = Store.forTest(File(tmp.root, "clock.json"))
        Boot.afterRestart(app, ms("2026-09-23T06:45"))
        assertEquals(day("2026-09-23"), store.alarm(1)!!.skipDay)
        assertEquals(ms("2026-09-24T07:00"), rings().single().triggerAtMs)
        assertEquals("Skipped: alarm at 7:00 AM", title(noticeOf(1)))
    }

    @Test fun snoozedNoticeWithDismiss() {
        val until = ms("2026-09-23T07:10")
        Scheduler.save(app, daily.copy(snoozedUntil = until), ms("2026-09-23T07:00:10"))
        val n = noticeOf(1)!!
        assertEquals("Snoozed until 7:10 AM", title(n))
        assertTrue("kept through Clear all", n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(until, n.`when`)
        assertEquals("Dismiss", n.actions.single().title.toString())
        press(n, ms("2026-09-23T07:01"))
        val a = store.alarm(1)!!
        assertEquals(0L, a.snoozedUntil)
        assertTrue("a repeating alarm stays on for its next day", a.enabled)
        assertEquals(ms("2026-09-24T07:00"), rings().single().triggerAtMs)
        assertNull(noticeOf(1))
    }

    @Test fun dismissOnAOneTimeSnoozeTurnsItOff() {
        Scheduler.save(app, Alarm(1, 7, 0, 0, snoozedUntil = ms("2026-09-23T07:10")), ms("2026-09-23T07:00:10"))
        press(noticeOf(1)!!, ms("2026-09-23T07:01"))
        assertFalse(store.alarm(1)!!.enabled)
        assertTrue(rings().isEmpty())
        assertNull(noticeOf(1))
    }

    @Test fun dismissWhileTheSnoozeIsAlreadyRingingLeavesTheRing() {
        val until = ms("2026-09-23T07:10")
        Scheduler.save(app, daily.copy(snoozedUntil = until), ms("2026-09-23T07:00:10"))
        val n = noticeOf(1)!!
        Notices.unsnooze(app, 1, until, ms("2026-09-23T07:10:05"))
        assertEquals("its moment has come: the ring answers it, not this", until, store.alarm(1)!!.snoozedUntil)
        assertEquals("Dismiss", n.actions.single().title.toString())
    }

    @Test fun theRestartsRingNowShowsNoSnoozedNotice() {
        val now = ms("2026-09-23T07:03")
        store.put(daily.copy(pendingAt = ms("2026-09-23T07:00")))
        Boot.afterRestart(app, now)
        assertTrue(shadowOf(nm).allNotifications.none { title(it)?.startsWith("Snoozed") == true })
    }

    // ------------------------------------------------------------------ how it goes away, and comes back

    @Test fun switchingOffTakesItDown() {
        Scheduler.save(app, daily, ms("2026-09-23T06:30"))
        Scheduler.save(app, store.alarm(1)!!.copy(enabled = false, snoozedUntil = 0L), ms("2026-09-23T06:35"))
        assertNull(noticeOf(1))
        assertTrue(shadowOf(am).scheduledAlarms.isEmpty())
    }

    @Test fun editingMovesIt() {
        Scheduler.save(app, daily, ms("2026-09-23T06:30"))
        Scheduler.save(app, store.alarm(1)!!.copy(hour = 9), ms("2026-09-23T06:35"))
        assertNull(noticeOf(1))
        assertEquals(ms("2026-09-23T08:00"), notices().single().triggerAtMs)
    }

    @Test fun aRestartInsideTheWindowPostsItOnce() {
        store.put(daily)
        Boot.afterRestart(app, ms("2026-09-23T06:30"))
        Boot.afterRestart(app, ms("2026-09-23T06:30:20"))
        assertEquals(1, shadowOf(nm).allNotifications.count { title(it) == "Alarm at 7:00 AM" })
    }

    @Test fun aRestartBeforeTheWindowSetsTheLookAgain() {
        store.put(daily)
        Boot.afterRestart(app, ms("2026-09-23T05:00"))
        assertEquals(ms("2026-09-23T06:00"), notices().single().triggerAtMs)
        assertNull(noticeOf(1))
    }

    @Test fun aClockJumpIntoTheWindowPostsIt() {
        Scheduler.save(app, daily, ms("2026-09-23T05:00"))
        Boot.clockChanged(app, ms("2026-09-23T06:30"))
        assertNotNull(noticeOf(1))
        assertTrue(notices().isEmpty())
    }

    @Test fun changingTheLeadRecomputes() {
        Scheduler.save(app, daily, ms("2026-09-23T05:30"))
        Scheduler.save(app, Alarm(2, 8, 0, Days.ALL, snoozedUntil = ms("2026-09-23T05:40")), ms("2026-09-23T05:30"))
        assertNull(noticeOf(1))
        store.setSettings(store.settings.copy(upcomingMin = 120))
        Scheduler.syncNotices(app, ms("2026-09-23T05:30"))
        assertEquals("Alarm at 7:00 AM", title(noticeOf(1)))
        store.setSettings(store.settings.copy(upcomingMin = 0))
        Scheduler.syncNotices(app, ms("2026-09-23T05:31"))
        assertNull(noticeOf(1))
        assertEquals("a snooze shows whatever the lead", "Snoozed until 5:40 AM", title(noticeOf(2)))
    }

    @Test fun ringingTakesTheNoticeDown() {
        // real time here: the ring service reads the clock itself
        val now = System.currentTimeMillis()
        val t = ZonedDateTime.now(ny)
        val a = Alarm(1, t.hour, t.minute, Days.ALL)
        store.put(a)
        Scheduler.syncNotice(app, a, now - 30 * 60_000L)
        assertNotNull(noticeOf(1))
        store.put(store.alarm(1)!!.copy(pendingAt = now))
        Robolectric.buildService(RingService::class.java,
            Intent(app, RingService::class.java).setAction(RingService.ACTION_RING).putExtra(RingService.EXTRA_ID, 1L))
            .create().startCommand(0, 1)
        assertNull(noticeOf(1))
        assertEquals("tomorrow's notice is set", 1, notices().size)
    }

    // ------------------------------------------------------------------ the timer

    @Test fun theRunningTimerIsRepostedEachMinute() {
        val now = ms("2026-09-23T09:00")
        Timers.start(app, 12 * 60_000L + 30_000L, now = Now(now, 40_000L, 2))
        val n = shadowOf(nm).getNotification(Notifier.ID_TIMER)!!
        assertEquals(Notifier.CH_TIMER, n.channelId)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, nm.getNotificationChannel(Notifier.CH_TIMER).importance)
        assertNull("the first, low channel is gone", nm.getNotificationChannel("timer"))
        assertNotNull("swiping it away is heard", n.deleteIntent)
        // the shade still has the exact countdown, which ticks only while it is open
        assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertEquals(now + 12 * 60_000L + 30_000L, n.`when`)
        assertEquals("the chip's next minute, <13m to <12m", now + 30_000L, notices().single().triggerAtMs)
        assertEquals("and the ring, on the since-boot clock", 40_000L + 12 * 60_000L + 30_000L, rings().single().triggerAtMs)
    }

    @Test fun swipingTheTimerAwayStopsTheMinuteUpdates() {
        Timers.start(app, 10 * 60_000L)
        assertEquals(1, notices().size)
        ActionReceiver().onReceive(app, Intent(ActionReceiver.TIMER_HIDDEN))
        assertTrue(notices().isEmpty())
        assertEquals("it still rings", 1, rings().size)
    }

    @Test fun aSwipeTakesDownARepostThatRacedIt() {
        Timers.start(app, 10 * 60_000L)
        // the minute update ran just before the swipe's delete intent: the notice is back up
        AlarmReceiver().onReceive(app, Intent(Scheduler.ACTION_TIMER_NOTICE))
        assertNotNull(shadowOf(nm).getNotification(Notifier.ID_TIMER))
        ActionReceiver().onReceive(app, Intent(ActionReceiver.TIMER_HIDDEN))
        assertNull("the swipe wins", shadowOf(nm).getNotification(Notifier.ID_TIMER))
        assertTrue(notices().isEmpty())
    }

    @Test fun pausedShowsPausedWithNothingTicking() {
        Timers.start(app, 10 * 60_000L)
        Timers.pause(app)
        val n = shadowOf(nm).getNotification(Notifier.ID_TIMER)!!
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
        assertTrue(text(n)!!.startsWith("Paused, "))
        assertTrue(shadowOf(am).scheduledAlarms.isEmpty())
    }

    @Test fun theStaleWakeUpsMomentIsOnTheQuietChannel() {
        assertEquals(Notifier.CH_SERVICE, Notifier.quiet(app).channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, nm.getNotificationChannel(Notifier.CH_SERVICE).importance)
    }
}
