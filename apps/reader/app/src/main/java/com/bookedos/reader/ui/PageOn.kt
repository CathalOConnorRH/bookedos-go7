// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.os.Handler
import android.os.Looper
import android.view.Window
import android.view.WindowManager

/**
 * "Keep the page on" (Settings; "System timeout", as before, by default): a reading screen keeps the screen on for the
 * chosen minutes after the last page turn, touch or key, whatever the system's own timeout (10 minutes on the Go 7, after
 * which the page gave way to the sleep picture, and coming back took the power button and the lock screen's swipe).
 *
 * One window flag and one Runnable that lifts it; lifted as the screen is paused, so it never outlasts the book. A
 * window flag, not a system setting: nothing is left behind if the app goes. Once it is lifted, the system's timeout,
 * counted from the same last touch, has long run out, and the screen sleeps then.
 */
class PageOn(private val window: Window, private val minutes: () -> Int) {
    private val main = Handler(Looper.getMainLooper())
    private val lift = Runnable { keep(false) }
    /** The flag is set now. */
    var on = false; private set

    /** A touch or a key, or the book back in front: the minutes start again. Nothing with "System timeout". */
    fun touched() {
        main.removeCallbacks(lift)
        val m = minutes()
        if (m <= 0) { keep(false); return }
        keep(true)
        main.postDelayed(lift, m * 60_000L)
    }

    /** The screen is paused: the system's own timeout again. */
    fun paused() { main.removeCallbacks(lift); keep(false) }

    private fun keep(v: Boolean) {
        if (v == on) return
        on = v
        if (v) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    companion object {
        /** The choices in Settings, in minutes; 0 is the system's timeout. */
        val CHOICES = listOf(0, 20, 30, 60)
        /** "System timeout", "20 minutes", ... */
        fun label(minutes: Int): String = if (minutes <= 0) "System timeout" else "$minutes minutes"
    }
}
