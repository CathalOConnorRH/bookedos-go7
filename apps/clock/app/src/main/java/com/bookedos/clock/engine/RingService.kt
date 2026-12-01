// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.engine

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.bookedos.clock.model.Ringing
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.Format
import com.bookedos.clock.ui.RingActivity

/**
 * The ringing: sound, the ring screen, and the notification that carries it, for as long as an alarm or the timer
 * is going off.
 *
 * A foreground service, because the sound has to outlive the ring screen: the screen can be covered, the panel
 * can sleep, and the lock screen can come back over it, and none of that may stop an alarm. Everything that
 * ends a ring (Stop, Snooze, +1 min, the auto-silence) comes back here as an intent, from the ring screen or
 * from the notification's buttons alike.
 *
 * More than one thing can ring at once (two alarms set for 7:00, or the timer running out during an alarm).
 * They ring together as one: one sound, one screen showing the newest, and Stop or Snooze answers all of them.
 *
 * Sound first, bookkeeping after: a ring starts its sound and its screen before it writes anything, so a full disk
 * or any other write failure can never cost the alarm. And it is sticky: if the process dies mid-ring the system
 * starts the service again, and it picks the ring up from the store (or reports it missed once the ring's time
 * is over), rather than leaving a one-time alarm to ring again the next day.
 */
class RingService : Service() {

    companion object {
        const val ACTION_RING = "com.bookedos.clock.action.RING"
        const val ACTION_SNOOZE = "com.bookedos.clock.action.SNOOZE"
        const val ACTION_DISMISS = "com.bookedos.clock.action.DISMISS"
        const val ACTION_ADD_MINUTE = "com.bookedos.clock.action.ADD_MINUTE"
        /** Stop the timer's ring only, leaving any alarm ringing (AlarmClock.ACTION_DISMISS_TIMER). */
        const val ACTION_STOP_TIMER = "com.bookedos.clock.action.STOP_TIMER"
        const val EXTRA_ID = "id"

        /** What is ringing, newest last. Empty when nothing is. */
        @Volatile var ringingIds: List<Long> = emptyList(); private set

        private val listeners = mutableSetOf<() -> Unit>()
        /** The ring screen listens: it redraws on a change and closes when [ringingIds] is empty. Main thread. */
        fun listen(l: () -> Unit) { synchronized(listeners) { listeners += l } }
        fun unlisten(l: () -> Unit) { synchronized(listeners) { listeners -= l } }

        private var startLock: PowerManager.WakeLock? = null

        /**
         * Keep the CPU up from the alarm's broadcast until the service is ringing. AlarmManager holds the device
         * awake only until onReceive returns, and the service starts after that.
         */
        fun holdAwake(ctx: Context) = synchronized(this) {
            if (startLock == null) startLock = ctx.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BookedClock:start")?.apply { setReferenceCounted(false) }
            startLock?.acquire(30_000L)
        }

        private fun letGo() = synchronized(this) { startLock?.let { if (it.isHeld) it.release() } }

        fun send(ctx: Context, action: String) { ctx.startService(Intent(ctx, RingService::class.java).setAction(action)) }

        /** For the tests, which run many services in one process. */
        internal fun forgetForTest() { ringingIds = emptyList(); synchronized(listeners) { listeners.clear() } }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var player: AlarmPlayer
    private var lock: PowerManager.WakeLock? = null
    private var foreground = false
    private var lastStartId = 0

    override fun onCreate() { super.onCreate(); player = AlarmPlayer(this) }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_RING -> ring(intent.getLongExtra(EXTRA_ID, 0L))
            ACTION_SNOOZE -> snooze()
            ACTION_DISMISS -> dismiss()
            ACTION_ADD_MINUTE -> addMinute()
            ACTION_STOP_TIMER -> stopTimer()
            null -> recover()                      // restarted by the system after the process died
            else -> if (ringingIds.isEmpty()) stop()
        }
        return START_STICKY
    }

    // ------------------------------------------------------------------ ringing

    private fun ring(id: Long) {
        val store = Store.get(this)
        val now = System.currentTimeMillis()
        // Decide before touching anything: is this wake-up still wanted?
        val alarm = if (id == Ringing.TIMER_ID) null else store.alarm(id)
        // The timer by the since-boot clock it was scheduled on (R2), so a wall-clock change cannot make it look early.
        val live = if (id == Ringing.TIMER_ID) store.timer.let { it.running && it.left(Clocks.now(this)) <= 2_000L }
            else alarm != null && (alarm.enabled || alarm.snoozedUntil > 0L) && alarm.pendingAt <= now + 60_000L
        if (!live) {
            // Started with startForegroundService, so it must reach the foreground even to stop at once. A plain
            // notice without the full-screen intent: a stale wake-up must not light the panel for nothing.
            if (!foreground) {
                startForeground(Notifier.ID_RING, Notifier.quiet(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
                foreground = true
            }
            letGo(); if (ringingIds.isEmpty()) stop() else refresh(); return
        }

        ringingIds = ringingIds.filter { it != id } + id
        startRinging(now)

        // Then the bookkeeping. A spent snooze is cleared and the next ring scheduled straight away, so an alarm that
        // is never answered still rings next time; a one-time alarm is turned off when this ring ends (until then it
        // is scheduled for tomorrow, which Stop cancels). The timer is finished: "Time is up" on its page until Stop here
        // or Done there acknowledges it (R2), so a ring nobody saw is still on the page afterwards.
        if (alarm != null) Scheduler.save(this, alarm.copy(snoozedUntil = 0L)) else Timers.finish(this)
        // The ring's time runs from its newest alarm, so one that joins a ring already going still gets its full time.
        store.setRinging(Ringing(ringingIds, now))
        armSilence(now)
        letGo()
    }

    /** Sound, notification and screen for what is in [ringingIds]. Writes nothing. */
    private fun startRinging(now: Long) {
        val store = Store.get(this)
        goForeground(now)
        if (!player.playing) {
            val sound = ringingIds.asReversed().firstNotNullOfOrNull { store.alarm(it)?.sound } ?: store.settings.defaultSound
            player.start(sound, store.settings.gradual)
        }
        hold()
        refresh()
        showScreen()
    }

    /**
     * The process died mid-ring and the system has started the service again: pick the ring up if its time is not
     * over, else report it missed exactly as the auto-silence would have.
     */
    private fun recover() {
        if (ringingIds.isNotEmpty()) return
        val store = Store.get(this)
        val r = store.ringing
        val ids = r.ids.filter { it == Ringing.TIMER_ID || store.alarm(it) != null }
        if (ids.isEmpty()) { if (r.ids.isNotEmpty()) store.setRinging(Ringing()); stop(); return }
        val now = System.currentTimeMillis()
        val limitMs = store.settings.silenceMin * 60_000L
        ringingIds = ids
        if (limitMs > 0L && now - r.since >= limitMs) { giveUp(); return }
        try { startRinging(now) } catch (_: Exception) { giveUp(); return }
        armSilence(r.since)
    }

    private fun goForeground(now: Long) {
        val n = notification(now)
        if (!foreground) {
            try { startForeground(Notifier.ID_RING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED) }
            catch (_: Exception) { startForeground(Notifier.ID_RING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) }
            foreground = true
        } else getSystemService(android.app.NotificationManager::class.java)?.notify(Notifier.ID_RING, n)
    }

    private fun anyAlarm(): Boolean = ringingIds.any { it != Ringing.TIMER_ID }

    private fun notification(now: Long): android.app.Notification {
        val store = Store.get(this)
        val newest = ringingIds.lastOrNull()
        val timer = newest == Ringing.TIMER_ID
        val a = newest?.let { store.alarm(it) }
        val title = when {
            timer -> "Time is up"
            a != null -> a.label.ifEmpty { "Alarm" }
            else -> "Alarm"
        }
        val text = when {
            timer -> store.timer.label.ifEmpty { Format.duration(store.timer.durationMs) + " timer" }
            a != null -> Format.time(this, a.hour, a.minute)
            else -> Format.time(this, now)
        }
        return Notifier.ringing(this, title, text, timer, anyAlarm(), store.settings.snoozeMin)
    }

    /** The notification and the ring screen follow what is ringing. */
    private fun refresh() {
        if (foreground) goForeground(System.currentTimeMillis())
        val ls = synchronized(listeners) { listeners.toList() }
        main.post { ls.forEach { it() } }
    }

    /**
     * Straight to the ring screen. A privileged app may start an activity from the background
     * (START_ACTIVITIES_FROM_BACKGROUND), which is what makes the screen come up while someone is using the device,
     * where a full-screen intent only shows as a banner. If the start is refused, the notification's
     * full-screen intent still brings the screen up over the lock screen and a sleeping panel.
     */
    private fun showScreen() {
        try {
            startActivity(Intent(this, RingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION))
        } catch (_: Exception) {}
    }

    private fun hold() {
        if (lock == null) lock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BookedClock:ring")?.apply { setReferenceCounted(false) }
        val minutes = Store.get(this).settings.silenceMin.takeIf { it > 0 } ?: 60
        lock?.acquire((minutes + 1) * 60_000L)
    }

    // ------------------------------------------------------------------ ending

    /** The auto-silence: an alarm left ringing stops after the set time and is reported missed. */
    private val silence = Runnable { giveUp() }

    /** Counted from when this ring began, so a ring picked up after a crash does not start its time over. */
    private fun armSilence(sinceMs: Long) {
        main.removeCallbacks(silence)
        val minutes = Store.get(this).settings.silenceMin
        if (minutes > 0) main.postDelayed(silence, (minutes * 60_000L - (System.currentTimeMillis() - sinceMs)).coerceAtLeast(0L))
    }

    private fun giveUp() {
        val store = Store.get(this)
        for (id in ringingIds) {
            if (id == Ringing.TIMER_ID) continue
            val a = store.alarm(id) ?: continue
            Notifier.missed(this, a, store.ringing.since.takeIf { it > 0L } ?: System.currentTimeMillis(),
                "Rang for ${store.settings.silenceMin} min with no answer")
            if (!a.repeats) Scheduler.save(this, a.copy(enabled = false, snoozedUntil = 0L))
        }
        stop()
    }

    private fun snooze() {
        val store = Store.get(this)
        val until = System.currentTimeMillis() + store.settings.snoozeMin * 60_000L
        for (id in ringingIds) {
            if (id == Ringing.TIMER_ID) continue
            store.alarm(id)?.let { Scheduler.save(this, it.copy(snoozedUntil = until)) }
        }
        stop()
    }

    private fun dismiss() {
        val store = Store.get(this)
        if (Ringing.TIMER_ID in ringingIds && store.timer.finished) Timers.reset(this)   // Stop acknowledges "Time is up"
        for (id in ringingIds) {
            if (id == Ringing.TIMER_ID) continue
            val a = store.alarm(id) ?: continue
            Scheduler.save(this, if (a.repeats) a.copy(snoozedUntil = 0L) else a.copy(enabled = false, snoozedUntil = 0L))
        }
        stop()
    }

    /** "+1 min" on a timer that has run out: a fresh minute, and the ring stops unless an alarm is ringing too. */
    private fun addMinute() {
        if (Ringing.TIMER_ID !in ringingIds) { if (ringingIds.isEmpty()) stop(); return }
        Timers.addMinute(this)
        dropTimer()
    }

    /** The timer's ring alone stops; an alarm ringing with it keeps ringing. */
    private fun stopTimer() {
        if (Ringing.TIMER_ID !in ringingIds) { if (ringingIds.isEmpty()) stop(); return }
        if (Store.get(this).timer.finished) Timers.reset(this)
        dropTimer()
    }

    private fun dropTimer() {
        ringingIds = ringingIds - Ringing.TIMER_ID
        if (ringingIds.isEmpty()) stop()
        else { Store.get(this).setRinging(Store.get(this).ringing.copy(ids = ringingIds)); refresh() }
    }

    private fun stop() {
        main.removeCallbacks(silence)
        player.stop()
        ringingIds = emptyList()
        Store.get(this).let { if (it.ringing.ids.isNotEmpty()) it.setRinging(Ringing()) }
        if (foreground) { stopForeground(STOP_FOREGROUND_REMOVE); foreground = false }
        lock?.let { if (it.isHeld) it.release() }
        refresh()
        // Only if no later start is waiting: an alarm that fires as another is stopped must not be torn down with it.
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        main.removeCallbacks(silence)
        player.stop()
        lock?.let { if (it.isHeld) it.release() }
        if (ringingIds.isNotEmpty()) {
            // The sound has stopped with the service; the store still holds the ring for recover() on a restart.
            ringingIds = emptyList()
            val ls = synchronized(listeners) { listeners.toList() }
            main.post { ls.forEach { it() } }
        }
        super.onDestroy()
    }
}
