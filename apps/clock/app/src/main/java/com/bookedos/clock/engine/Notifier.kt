// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.bookedos.clock.R
import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Schedule
import com.bookedos.clock.model.TimerState
import com.bookedos.clock.ui.Format
import com.bookedos.clock.ui.MainActivity
import com.bookedos.clock.ui.RingActivity

/**
 * The app's notifications: the one that rings (with the ring screen as its full-screen intent), a missed
 * alarm, a running timer, and each alarm's notice before it rings or while it is snoozed. The ringing channel
 * is silent itself; the sound is the ring service's, on the alarm stream, so it follows the alarm volume and
 * not the notification volume. Every other channel is silent too, and none of them pops up a banner.
 */
object Notifier {

    const val CH_RING = "ringing"
    const val CH_MISSED = "missed"
    /**
     * The running timer. At the default importance, not low as it first was: this build hides the status bar icons
     * of low (silent) notifications, and the timer is meant to be seen there (2026-09-23). A channel's
     * importance cannot be raised once made, so it is a new channel and the old one ([OLD_CH_TIMER]) is deleted.
     */
    const val CH_TIMER = "timer_running"
    const val CH_UPCOMING = "upcoming"
    /** The moment a stale wake-up spends in the foreground before it stops. Low: no icon, nothing to see. */
    const val CH_SERVICE = "service"
    /** The first timer channel, at low importance. Never to be made again: making a deleted id brings the old one back, low. */
    private const val OLD_CH_TIMER = "timer"

    const val ID_RING = 1
    const val ID_TIMER = 2
    private const val ID_MISSED = 1000
    /** The alarm notices' tag; with the alarm's id as the notification id, apart from every untagged one above. */
    const val TAG_NOTICE = "notice"

    /**
     * Notification.EXTRA_REQUEST_PROMOTED_ONGOING, the ask for a status bar chip ("Live updates"). It is in Android 16
     * QPR2 (36.1), later than the SDK this is built against, so it is set by name, as the platform's own builder does.
     */
    private const val EXTRA_REQUEST_PROMOTED = "android.requestPromotedOngoing"

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CH_RING, "Ringing alarms and timers", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shows the alarm screen when an alarm or timer goes off"
            setSound(null, null); enableVibration(false); setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        nm.createNotificationChannel(NotificationChannel(CH_MISSED, "Missed alarms", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "An alarm that rang with no answer, or came due while the device was off"
            setSound(null, null); enableVibration(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_TIMER, "Running timer", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "The time left while a timer runs, in the status bar and the notifications"
            setSound(null, null); enableVibration(false); setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_UPCOMING, "Upcoming and snoozed alarms", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "An alarm that rings soon, with Skip, and a snoozed alarm, with Dismiss"
            setSound(null, null); enableVibration(false); setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "Alarm checks", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown for a moment while an alarm that is no longer due is checked and let go"
            setSound(null, null); enableVibration(false); setShowBadge(false)
        })
        try { nm.deleteNotificationChannel(OLD_CH_TIMER) } catch (_: Exception) {}
    }

    private fun open(ctx: Context, tab: Int, req: Int): PendingIntent = PendingIntent.getActivity(ctx, 100 + req,
        Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun service(ctx: Context, action: String, req: Int): PendingIntent = PendingIntent.getService(ctx, 200 + req,
        Intent(ctx, RingService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun receiver(ctx: Context, action: String, req: Int): PendingIntent = PendingIntent.getBroadcast(ctx, 300 + req,
        Intent(ctx, ActionReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The ringing notification. Its full-screen intent is the ring screen: shown straight away over the lock screen or a sleeping panel. */
    fun ringing(ctx: Context, title: String, text: String, timer: Boolean, anyAlarm: Boolean, snoozeMin: Int): Notification {
        val screen = PendingIntent.getActivity(ctx, 2, Intent(ctx, RingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(ctx, CH_RING)
            .setSmallIcon(if (timer) R.drawable.ic_stat_timer else R.drawable.ic_stat_alarm)
            .setContentTitle(title).setContentText(text)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true).setAutoCancel(false).setShowWhen(false)
            .setFullScreenIntent(screen, true).setContentIntent(screen)
        // Snooze whenever an alarm is ringing, even if the timer ran out after it: an alarm is never stopped for want of the button.
        if (anyAlarm) b.addAction(Notification.Action.Builder(null, "Snooze $snoozeMin min", service(ctx, RingService.ACTION_SNOOZE, 2)).build())
        else b.addAction(Notification.Action.Builder(null, "+1 min", service(ctx, RingService.ACTION_ADD_MINUTE, 1)).build())
        b.addAction(Notification.Action.Builder(null, "Stop", service(ctx, RingService.ACTION_DISMISS, 3)).build())
        return b.build()
    }

    /** A notice with no full-screen intent, for the moment a stale wake-up spends in the foreground before it stops. */
    fun quiet(ctx: Context): Notification = Notification.Builder(ctx, CH_SERVICE)
        .setSmallIcon(R.drawable.ic_stat_alarm).setContentTitle("Checking alarms").setOngoing(true).build()

    fun missed(ctx: Context, a: Alarm, at: Long, why: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val time = Format.time(ctx, at)
        nm.notify(ID_MISSED + a.id.toInt(), Notification.Builder(ctx, CH_MISSED)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("Missed alarm, $time")
            .setContentText(listOf(a.label, why).filter { it.isNotEmpty() }.joinToString(" · "))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setWhen(at).setShowWhen(true).setAutoCancel(true)
            .setContentIntent(open(ctx, MainActivity.TAB_ALARMS, a.id.toInt() and 0xFF))
            .build())
    }

    fun missedTimer(ctx: Context, at: Long) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.notify(ID_MISSED, Notification.Builder(ctx, CH_MISSED)
            .setSmallIcon(R.drawable.ic_stat_timer)
            .setContentTitle("Timer ended, ${Format.time(ctx, at)}")
            .setContentText("It ran out while the device was off")
            .setWhen(at).setShowWhen(true).setAutoCancel(true)
            .setContentIntent(open(ctx, MainActivity.TAB_TIMER, 90))
            .build())
    }

    // ------------------------------------------------------------------ the timer

    /**
     * The running or paused timer, or nothing when it is idle: in the status bar as a chip, and in the shade.
     *
     * The chip is the platform's promoted notification, asked for here and shown by SystemUI next to the clock.
     * Running, it says under how many minutes are left, "<4m" with 3:22 to go ([Format.chip]), reposted as the minute
     * changes by a non-waking alarm ([Scheduler.syncTimerNotice]). Not SystemUI's per-second countdown: tried, and on
     * this panel the daemon repainted the chip's last digit in full mode about every 3.4 s, a flash in whatever app was
     * in front. A bare "4m" read as four minutes, hence the "<" (2026-09-23). Its text is always set while it
     * runs, or the chip falls back to that ticking countdown. Paused, it shows the exact time left, "Paused 03:18", in
     * SystemUI's format. SystemUI hides the chip while this app is in front, where its page shows the countdown. If
     * promotion is refused (the person turned "Live updates" off for the clock) the same notification still puts the
     * timer icon in the status bar, from its channel.
     *
     * The shade keeps the exact countdown (a chronometer), which only ticks while the shade is open to look at it.
     */
    fun timer(ctx: Context, t: TimerState, nowMs: Long = System.currentTimeMillis()) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (!t.active) { nm.cancel(ID_TIMER); return }
        val b = Notification.Builder(ctx, CH_TIMER)
            .setSmallIcon(R.drawable.ic_stat_timer)
            .setContentTitle(t.label.ifEmpty { "Timer" })
            .setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(open(ctx, MainActivity.TAB_TIMER, 91))
            .setDeleteIntent(receiver(ctx, ActionReceiver.TIMER_HIDDEN, 4))
        val chip: String
        if (t.running) {
            chip = Format.chip(t.minutesLeft(nowMs))
            b.setUsesChronometer(true).setChronometerCountDown(true).setWhen(t.endAt).setShowWhen(true)
                .setContentText("Ends at ${Format.time(ctx, t.endAt)}")
                .addAction(Notification.Action.Builder(null, "Pause", receiver(ctx, ActionReceiver.TIMER_PAUSE, 1)).build())
        } else {
            chip = "Paused " + Format.elapsed(t.remainingMs)
            b.setShowWhen(false).setContentText("Paused, ${Format.duration(t.remainingMs)} left")
                .addAction(Notification.Action.Builder(null, "Resume", receiver(ctx, ActionReceiver.TIMER_RESUME, 2)).build())
        }
        b.addAction(Notification.Action.Builder(null, "Cancel", receiver(ctx, ActionReceiver.TIMER_CANCEL, 3)).build())
        // Only where the chip's own text can be set: promoted without it, a running timer's chip would count the seconds.
        if (Build.VERSION.SDK_INT >= 36) {
            b.setShortCriticalText(chip)
            b.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED, true) })
        }
        nm.notify(ID_TIMER, b.build())
    }

    // ------------------------------------------------------------------ an alarm's notice

    /**
     * [a]'s notice as [Schedule.notice] planned it, or none: "Alarm at 7:00 AM" with Skip, "Skipped" with Undo, or
     * "Snoozed until 7:10 AM" with Dismiss. Each takes itself down at the moment it is about, even if nothing here
     * runs then. Every button carries that moment, so a tap on one that has gone out of date changes nothing.
     */
    fun notice(ctx: Context, a: Alarm, show: Schedule.Notice?, nowMs: Long = System.currentTimeMillis()) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val id = a.id.toInt()
        if (show == null) { nm.cancel(TAG_NOTICE, id); return }
        val b = Notification.Builder(ctx, CH_UPCOMING)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setOnlyAlertOnce(true)
            .setContentIntent(open(ctx, MainActivity.TAB_ALARMS, 92))
        when (show) {
            is Schedule.Notice.Upcoming -> {
                b.setContentTitle("Alarm at ${Format.time(ctx, show.ringAt)}")
                    // "in 45 min" in the header, from the ring time; no ticking chronometer
                    .setWhen(show.ringAt).setShowWhen(true)
                    .setTimeoutAfter((show.ringAt - nowMs).coerceAtLeast(1L))
                    .addAction(action(ctx, if (a.repeats) "Skip this one" else "Turn off", ActionReceiver.ALARM_SKIP, a.id, show.ringAt))
                if (a.label.isNotEmpty()) b.setContentText(a.label)
            }
            is Schedule.Notice.Skipped -> {
                b.setContentTitle("Skipped: alarm at ${Format.time(ctx, show.skippedAt)}")
                    .setContentText(listOf("Next: ${Format.dayAndTime(ctx, show.nextAt, nowMs)}", a.label).filter { it.isNotEmpty() }.joinToString(" · "))
                    .setShowWhen(false)
                    .setTimeoutAfter((show.skippedAt - nowMs).coerceAtLeast(1L))
                    .addAction(action(ctx, "Undo", ActionReceiver.ALARM_UNSKIP, a.id, show.skippedAt))
            }
            is Schedule.Notice.Snoozed -> {
                b.setContentTitle("Snoozed until ${Format.time(ctx, show.until)}")
                    .setWhen(show.until).setShowWhen(true)
                    // kept through "Clear all", as the snooze itself is: Dismiss is how it goes
                    .setOngoing(true)
                    .setTimeoutAfter((show.until - nowMs).coerceAtLeast(1L))
                    .addAction(action(ctx, "Dismiss", ActionReceiver.ALARM_UNSNOOZE, a.id, show.until))
                if (a.label.isNotEmpty()) b.setContentText(a.label)
            }
        }
        nm.notify(TAG_NOTICE, id, b.build())
    }

    fun cancelNotice(ctx: Context, id: Long) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(TAG_NOTICE, id.toInt())
    }

    /**
     * A notice's button: [what] to alarm [id], about the moment [at]. Both are in the data URI, so each alarm's buttons
     * and each version of one are their own PendingIntent: an update never rewrites the moment an older button carries.
     */
    private fun action(ctx: Context, label: String, what: String, id: Long, at: Long): Notification.Action =
        Notification.Action.Builder(null, label, PendingIntent.getBroadcast(ctx, 0,
            Intent(ctx, ActionReceiver::class.java).setAction(what).setData(Uri.parse("clock://notice/$id/$at"))
                .putExtra(ActionReceiver.EXTRA_ID, id).putExtra(ActionReceiver.EXTRA_AT, at),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
}
