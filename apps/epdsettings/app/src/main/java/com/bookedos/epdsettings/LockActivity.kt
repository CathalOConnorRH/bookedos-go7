// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView

/**
 * BOOX.os lock screen: a white page above Android's keyguard (whose 20 % black scrim cannot
 * be removed). Swipe up to unlock: the keyguard's PIN pad comes up, and on success this
 * closes. Untouched for a while it asks the bridge to sleep.
 */
class LockActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val idle = Runnable { EinkEventService.emit(this, "LOCK_IDLE") }
    private lateinit var status: TextView
    private var downY = -1f
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> finish()
                Intent.ACTION_BATTERY_CHANGED -> status.text = batteryLine(intent)
            }
        }
    }
    private fun batteryLine(i: Intent): String {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val pct = if (level >= 0) level * 100 / scale else -1
        return when {
            st == BatteryManager.BATTERY_STATUS_FULL -> "Fully charged"
            st == BatteryManager.BATTERY_STATUS_CHARGING -> "Charging  ·  $pct%"
            pct >= 0 -> "Battery  ·  $pct%"
            else -> ""
        }
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    /** The page's two inks: black on white, or white on black in Dark theme ([Ink]). */
    private val ink get() = Ink.fg(this)
    private val paper get() = Ink.bg(this)
    private fun rule(): View = View(this).apply {
        setBackgroundColor(ink)
        layoutParams = LinearLayout.LayoutParams(dp(56), dp(2)).apply { topMargin = dp(20); bottomMargin = dp(20) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // Android must not time the display out under us; our idle timer sleeps the reader with the sleep screen
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
        overridePendingTransition(0, 0)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setBackgroundColor(paper)
            setPadding(dp(40), dp(140), dp(40), dp(56))
        }
        // date, small, tracked-out capitals
        root.addView(TextClock(this).apply {
            format12Hour = "EEEE, MMMM d"; format24Hour = "EEEE, MMMM d"; textSize = 18f; setTextColor(ink)
            letterSpacing = 0.18f; isAllCaps = true; gravity = Gravity.CENTER
        })
        // the clock, the one big element on the page
        root.addView(TextClock(this).apply {
            format12Hour = "h:mm"; format24Hour = "HH:mm"; textSize = 150f; setTextColor(ink)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); includeFontPadding = false; gravity = Gravity.CENTER
        })
        root.addView(rule())
        status = TextView(this).apply { textSize = 18f; setTextColor(ink); letterSpacing = 0.06f; gravity = Gravity.CENTER }
        root.addView(status)
        root.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        // unlock hint: chevron over the words, plenty of room for the swipe
        root.addView(TextView(this).apply { text = "⌃"; textSize = 30f; setTextColor(ink); gravity = Gravity.CENTER })
        root.addView(TextView(this).apply { text = "SWIPE UP TO UNLOCK"; textSize = 15f; setTextColor(ink); letterSpacing = 0.2f; gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(24)) })
        root.addView(View(this).apply { setBackgroundColor(ink); layoutParams = LinearLayout.LayoutParams(dp(120), dp(4)) })
        setContentView(root)
        registerReceiver(receiver, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_BATTERY_CHANGED) })
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = e.y; handler.removeCallbacks(idle); handler.postDelayed(idle, 15_000) }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (downY >= 0 && downY - e.y > dp(90)) { downY = -1f; unlock() }
        }
        return true
    }
    private fun unlock() {
        handler.removeCallbacks(idle)
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isKeyguardLocked) { finish(); return }
        // With a PIN set, the keyguard answers this with its bouncer over us. When the PIN succeeds the
        // keyguard drops and THIS activity was the top task again for the frames before
        // onDismissSucceeded ran, so the white lock page flashed back for a moment (2026-09-15).
        // Hand over and leave at once: the request is registered with the keyguard before we finish,
        // and with the swipe lock (no PIN) it dismisses immediately. If the PIN pad is cancelled, Android's
        // own lock screen stays up, which is what the PIN pad was showing anyway.
        km.requestDismissKeyguard(this, null)
        finish()
    }
    override fun onResume() {
        super.onResume()
        // never sit on top of an unlocked device (a bridge restart used to put this up, then sleep the reader)
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isKeyguardLocked) { finish(); return }
        EinkEventService.emit(this, "LOCK_SHOWN")
        handler.removeCallbacks(idle); handler.postDelayed(idle, 15_000)
    }
    override fun onPause() { handler.removeCallbacks(idle); super.onPause() }
    override fun onDestroy() { try { unregisterReceiver(receiver) } catch (_: Exception) {}; super.onDestroy() }
    override fun onBackPressed() { }
}
