// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.Window
import android.view.WindowInsetsController

/**
 * The app's own pages in two inks (2026-10-07: "ensure the entire system can in fact handle dark mode"): black
 * on white by day, white on black when Android's Dark theme is on. A day colour becomes its night one by inversion, the
 * rule the system overlays follow too, so a grey keeps its place between the two inks. The pages that are paper for
 * the pen (the pen pad) and the sleep picture stay white.
 */
object Ink {
    fun night(ctx: Context) = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    /** [day] as the page shows it: itself by day, inverted at night (its alpha kept). */
    fun of(ctx: Context, day: Int): Int = if (!night(ctx)) day else Color.argb(Color.alpha(day), 255 - Color.red(day), 255 - Color.green(day), 255 - Color.blue(day))
    /** The ink: black by day, white at night. */
    fun fg(ctx: Context) = of(ctx, Color.BLACK)
    /** The paper: white by day, black at night. */
    fun bg(ctx: Context) = of(ctx, Color.WHITE)
    /** The status bar's icons: dark over the white page by day, light over the black one at night. */
    fun bars(window: Window, ctx: Context) {
        val light = if (night(ctx)) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        window.insetsController?.setSystemBarsAppearance(light, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
    }
}
