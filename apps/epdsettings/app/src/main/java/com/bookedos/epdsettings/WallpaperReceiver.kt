// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Sets the bundled BOOX.os wallpaper through the wallpaper service. A wallpaper that only
 * exists as the framework's built-in default never gets its colors analyzed, so the status
 * bar, clock and navigation bar stay white (invisible on e-paper). Setting it through the
 * service makes Android see a light image and switch to dark text and icons.
 * Triggered by the bridge at first boot: am broadcast -a com.bookedos.epdsettings.APPLY_WALLPAPER
 */
class WallpaperReceiver : BroadcastReceiver() {
    companion object {
        /** The lock screen's plain wallpaper in the theme's paper: white by day, black at night (2026-11-13, the owner on the
         *  Android 17 QPR2 lock screen: "no gray"; it was white in both themes, so at night the lock screen was a white page
         *  under the dark theme). Called at every Dark theme change (EinkEventService.tellNight) and at first boot. */
        fun setLock(ctx: Context, night: Boolean) {
            try {
                val b = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
                b.eraseColor(if (night) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                WallpaperManager.getInstance(ctx).setBitmap(b, null, true, WallpaperManager.FLAG_LOCK)
                Log.i("EpdWallpaper", "lock wallpaper " + if (night) "black" else "white")
            } catch (e: Exception) { Log.e("EpdWallpaper", "lock wallpaper failed", e) }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        try {
            val wm = WallpaperManager.getInstance(context)
            // both flags in one call, as before: set as system-only the colors never got computed
            // (null), which made the launcher and the bars assume a dark wallpaper (white text)
            // The artwork is a 1680 x 1680 square with the design centred: portrait shows its middle
            // 1264 columns, landscape its middle 1264 rows, both at 1:1. Passing the whole square as
            // the visible crop stops the service from cropping it to the portrait screen at set time
            // (which then had to be scaled up, clipped, in landscape).
            // 2026-12-02: the built-in picture is the BookedOS robot wireframe (tools/illustrations/wallpaper-robot)
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.resources.openRawResource(R.raw.wallpaper).use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
            val full = android.graphics.Rect(0, 0, opts.outWidth, opts.outHeight)
            context.resources.openRawResource(R.raw.wallpaper).use { s ->
                wm.setStream(s, full, true, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
            }
            // The launcher asks for a two-screen-wide wallpaper (parallax) and then parks it on the
            // left page; with the desired size equal to the square there is nothing to pan and both
            // orientations show the centre.
            @Suppress("DEPRECATION") wm.suggestDesiredDimensions(opts.outWidth, opts.outHeight)
            // Home: our own live wallpaper (BooxWallpaper) so the square is centred in both
            // orientations. System API, needs SET_WALLPAPER_COMPONENT (privileged app), called
            // through reflection because it is not in the public SDK.
            try {
                val cn = android.content.ComponentName(context, BooxWallpaper::class.java)
                WallpaperManager::class.java.getMethod("setWallpaperComponent", android.content.ComponentName::class.java).invoke(wm, cn)
                Log.i("EpdWallpaper", "live wallpaper component set")
            } catch (e: Exception) { Log.e("EpdWallpaper", "setWallpaperComponent failed (not privileged?)", e) }
            // Lock screen: plain white. SystemUI is patched (tools/patch-systemui-battery.py) so the keyguard's
            // 20 % black scrim has alpha 0; without that patch a white wallpaper could only be 80 % gray, which
            // is why this was black until 2026-09-17. White wallpaper = dark clock and text.
            setLock(context, Ink.night(context))
            Log.i("EpdWallpaper", "home wallpaper + white lock wallpaper applied through the wallpaper service")
            Log.i("EpdWallpaper", "system colors: " + wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM) + " lock colors: " + wm.getWallpaperColors(WallpaperManager.FLAG_LOCK))
        } catch (e: Exception) {
            Log.e("EpdWallpaper", "failed", e)
        }
    }
}
