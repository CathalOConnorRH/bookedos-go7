// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.AlarmClock
import com.bookedos.clock.engine.RingService
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.engine.Timers
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.Ringing
import com.bookedos.clock.model.Store

/**
 * The platform's clock intents (android.provider.AlarmClock), so the system and other apps reach this clock the
 * way they would reach any: set an alarm or a timer, show them, snooze or stop what is ringing. No window of its
 * own; it acts and hands over to the main screen, or just finishes when asked to skip the UI.
 *
 * One extra of ours, [EXTRA_ENABLED]: SET_ALARM normally turns the new alarm on, and false sets it up switched off,
 * which is how alarms are carried across from another clock without ringing on a day nobody asked for.
 */
class ApiActivity : Activity() {

    companion object { const val EXTRA_ENABLED = "com.bookedos.clock.extra.ENABLED" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        val skip = i.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false)
        // Everything that changes something arrives through the .HandleSetAlarm alias, which requires SET_ALARM. The
        // activity itself is exported for the show intents only, so an explicit launch of it cannot skip that check.
        val guarded = i.component?.className?.endsWith(".HandleSetAlarm") == true
        if (!guarded && i.action !in setOf(AlarmClock.ACTION_SHOW_ALARMS, AlarmClock.ACTION_SHOW_TIMERS)) {
            finish(); return
        }
        when (i.action) {
            AlarmClock.ACTION_SET_ALARM -> {
                if (!i.hasExtra(AlarmClock.EXTRA_HOUR)) open(MainActivity.TAB_ALARMS, newAlarm = true)
                else { setAlarm(i); if (!skip) open(MainActivity.TAB_ALARMS) }
            }
            AlarmClock.ACTION_SHOW_ALARMS -> open(MainActivity.TAB_ALARMS)
            AlarmClock.ACTION_SET_TIMER -> {
                val secs = i.getIntExtra(AlarmClock.EXTRA_LENGTH, 0)
                if (secs > 0) {
                    i.getStringExtra(AlarmClock.EXTRA_MESSAGE)?.let { Timers.setLabel(this, it) }
                    Timers.start(this, secs * 1000L)
                }
                if (!skip || secs <= 0) open(MainActivity.TAB_TIMER)
            }
            AlarmClock.ACTION_SHOW_TIMERS -> open(MainActivity.TAB_TIMER)
            AlarmClock.ACTION_DISMISS_ALARM -> RingService.send(this, RingService.ACTION_DISMISS)
            AlarmClock.ACTION_SNOOZE_ALARM -> RingService.send(this, RingService.ACTION_SNOOZE)
            AlarmClock.ACTION_DISMISS_TIMER -> if (Ringing.TIMER_ID in RingService.ringingIds) RingService.send(this, RingService.ACTION_STOP_TIMER)
        }
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    private fun setAlarm(i: Intent) {
        val hour = i.getIntExtra(AlarmClock.EXTRA_HOUR, -1)
        val minute = i.getIntExtra(AlarmClock.EXTRA_MINUTES, 0)
        if (hour !in 0..23 || minute !in 0..59) return
        val days = i.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS)?.let { Days.fromCalendarDays(it) } ?: 0
        val label = i.getStringExtra(AlarmClock.EXTRA_MESSAGE) ?: ""
        val enabled = i.getBooleanExtra(EXTRA_ENABLED, true)
        val store = Store.get(this)
        // The same time, days and label is the same alarm: switched on (or as asked) rather than doubled.
        val same = store.alarms.firstOrNull { it.hour == hour && it.minute == minute && it.days == days && it.label == label }
        val a = (same ?: store.newAlarm(hour, minute)).copy(hour = hour, minute = minute, days = days, label = label,
            enabled = enabled, snoozedUntil = 0L, skipDay = 0L)
        Scheduler.save(this, a)
    }

    private fun open(tab: Int, newAlarm: Boolean = false) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
            .putExtra(MainActivity.EXTRA_NEW_ALARM, newAlarm)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }
}
