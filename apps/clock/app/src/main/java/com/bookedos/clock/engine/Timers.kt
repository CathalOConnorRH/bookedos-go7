// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.bookedos.clock.model.Now
import com.bookedos.clock.model.Settled
import com.bookedos.clock.model.StopwatchState
import com.bookedos.clock.model.Store
import com.bookedos.clock.model.TimerState

/** The timer's moves. Each one stores the new state, reschedules the wake-up and updates the shade. */
object Timers {

    fun start(ctx: Context, durationMs: Long, label: String = Store.get(ctx).timer.label, now: Now = Clocks.now(ctx)) {
        if (durationMs <= 0L) return
        apply(ctx, Store.get(ctx).timer.started(durationMs, now, label), now)
    }

    fun pause(ctx: Context, now: Now = Clocks.now(ctx)) {
        val t = settled(ctx, now)
        if (t.running) apply(ctx, t.paused(now), now)
    }

    fun resume(ctx: Context, now: Now = Clocks.now(ctx)) {
        val t = Store.get(ctx).timer
        if (t.paused) apply(ctx, t.resumed(now), now)
    }

    /** A minute more: onto the running countdown, onto what is left when paused, or a fresh minute once it has rung. */
    fun addMinute(ctx: Context, now: Now = Clocks.now(ctx)) = apply(ctx, settled(ctx, now).plusMinute(now), now)

    /** Back to idle, keeping the length so Start runs the same timer again. Also how "Time is up" is acknowledged. */
    fun reset(ctx: Context, now: Now = Clocks.now(ctx)) = apply(ctx, Store.get(ctx).timer.cleared(), now)

    /** It has rung: "Time is up" stays on the Timer page until someone acknowledges it. */
    fun finish(ctx: Context, now: Now = Clocks.now(ctx)) = apply(ctx, Store.get(ctx).timer.finishedNow(now), now)

    fun setDuration(ctx: Context, durationMs: Long) {
        val t = Store.get(ctx).timer
        if (t.idle) Store.get(ctx).setTimer(t.copy(durationMs = durationMs))
    }

    fun setLabel(ctx: Context, label: String) = Store.get(ctx).let { it.setTimer(it.timer.copy(label = label)) }

    /**
     * The stored timer against the clocks now (R2), stored if it changed: after a restart, a clock or zone change, and
     * whenever the app or its ring service starts. An expired one is reported in the shade ("Timer ended"), never rung.
     */
    fun settle(ctx: Context, now: Now = Clocks.now(ctx)): Settled {
        val (t, what) = Store.get(ctx).timer.settle(now)
        when (what) {
            Settled.NONE -> {}
            Settled.EXPIRED -> { apply(ctx, t, now); Notifier.missedTimer(ctx, t.finishedAt) }
            else -> apply(ctx, t, now)
        }
        return what
    }

    private fun settled(ctx: Context, now: Now): TimerState { settle(ctx, now); return Store.get(ctx).timer }

    private fun apply(ctx: Context, t: TimerState, now: Now) {
        Store.get(ctx).setTimer(t)
        Scheduler.syncTimer(ctx, now)
        Notifier.timer(ctx, t, now.wall)
    }
}

/**
 * The stopwatch's moves, and its checkpoint (R2): the reading written down at the start, at each lap, every minute while
 * it runs (a non-waking alarm, so a sleeping device is not woken for it), when the app goes to the background and when
 * the device shuts down. After a restart the stopwatch stops there, marked interrupted.
 */
object Stopwatches {

    const val ACTION_CHECKPOINT = "com.bookedos.clock.action.STOPWATCH_CHECKPOINT"
    const val CHECKPOINT_MS = 60_000L

    private fun store(ctx: Context) = Store.get(ctx)

    fun start(ctx: Context, now: Now = Clocks.now(ctx)) = apply(ctx, StopwatchState().started(now), now)
    fun pause(ctx: Context, now: Now = Clocks.now(ctx)) = apply(ctx, store(ctx).stopwatch.paused(now), now)
    fun resume(ctx: Context, now: Now = Clocks.now(ctx)) = apply(ctx, store(ctx).stopwatch.resumed(now), now)
    fun lap(ctx: Context, now: Now = Clocks.now(ctx)) = apply(ctx, store(ctx).stopwatch.lapped(now), now)
    fun reset(ctx: Context, now: Now = Clocks.now(ctx)) = apply(ctx, StopwatchState(), now)

    /** Write the running reading down now. Nothing when it is not running. */
    fun checkpoint(ctx: Context, now: Now = Clocks.now(ctx)) {
        val s = store(ctx).stopwatch
        if (!s.running) return syncCheckpoint(ctx, s, now)
        if (!s.sameBoot(now)) { settle(ctx, now); return }
        apply(ctx, s.checkpointed(now), now)
    }

    /** A run from before a restart stops at its checkpoint, marked interrupted. */
    fun settle(ctx: Context, now: Now = Clocks.now(ctx)): Settled {
        val (s, what) = store(ctx).stopwatch.settle(now)
        if (what != Settled.NONE) apply(ctx, s, now)
        return what
    }

    private fun apply(ctx: Context, s: StopwatchState, now: Now) {
        if (s != store(ctx).stopwatch) store(ctx).setStopwatch(s)
        syncCheckpoint(ctx, s, now)
    }

    private fun pi(ctx: Context): PendingIntent = PendingIntent.getBroadcast(ctx, 0,
        Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_CHECKPOINT).setData(Uri.parse("clock://stopwatch")),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The next minute's checkpoint while it runs, on the since-boot clock and non-waking; none while it is stopped. */
    private fun syncCheckpoint(ctx: Context, s: StopwatchState, now: Now) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = pi(ctx)
        if (!s.running) { am.cancel(pi); return }
        val at = now.elapsed + CHECKPOINT_MS
        if (Scheduler.canExact(ctx)) am.setExact(AlarmManager.ELAPSED_REALTIME, at, pi) else am.set(AlarmManager.ELAPSED_REALTIME, at, pi)
    }
}
