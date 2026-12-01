// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.view.View
import com.bookedos.inknotes.data.Prefs

/**
 * The app lock (2026-09-22): "only they can access".
 *
 * It does not invent a passcode. It asks for whatever already unlocks this device, whichever of
 * them the owner set up: the PIN, the pattern, the password or a fingerprint. A second secret kept
 * by a notes app would be one more thing to forget and one more thing to get wrong, and it would
 * be no stronger than the one the device already has.
 *
 * Every activity in the app goes through here, because a task can be resumed straight into a note
 * or into Pages, not only into the shelf. While it is locked the window's content is hidden rather
 * than merely covered by the prompt, so nothing of the notes shows around the edges of the dialog.
 * Cancelling closes the app rather than leaving it open behind the prompt.
 *
 * It locks again the moment the last activity stops, which is what "came back to it" means: leaving
 * for the launcher, the screen going off, another app taking over. Moving between this app's own
 * screens never asks twice, because one of them is always started.
 */
object AppLock : Application.ActivityLifecycleCallbacks {

    private var started = 0
    private var unlocked = false
    private var asking = false
    private val hidden = java.util.WeakHashMap<Activity, Boolean>()

    fun install(app: Application) = app.registerActivityLifecycleCallbacks(this)

    /** On, and possible: a device with no screen lock of its own has nothing to ask for. */
    fun wanted(ctx: Context): Boolean = Prefs(ctx).requireUnlock && deviceIsSecure(ctx)

    fun deviceIsSecure(ctx: Context): Boolean =
        (ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure

    override fun onActivityStarted(activity: Activity) {
        started++
        if (activity is UnlockActivity) return   // the one that does the asking
        if (!wanted(activity)) { unlocked = true; cover(activity, false); return }
        if (unlocked) { cover(activity, false); return }
        cover(activity, true)
        // after the window is up, not during the callback: the prompt is a window of its own and a
        // dialog raised before the activity has one can be taken down again with it
        // (the lock may have been opened by the time this runs: the screen under the prompt is started again as the
        // prompt's answer arrives, and a second prompt was then asked for over notes already unlocked)
        if (!asking) { asking = true; activity.window.decorView.post { if (unlocked) asking = false else ask(activity) } }
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        if (started == 0) { unlocked = false; asking = false }   // gone from the screen: lock it again
        hidden.remove(activity)
    }

    private fun ask(activity: Activity) {
        try {
            activity.startActivity(android.content.Intent(activity, UnlockActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (e: Exception) {
            asking = false
            letIn(activity, "The screen lock could not be shown, so the notes opened without it.")
        }
    }

    /** UnlockActivity's answers. */
    fun opened() { asking = false; letIn(null) }
    fun refused(a: Activity) { asking = false; if (!a.isFinishing) a.finishAffinity() }
    fun couldNotAsk(a: Activity) {
        // the owner is let into their own notes rather than shut out of them by a fault in this code
        asking = false
        letIn(a, "The screen lock could not be shown, so the notes opened without it.")
    }

    private fun letIn(activity: Activity?, why: String? = null) {
        unlocked = true
        uncoverAll()
        if (activity != null && why != null) android.widget.Toast.makeText(activity, why, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun cover(a: Activity, on: Boolean) {
        a.findViewById<View>(android.R.id.content)?.visibility = if (on) View.INVISIBLE else View.VISIBLE
        if (on) hidden[a] = true else hidden.remove(a)
    }

    private fun uncoverAll() { for (a in hidden.keys.toList()) cover(a, false) }

    // the rest of the callbacks are not this object's business
    override fun onActivityCreated(a: Activity, b: android.os.Bundle?) {}

    /** Nothing stays hidden once the lock is open: a second way back to the notes, never a blank screen. */
    override fun onActivityResumed(a: Activity) { if (unlocked) cover(a, false) }
    override fun onActivityPaused(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, b: android.os.Bundle) {}
    override fun onActivityDestroyed(a: Activity) { hidden.remove(a) }
}
