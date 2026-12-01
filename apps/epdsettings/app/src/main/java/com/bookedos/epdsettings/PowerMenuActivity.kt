// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The reader's own power menu (the bridge opens it on a long press). Every choice goes
 * through the bridge so the sleep screen is on the panel before Android sleeps, restarts or
 * shuts down: the panel keeps that image while the unit is off.
 */
class PowerMenuActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    /** The card's two inks: black on white, or white on black in Dark theme ([Ink]). */
    private val ink get() = Ink.fg(this)
    private val paper get() = Ink.bg(this)
    /** One choice: a big outlined tile, icon on the left, label. all outlined, none filled (2026-09-17). */
    private fun choice(icon: Int, label: String, filled: Boolean, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(14), dp(18), dp(14))
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setStroke(dp(3), ink); setColor(if (filled) ink else paper) }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
        val fgc = if (filled) paper else ink
        addView(ImageView(this@PowerMenuActivity).apply { setImageResource(icon); setColorFilter(fgc); layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(16) } })
        addView(TextView(this@PowerMenuActivity).apply { text = label; textSize = 22f; setTextColor(fgc); typeface = Typeface.DEFAULT_BOLD; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) })
        setOnClickListener { onClick() }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
        overridePendingTransition(0, 0)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        // a card in the middle of the page; the page behind stays visible (translucent theme) and a tap on it cancels
        /* the translucent theme from the manifest only applies after a reboot (the package manager keeps the old
           manifest until then); with the opaque theme a transparent page would render black, so it is white */
        val translucent = obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent)).let { a -> val v = a.getBoolean(0, false); a.recycle(); v }
        val root = FrameLayout(this).apply { setBackgroundColor(if (translucent) Color.TRANSPARENT else paper); setOnClickListener { finish() } }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(26), dp(24), dp(22))
            background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setStroke(dp(3), ink); setColor(paper) }
            layoutParams = FrameLayout.LayoutParams(dp(300), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            isClickable = true   /* taps on the card stay on the card */
        }
        card.addView(choice(R.drawable.ic_tile_sleep, "Sleep", false) { EinkEventService.emit(this, "SLEEP_REQUEST"); finish() })
        card.addView(choice(R.drawable.zz_ic_restart, "Restart", false) { EinkEventService.emit(this, "REBOOT"); finish() })
        card.addView(choice(R.drawable.ic_tile_power, "Power off", false) { EinkEventService.emit(this, "POWER_OFF"); finish() })
        card.addView(TextView(this).apply {
            text = "Cancel"; textSize = 18f; setTextColor(ink); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; letterSpacing = 0.06f
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setStroke(dp(2), ink); setColor(paper) }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54)).apply { topMargin = dp(4) }
            setOnClickListener { finish() }
        })
        root.addView(card)
        setContentView(root)
    }
    override fun onBackPressed() { finish() }
}
