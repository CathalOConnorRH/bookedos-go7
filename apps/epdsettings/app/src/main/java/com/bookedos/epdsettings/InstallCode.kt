// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The installer's check code on setup's first screen, between the tagline and "Let's set you up" (2026-12-03: it was
 * only a notification, and notifications are hidden until setup is done, so nobody installing could read it). The
 * updater has the code (NoticeProvider, "install_code") about a minute after the first start, so it is asked every few
 * seconds while the screen is up. Nothing shows when there is no code (a factory reset, a tablet set up already).
 */
class InstallCode(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var slot: Rect? = null
    private var code = ""
    private var asking = false
    private val ask = object : Runnable {
        override fun run() {
            if (slot == null || code.isNotEmpty() || asking) return
            asking = true
            Thread {
                val got = try { context.contentResolver.call(SOURCE, "install_code", null, null)?.getString("code") ?: "" } catch (_: Exception) { "" }
                main.post { asking = false; code = got; draw(); if (got.isEmpty() && slot != null) main.postDelayed(this, 3000) }
            }.start()
        }
    }

    /** The free space on the welcome page in screen pixels, or null when another screen is in front. */
    fun place(at: Rect?) {
        if (at == slot) return
        slot = at
        main.removeCallbacks(ask)
        draw()
        if (at != null && code.isEmpty()) main.post(ask)
    }

    private fun draw() {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        view?.let { try { wm.removeView(it) } catch (_: Exception) {} }; view = null
        val at = slot ?: return
        if (code.length != 6) return
        try {
            val v = card(context, code)
            v.measure(View.MeasureSpec.makeMeasureSpec(at.width(), View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val lp = WindowManager.LayoutParams(v.measuredWidth, v.measuredHeight, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT)
            lp.fitInsetsTypes = 0
            lp.gravity = Gravity.TOP or Gravity.LEFT
            lp.x = at.centerX() - v.measuredWidth / 2
            lp.y = at.centerY() - v.measuredHeight / 2
            wm.addView(v, lp); view = v
            Log.i("EinkEvents", "install check code shown on the setup screen at ${lp.x},${lp.y}")
        } catch (e: Exception) { Log.w("EinkEvents", "install check code", e) }
    }

    companion object {
        private val SOURCE: Uri = Uri.parse("content://com.bookedos.updater.notice")

        fun card(context: Context, code: String): View {
            val d = context.resources.displayMetrics.density
            fun line(words: String, size: Float, weight: Int) = TextView(context).apply {
                text = words; textSize = size; setTextColor(Ink.fg(context)); gravity = Gravity.CENTER; maxLines = 1
                typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), weight, false)
            }
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setBackgroundColor(Ink.bg(context))          // the animation's lines stay out from behind the digits
                setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), (10 * d).toInt())
                addView(line("Type this code on your computer", 16f, 400))
                addView(line("${code.substring(0, 3)} ${code.substring(3)}", 44f, 600))
            }
        }

        /** The free space between the tagline's bottom and the title's top, inside the page's box. */
        fun slot(box: Rect, taglineBottom: Int?, titleTop: Int?): Rect? {
            val top = taglineBottom?.takeIf { it in box.top..box.bottom } ?: (box.top + box.height() * 2 / 5)
            val bottom = titleTop?.takeIf { it in top..box.bottom } ?: (box.top + box.height() * 7 / 10)
            return Rect(box.left, top, box.right, bottom).takeIf { it.width() > 0 && it.height() > 0 }
        }
    }
}
