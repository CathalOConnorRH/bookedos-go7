// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.engine

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.bookedos.clock.model.Ringing
import com.bookedos.clock.model.Schedule
import com.bookedos.clock.model.Store

/**
 * An alarm or the timer is due: hand it to the ring service, holding the device awake until it is ringing. Also the
 * two non-waking look-agains: an alarm's notice is due in the shade, or the running timer's minute has changed.
 * Both recompute from the store, so one that arrives late (held while the panel slept) or out of date is harmless.
 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Scheduler.ACTION_NOTICE -> {
                val id = intent.getLongExtra(Scheduler.EXTRA_ID, Long.MIN_VALUE)
                Store.get(ctx).alarm(id)?.let { Scheduler.syncNotice(ctx, it) } ?: Notifier.cancelNotice(ctx, id)
                return
            }
            Scheduler.ACTION_TIMER_NOTICE -> {
                Notifier.timer(ctx, Store.get(ctx).timer)
                Scheduler.syncTimerNotice(ctx)
                return
            }
            Stopwatches.ACTION_CHECKPOINT -> { Stopwatches.checkpoint(ctx); return }
            Scheduler.ACTION_FIRE -> {}
            else -> return
        }
        val id = intent.getLongExtra(Scheduler.EXTRA_ID, Long.MIN_VALUE)
        if (id == Long.MIN_VALUE) return
        RingService.holdAwake(ctx)
        ctx.startForegroundService(Intent(ctx, RingService::class.java)
            .setAction(RingService.ACTION_RING).putExtra(RingService.EXTRA_ID, id))
    }
}

/**
 * Everything that invalidates what AlarmManager holds: a restart (it keeps nothing across one), the clock or the
 * zone changing under a wall-clock alarm, the app being updated, the exact-alarm permission changing.
 *
 * Registered for the locked boot as well as the normal one, and the whole app is direct-boot aware, so after a
 * restart the alarms are back before anyone has unlocked the device.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED -> Boot.afterRestart(ctx)
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> Boot.clockChanged(ctx)
            Intent.ACTION_MY_PACKAGE_REPLACED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> Boot.resync(ctx)
            // Sent to registered receivers only on most builds (App registers one too); here in case this one hears it.
            Intent.ACTION_SHUTDOWN -> Stopwatches.checkpoint(ctx)
        }
    }
}

object Boot {
    /**
     * After a restart: settle what came due while the device was off, then schedule everything again.
     *
     * An alarm that came due less than one ring's length ago (the auto-silence time) rings now: the device was
     * off for a moment, and it is still the morning. One further back is reported missed, and a one-time alarm
     * is turned off, since its moment has gone. A ring the restart cut short is reported the same way.
     *
     * Runs twice after most restarts (locked boot, then boot) and the second run finds nothing to do: each
     * alarm's pending time has moved on by then, and a ring the first run started is live, not cut short.
     */
    fun afterRestart(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        val store = Store.get(ctx)
        if (store.ringing.ids.isNotEmpty() && RingService.ringingIds.isEmpty()) {
            for (id in store.ringing.ids) {
                val a = store.alarm(id) ?: continue
                Notifier.missed(ctx, a, store.ringing.since, "The device restarted while it rang")
                if (!a.repeats) store.put(a.copy(enabled = false, snoozedUntil = 0L))
            }
            store.setRinging(Ringing())
        }
        settle(ctx, nowMs)
        // R2: a timer that ran out while the device was off is Expired (in the shade and on its page, never rung); one
        // still to run is rescheduled and marked Restored. A running stopwatch stops at its checkpoint, Interrupted.
        Timers.settle(ctx)
        Stopwatches.settle(ctx)
        Scheduler.syncAll(ctx, nowMs)
        Notifier.timer(ctx, store.timer)
    }

    /**
     * The clock or the zone was set. A running timer keeps counting on the since-boot clock (only its "Ends" moves); an alarm the jump carried the clock
     * past is settled as after a restart (rings if it is only just past, else missed), rather than being skipped
     * without a word when its wake-up is recomputed from the new time.
     */
    fun clockChanged(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        Timers.settle(ctx)
        resync(ctx, nowMs)
    }

    /** Settle anything overdue and schedule everything again. */
    fun resync(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        settle(ctx, nowMs)
        Scheduler.syncAll(ctx, nowMs)
        Notifier.timer(ctx, Store.get(ctx).timer)
    }

    private fun grace(ctx: Context): Long = (Store.get(ctx).settings.silenceMin.takeIf { it > 0 } ?: 10) * 60_000L

    /** Alarms whose wake-up time has passed without being delivered: ring now if only just late, else report them. */
    private fun settle(ctx: Context, nowMs: Long) {
        val store = Store.get(ctx)
        val graceMs = grace(ctx)
        for (a in store.alarms) {
            if (a.id in RingService.ringingIds) continue
            when (Schedule.missedOnBoot(a, nowMs, graceMs)) {
                Schedule.Late.RING -> store.put(a.copy(snoozedUntil = nowMs + 1_500L))
                Schedule.Late.MISSED -> {
                    Notifier.missed(ctx, a, a.pendingAt, "The device was off or its clock moved past it")
                    store.put(if (a.repeats) a.copy(snoozedUntil = 0L) else a.copy(enabled = false, snoozedUntil = 0L))
                }
                Schedule.Late.NONE -> {}
            }
        }
    }
}

/** The buttons on the running timer's notification and on the alarms' notices. */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val TIMER_PAUSE = "com.bookedos.clock.action.TIMER_PAUSE"
        const val TIMER_RESUME = "com.bookedos.clock.action.TIMER_RESUME"
        const val TIMER_CANCEL = "com.bookedos.clock.action.TIMER_CANCEL"
        /** The timer's notice was swiped away (its delete intent). */
        const val TIMER_HIDDEN = "com.bookedos.clock.action.TIMER_HIDDEN"
        const val ALARM_SKIP = "com.bookedos.clock.action.ALARM_SKIP"
        const val ALARM_UNSKIP = "com.bookedos.clock.action.ALARM_UNSKIP"
        const val ALARM_UNSNOOZE = "com.bookedos.clock.action.ALARM_UNSNOOZE"
        const val EXTRA_ID = "id"
        /** The moment the notice was about, so a tap on an out-of-date one changes nothing. */
        const val EXTRA_AT = "at"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, Long.MIN_VALUE)
        val at = intent.getLongExtra(EXTRA_AT, 0L)
        when (intent.action) {
            TIMER_PAUSE -> Timers.pause(ctx)
            TIMER_RESUME -> Timers.resume(ctx)
            TIMER_CANCEL -> Timers.reset(ctx)
            // Also takes down a repost that raced the swipe: a minute update handled just before this would otherwise
            // bring the swiped notice back, frozen. Cancelling it here does not fire the delete intent again.
            TIMER_HIDDEN -> {
                Scheduler.stopTimerNotice(ctx)
                ctx.getSystemService(android.app.NotificationManager::class.java)?.cancel(Notifier.ID_TIMER)
            }
            ALARM_SKIP -> if (id != Long.MIN_VALUE) Notices.skip(ctx, id, at)
            ALARM_UNSKIP -> if (id != Long.MIN_VALUE) Notices.unskip(ctx, id, at)
            ALARM_UNSNOOZE -> if (id != Long.MIN_VALUE) Notices.unsnooze(ctx, id, at)
        }
    }
}
