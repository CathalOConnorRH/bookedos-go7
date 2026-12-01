// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter

/**
 * The wallpaper and the sleep picture in the theme's own tone (2026-10-07: "make wallpapers and sleep screen in
 * dark mode by inverting those images if it's a light image and vice versa"). With the setting on, a light picture is
 * shown inverted while Dark theme is on, and a dark one while it is off; a picture already in the theme's tone is shown
 * as it is. The restart and power-off pictures are left alone: the bridge checks those pixel for pixel.
 */
object ThemePictures {
    /** Draws a picture inverted (alpha kept). */
    val invert = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f)))

    /** Mostly light: the mean luma of a coarse grid over the picture is above middle grey. */
    fun light(b: Bitmap): Boolean {
        val n = 48; var sum = 0L; var count = 0
        for (j in 0 until n) for (i in 0 until n) {
            val p = b.getPixel((i * (b.width - 1)) / (n - 1), (j * (b.height - 1)) / (n - 1))
            val a = (p ushr 24) and 0xff
            val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val bl = p and 0xff
            /* transparent parts show the white page under them */
            val y = (r * 299 + g * 587 + bl * 114) / 1000
            sum += (y * a + 255 * (255 - a)) / 255; count++
        }
        return sum / count > 127
    }

    /** Whether a picture of this tone is shown inverted now: the setting on, and the picture against the theme. */
    fun inverted(ctx: Context, light: Boolean): Boolean = ConfigStore.load(ctx).picturesFollowTheme && Ink.night(ctx) == light

    /** The powered-off picture's own switch: shown inverted when it follows the theme and its tone is against it. The display
     *  service decides the same way (epdbridge.c off_invert, pic_light), so the screen it checks is the one drawn here. */
    fun offInverted(ctx: Context, light: Boolean): Boolean = UserPictures.offInverted(ConfigStore.load(ctx).offPicturesFollowTheme, Ink.night(ctx), light)
}
