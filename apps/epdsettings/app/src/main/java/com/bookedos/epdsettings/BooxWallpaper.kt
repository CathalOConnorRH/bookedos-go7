// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.WallpaperColors
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder

/**
 * The home wallpaper as a tiny live wallpaper: the square artwork drawn scaled to cover the
 * surface and centred, in whichever orientation the surface has. The stock image wallpaper
 * pans a launcher-sized (two-screen-wide) canvas and parks it on the left page, which clipped
 * the design in portrait and zoomed it in landscape; this one ignores offsets entirely.
 * Colours are reported as the picture's own tone, so the launcher and bars keep dark text over
 * the light artwork. With "Wallpaper and sleep screen follow theme" on, the artwork is shown
 * inverted against the theme (ThemePictures) and the colours say dark, for light labels.
 */
class BooxWallpaper : WallpaperService() {
    override fun onCreateEngine(): Engine = Art().also { live = it }

    /* Dark theme on or off: the artwork's tone may have to follow it */
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); live?.update() }

    companion object {
        /** The engine drawing now (the service and the settings screen share the app's process and its main thread). */
        @Volatile var live: Art? = null
        /** The setting changed: drawn again in the tone it now asks for. */
        fun refresh() { live?.update() }
        /** A picture was chosen (or the built-in one taken back): read again and drawn. */
        fun reload() { live?.reload() }
    }

    inner class Art : Engine() {
        private var art: Bitmap? = null
        private var artLight = true
        private var shownInverted = false
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        override fun onCreate(holder: SurfaceHolder) {
            super.onCreate(holder)
            load()
            shownInverted = ThemePictures.inverted(this@BooxWallpaper, artLight)
            setOffsetNotificationsEnabled(false)
            notifyColorsChanged()   /* the system only asks for colours after this; without it they stay null and the bars/labels go white */
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { draw(holder) }
        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) { draw(holder) }
        override fun onVisibilityChanged(visible: Boolean) { if (visible) update() }
        override fun onOffsetsChanged(x: Float, y: Float, xs: Float, ys: Float, xp: Int, yp: Int) { /* deliberately ignored */ }

        /** The user's picture (UserPictures) or the built-in artwork, and its tone. */
        private fun load() {
            art = UserPictures.wallpaperBitmap(this@BooxWallpaper)
                ?: resources.openRawResource(R.raw.wallpaper).use { BitmapFactory.decodeStream(it) }   /* closed: each engine left one asset stream open */
            artLight = art?.let { ThemePictures.light(it) } ?: true
        }

        /** A new picture: read, then drawn in the tone the setting asks for, the colours told again. */
        fun reload() {
            val old = art; load(); if (old !== art) old?.recycle()
            shownInverted = ThemePictures.inverted(this@BooxWallpaper, artLight)
            draw(surfaceHolder); notifyColorsChanged()
        }

        /** The theme or the setting may have changed: drawn again, and the colours told again when the tone flipped. */
        fun update() {
            val inv = ThemePictures.inverted(this@BooxWallpaper, artLight)
            val flipped = inv != shownInverted
            shownInverted = inv
            draw(surfaceHolder)
            if (flipped) notifyColorsChanged()
        }

        private fun draw(holder: SurfaceHolder) {
            val b = art ?: return
            val c: Canvas = try { holder.lockCanvas() } catch (_: Exception) { null } ?: return
            try {
                c.drawColor(if (shownInverted) Color.BLACK else Color.WHITE)
                paint.colorFilter = if (shownInverted) ThemePictures.invert else null
                val w = c.width.toFloat(); val h = c.height.toFloat()
                val s = maxOf(w / b.width, h / b.height)   // cover
                val m = Matrix().apply { setScale(s, s); postTranslate((w - b.width * s) / 2f, (h - b.height * s) / 2f) }
                c.drawBitmap(b, m, paint)
            } finally { holder.unlockCanvasAndPost(c) }
        }

        /* fromBitmap also derives the "supports dark text" hint from the light image; the plain constructor does not, and then
           SystemUI paints white icons. Shown inverted, the picture is the opposite tone: said so, for labels to match. */
        override fun onComputeColors(): WallpaperColors? {
            val b = art ?: return null
            if (!shownInverted) return WallpaperColors.fromBitmap(b)
            return if (artLight) WallpaperColors(Color.valueOf(Color.BLACK), null, null, WallpaperColors.HINT_SUPPORTS_DARK_THEME)
                   else WallpaperColors(Color.valueOf(Color.WHITE), null, null, WallpaperColors.HINT_SUPPORTS_DARK_TEXT)
        }

        override fun onDestroy() { if (live === this) live = null; art?.recycle(); art = null; super.onDestroy() }
    }
}
