// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import android.view.WindowManager

/**
 * The sleep screen. The panel driver captures frames as SurfaceFlinger commits them, so the
 * only way to leave an image on the panel while the device sleeps is to have Android draw it
 * first: the bridge starts this activity on a power press, waits for the frame, then sleeps.
 * On the next screen-on the activity closes itself so the keyguard is what comes back.
 */
class SleepActivity : Activity() {
    private val wake = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            // gone as soon as the panel is frozen (screen off), so nothing lingers behind the keyguard
            if (intent.action == Intent.ACTION_SCREEN_OFF || intent.action == Intent.ACTION_SCREEN_ON) finish()
        }
    }
    /* Power off as one sequence (2026-09-21): POWERING DOWN for 1.5 s on the glass, then the powered-off picture,
       both drawn by Android so the panel shows exactly what was composed. The bridge sends SHOW_POWERED_OFF once the
       powering-down page has been on the panel for 1.5 s; this view swaps its picture and reports POWERED_OFF_SHOWN when
       that frame has been handed to the compositor. The bridge then checks the composed pixels against the picture,
       gives it one full-quality update and only then shuts down. */
    private var image: PanelImage? = null
    private var poweredOff = false
    private val showPoweredOff = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) { swapToPoweredOff("bridge") }
    }
    private fun swapToPoweredOff(why: String) {
        val v = image ?: return
        if (poweredOff) return
        poweredOff = true
        /* the user's picture (UserPictures, panel-sized, drawn 1:1) or the built-in night one; inverted when its own switch
           follows the theme and its tone is against it, as the bridge decides for the picture it checks (off_invert) */
        val b = UserPictures.poweredOffBitmap(this) ?: raw(R.raw.powered_off)
        v.inverted = b?.let { ThemePictures.offInverted(this, ThemePictures.light(it)) } ?: false; v.bitmap = b
        v.viewTreeObserver.registerFrameCommitCallback { EinkEventService.emit(this, "POWERED_OFF_SHOWN $why") }
        v.invalidate()
    }
    /* res/raw has no density: decodeResource treated the 1264x1680 artwork as 160 dpi and scaled it 2.1x up (38 MB),
       PanelImage scaled it back down, and the panel got a resampled, softer copy. Decoded as it is, it draws 1:1. */
    private fun raw(id: Int): Bitmap? = BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply { inScaled = false })
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        // No swipe-to-reveal here (the old IMMERSIVE_STICKY): the swipe that opens the Quick Panel from an app
        // that hides the status bar also reveals the bar "transiently", and that revealed bar (white icons, the
        // battery percentage in black) stayed composed over the sleep image (2026-09-20). BEHAVIOR_DEFAULT
        // makes this window a target that cannot show transient bars, so the policy aborts them when it takes focus.
        overridePendingTransition(0, 0)
        val v = PanelImage(this).apply {
            // purpose 1/5 = sleep (the sleep image); 2 restart = restarting.png, under which the bridge draws the
            // progress pill once the frame is on the panel; 3 power off = powerdown.png, swapped to powered_off.png on the bridge's SHOW_POWERED_OFF; 4 (a shutdown started elsewhere) = the powered-off image.
            val purpose = intent.getIntExtra("purpose", 1)
            bitmap = if (purpose == 4) UserPictures.poweredOffBitmap(this@SleepActivity) ?: raw(R.raw.powered_off)
                     else raw(when (purpose) { 2 -> R.raw.restarting; 3 -> R.raw.powerdown; else -> R.raw.screen_off })
            /* the sleep picture follows the theme when the setting asks (ThemePictures); the restart and power-off ones
               never do: the bridge checks those against its own copy */
            if (purpose == 1 || purpose == 5) inverted = bitmap?.let { ThemePictures.inverted(this@SleepActivity, ThemePictures.light(it)) } ?: false
            /* the powered-off picture follows the theme (2026-10-11: "if device is in light mode, have a light mode
               version of the wallpaper when off"): inverted, black on white, with Dark theme off; the bridge checks it
               against its powered_off_light.pgm, the same inversion */
            if (purpose == 4) inverted = bitmap?.let { ThemePictures.offInverted(this@SleepActivity, ThemePictures.light(it)) } ?: false
        }
        setContentView(v)
        image = v
        if (intent.getIntExtra("purpose", 1) == 3) {
            val f = IntentFilter("com.bookedos.epdsettings.SHOW_POWERED_OFF")
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(showPoweredOff, f, Context.RECEIVER_EXPORTED) else registerReceiver(showPoweredOff, f)
            v.postDelayed({ swapToPoweredOff("timer") }, 5000)   /* the bridge asks at about 2 s; this only covers a lost request */
        }
        window.decorView.windowInsetsController?.let { c ->
            c.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_DEFAULT
            c.hide(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
        }
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN   /* legacy flags too, without IMMERSIVE_STICKY */
        registerReceiver(wake, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) })
    }
    override fun onResume() { super.onResume(); EinkEventService.emit(this, "SLEEP_SCREEN_SHOWN") }
    override fun onDestroy() { try { unregisterReceiver(wake) } catch (_: Exception) {}; try { unregisterReceiver(showPoweredOff) } catch (_: Exception) {}; super.onDestroy() }
    override fun onBackPressed() { /* the panel is asleep behind this; ignore */ }
}

/* The pictures are portrait artwork for the physical panel. With the display rotated they used to be fitted into a
   sideways window (small, letterboxed), and the bridge's pixel check of the powered-off picture could not match them.
   Drawn turned against the display rotation instead, they land upright and full size on the glass whatever the
   rotation, as on stock: the display at ROTATION_90 turns everything drawn clockwise, so this draws it turned
   counterclockwise by the same angle. */
private class PanelImage(ctx: android.content.Context) : android.view.View(ctx) {
    var bitmap: Bitmap? = null
        set(v) { field = v; invalidate() }
    /** Drawn inverted, on black (the sleep picture following Dark theme). */
    var inverted = false
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        c.drawColor(if (inverted) Color.BLACK else Color.WHITE)
        paint.colorFilter = if (inverted) ThemePictures.invert else null
        val b = bitmap ?: return
        val r = display?.rotation ?: 0
        val w = width.toFloat(); val h = height.toFloat()
        val pw = if (r % 2 == 1) h else w; val ph = if (r % 2 == 1) w else h   /* the view in panel axes */
        val s = minOf(pw / b.width, ph / b.height)
        c.save()
        c.translate(w / 2f, h / 2f); c.rotate(-90f * r); c.scale(s, s)
        c.drawBitmap(b, -b.width / 2f, -b.height / 2f, paint)
        c.restore()
    }
}
