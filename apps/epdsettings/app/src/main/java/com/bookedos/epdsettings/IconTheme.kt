// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.Application
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper

/**
 * This app's launcher icon drawn again for the theme (black on white by day, white on black at night). The launcher keeps
 * an icon as it drew it and draws a package's icons again when the package changes: the app turns its own IconRefresh alias
 * off and on, two seconds after the theme changes so the launcher has it. DONT_KILL_APP, and an app may always change its
 * own components, so nothing is stopped and no permission is needed. The display service does the same with pm for apps
 * with no process; a running one (an open book, the keyboard) it could not, as pm stops the app, and its icon stayed in the
 * other theme (2026-11-04). The first try, E-Ink Settings changing every app's alias with a system permission and at its
 * every start, left the panel all white and was rolled back. Here it changes only its own, and only at a theme change.
 */
object IconTheme {
    private const val ALIAS = "com.bookedos.epdsettings.IconRefresh"
    private var night = -1
    private val main = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    /** The theme now, as the one the icon was drawn in. */
    fun start(ctx: Context) { if (night < 0) night = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }

    /** For an app with an Application: [start], and every configuration change after. */
    fun install(app: Application) {
        start(app)
        app.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(c: Configuration) = configChanged(app, c)
            @Deprecated("") override fun onLowMemory() {}
        })
    }

    fun configChanged(ctx: Context, c: Configuration) {
        val n = c.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (night < 0) { night = n; return }
        if (n == night) return
        night = n
        val app = ctx.applicationContext
        pending?.let { main.removeCallbacks(it) }
        val r = Runnable { pending = null; redraw(app) }
        pending = r; main.postDelayed(r, 2_000L)
    }

    private fun redraw(ctx: Context) {
        val c = ComponentName(ctx.packageName, ALIAS)
        try {
            ctx.packageManager.setComponentEnabledSetting(c, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
            ctx.packageManager.setComponentEnabledSetting(c, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        } catch (_: Exception) {}
    }
}
