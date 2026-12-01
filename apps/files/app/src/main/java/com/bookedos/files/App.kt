// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.WindowInsetsController
import com.bookedos.files.core.Journal
import com.bookedos.files.data.FilesDatabase
import com.bookedos.files.ui.Design

/**
 * The palette is set from the device's Dark theme just before each screen is built (a change of Dark theme
 * recreates the screen: uiMode is not in the activity's configChanges). And once per process, any job the journal
 * still calls RUNNING is marked INTERRUPTED: no runner can be alive in a process that has just started.
 */
class App : Application() {

    val db: FilesDatabase by lazy { FilesDatabase(this) }
    val journal: Journal by lazy { Journal(db) }
    val settings: Settings by lazy { Settings(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // before anything can start a job in this process (a small read, once)
        try { journal.markInterrupted(); db.prune() } catch (_: Exception) {}
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                Design.setDark(isNight(activity))
                activity.window.setBackgroundDrawable(ColorDrawable(Design.PAPER))
            }
            override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
                val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                activity.window.insetsController?.setSystemBarsAppearance(if (Design.dark) 0 else light, light)
            }
            override fun onActivityResumed(activity: Activity) { Design.setDark(isNight(activity)) }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun isNight(a: Activity) = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    companion object {
        lateinit var instance: App; private set
        fun of(ctx: Context): App = ctx.applicationContext as App
    }
}

/** The few settings, in shared preferences (excluded from backup). */
class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var showHidden: Boolean
        get() = p.getBoolean("hidden", false)
        set(v) { p.edit().putBoolean("hidden", v).apply() }
    var thumbnails: Boolean
        get() = p.getBoolean("thumbs", false)
        set(v) { p.edit().putBoolean("thumbs", v).apply() }
    /** 0 name, 1 date, 2 size, 3 type */
    var sortBy: Int
        get() = p.getInt("sort", 0)
        set(v) { p.edit().putInt("sort", v).apply() }
    var sortDescending: Boolean
        get() = p.getBoolean("desc", false)
        set(v) { p.edit().putBoolean("desc", v).apply() }
}
