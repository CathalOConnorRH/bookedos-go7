// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.bookedos.clock.engine.AlarmReceiver
import com.bookedos.clock.engine.Boot
import com.bookedos.clock.engine.BootReceiver
import com.bookedos.clock.engine.Clocks
import com.bookedos.clock.engine.RingService
import com.bookedos.clock.engine.Stopwatches
import com.bookedos.clock.engine.Timers
import com.bookedos.clock.model.Now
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
import java.util.TimeZone

/**
 * Plan section 8, R2: every row of the timer and stopwatch state table across process death (the store read back from
 * its file by a new instance), a restart (a new boot id and a since-boot clock started again) and a wall-clock change,
 * and the file of 2026-11-15 loading into the new states.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class R2StateTest {

    @get:Rule val tmp = TemporaryFolder()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val am: AlarmManager get() = app.getSystemService(AlarmManager::class.java)
    private val file get() = File(tmp.root, "clock.json")
    private lateinit var store: Store

    /** The clocks the app reads; each test moves them. Boot 7 starts at wall T0 with 2 h on its since-boot clock. */
    private var clock = Now(T0, 7_200_000L, 7)

    companion object { const val T0 = 1_794_765_360_000L }   // 2026-11-15 12:56 EST

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        Clocks.fake = { clock }
        store = Store.forTest(file)
        RingService.forgetForTest()
    }

    @After fun tearDown() { Clocks.fake = null; Store.reset(); RingService.forgetForTest() }

    private fun later(ms: Long) { clock = clock.copy(wall = clock.wall + ms, elapsed = clock.elapsed + ms) }
    /** The wall clock set by [ms], nothing else. */
    private fun wallSet(ms: Long) { clock = clock.copy(wall = clock.wall + ms) }
    /** The process dies and comes back: everything from the file. */
    private fun death() { store = Store.forTest(file) }
    /** The device is off for [offMs] and starts again: a new boot, the since-boot clock from 25 s, then what the app does at boot. */
    private fun reboot(offMs: Long) {
        clock = Now(clock.wall + offMs, 25_000L, clock.boot + 1)
        death()
        Boot.afterRestart(app, clock.wall)
    }
    private fun timerWakeups() = shadowOf(am).scheduledAlarms.filter {
        it.type == AlarmManager.ELAPSED_REALTIME_WAKEUP || it.type == AlarmManager.RTC_WAKEUP }
    private fun checkpointAlarms() = shadowOf(am).scheduledAlarms.filter { it.type == AlarmManager.ELAPSED_REALTIME }
    private fun notified(prefix: String) = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        .any { it.extras.getString("android.title")?.startsWith(prefix) == true }

    // ------------------------------------------------------------------ timer idle

    @Test fun timerIdleStaysIdleAcrossDeathRebootAndClockChange() {
        Timers.start(app, 7 * 60_000L); Timers.reset(app)
        death(); assertTrue(store.timer.idle); assertEquals(7 * 60_000L, store.timer.durationMs)
        wallSet(3_600_000L); Timers.settle(app); assertTrue(store.timer.idle)
        reboot(60_000L); assertTrue(store.timer.idle); assertEquals(7 * 60_000L, store.timer.durationMs)
        assertTrue("nothing scheduled", timerWakeups().isEmpty())
    }

    // ------------------------------------------------------------------ timer running

    @Test fun timerRunningStoresBothDeadlinesAndTheBoot() {
        Timers.start(app, 10 * 60_000L)
        val t = store.timer
        assertEquals(T0 + 600_000L, t.endAt)
        assertEquals(7_200_000L + 600_000L, t.endElapsed)
        assertEquals(7, t.bootId)
        val w = timerWakeups().single()
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, w.type)
        assertEquals(t.endElapsed, w.triggerAtMs)
    }

    @Test fun timerRunningAfterProcessDeathRunsOnFromTheSinceBootClock() {
        Timers.start(app, 10 * 60_000L)
        later(4 * 60_000L); death()
        assertTrue(store.timer.running)
        assertEquals(6 * 60_000L, store.timer.left(clock))
        assertFalse("not restored: same boot", store.timer.restored)
    }

    @Test fun timerRunningAcrossAWallClockChangeKeepsItsTimeLeft() {
        Timers.start(app, 10 * 60_000L)
        later(60_000L); wallSet(-2 * 3_600_000L)            // the clock is set two hours back
        Boot.clockChanged(app, clock.wall)
        assertEquals(9 * 60_000L, store.timer.left(clock))
        assertEquals("Ends follows the new wall clock", clock.wall + 9 * 60_000L, store.timer.endAt)
        assertEquals("the wake-up is where it was", 7_200_000L + 600_000L, timerWakeups().single().triggerAtMs)
        death(); assertEquals(9 * 60_000L, store.timer.left(clock))
    }

    @Test fun timerRunningRebootedAfterItsDeadlineIsExpiredNotRung() {
        Timers.start(app, 5 * 60_000L)
        later(60_000L)
        reboot(10 * 60_000L)                                 // off for 10 min: it ran out 6 min ago
        val t = store.timer
        assertTrue(t.finished); assertTrue(t.expired); assertFalse(t.running)
        assertEquals("finished at its wall deadline", T0 + 5 * 60_000L, t.finishedAt)
        assertTrue("not rung: nothing scheduled", timerWakeups().isEmpty())
        assertTrue(RingService.ringingIds.isEmpty())
        assertTrue("shown in the shade", notified("Timer ended"))
        death(); assertTrue("still there after another death", store.timer.expired)
        Timers.reset(app); assertTrue(store.timer.idle)
    }

    @Test fun timerRunningRebootedBeforeItsDeadlineIsRescheduledAndRestored() {
        Timers.start(app, 30 * 60_000L)
        later(5 * 60_000L)
        reboot(10 * 60_000L)                                 // 15 min left by the wall deadline
        val t = store.timer
        assertTrue(t.running); assertTrue(t.restored)
        assertEquals(8, t.bootId)
        assertEquals(15 * 60_000L, t.left(clock))
        val w = timerWakeups().single()
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, w.type)
        assertEquals(25_000L + 15 * 60_000L, w.triggerAtMs)
        Boot.afterRestart(app, clock.wall)                   // the second boot broadcast changes nothing
        assertEquals(t, store.timer)
    }

    @Test fun aBootIdThatCannotBeReadStillTellsARestartByTheSinceBootClock() {
        clock = clock.copy(boot = 0)
        Timers.start(app, 30 * 60_000L)
        clock = Now(clock.wall + 60_000L, 10_000L, 0)        // same "boot" 0, but the since-boot clock went back
        death(); Timers.settle(app)
        assertTrue(store.timer.restored)
        assertEquals(29 * 60_000L, store.timer.left(clock))
    }

    // ------------------------------------------------------------------ timer paused

    @Test fun timerPausedKeepsItsRemainingThroughEverything() {
        Timers.start(app, 10 * 60_000L)
        later(3 * 60_000L); Timers.pause(app)
        assertEquals(7 * 60_000L, store.timer.remainingMs)
        death(); assertEquals(7 * 60_000L, store.timer.left(clock))
        wallSet(5 * 3_600_000L); Boot.clockChanged(app, clock.wall); assertEquals(7 * 60_000L, store.timer.left(clock))
        reboot(3_600_000L)
        assertTrue(store.timer.paused); assertEquals(7 * 60_000L, store.timer.remainingMs)
        assertTrue("nothing scheduled", timerWakeups().isEmpty())
    }

    // ------------------------------------------------------------------ timer finished

    @Test fun timerFinishedIsTimeIsUpUntilAcknowledged() {
        Timers.start(app, 60_000L)
        later(60_000L); Timers.finish(app)
        assertTrue(store.timer.finished); assertFalse(store.timer.expired)
        assertEquals(T0 + 60_000L, store.timer.finishedAt)
        assertTrue(timerWakeups().isEmpty())
        death(); assertTrue(store.timer.finished)
        reboot(60_000L); assertTrue("same after a restart", store.timer.finished)
        assertFalse("and not called expired", store.timer.expired)
        Timers.reset(app); assertTrue(store.timer.idle); assertEquals(60_000L, store.timer.durationMs)
    }

    // ------------------------------------------------------------------ stopwatch running

    @Test fun stopwatchRunningStoresItsStartBootAndCheckpoint() {
        Stopwatches.start(app)
        val s = store.stopwatch
        assertTrue(s.running); assertEquals(7_200_000L, s.startElapsed); assertEquals(7, s.bootId)
        assertEquals("checkpoint at the start", 0L, s.checkpointMs)
        assertEquals("and the next one a minute on", 7_200_000L + 60_000L, checkpointAlarms().single().triggerAtMs)
    }

    @Test fun stopwatchRunningAfterProcessDeathRunsOn() {
        Stopwatches.start(app)
        later(83_456L); death()
        assertTrue(store.stopwatch.running)
        assertEquals(83_456L, store.stopwatch.total(clock))
    }

    @Test fun stopwatchRunningIgnoresTheWallClock() {
        Stopwatches.start(app)
        later(10_000L); wallSet(-3_600_000L); Boot.clockChanged(app, clock.wall)
        assertEquals(10_000L, store.stopwatch.total(clock))
        death(); assertEquals(10_000L, store.stopwatch.total(clock))
    }

    @Test fun stopwatchCheckpointsAtEachLapEveryMinuteInTheBackgroundAndAtShutdown() {
        Stopwatches.start(app)
        later(12_340L); Stopwatches.lap(app)
        assertEquals(listOf(12_340L), store.stopwatch.laps)
        assertEquals("each lap", 12_340L, store.stopwatch.checkpointMs)
        later(60_000L); AlarmReceiver().onReceive(app, Intent(Stopwatches.ACTION_CHECKPOINT))
        assertEquals("every minute", 72_340L, store.stopwatch.checkpointMs)
        assertEquals(clock.elapsed + 60_000L, checkpointAlarms().single().triggerAtMs)
        later(5_000L); BootReceiver().onReceive(app, Intent(Intent.ACTION_SHUTDOWN))
        assertEquals("at shutdown", 77_340L, store.stopwatch.checkpointMs)
        later(1_000L); Stopwatches.checkpoint(app)          // MainActivity.onStop, going to the background
        assertEquals(78_340L, store.stopwatch.checkpointMs)
        Stopwatches.pause(app)
        assertTrue("no checkpoint alarm while stopped", checkpointAlarms().isEmpty())
    }

    @Test fun stopwatchRunningWithNoLapsRebooted90sAfterItsCheckpointIsInterruptedAtTheCheckpoint() {
        Stopwatches.start(app)
        later(60_000L); AlarmReceiver().onReceive(app, Intent(Stopwatches.ACTION_CHECKPOINT))
        assertEquals(60_000L, store.stopwatch.checkpointMs)
        later(90_000L)                                        // runs on 90 s, then the device restarts with no warning
        reboot(5 * 60_000L)
        val s = store.stopwatch
        assertFalse(s.running); assertTrue(s.interrupted)
        assertEquals("the checkpoint, never the new boot's clock or the wall clock", 60_000L, s.total(clock))
        later(30_000L); assertEquals(60_000L, store.stopwatch.total(clock))
        death(); assertTrue(store.stopwatch.interrupted); assertEquals(60_000L, store.stopwatch.total(clock))
        Stopwatches.resume(app); later(1_000L)
        assertEquals("resumes from it", 61_000L, store.stopwatch.total(clock))
        assertFalse(store.stopwatch.interrupted)
    }

    @Test fun stopwatchInterruptedKeepsItsLaps() {
        Stopwatches.start(app)
        later(5_000L); Stopwatches.lap(app); later(7_000L); Stopwatches.lap(app); later(20_000L)
        reboot(60_000L)
        assertEquals(listOf(5_000L, 12_000L), store.stopwatch.laps)
        assertEquals(12_000L, store.stopwatch.total(clock))
        assertTrue(store.stopwatch.interrupted)
    }

    // ------------------------------------------------------------------ stopwatch paused

    @Test fun stopwatchPausedStaysPausedThroughEverything() {
        Stopwatches.start(app); later(4_321L); Stopwatches.lap(app); later(1_000L); Stopwatches.pause(app)
        val s = store.stopwatch
        death(); assertEquals(s, store.stopwatch); assertEquals(5_321L, store.stopwatch.total(clock))
        wallSet(86_400_000L); Boot.clockChanged(app, clock.wall); assertEquals(5_321L, store.stopwatch.total(clock))
        reboot(60_000L); assertFalse(store.stopwatch.interrupted); assertEquals(5_321L, store.stopwatch.total(clock))
        assertTrue(checkpointAlarms().isEmpty())
    }

    @Test fun lapsStopAtOneThousand() {
        var s = StopwatchState().started(clock)
        repeat(1_005) { clock = clock.copy(elapsed = clock.elapsed + 10L); s = s.lapped(clock) }
        assertEquals(StopwatchState.MAX_LAPS, s.laps.size)
        assertTrue(s.full)
    }

    // ------------------------------------------------------------------ the file of 2026-11-15

    private fun fixture(name: String): Store {
        file.writeBytes(javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes())
        return Store.forTest(file).also { store = it }
    }

    @Test fun todaysPausedTimerAndStoppedStopwatchLoadAsTheyWere() {
        fixture("clock-v1-paused.json")
        assertTrue(store.timer.paused); assertEquals(200_000L, store.timer.left(clock)); assertEquals("Tea", store.timer.label)
        assertTrue(store.stopwatch.paused); assertFalse(store.stopwatch.interrupted)
        assertEquals(83_700L, store.stopwatch.total(clock)); assertEquals(listOf(16_000L, 32_000L), store.stopwatch.laps)
        // written back as version 2, it reads the same again
        store.setCities(store.cities)
        val again = Store.forTest(file)
        assertTrue(file.readText().contains("\"version\":2"))
        assertEquals(store.timer, again.timer); assertEquals(store.stopwatch, again.stopwatch); assertEquals(store.alarms, again.alarms)
    }

    @Test fun todaysRunningTimerSettlesByItsWallDeadline() {
        fixture("clock-v1-running.json")                    // ends at T0 + 2 min, stored with no boot id
        assertEquals(TimerState(durationMs = 300_000L, endAt = T0 + 120_000L), store.timer)
        Boot.afterRestart(app, clock.wall)
        assertTrue(store.timer.restored); assertEquals(120_000L, store.timer.left(clock))
    }

    @Test fun todaysRunningTimerPastItsDeadlineIsExpired() {
        fixture("clock-v1-running.json")
        later(10 * 60_000L)
        Boot.afterRestart(app, clock.wall)
        assertTrue(store.timer.expired); assertEquals(T0 + 120_000L, store.timer.finishedAt)
    }

    @Test fun todaysRunningStopwatchComesBackInterruptedAtItsLastWrittenTime() {
        fixture("clock-v1-running.json")                    // running since T0 - 1 min, 10 s before that, a lap at 5 s
        val s = store.stopwatch
        assertFalse(s.running); assertTrue(s.interrupted)
        assertEquals("never extended by the wall clock", 10_000L, s.total(clock))
        assertEquals(listOf(5_000L), s.laps)
    }
}
