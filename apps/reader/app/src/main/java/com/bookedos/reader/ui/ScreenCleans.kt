// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.lang.ref.WeakReference

/**
 * One clean of the whole screen each time a screen of this app takes the place of another of its screens: opening one
 * (Settings from the shelf, Libraries from Settings, Add books) and going back from it (2026-09-24: "clicking into
 * settings and going into features and such to add / edit / etc are now ghosting when going back").
 *
 * Measured on the Go 7 the same day: a screen change inside the app reaches the panel only as the daemon's partial of the
 * new screen (SET_EBC_SEND_UPDATE 0,80 1264x1600, flags 0), 0.6 to 0.9 s after the tap, and nothing full after it: the
 * daemon's own cleans stand aside for this app, which owns its refresh (selfclean_pkgs in epdbridge.c). A partial drives
 * only the pixels the driver thinks changed, so the screen left behind stayed on the glass as a ghost under the new one.
 *
 * Not for a screen coming back from another app's (the document picker, Libby's app, a file manager) or from the lock
 * screen: the daemon repaints a switch of app itself, and a clean as well would be a second flash. That is told two ways:
 * the same screen coming back that was paused last, or any screen of the app coming to the front after the app was put
 * behind something else (a screen of it stopped while none of its screens was in front): Add books, answered by the
 * picker, closes before it is shown, and the shelf comes back from the picker, not from Add books (review, S3). The
 * reading screens clean their own first page; coming back to one ([CleansItself]) asks it for its own clean, which knows
 * about its sheets and a page on its way.
 *
 * Except a return from the screen being off (2026-10-04: "If device it asleep and you have bookedreader open, the
 * sleep screen ghosts upon waking up on a page. have it do a screen clean on wake up"). The daemon's own redraw at a wake
 * goes with the first frame after the display comes on, which can still be the sleep picture, and it leaves this app's
 * pages to it: the page then came back as a partial over the sleep picture, which stayed on the glass. So the screen in
 * front after the screen has been off asks its clean as on a return, the same screen included: once it is resumed, or
 * at the screen coming on for one that is in front by then. Only once the screen is on: the sleep page gives way to the
 * app as the display goes off, and a clean asked then went to a panel that was off (traced 2026-10-06: the page's
 * resume 0.1 s after the display went off, the clean with it, and the wake had none). Only on dark pages: in the light
 * the daemon's own repaint at the wake is a whole-screen flash, and a clean as well would be a second one; on dark pages
 * that repaint goes on the quiet dark table, which does not take the sleep picture off, and the dark clean does.
 */
object ScreenCleans : Application.ActivityLifecycleCallbacks {

    /** A screen that owns its cleans (the reading screens): told when it is in front again after another of the app's. */
    interface CleansItself { fun screenReturned() }

    private var app: Application? = null
    /** The screen paused last: the one the screen resumed now took the place of. */
    private var lastPaused: WeakReference<Activity>? = null
    /** Screens made and not yet resumed: their first time in front is an opening, not a return. */
    private val fresh = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>())
    /** The app's screens in front now. */
    private val resumed = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>())
    /** The app went behind something that is not its own (another app, the lock screen): the next screen in front is its return. */
    private var fromOutside = false
    /** The screen has gone off since a screen of the app was last in front: the next one in front comes back over the sleep picture. */
    private var slept = false
    /** When the screen came on (uptime), 0 until it has: a screen first in front long after that came from elsewhere. */
    private var onAt = 0L
    /** How long after the screen comes on a screen of the app coming to the front is the wake's return (the unlock swipe). */
    const val WAKE_RETURN_MS = 60_000L
    private val screenOnOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
            when (i?.action) {
                android.content.Intent.ACTION_SCREEN_OFF -> { slept = true; onAt = 0L }
                android.content.Intent.ACTION_SCREEN_ON -> {
                    onAt = android.os.SystemClock.uptimeMillis()
                    // a screen in front as the screen comes on (it stayed in front through the sleep, or came back while the
                    // display was still off) gets no resume now: it is asked here
                    if (slept) resumed.firstOrNull { !it.isFinishing }?.let { slept = false; woke(it) }
                }
            }
        }
    }

    /** From the Application, once; a new Application (each Robolectric test has one) starts afresh. */
    fun install(a: Application) {
        if (app === a) return
        app?.let { old -> old.unregisterActivityLifecycleCallbacks(this); runCatching { old.unregisterReceiver(screenOnOff) } }
        app = a; lastPaused = null; fresh.clear(); resumed.clear(); fromOutside = false; slept = false; onAt = 0L
        a.registerActivityLifecycleCallbacks(this)
        val f = android.content.IntentFilter().apply { addAction(android.content.Intent.ACTION_SCREEN_OFF); addAction(android.content.Intent.ACTION_SCREEN_ON) }
        if (android.os.Build.VERSION.SDK_INT >= 33) a.registerReceiver(screenOnOff, f, android.content.Context.RECEIVER_NOT_EXPORTED)
        else a.registerReceiver(screenOnOff, f)
    }

    /** [a] is in front again after the screen was off: its clean, as on a return to it, on dark pages (the light's is the daemon's). */
    private fun woke(a: Activity) {
        if (!com.bookedos.reader.epd.EpdBridgeBackend.darkPages) return
        if (a is CleansItself) a.screenReturned() else PanelClean.screenChanged(a)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) { fresh.add(activity) }
    override fun onActivityPaused(activity: Activity) { lastPaused = WeakReference(activity); resumed.remove(activity) }

    /** A screen stopped with none of the app's in front: the app is behind another app, or the lock screen. */
    override fun onActivityStopped(activity: Activity) { if (resumed.isEmpty() && !activity.isChangingConfigurations) fromOutside = true }

    /** The screen resumed last came back from a reading screen (the shelf after a book), not opened or from elsewhere. */
    var backFromReading = false
        private set

    override fun onActivityResumed(activity: Activity) {
        resumed.add(activity)
        backFromReading = false
        // a screen closing as it comes back (Add books, answered by the picker) is not shown: the screen under it is the
        // return, and it keeps what came before
        if (activity.isFinishing) return
        val first = fresh.remove(activity)
        val prev = lastPaused?.get()
        lastPaused = null
        val outside = fromOutside; fromOutside = false
        // back from the screen being off, the same screen too: over the sleep picture, so its clean once it is drawn. In
        // front again while the display is still off, it waits for the screen to come on (screenOnOff)
        val awake = onAt > 0L
        val wake = slept && awake && !first && android.os.SystemClock.uptimeMillis() - onAt < WAKE_RETURN_MS
        if (awake) slept = false
        if (wake) { woke(activity); return }
        // the app starting, or back from another app or the lock screen: the daemon's own repaint. Not on light pages
        // (2026-10-17: "have it do a cleanup when home is launched with app"): the daemon stands aside for this
        // app, which owns its refresh, and traced the reader opening from the home screen as one partial of the list
        // (0,220 down), the launcher left on the glass under it. There the screen asks its own clean with its first
        // frame; a reading screen cleans its own first page.
        if (prev == null || prev === activity || outside) {
            if (!com.bookedos.reader.epd.EpdBridgeBackend.darkPages && activity !is CleansItself) PanelClean.launched(activity)
            // dark pages: the daemon's own full pass paints the app coming to the front; the page on the dark table follows
            // it, which takes off the white text ghosts that pass leaves (2026-11-14)
            // (opened or back from another app only: not the same screen resumed under a panel that was over it)
            else if (activity !is CleansItself && (prev == null || outside)) PanelClean.darkFinish(activity)
            return
        }
        if (activity is CleansItself) { if (!first) activity.screenReturned(); return }
        backFromReading = prev is CleansItself
        // Dark pages, between two screens that are not reading screens (the shelf and Settings, Settings and its own
        // screens): painted as a page turn, one update in the page-turn table, not cleaned (2026-10-17: the shelf
        // stayed in the glass under Settings; the clean table did that to the Libby dialog too). A reading screen on
        // either side keeps the clean: the turn table left a book's text on the screen after it (tested 2026-10-17).
        if (com.bookedos.reader.epd.EpdBridgeBackend.darkPages && prev !is CleansItself) { PanelClean.screenTurned(activity); return }
        // once its frame is on the glass, as after a dialog; not if a dialog opens over it first
        PanelClean.screenChanged(activity)
    }

    override fun onActivityStarted(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) { fresh.remove(activity); resumed.remove(activity) }
}
