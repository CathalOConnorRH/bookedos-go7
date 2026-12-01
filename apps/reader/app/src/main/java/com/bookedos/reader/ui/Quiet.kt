// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.app.Activity
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import android.util.Log
import androidx.core.content.ContextCompat
import com.bookedos.reader.data.Prefs

/**
 * "Quiet while reading" (Settings, off by default): while a book is open and in front, the reading screen or the Libby
 * window, Do Not Disturb holds notifications back, their sounds and the heads-up cards that came down over the page
 * included (SystemUI's low-battery warning among them). Alarms still ring (BookedClock's ring is an alarm), and media
 * still plays. Held notifications stay in the shade.
 *
 * It is one Do Not Disturb rule of the app's own (an AutomaticZenRule), switched on as a book comes in front and off as
 * it goes. The person's own Do Not Disturb and every other rule are never touched, so with the rule off everything is
 * exactly as it was. Nothing happens until the setting is switched on, and switching it on first asks Android for Do
 * Not Disturb access on the system's own screen. The rule goes off [LINGER_MS] after the book has left the front, so a
 * short trip from the book to the app's own Settings, or the screen being built again, does not switch it off and on (a
 * trip longer than that ends it, and the book coming back starts it again). The screen going off ends it at once. A rule
 * left on by an app that died while quiet is switched off at the app's next start ([appStarted]), and an update or a
 * reboot starts the app for that ([QuietReceiver]); switching the setting off removes the rule.
 */
object Quiet {

    /** Android's side of it: whether the app may keep a rule, and the rule. A stand-in in the tests. */
    interface Zen {
        fun granted(): Boolean
        /** The app's rule on (made first when there is none) or off (nothing when there is none). */
        fun set(on: Boolean)
        /** The app's rule taken away. */
        fun remove()
    }

    /** Which of the app's rules is this one. */
    val CONDITION: Uri = Uri.parse("condition://com.bookedos.reader/reading")
    /**
     * How long the book may be away from the front before the quiet ends. Long enough for a short trip and back, and
     * long enough to end clear of the clean of the screen that took the book's place ([PanelClean.HOLDS_PANEL_MS]):
     * the rule's icon leaves the status bar as the quiet ends, and an icon that left while that clean still held the
     * panel was never taken off the glass (2026-10-01: at 2 s it left 1.3 s after the shelf's clean on light pages, and
     * the panel was sent nothing for it).
     */
    const val LINGER_MS = 3_000L

    /** Android's rule on the device; set by the tests. */
    @JvmStatic internal var zenFor: ((Context) -> Zen)? = null
    private fun zen(ctx: Context): Zen = zenFor?.invoke(ctx) ?: SystemZen(ctx.applicationContext)

    private val main = Handler(Looper.getMainLooper())
    /** This process has switched the rule on and not yet off. */
    private var on = false
    private var ending: Runnable? = null
    /** Registered only while the quiet lingers ([away]), on the context it was registered with: the screen going off ends it. */
    private var screenOff: Pair<Context, BroadcastReceiver>? = null
    /** [appStarted] has run in this process. */
    private var started = false

    /** The app has Do Not Disturb access. */
    fun granted(ctx: Context): Boolean = try { zen(ctx).granted() } catch (_: Exception) { false }

    /** A book has come in front ([a]'s onResume): quiet, when the setting is on and the access still there. */
    fun reading(a: Activity) {
        stopLinger()
        if (on || !Prefs(a).quietWhileReading) return
        try {
            val z = zen(a)
            if (!z.granted()) return
            z.set(true); on = true
            Log.i(TAG, "quiet while reading: on")
        } catch (e: Exception) { Log.w(TAG, "quiet while reading: not switched on: $e") }
    }

    /**
     * The book has left the front ([a]'s onPause): the quiet ends [LINGER_MS] from now, unless a book is back by then, or
     * at once when the screen goes off. The linger's clock is uptime, which stops while the device sleeps: with the power
     * button or the timeout it went on through the whole sleep, and held back the first message that woke the device.
     */
    fun away(a: Activity) {
        if (!on) return
        val ctx = a.applicationContext
        // the power button or the timeout: by this pause the screen is already on its way off
        if (!interactive(ctx)) { end(ctx); return }
        stopLinger()
        ending = Runnable { ending = null; end(ctx) }.also { main.postDelayed(it, LINGER_MS) }
        // off within the linger (Back to the shelf, then the power button): ends now too
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { end(ctx) } }
        try { ContextCompat.registerReceiver(ctx, r, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED); screenOff = ctx to r } catch (_: Exception) {}
    }

    /** The screen is on and taking input. Unknown counts as on: the linger, as before. */
    private fun interactive(ctx: Context): Boolean = try { ctx.getSystemService(PowerManager::class.java)?.isInteractive != false } catch (_: Exception) { true }

    /** The linger's timer and its screen-off watch go. */
    private fun stopLinger() {
        ending?.let { main.removeCallbacks(it) }; ending = null
        screenOff?.let { (c, r) -> try { c.unregisterReceiver(r) } catch (_: Exception) {} }; screenOff = null
    }

    /** The quiet ends now. */
    fun end(ctx: Context) {
        stopLinger()
        if (!on) return
        on = false
        try { zen(ctx).set(false); Log.i(TAG, "quiet while reading: off") } catch (e: Exception) { Log.w(TAG, "quiet while reading: not switched off: $e") }
    }

    /**
     * The app has started (ReaderApp), or an update or a reboot has started it ([QuietReceiver]). A rule this app left on
     * when it died while quiet is switched off, so the device is never left silenced past the next start. Only with the
     * setting on: with it off there is no rule. Once a process: a boot broadcast that comes after a book has been opened
     * must not end that book's quiet.
     */
    fun appStarted(ctx: Context) {
        if (started) return
        started = true
        on = false; stopLinger()
        try {
            val quiet = Prefs(ctx).quietWhileReading
            // the receiver follows the setting, whatever changed it (a restore, cleared data)
            watchRestarts(ctx, quiet)
            if (!quiet) return
            val z = zen(ctx)
            if (z.granted()) z.set(false)
        } catch (_: Throwable) {}
    }

    /** The setting has been switched on (the access given): an update or a reboot now starts the app, whose start ends a quiet left on. */
    fun switchedOn(ctx: Context) = watchRestarts(ctx, true)

    /** The setting has been switched off: the quiet ends, the rule is taken away, and nothing starts the app any more. */
    fun switchedOff(ctx: Context) {
        end(ctx)
        try { val z = zen(ctx); if (z.granted()) z.remove() } catch (_: Exception) {}
        watchRestarts(ctx, false)
    }

    /**
     * [QuietReceiver] on while the setting is, else as the manifest has it (off): with the setting off an update or a
     * boot starts nothing, as before. Written only when it changes (each write tells the launcher the package changed).
     */
    internal fun watchRestarts(ctx: Context, on: Boolean) {
        try {
            val pm = ctx.packageManager; val c = ComponentName(ctx, QuietReceiver::class.java)
            val want = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            if (pm.getComponentEnabledSetting(c) != want) pm.setComponentEnabledSetting(c, want, PackageManager.DONT_KILL_APP)
        } catch (_: Exception) {}
    }

    /**
     * The rule: alarms and media through, every other sound held (calls, messages, conversations, reminders, events,
     * system sounds, priority channels); no heads-up card, full-screen notice, light or ambient notice for what is held,
     * while it still waits in the shade and its icon in the status bar. Its settings page is the app's Settings.
     */
    internal fun rule(ctx: Context): AutomaticZenRule {
        val policy = ZenPolicy.Builder()
            .disallowAllSounds().allowAlarms(true).allowMedia(true)
            .showAllVisualEffects().showPeeking(false).showFullScreenIntent(false).showLights(false).showInAmbientDisplay(false)
            .apply { if (Build.VERSION.SDK_INT >= 35) allowPriorityChannels(false) }
            .build()
        val settings = ComponentName(ctx, SettingsActivity::class.java)
        return if (Build.VERSION.SDK_INT >= 35) AutomaticZenRule.Builder(NAME, CONDITION)
            .setConfigurationActivity(settings).setZenPolicy(policy).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            .setType(AutomaticZenRule.TYPE_IMMERSIVE).setTriggerDescription("While a book is open").setEnabled(true).build()
        else AutomaticZenRule(NAME, null, settings, CONDITION, policy, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true)
    }

    /** For the tests, which share this object across activities (and across app starts). */
    fun reset() { on = false; started = false; stopLinger() }

    private const val NAME = "Reading"
    private const val TAG = "Quiet"

    /** The rule kept by Android's NotificationManager. */
    private class SystemZen(private val ctx: Context) : Zen {
        private val nm = ctx.getSystemService(NotificationManager::class.java)
        override fun granted(): Boolean = nm.isNotificationPolicyAccessGranted
        private fun ours(): String? = nm.automaticZenRules.entries.firstOrNull { it.value.conditionId == CONDITION }?.key
        override fun set(on: Boolean) {
            val id = ours() ?: if (on) nm.addAutomaticZenRule(rule(ctx)) else return
            val state = if (on) Condition.STATE_TRUE else Condition.STATE_FALSE
            nm.setAutomaticZenRuleState(id, if (Build.VERSION.SDK_INT >= 35) Condition(CONDITION, "A book is open", state, Condition.SOURCE_CONTEXT) else Condition(CONDITION, "A book is open", state))
        }
        override fun remove() { ours()?.let { nm.removeAutomaticZenRule(it) } }
    }
}

/**
 * An update of the app (MY_PACKAGE_REPLACED) or the device's start (BOOT_COMPLETED) with "Quiet while reading" on. Either
 * can end the process with a book in front, and nothing then started the app again, so its Do Not Disturb rule stayed on
 * until the app was next opened. Receiving this starts the process, and [Quiet.appStarted] switches the rule off. Enabled
 * only while the setting is on ([Quiet.watchRestarts]); no timer, no wakelock.
 */
class QuietReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Quiet.appStarted(context)
}
