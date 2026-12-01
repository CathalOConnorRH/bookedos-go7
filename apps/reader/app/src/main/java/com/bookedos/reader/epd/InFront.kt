// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.epd

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Whether a screen of this app is in front (resumed), for the update ring.
 *
 * The daemon drains this app's ring only while the app is the one on screen (ering_attach follows the foreground
 * package). A request posted while it is not, a toast's band clean after a quick switch to another app, a dialog's
 * clean after the power button, the Libby window's clean behind the lock screen, waited in the ring, and when the app
 * came back the daemon replayed it, merged with the rest into one full-mode box: a flash on arrival, on top of the
 * daemon's own switch or unlock repaint. Every request that matters (the first page, turns, the cleans after dialogs)
 * is posted while a screen of this app is resumed; a dialog or a popup does not pause its screen.
 */
object InFront : Application.ActivityLifecycleCallbacks {
    private var app: Application? = null
    /** The screens resumed now, held weakly; touched on the main thread only, as the lifecycle runs there. */
    private val resumed = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>())
    @Volatile private var count = 0

    /**
     * Counting from now on, for [a]. Called once, from the Application; a new Application (each Robolectric test has
     * one) starts the count again. Until it is called, every request goes out, as before.
     */
    fun install(a: Application) {
        if (app === a) return
        app?.unregisterActivityLifecycleCallbacks(this)
        app = a; resumed.clear(); count = 0
        a.registerActivityLifecycleCallbacks(this)
    }

    /** A screen of this app is resumed, or nothing is counting (a context with no Application of ours). */
    val any: Boolean get() = app == null || count > 0

    /**
     * [a] is resumed (or nothing is counting). A screen that has started another is paused at once, well before the new
     * window takes the focus from it, so this is the sure sign that a clean waiting for [a] would land on another screen.
     */
    fun resumed(a: Activity): Boolean = app == null || a in resumed

    override fun onActivityResumed(activity: Activity) { resumed.add(activity); count = resumed.size }
    override fun onActivityPaused(activity: Activity) { resumed.remove(activity); count = resumed.size }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
