// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import android.app.Activity
import android.webkit.WebView
import java.util.Collections
import java.util.WeakHashMap

/**
 * The web engine's timers (layout, parsing, a page's own scripts) are the whole process's: WebView.pauseTimers stops
 * them for every WebView the app has, not only the one it is called on.
 *
 * Libby's reader left behind the home screen kept Libby's page and the web engine ticking every 13 to 20 seconds, about
 * 120 ms of CPU a minute across the app and the engine's processes, until Android ended the process, over an hour on the
 * Go 7 (sweep of 2026-09-26). The reading window now pauses them once it has been out of sight a while
 * (LibbyReadActivity.onStop), but only when none of the app's web screens is in front: the library sign-in
 * (LibbySignInActivity) runs a web page of its own and may be the screen that covered the reading window.
 *
 * Main thread only.
 */
internal object WebTimers {
    /** The app's web screens that are started (on screen, or about to be). */
    private val started = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    /**
     * The WebView the timers were paused through; null while they run. Held strongly so there is always a live one to
     * resume them through: [destroying] lets it go with its screen.
     */
    private var pausedWith: WebView? = null

    /** How the timers are paused and resumed: the WebView's own calls on the device; recorders in the tests. */
    @JvmStatic internal var pause: (WebView) -> Unit = { it.pauseTimers() }
    @JvmStatic internal var resume: (WebView) -> Unit = { it.resumeTimers() }

    /** Whether the timers are paused now. */
    val paused: Boolean get() = pausedWith != null

    /** Web screen [a] is started: the timers run again if they were paused. */
    fun started(a: Activity) {
        started.add(a)
        pausedWith?.let { resume(it) }
        pausedWith = null
    }

    /** Web screen [a] is stopped. */
    fun stopped(a: Activity) { started.remove(a) }

    /** The timers paused through [web] when none of the app's web screens is started; true when they were. */
    fun pauseIfNoneStarted(web: WebView): Boolean {
        if (started.isNotEmpty()) return false
        if (pausedWith == null) { pause(web); pausedWith = web }
        return true
    }

    /**
     * [web] is about to be destroyed: when the timers were paused through it they run again first, through it, since a
     * destroyed WebView can no longer resume them and the next web screen's page would wait on them.
     */
    fun destroying(web: WebView) {
        if (pausedWith === web) { resume(web); pausedWith = null }
    }

    /** A fresh start, for the tests. */
    fun reset() { started.clear(); pausedWith = null; pause = { it.pauseTimers() }; resume = { it.resumeTimers() } }
}
