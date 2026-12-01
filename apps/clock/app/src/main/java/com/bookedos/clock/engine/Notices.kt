// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.engine

import android.content.Context
import com.bookedos.clock.model.Schedule
import com.bookedos.clock.model.Store
import java.time.Instant
import java.time.ZoneId

/**
 * What the buttons on an alarm's notice do (and the Alarms page's Undo). Each checks that the moment the notice was
 * about is still the one coming up, then goes through [Scheduler.save] like any edit, so the ring, the status bar's
 * next alarm and the notice all follow. A tap on a notice that has gone out of date (the alarm was edited, has rung,
 * or its snooze is already ringing) only brings the notice up to date.
 */
object Notices {

    /** Skip the occurrence at [at]: a repeating alarm rings next time instead, a one-time alarm is turned off. */
    fun skip(ctx: Context, id: Long, at: Long, nowMs: Long = System.currentTimeMillis()) {
        val a = Store.get(ctx).alarm(id) ?: return Notifier.cancelNotice(ctx, id)
        val ring = Schedule.nextRing(a, Instant.ofEpochMilli(nowMs), ZoneId.systemDefault())
        if (a.snoozedUntil > nowMs || ring == null || ring.toInstant().toEpochMilli() != at) {
            Scheduler.syncNotice(ctx, a, nowMs); return
        }
        Scheduler.save(ctx, if (a.repeats) a.copy(skipDay = ring.toLocalDate().toEpochDay())
            else a.copy(enabled = false, snoozedUntil = 0L, skipDay = 0L), nowMs)
    }

    /** Ring after all: take back the skip of the occurrence at [at], or (from the Alarms page, [at] null) whatever is skipped. */
    fun unskip(ctx: Context, id: Long, at: Long?, nowMs: Long = System.currentTimeMillis()) {
        val a = Store.get(ctx).alarm(id) ?: return Notifier.cancelNotice(ctx, id)
        val s = Schedule.skipped(a, Instant.ofEpochMilli(nowMs), ZoneId.systemDefault())
        if (s == null || (at != null && s.toInstant().toEpochMilli() != at)) { Scheduler.syncNotice(ctx, a, nowMs); return }
        Scheduler.save(ctx, a.copy(skipDay = 0L), nowMs)
    }

    /**
     * Dismiss on a snoozed alarm's notice: the snooze is called off and the alarm counts as answered, exactly as Stop
     * on the ring screen would have left it (a one-time alarm off, a repeating one on for its next day). Not while its
     * snooze is already ringing: the ring screen answers that.
     */
    fun unsnooze(ctx: Context, id: Long, at: Long, nowMs: Long = System.currentTimeMillis()) {
        val a = Store.get(ctx).alarm(id) ?: return Notifier.cancelNotice(ctx, id)
        if (a.id in RingService.ringingIds || a.snoozedUntil != at || at <= nowMs) { Scheduler.syncNotice(ctx, a, nowMs); return }
        Scheduler.save(ctx, if (a.repeats) a.copy(snoozedUntil = 0L) else a.copy(enabled = false, snoozedUntil = 0L), nowMs)
    }
}
