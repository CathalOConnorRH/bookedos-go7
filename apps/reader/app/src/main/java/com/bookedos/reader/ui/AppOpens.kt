// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Each time the app is opened, as the person using it sees it: the first of its screens in front after the app was away,
 * whether it has just started, or comes back from the home screen, another app or the lock screen. Going between the app's
 * own screens is not an opening, and neither is coming back from a screen of another app that the app itself opened and
 * waits on (the document picker, Android's Do Not Disturb access screen), named with [expectReturn] as it is opened.
 *
 * For what the app does once per opening (2026-09-24: "auto refresh on opening the app"): the shelf looks through
 * the folders it checks and asks Libby for its loans and holds ([take]).
 */
object AppOpens : Application.ActivityLifecycleCallbacks {

    private var app: Application? = null
    /** The app's screens in front now. */
    private val resumed = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>())
    /** The app is behind something that is not its own, or has not shown a screen yet: the next screen in front opens it. */
    private var away = true
    /** A screen of another app was opened by this one, which waits for its answer: coming back from it is no opening. */
    private var returnExpected = false
    /** How many times the app has been opened in this process. */
    var count = 0
        private set
    /** For each of [take]'s keys, the opening it was last taken for. */
    private val taken = HashMap<String, Int>()

    /** From the Application, once; a new Application (each Robolectric test has one) starts afresh, as a new process. */
    fun install(a: Application) {
        if (app === a) return
        app?.unregisterActivityLifecycleCallbacks(this)
        app = a; resumed.clear(); away = true; returnExpected = false; count = 0; taken.clear()
        a.registerActivityLifecycleCallbacks(this)
    }

    /**
     * A screen of another app has just been opened for an answer (a picker): its closing brings the app back, but does not
     * open it. Called once it has been asked for (a picker that is not there throws first, and nothing is expected).
     */
    fun expectReturn() { returnExpected = true }

    /**
     * True once per opening for [key], the first time it is asked after the app was opened: what [key] names is done then,
     * and not again until the app is opened again.
     */
    fun take(key: String): Boolean {
        if (count == 0 || taken[key] == count) return false
        taken[key] = count
        return true
    }

    override fun onActivityResumed(activity: Activity) {
        resumed.add(activity)
        // back without the app having gone behind it (a window that let the app's screen show through): nothing to wait for
        if (!away) { returnExpected = false; return }
        away = false
        if (returnExpected) { returnExpected = false; return }
        count++
    }

    override fun onActivityPaused(activity: Activity) { resumed.remove(activity) }

    /** A screen stopped with none of the app's in front: the app is behind another app, or the lock screen. */
    override fun onActivityStopped(activity: Activity) { if (resumed.isEmpty() && !activity.isChangingConfigurations) away = true }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) { resumed.remove(activity) }
}
