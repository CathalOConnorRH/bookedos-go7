// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Now
import com.bookedos.clock.model.Ringing
import com.bookedos.clock.model.Schedule
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.MainActivity
import java.time.Instant
import java.time.ZoneId

/**
 * Hands the store's alarms and timer to AlarmManager, one wake-up each.
 *
 * Alarms go in with setAlarmClock, the one kind of alarm the system never defers or batches: it wakes the
 * device from its deepest idle, puts the alarm icon in the status bar, and gives the lock screen its
 * "next alarm" line. The timer goes in as an exact wake-up instead, so a running timer does not show as
 * an alarm.
 *
 * Every call recomputes from the store, so calling it twice is harmless; the boot, time and zone
 * receivers call [syncAll] and nothing else needs to remember what was scheduled.
 *
 * Two more that never wake the device: each alarm's notice ([syncNotice]), set for when its upcoming notice is due in
 * the shade, and the running timer's chip ([syncTimerNotice]), set for each minute its time left drops. Both go in as
 * RTC, not RTC_WAKEUP: a notice on a sleeping panel helps nobody, and a held one is delivered the moment it wakes.
 */
object Scheduler {

    const val ACTION_FIRE = "com.bookedos.clock.action.FIRE"
    const val ACTION_NOTICE = "com.bookedos.clock.action.NOTICE"
    const val ACTION_TIMER_NOTICE = "com.bookedos.clock.action.TIMER_NOTICE"
    const val EXTRA_ID = "id"

    private fun am(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)

    /** The broadcast for one alarm, or for the timer. The data URI keeps each alarm's PendingIntent distinct. */
    fun firePi(ctx: Context, id: Long): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_FIRE)
            .setData(Uri.parse(if (id == Ringing.TIMER_ID) "clock://timer" else "clock://alarm/$id"))
            .putExtra(EXTRA_ID, id)
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * The look-again for one alarm's notice. Its action and data both differ from [firePi]'s, so the two never replace
     * or cancel each other.
     */
    fun noticePi(ctx: Context, id: Long): PendingIntent = PendingIntent.getBroadcast(ctx, 0,
        Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_NOTICE)
            .setData(Uri.parse("clock://notice/$id")).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun timerNoticePi(ctx: Context): PendingIntent = PendingIntent.getBroadcast(ctx, 0,
        Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_TIMER_NOTICE).setData(Uri.parse("clock://timer-notice")),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Where the status bar's alarm icon and the lock screen's next-alarm line take you. */
    private fun showPi(ctx: Context): PendingIntent = PendingIntent.getActivity(ctx, 1,
        Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_ALARMS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun canExact(ctx: Context): Boolean = try { am(ctx).canScheduleExactAlarms() } catch (_: Exception) { false }

    /**
     * Schedule or cancel [a] to match its state, and its notice with it, returning it with [Alarm.pendingAt] set to what
     * was scheduled and a spent skip dropped. Not stored.
     */
    fun sync(ctx: Context, a0: Alarm, nowMs: Long = System.currentTimeMillis()): Alarm {
        val now = Instant.ofEpochMilli(nowMs); val zone = ZoneId.systemDefault()
        val a = a0.copy(skipDay = Schedule.liveSkip(a0, now, zone))
        val pi = firePi(ctx, a.id)
        val at = Schedule.trigger(a, now, zone)?.toEpochMilli()
        if (at == null) am(ctx).cancel(pi)
        else if (canExact(ctx)) am(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(at, showPi(ctx)), pi)
        else am(ctx).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)   // never expected: USE_EXACT_ALARM is granted at install
        return a.copy(pendingAt = at ?: 0L).also { syncNotice(ctx, it, nowMs) }
    }

    /** Store [a] and schedule it. The one call every edit goes through. */
    fun save(ctx: Context, a: Alarm, nowMs: Long = System.currentTimeMillis()) = Store.get(ctx).put(sync(ctx, a, nowMs))

    /** Unschedule and forget [id], and take its notice down. */
    fun delete(ctx: Context, id: Long) {
        am(ctx).cancel(firePi(ctx, id))
        am(ctx).cancel(noticePi(ctx, id))
        Notifier.cancelNotice(ctx, id)
        Store.get(ctx).remove(id)
    }

    /**
     * [a]'s notice in the shade as it should be now, and a look-again for when it next changes (its lead time before
     * the next ring). Posts, replaces or takes down; remembers nothing.
     */
    fun syncNotice(ctx: Context, a: Alarm, nowMs: Long = System.currentTimeMillis()) {
        val lead = Store.get(ctx).settings.upcomingMin * 60_000L
        val plan = Schedule.notice(a, nowMs, ZoneId.systemDefault(), lead)
        val pi = noticePi(ctx, a.id)
        val again = plan.lookAgainAt
        when {
            again == null -> am(ctx).cancel(pi)
            canExact(ctx) -> am(ctx).setExact(AlarmManager.RTC, again, pi)
            else -> am(ctx).set(AlarmManager.RTC, again, pi)
        }
        Notifier.notice(ctx, a, plan.show, nowMs)
    }

    /** Every alarm's notice again, after the lead time was changed. Writes nothing to the store. */
    fun syncNotices(ctx: Context, nowMs: Long = System.currentTimeMillis()) =
        Store.get(ctx).alarms.forEach { syncNotice(ctx, it, nowMs) }

    /**
     * The running timer's wake-up, on the since-boot clock (R2: within a boot every interval is elapsedRealtime), so
     * setting the wall clock cannot move it. A timer from another boot not yet settled goes by its wall deadline.
     */
    fun syncTimer(ctx: Context, now: Now = Clocks.now(ctx)) {
        val t = Store.get(ctx).timer
        val pi = firePi(ctx, Ringing.TIMER_ID)
        val (type, at) = if (t.sameBoot(now)) AlarmManager.ELAPSED_REALTIME_WAKEUP to t.endElapsed else AlarmManager.RTC_WAKEUP to t.endAt
        if (!t.running) am(ctx).cancel(pi)
        else if (canExact(ctx)) am(ctx).setExactAndAllowWhileIdle(type, at, pi)
        else am(ctx).setAndAllowWhileIdle(type, at, pi)
        syncTimerNotice(ctx, now.wall)
    }

    /** The next minute the running timer's chip changes ("<13m" to "<12m"), as a non-waking alarm; none when there is no next. */
    fun syncTimerNotice(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        val pi = timerNoticePi(ctx)
        val at = Store.get(ctx).timer.nextMinute(nowMs)
        when {
            at == null -> am(ctx).cancel(pi)
            canExact(ctx) -> am(ctx).setExact(AlarmManager.RTC, at, pi)
            else -> am(ctx).set(AlarmManager.RTC, at, pi)
        }
    }

    /** The timer's notice was swiped away: no more minute updates bring it back until the timer is next changed. */
    fun stopTimerNotice(ctx: Context) = am(ctx).cancel(timerNoticePi(ctx))

    /** Everything again, from the store: after a restart, a clock or zone change, or an update of the app. */
    fun syncAll(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        val s = Store.get(ctx)
        for (a in s.alarms) s.put(sync(ctx, a, nowMs))
        syncTimer(ctx)
    }

    /** Ring [id] a second from now, through the same path as any alarm: for one that came due while the device was off. */
    fun fireSoon(ctx: Context, id: Long) {
        val at = System.currentTimeMillis() + 1_000L
        if (canExact(ctx)) am(ctx).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, firePi(ctx, id))
        else am(ctx).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, firePi(ctx, id))
    }

    /** The alarm that rings next and when, for the headline on the Alarms and Clock pages. */
    fun next(store: Store, nowMs: Long = System.currentTimeMillis()): Pair<Alarm, Long>? {
        val now = Instant.ofEpochMilli(nowMs); val zone = ZoneId.systemDefault()
        return store.alarms.mapNotNull { a -> Schedule.trigger(a, now, zone)?.let { a to it.toEpochMilli() } }.minByOrNull { it.second }
    }
}
