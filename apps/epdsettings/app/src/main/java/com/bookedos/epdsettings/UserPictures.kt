// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import java.io.File

/**
 * The pictures the user chose (2026-10-11: "allow end user to set wallpaper and powered off wallpaper, with the
 * option of invert if they'd like to when switching light or dark mode"), kept in the app's device-protected files,
 * where the display service reads the powered-off one too:
 *   wallpaper_user.png    the home wallpaper as chosen, at most 2048 px on its long side; BooxWallpaper covers the screen
 *                         with it as it does with the built-in one
 *   powered_off_user.pgm  the powered-off picture already at the panel's size and in grey (1264 x 1680, cropped to cover):
 *                         SleepActivity draws it 1:1 at a power off, and the display service checks the screen against
 *                         it, paints it if Android did not, and keeps a copy for charger mode (no Android there)
 * Neither there: the built-in pictures. Inverting with the theme is the settings' (ThemePictures).
 */
object UserPictures {
    const val WALLPAPER = "wallpaper_user.png"
    const val POWERED_OFF = "powered_off_user.pgm"
    const val PANEL_W = 1264
    const val PANEL_H = 1680
    private const val WALLPAPER_MAX = 2048

    fun wallpaperFile(ctx: Context) = File(Store.dir(ctx), WALLPAPER)
    fun poweredOffFile(ctx: Context) = File(Store.dir(ctx), POWERED_OFF)

    /** A rectangle in plain numbers (the JVM tests have no android.graphics). */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** The powered-off picture is shown inverted when its switch follows the theme and its tone is against it; the display
     *  service decides the same way (epdbridge.c off_invert). */
    fun offInverted(follow: Boolean, night: Boolean, light: Boolean): Boolean = follow && night == light

    /** The part of a [w] x [h] picture that covers a [tw] x [th] target, centred: the largest rectangle of the target's shape. */
    fun coverCrop(w: Int, h: Int, tw: Int, th: Int): Box {
        // compare w/h with tw/th without rounding: w*th against h*tw
        return if (w.toLong() * th > h.toLong() * tw) {   // wider than the target: full height, the middle columns
            val cw = ((h.toLong() * tw + th / 2) / th).toInt().coerceIn(1, w); val x = (w - cw) / 2
            Box(x, 0, x + cw, h)
        } else {                                           // taller (or the same shape): full width, the middle rows
            val ch = ((w.toLong() * th + tw / 2) / tw).toInt().coerceIn(1, h); val y = (h - ch) / 2
            Box(0, y, w, y + ch)
        }
    }

    /** A grey PGM (P5, maxval 255) of [px], [w] x [h] bytes. */
    fun pgm(w: Int, h: Int, px: ByteArray): ByteArray {
        require(px.size == w * h)
        return "P5\n$w $h\n255\n".toByteArray() + px
    }

    /** A P5 PGM with maxval 255 as written by [pgm]: its width, height and pixels; null for anything else. */
    fun readPgm(b: ByteArray): Triple<Int, Int, ByteArray>? {
        if (b.size < 11 || b[0] != 'P'.code.toByte() || b[1] != '5'.code.toByte()) return null
        var i = 2; val nums = IntArray(3)
        for (k in 0 until 3) {
            while (i < b.size && b[i].toInt().toChar().isWhitespace()) i++
            var v = 0; var digits = 0
            while (i < b.size && b[i].toInt().toChar().isDigit()) { v = v * 10 + (b[i] - '0'.code.toByte()); i++; digits++ }
            if (digits == 0) return null
            nums[k] = v
        }
        i++   // the one whitespace byte after maxval
        val (w, h, mx) = Triple(nums[0], nums[1], nums[2])
        if (mx != 255 || w <= 0 || h <= 0 || b.size - i != w * h) return null
        return Triple(w, h, b.copyOfRange(i, b.size))
    }

    /** The picture's grey (the luma the panel shows), one byte a pixel. */
    fun grey(b: Bitmap): ByteArray {
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return ByteArray(px.size) { i ->
            val p = px[i]; val a = (p ushr 24) and 0xff
            val y = (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
            ((y * a + 255 * (255 - a)) / 255).toByte()   // transparent parts are the white page under them
        }
    }

    private fun decode(ctx: Context, uri: Uri, size: (Int, Int) -> Pair<Int, Int>): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            val (tw, th) = size(info.size.width, info.size.height)
            d.setTargetSize(tw, th); d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    private fun writeAtomically(f: File, data: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.outputStream().use { it.write(data); it.fd.sync() }
        tmp.setReadable(true, false)
        if (!tmp.renameTo(f)) { tmp.delete(); error("could not keep ${f.name}") }
    }

    /** The home wallpaper from [uri], at most 2048 px on its long side. True when kept. */
    fun setWallpaper(ctx: Context, uri: Uri): Boolean = runCatching {
        val b = decode(ctx, uri) { w, h -> val s = minOf(1f, WALLPAPER_MAX.toFloat() / maxOf(w, h)); maxOf(1, (w * s).toInt()) to maxOf(1, (h * s).toInt()) }
        val out = java.io.ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, out); b.recycle()
        writeAtomically(wallpaperFile(ctx), out.toByteArray())
    }.isSuccess

    /** The powered-off picture from [uri]: cropped to cover the panel, at its size, in grey. True when kept. */
    fun setPoweredOff(ctx: Context, uri: Uri): Boolean = runCatching {
        val b = decode(ctx, uri) { w, h -> val s = maxOf(PANEL_W.toFloat() / w, PANEL_H.toFloat() / h); maxOf(PANEL_W, Math.ceil(w * s.toDouble()).toInt()) to maxOf(PANEL_H, Math.ceil(h * s.toDouble()).toInt()) }
        val r = coverCrop(b.width, b.height, PANEL_W, PANEL_H)
        val panel = Bitmap.createBitmap(PANEL_W, PANEL_H, Bitmap.Config.ARGB_8888)
        Canvas(panel).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(b, Rect(r.left, r.top, r.right, r.bottom), Rect(0, 0, PANEL_W, PANEL_H), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)) }
        b.recycle()
        val g = grey(panel); panel.recycle()
        writeAtomically(poweredOffFile(ctx), pgm(PANEL_W, PANEL_H, g))
    }.isSuccess

    fun clearWallpaper(ctx: Context) { wallpaperFile(ctx).delete() }
    fun clearPoweredOff(ctx: Context) { poweredOffFile(ctx).delete() }

    /** The chosen wallpaper, or null for the built-in one. */
    fun wallpaperBitmap(ctx: Context): Bitmap? = wallpaperFile(ctx).takeIf { it.exists() }?.let { runCatching { android.graphics.BitmapFactory.decodeFile(it.path) }.getOrNull() }

    /** The chosen powered-off picture at the panel's size, or null for the built-in one. */
    fun poweredOffBitmap(ctx: Context): Bitmap? {
        val f = poweredOffFile(ctx).takeIf { it.exists() } ?: return null
        val (w, h, px) = readPgm(runCatching { f.readBytes() }.getOrNull() ?: return null) ?: return null
        val argb = IntArray(w * h) { i -> val v = px[i].toInt() and 0xff; (0xff shl 24) or (v shl 16) or (v shl 8) or v }
        return Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
    }
}
