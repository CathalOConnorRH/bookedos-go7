// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import com.bookedos.clock.engine.Notifier
import com.bookedos.clock.engine.Stopwatches
import com.bookedos.clock.ui.Design

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.channels(this)
        IconTheme.install(this)   // the launcher icon follows the theme while the app runs
        // The palette follows Dark theme (plan section 2): set from the device's theme just before each screen builds its
        // views, so all of them are drawn in it. A change of Dark theme recreates the screens (uiMode is not among the
        // activities' configChanges), and this runs again for the new ones.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(a: Activity, b: Bundle?) {
                Design.setDark(Design.isNight(a))
                a.window.setBackgroundDrawable(ColorDrawable(Design.PAPER))   // no white first frame on a black screen
            }
            override fun onActivityPostCreated(a: Activity, b: Bundle?) = Design.barIcons(a.window)
            // back to a screen made in the other theme while it was behind another: its palette again
            override fun onActivityResumed(a: Activity) = Design.setDark(Design.isNight(a))
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        // The shutdown broadcast goes to registered receivers only: a running stopwatch writes its reading down here, so
        // after the restart it stops at the moment the device went off rather than at its last minute's checkpoint.
        try {
            registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) = Stopwatches.checkpoint(c)
            }, IntentFilter(Intent.ACTION_SHUTDOWN), Context.RECEIVER_NOT_EXPORTED)
        } catch (_: Exception) {}
    }
}
