// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import com.bookedos.clock.engine.RingService
import com.bookedos.clock.model.Ringing
import com.bookedos.clock.model.Settings
import com.bookedos.clock.model.Store
import java.time.ZonedDateTime

/**
 * The screen an alarm rings on: over the lock screen, lighting a sleeping panel, the time as large as the screen
 * allows and two buttons a hand can find half awake. Snooze (or +1 min for a timer) and Stop.
 *
 * It draws once when it comes up and then only on the minute, so the panel is not refreshing under a ringing
 * alarm. The page buttons answer it too, set in Settings (snooze by default), as the side buttons do on a phone.
 */
class RingActivity : Activity() {

    private lateinit var store: Store
    private val onRingChange: () -> Unit = { if (RingService.ringingIds.isEmpty()) finish() else render() }
    private val tick = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = render() }
    private lateinit var box: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = Store.get(this)
        box = Design.vertical(this).apply {
            setBackgroundColor(Design.PAPER)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        Design.insetForSystemBars(box)
        setContentView(box)
        Design.holdKeyFocus(box)   // the first page button press answers the ring, even right after a touch
        render()
    }

    override fun onResume() {
        super.onResume()
        RingService.listen(onRingChange)
        registerReceiver(tick, IntentFilter(Intent.ACTION_TIME_TICK), Context.RECEIVER_NOT_EXPORTED)
        if (RingService.ringingIds.isEmpty()) finish() else render()
    }

    override fun onPause() {
        RingService.unlisten(onRingChange)
        try { unregisterReceiver(tick) } catch (_: Exception) {}
        super.onPause()
    }

    private fun render() {
        val ids = RingService.ringingIds
        val newest = ids.lastOrNull() ?: return
        val timer = newest == Ringing.TIMER_ID
        val alarms = ids.filter { it != Ringing.TIMER_ID }.mapNotNull { store.alarm(it) }
        val now = ZonedDateTime.now()
        box.removeAllViews()

        box.addView(Design.gap(this, 0f).apply { layoutParams = LinearLayout.LayoutParams(1, 0, 1f) })
        box.addView(Design.icon(this, if (timer) Design.Icon.TIMER else Design.Icon.ALARM, 56f))
        val heading = when {
            timer -> "Time is up"
            alarms.size > 1 -> alarms.joinToString(", ") { it.label.ifEmpty { Format.time(this, it.hour, it.minute) } }
            else -> alarms.firstOrNull()?.label?.ifEmpty { "Alarm" } ?: "Alarm"
        }
        box.addView(Design.text(this, heading, 28f, 700).apply {
            gravity = Gravity.CENTER; setPadding(Design.dp(context, 24f), Design.dp(context, 18f), Design.dp(context, 24f), 0)
        })
        box.addView(Design.horizontal(this).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL   // the row is full width: centre the time and AM as one group
            setPadding(0, Design.dp(context, 18f), 0, 0)
            addView(Design.digits(context, Format.digits(context, now.hour, now.minute), 96f, 400))
            val m = Format.meridiem(context, now.hour)
            if (m.isNotEmpty()) addView(Design.text(context, m, 30f, 500).apply { setPadding(Design.dp(context, 12f), 0, 0, Design.dp(context, 20f)) })
        })
        box.addView(Design.text(this, if (timer) store.timer.label.ifEmpty { Format.duration(store.timer.durationMs) + " timer" } else Format.longDate(now), 21f).apply {
            gravity = Gravity.CENTER
        })
        box.addView(Design.gap(this, 0f).apply { layoutParams = LinearLayout.LayoutParams(1, 0, 1.3f) })

        val bottom = Design.vertical(this).apply {
            setPadding(Design.dp(context, 28f), 0, Design.dp(context, 28f), Design.dp(context, 36f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // big labels on big buttons: this screen is read half awake, at arm's length
        val anyAlarm = alarms.isNotEmpty()
        val second = if (!anyAlarm) Design.pill(this, "+1 min", false, Design.Icon.ADD, 84f, 24f) { RingService.send(this, RingService.ACTION_ADD_MINUTE) }
            else Design.pill(this, "Snooze ${store.settings.snoozeMin} min", false, Design.Icon.SNOOZE, 84f, 24f) { RingService.send(this, RingService.ACTION_SNOOZE) }
        bottom.addView(second.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 84f)) })
        bottom.addView(Design.pill(this, "Stop", true, Design.Icon.CLOSE, 84f, 24f) { RingService.send(this, RingService.ACTION_DISMISS) }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 84f)).apply { topMargin = Design.dp(context, 16f) }
        })
        box.addView(bottom)
    }

    /** The page buttons (and volume keys, which is what they are underneath) answer the ring as set in Settings. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val paging = keyCode in setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
        if (!paging) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) when (store.settings.buttons) {
            // snooze when any alarm is ringing (a timer that ran out beside it must not get the alarm stopped); a timer alone just stops
            Settings.BUTTONS_SNOOZE -> RingService.send(this, if (RingService.ringingIds.any { it != Ringing.TIMER_ID }) RingService.ACTION_SNOOZE else RingService.ACTION_STOP_TIMER)
            Settings.BUTTONS_STOP -> RingService.send(this, RingService.ACTION_DISMISS)
        }
        return true      // eaten either way: a page button must not change the alarm volume mid-ring
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        if (keyCode in setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)) true else super.onKeyUp(keyCode, event)

    /** Back does nothing here: an alarm is answered, not dismissed by accident. */
    @Deprecated("the platform's back path; the manifest keeps it in force (enableOnBackInvokedCallback=false)")
    override fun onBackPressed() {}
}
