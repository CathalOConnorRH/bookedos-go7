// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.view.WindowInsetsController

/**
 * The house colours (docs/specs/BOOKED-APPS-PLAN.md section 2). There is no colour on the panel, so a state reads as
 * fill or outline, and everything meant to be read is [INK]. [DISABLED] is only for what cannot be used.
 *
 * Light and dark follow the system's Dark theme. Call [apply] before an activity builds its views (in onCreate, before
 * the first view): every view reads the palette when it is made, and a change of Dark theme recreates the activity
 * (leave uiMode out of the manifest's configChanges). The dark values are BookedNotes' and BookedReader's: white ink
 * on black paper, the greys re-derived for black.
 */
object Palette {
    var INK = 0xFF0A0A09.toInt(); private set
    var PAPER = 0xFFFFFFFF.toInt(); private set
    var CHROME = 0xFFFAFAF8.toInt(); private set
    var HAIRLINE = 0xFFE4E2DD.toInt(); private set
    var OUTLINE = 0xFFCFCDC7.toInt(); private set
    var DISABLED = 0xFFC6C4BE.toInt(); private set

    var dark = false; private set

    fun setDark(on: Boolean) {
        dark = on
        if (on) {
            INK = 0xFFFFFFFF.toInt(); PAPER = 0xFF000000.toInt(); CHROME = 0xFF0C0C0C.toInt()
            HAIRLINE = 0xFF2A2A2A.toInt(); OUTLINE = 0xFF3C3C3A.toInt(); DISABLED = 0xFF4A4A48.toInt()
        } else {
            INK = 0xFF0A0A09.toInt(); PAPER = 0xFFFFFFFF.toInt(); CHROME = 0xFFFAFAF8.toInt()
            HAIRLINE = 0xFFE4E2DD.toInt(); OUTLINE = 0xFFCFCDC7.toInt(); DISABLED = 0xFFC6C4BE.toInt()
        }
    }

    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /**
     * Set the palette from [activity]'s Dark theme, paint its window in it before the first frame, and turn the status
     * and navigation bar icons to match (dark icons on paper, light icons on black).
     */
    fun apply(activity: Activity) {
        setDark(isNight(activity))
        activity.window.setBackgroundDrawable(ColorDrawable(PAPER))
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        // through the decor view, which this call creates if the window has none yet (the window's own
        // insetsController reads a decor that does not exist before setContentView)
        activity.window.decorView.windowInsetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
    }
}
