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
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder

/**
 * The home wallpaper as a tiny live wallpaper: the square artwork drawn scaled to cover the
 * surface and centred, in whichever orientation the surface has. The stock image wallpaper
 * pans a launcher-sized (two-screen-wide) canvas and parks it on the left page, which clipped
 * the design in portrait and zoomed it in landscape; this one ignores offsets entirely.
 * Colours are reported as the picture's own tone, so the launcher and bars keep dark text over
 * the light artwork. With "Wallpaper and sleep screen follow theme" on, the artwork is shown
 * inverted against the theme (ThemePictures) and the colours say dark, for light labels. The built-in robot has a picture
 * of its own for that (res/raw/wallpaper_dark.png, mid greys on black): inverted, its light greys came out too faint.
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
        /** The robot's turn on the home screen (2026-12-02, the owner: "make this wallpaper animated ... rotate horizontally"),
         *  after a wake or a boot only: on unless switched off in E-Ink Settings > Wallpaper. Kept in the app's own preferences. */
        fun turns(c: android.content.Context) = prefs(c).getBoolean("turn", true)
        fun setTurns(c: android.content.Context, on: Boolean) { prefs(c).edit().putBoolean("turn", on).apply() }

        /** The wallpaper's preferences, in the storage Android opens before the user is unlocked: the engine starts at boot
         *  ahead of the unlock, and the app's usual storage throws there. 0.1.12 read it in onCreate and crashed the whole
         *  E-Ink Settings process at every start, the side pull-downs and the display rules with it (2026-12-03, a user on
         *  1.1.4: "E-ink Settings keeps stopping"). After the unlock, a value kept only in the old place is copied over, key
         *  by key: a boot before the unlock may already have written turned_boot here, and the user's "off" for the turn
         *  must still come across (review 2026-12-03, item 2). Marked done only when the copy was written. */
        @Volatile private var merged = false
        fun prefs(c: android.content.Context): android.content.SharedPreferences {
            val p = c.createDeviceProtectedStorageContext().getSharedPreferences("wallpaper", 0)
            if (!merged && c.getSystemService(android.os.UserManager::class.java)?.isUserUnlocked == true) {
                try {
                    val e = p.edit()
                    for ((k, v) in c.getSharedPreferences("wallpaper", 0).all) {
                        if (p.contains(k)) continue
                        when (v) {
                            is Boolean -> e.putBoolean(k, v)
                            is Int -> e.putInt(k, v)
                            is Long -> e.putLong(k, v)
                            is Float -> e.putFloat(k, v)
                            is String -> e.putString(k, v)
                        }
                    }
                    if (e.commit()) merged = true
                } catch (_: Exception) {}
            }
            return p
        }
    }

    inner class Art : Engine() {
        private var art: Bitmap? = null
        private var artLight = true
        private var shownInverted = false
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var custom = false   /* the user's own picture: it never turns */
        /* The built-in robot in Dark theme (2026-12-02, the owner: "you can barely see it after it stops"): its own picture,
           mid greys on black (render.sh ... dark), in place of the light one inverted. Read the first time it is shown. */
        private var dark: Bitmap? = null
        private fun darkArt(): Bitmap? = dark ?: try { resources.openRawResource(R.raw.wallpaper_dark).use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }.also { dark = it }
        private val wire: Wire? by lazy { try { resources.openRawResource(R.raw.robot_wire).use { Wire.read(it.readBytes().decodeToString()) } } catch (_: Exception) { null } }
        private val ui = Handler(Looper.getMainLooper())
        private var turnStart = 0L   /* uptime the turn began, 0 = still */
        private val ink = Paint().apply { style = Paint.Style.STROKE; isAntiAlias = false; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
        /* the turn: one eased full turn of TURN_MS, a frame every FRAME_MS (the panel's fast black-and-white update takes
           about that long; the daemon sends the newest frame when it is busy), then the grey picture again */
        private val tick = object : Runnable { override fun run() {
            if (turnStart == 0L) return
            val e = SystemClock.uptimeMillis() - turnStart
            /* the box off first, the grey picture a moment later: drawn with the box still on, it went out in black and white */
            if (e >= TURN_MS) { turnStart = 0L; draw(surfaceHolder, 1f); box(false); ui.postDelayed(still, STILL_AFTER_MS); return }
            draw(surfaceHolder, e.toFloat() / TURN_MS)
            ui.postDelayed(this, FRAME_MS)
        } }
        private val still = Runnable { if (turnStart == 0L) draw(surfaceHolder) }
        /* The turn is due only after the screen wakes and on the first home screen after a power-up or restart (2026-12-02,
           the owner: "only be animated when waking up the device or after power up or reboot"); otherwise coming home shows
           the still picture. Due until the deadline, so a home screen that shows a little after the wake still gets it. */
        private var dueUntil = 0L   /* elapsedRealtime the due turn lapses, 0 = none due */
        private val wake = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                dueUntil = if (i.action == android.content.Intent.ACTION_SCREEN_ON) SystemClock.elapsedRealtime() + WAKE_WINDOW_MS else 0L
            }
        }
        private fun bootCount() = android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0)
        private val begin = Runnable {
            if (!isVisible || custom || wire == null || !turns(this@BooxWallpaper)) return@Runnable
            if (dueUntil == 0L || SystemClock.elapsedRealtime() > dueUntil) return@Runnable
            dueUntil = 0L
            prefs(this@BooxWallpaper).edit().putInt("turned_boot", bootCount()).apply()
            turnStart = SystemClock.uptimeMillis(); box(true); tick.run()
        }
        /* The daemon sends the frames inside this box as fast black-and-white updates, nothing else of the screen, while the
           launcher is in front ("ANIM_BOX l t r b <pkg>"; it lapses by itself after 8 s). Portrait only: the daemon maps
           the box from the portrait screen. "off" hands the still picture back to the usual quality pass. */
        private var boxSent = false
        private fun box(on: Boolean) {
            val wf = wire ?: return
            if (!on) { if (boxSent) { boxSent = false; EinkEventService.emit(this@BooxWallpaper, "ANIM_BOX off") }; return }
            val f = surfaceHolder.surfaceFrame; val w = f.width().toFloat(); val h = f.height().toFloat()
            if (w <= 0f || w >= h) return
            val s = maxOf(w / wf.size, h / wf.size); val ox = (w - wf.size * s) / 2f; val oy = (h - wf.size * s) / 2f
            val r = wf.bounds()
            val l = maxOf(0, (ox + r.left * s).toInt() - 8); val tp = maxOf(0, (oy + r.top * s).toInt() - 8)
            val rt = minOf(w.toInt(), (ox + r.right * s).toInt() + 8); val bt = minOf(h.toInt(), (oy + r.bottom * s).toInt() + 8)
            boxSent = true; EinkEventService.emit(this@BooxWallpaper, "ANIM_BOX $l $tp $rt $bt com.android.launcher3")
        }

        override fun onCreate(holder: SurfaceHolder) {
            super.onCreate(holder)
            load()
            shownInverted = ThemePictures.inverted(this@BooxWallpaper, artLight)
            setOffsetNotificationsEnabled(false)
            notifyColorsChanged()   /* the system only asks for colours after this; without it they stay null and the bars/labels go white */
            registerReceiver(wake, android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_SCREEN_ON); addAction(android.content.Intent.ACTION_SCREEN_OFF)
            }, android.content.Context.RECEIVER_NOT_EXPORTED)
            /* a new boot: due once, kept by boot count so an engine made again later in the same boot does not turn */
            if (prefs(this@BooxWallpaper).getInt("turned_boot", -1) != bootCount()) dueUntil = SystemClock.elapsedRealtime() + BOOT_WINDOW_MS
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { draw(holder) }
        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) { draw(holder) }
        override fun onVisibilityChanged(visible: Boolean) {
            ui.removeCallbacks(begin); ui.removeCallbacks(tick); ui.removeCallbacks(still)
            if (visible) { turnStart = 0L; update(); ui.postDelayed(begin, TURN_DELAY_MS) }
            else if (turnStart != 0L) { turnStart = 0L; box(false); draw(surfaceHolder) }   /* left mid-turn: the still picture under the next app */
        }
        override fun onOffsetsChanged(x: Float, y: Float, xs: Float, ys: Float, xp: Int, yp: Int) { /* deliberately ignored */ }

        /** The user's picture (UserPictures), or the built-in one: the BookedOS robot as a light grey wireframe on white
         *  (2026-12-02, tools/illustrations/wallpaper-robot; the book artwork before it was removed the same day). */
        private fun load() {
            art = UserPictures.wallpaperBitmap(this@BooxWallpaper).also { custom = it != null }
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

        /** [turn] null: the picture as it is; 0..1: the robot's wireframe that far through its turn, in plain ink lines
         *  (the fast updates that carry the frames show black and white only; the grey picture comes back at the end). */
        private fun draw(holder: SurfaceHolder, turn: Float? = null) {
            val c: Canvas = try { holder.lockCanvas() } catch (_: Exception) { null } ?: return
            try {
                c.drawColor(if (shownInverted) Color.BLACK else Color.WHITE)
                val w = c.width.toFloat(); val h = c.height.toFloat()
                val wf = wire
                if (turn != null && wf != null) {
                    val s = maxOf(w / wf.size, h / wf.size)
                    c.translate((w - wf.size * s) / 2f, (h - wf.size * s) / 2f); c.scale(s, s)
                    /* eased: slow away, quick through the side views, slow into the rest */
                    val e = (1 - Math.cos(Math.PI * turn)) / 2
                    ink.color = if (shownInverted) Color.WHITE else Color.BLACK
                    wf.draw(c, ink, wf.yaw + 360.0 * e)
                    return
                }
                val d = if (shownInverted && !custom) darkArt() else null
                val b = d ?: art ?: return
                paint.colorFilter = if (shownInverted && d == null) ThemePictures.invert else null
                val s = maxOf(w / b.width, h / b.height)   // cover
                val m = Matrix().apply { setScale(s, s); postTranslate((w - b.width * s) / 2f, (h - b.height * s) / 2f) }
                c.drawBitmap(b, m, paint)
            } finally { holder.unlockCanvasAndPost(c) }
        }

        /* fromBitmap also derives the "supports dark text" hint from the light image; the plain constructor does not, and then
           SystemUI paints white icons. Shown inverted, the picture is the opposite tone: said so, for labels to match. */
        override fun onComputeColors(): WallpaperColors? {
            val b = art ?: return if (shownInverted) WallpaperColors(Color.valueOf(Color.BLACK), null, null, WallpaperColors.HINT_SUPPORTS_DARK_THEME)
                               else WallpaperColors(Color.valueOf(Color.WHITE), null, null, WallpaperColors.HINT_SUPPORTS_DARK_TEXT)
            if (!shownInverted) return WallpaperColors.fromBitmap(b)
            return if (artLight) WallpaperColors(Color.valueOf(Color.BLACK), null, null, WallpaperColors.HINT_SUPPORTS_DARK_THEME)
                   else WallpaperColors(Color.valueOf(Color.WHITE), null, null, WallpaperColors.HINT_SUPPORTS_DARK_TEXT)
        }

        override fun onDestroy() { try { unregisterReceiver(wake) } catch (_: Exception) {}; ui.removeCallbacks(begin); ui.removeCallbacks(tick); ui.removeCallbacks(still); turnStart = 0L; box(false); if (live === this) live = null; art?.recycle(); art = null; dark?.recycle(); dark = null; super.onDestroy() }
    }
}

private const val TURN_MS = 4200L
private const val WAKE_WINDOW_MS = 15_000L    /* a home screen this soon after the screen wakes gets the turn */
private const val BOOT_WINDOW_MS = 180_000L   /* the first home screen after a boot, which can take a while to settle */
private const val FRAME_MS = 120L
private const val TURN_DELAY_MS = 2400L   /* after the home screen shows, its arrival cleans (a deep pass, then GC16) and the daemon's
                                            look at the screen after them (about 2.3 s): frames sent during them waited 0.8 s each */
private const val STILL_AFTER_MS = 250L

/** The robot as the wireframe the still picture was drawn from (res/raw/robot_wire.json, written by
 *  tools/illustrations/wallpaper-robot/render.sh ... model): outlines and ribs in picture pixels round the robot's centre,
 *  and the view (yaw, pitch, depth, perspective) the picture used, so the turn starts and ends on the picture. */
internal class Wire(val size: Float, val cx: Float, val cy: Float, val f: Double, val depth: Double, val yaw: Double, val pitch: Double,
                    val loops: List<FloatArray>, val ribs: FloatArray) {
    private val path = Path()
    fun draw(c: Canvas, p: Paint, yawDeg: Double) {
        val a = Math.toRadians(yawDeg); val ca = Math.cos(a); val sa = Math.sin(a)
        val b = Math.toRadians(pitch); val cb = Math.cos(b); val sb = Math.sin(b)
        val out = FloatArray(2)
        fun pr(x: Float, y: Float, z: Double) {
            val x1 = x * ca + z * sa; val z1 = -x * sa + z * ca
            val y2 = y * cb - z1 * sb; val z2 = y * sb + z1 * cb
            val k = f / (f - z2); out[0] = (cx + x1 * k).toFloat(); out[1] = (cy + y2 * k).toFloat()
        }
        fun face(z: Double) { for (l in loops) { path.rewind(); var i = 0
            while (i < l.size) { pr(l[i], l[i + 1], z); if (i == 0) path.moveTo(out[0], out[1]) else path.lineTo(out[0], out[1]); i += 2 }
            path.close(); c.drawPath(path, p) } }
        p.strokeWidth = 2.5f; face(-depth / 2)
        var i = 0; while (i < ribs.size) { pr(ribs[i], ribs[i + 1], -depth / 2); val x0 = out[0]; val y0 = out[1]
            pr(ribs[i], ribs[i + 1], depth / 2); c.drawLine(x0, y0, out[0], out[1], p); i += 2 }
        p.strokeWidth = 5f; face(depth / 2)
    }
    /** Everything the turn ever covers, in picture pixels: the outlines' corners at 36 angles round the turn. */
    fun bounds(): android.graphics.RectF {
        val r = android.graphics.RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        val bp = Math.toRadians(pitch); val cb = Math.cos(bp); val sb = Math.sin(bp)
        for (k in 0 until 36) { val a = Math.toRadians(yaw + k * 10.0); val ca = Math.cos(a); val sa = Math.sin(a)
            for (z in doubleArrayOf(-depth / 2, depth / 2)) for (l in loops) { var i = 0; while (i < l.size) {
                val x1 = l[i] * ca + z * sa; val z1 = -l[i] * sa + z * ca; val y2 = l[i + 1] * cb - z1 * sb; val z2 = l[i + 1] * sb + z1 * cb
                val kk = f / (f - z2); val px = (cx + x1 * kk).toFloat(); val py = (cy + y2 * kk).toFloat()
                r.union(px, py); i += 2 } } }
        return r
    }
    companion object {
        fun read(json: String): Wire {
            val o = org.json.JSONObject(json)
            fun arr(a: org.json.JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
            val ls = o.getJSONArray("loops")
            return Wire(o.getDouble("size").toFloat(), o.getDouble("cx").toFloat(), o.getDouble("cy").toFloat(), o.getDouble("f"),
                o.getDouble("depth"), o.getDouble("yaw"), o.getDouble("pitch"), List(ls.length()) { arr(ls.getJSONArray(it)) }, arr(o.getJSONArray("ribs")))
        }
    }
}
