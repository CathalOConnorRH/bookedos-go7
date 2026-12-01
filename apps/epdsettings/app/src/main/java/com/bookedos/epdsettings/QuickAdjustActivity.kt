// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Button-driven adjustments. While this page is in front the bridge turns the side buttons into
 * its keys: tap = up / down (VOLUME_UP / VOLUME_DOWN), hold = ENTER, both held = ESC.
 * List: up/down move the highlight, ENTER opens the row (or Done / Cancel). In a row: up/down change the
 * value, applied at once so you see it; ENTER keeps it, ESC restores that row. ESC on the list restores
 * everything and closes. Touch works too. The scope is the app that was in front (state file "fg").
 */
class QuickAdjustActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private var original = Config()
    private var config = Config()
    private var pkg = "*"
    private var label = "Device"
    private var row = 0
    private var editing = false
    private var rowOriginal: Config? = null
    /* the names Settings uses since the 2026-11-14 redesign: Darker ink, Brightness, Refresh (the four styles), Style */
    private val rows = listOf("Darker ink", "Brightness", "Warmth", "Refresh", "Style", "Done", "Cancel")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    /** The page's two inks: black on white, or white on black in Dark theme ([Ink]). */
    private val ink get() = Ink.fg(this)
    private val paper get() = Ink.bg(this)
    private fun value(i: Int): String = when (i) {
        0 -> when (config.scope(pkg).enh) { "text" -> "Text"; "all" -> "Everything"; else -> "Off" }
        1 -> bar(config.lightOf(pkg).first)
        2 -> bar(config.lightOf(pkg).second)
        3 -> RefreshStyle.title(config, pkg)
        4 -> config.presetOf[pkg]?.let { if (it == "Night") "Inverted reading" else it } ?: "Custom"
        else -> ""
    }
    /** a text bar instead of a number: 8 cells, filled by level */
    private fun bar(v: Int): String { val n = (v * 8 + 16) / 32; return "\u25A0".repeat(n) + "\u25A1".repeat(8 - n) }
    private fun step(i: Int, up: Boolean) {
        val s = config.scope(pkg)
        config = when (i) {
            0 -> { val order = listOf("off", "text", "all"); val n = (order.indexOf(s.enh) + if (up) 1 else -1).coerceIn(0, 2); config.withScopeEnh(pkg, enh = order[n]) }
            1 -> config.withShownLight(pkg, c = (config.lightOf(pkg).first + if (up) 2 else -2).coerceIn(0, 32))
            2 -> config.withShownLight(pkg, w = (config.lightOf(pkg).second + if (up) 2 else -2).coerceIn(0, 32))
            3 -> { val keys = (if (pkg == "*") RefreshStyle.device else RefreshStyle.app).map { it.key }; val n = (keys.indexOf(RefreshStyle.current(config, pkg)).coerceAtLeast(0) + if (up) 1 else -1).coerceIn(0, keys.size - 1); RefreshStyle.apply(config, pkg, keys[n]) }
            4 -> { val ps = Profile.presets; val n = (ps.indexOfFirst { it.name == config.presetOf[pkg] } + if (up) 1 else -1).coerceIn(0, ps.size - 1); config.applyStyle(pkg, ps[n]) }
            else -> config
        }
        ConfigStore.save(this, config)   // live: the bridge applies it within a second
        render()
    }
    private fun render() {
        list.removeAllViews()
        rows.forEachIndexed { i, name ->
            val sel = i == row
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setStroke(dp(if (sel) 4 else 2), ink); setColor(if (sel && editing) ink else paper) }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
                setOnClickListener { row = i; if (i >= 5) activate() else if (!editing) activate() else { editing = false; rowOriginal = null; render() } }
            }
            val fg = if (sel && editing) paper else ink
            r.addView(TextView(this).apply { text = name; textSize = 20f; setTextColor(fg); typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) })
            r.addView(TextView(this).apply { text = value(i); textSize = 20f; setTextColor(fg); typeface = Typeface.DEFAULT_BOLD })
            list.addView(r)
        }
        status.text = if (editing) "Tap: change · Hold: keep · Both: put back" else "Tap: move · Hold: open"
    }
    private fun activate() {
        when (row) {
            5 -> { finish() }
            6 -> { ConfigStore.save(this, original); finish() }
            else -> if (!editing) { editing = true; rowOriginal = config; render() } else { editing = false; rowOriginal = null; render() }
        }
    }
    private fun cancelRow() {
        if (editing) { rowOriginal?.let { config = it; ConfigStore.save(this, it) }; editing = false; rowOriginal = null; render() }
        else { ConfigStore.save(this, original); finish() }
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> { if (editing) step(row, true) else { row = (row - 1).coerceAtLeast(0); render() }; return true }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { if (editing) step(row, false) else { row = (row + 1).coerceAtMost(rows.size - 1); render() }; return true }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> { activate(); return true }
            KeyEvent.KEYCODE_ESCAPE -> { cancelRow(); return true }
            KeyEvent.KEYCODE_BACK -> { cancelRow(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)
        original = ConfigStore.load(this); config = original
        val st = try { Store.file(this, "state").readLines().associate { it.substringBefore('=') to it.substringAfter('=', "") } } catch (_: Exception) { emptyMap() }
        pkg = intent.getStringExtra("pkg") ?: st["fg"]?.takeIf { it.isNotBlank() && it != packageName && !it.contains("launcher") } ?: "*"
        label = if (pkg == "*") "Device" else try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(paper); setPadding(dp(24), dp(28), dp(24), dp(20)) }
        root.addView(TextView(this).apply { text = "Quick adjustments"; textSize = 26f; setTextColor(ink); typeface = Typeface.DEFAULT_BOLD })
        root.addView(TextView(this).apply { text = label; textSize = 16f; setTextColor(ink); setPadding(0, dp(4), 0, dp(16)) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        status = TextView(this).apply { textSize = 15f; setTextColor(ink); setPadding(0, dp(10), 0, 0) }
        root.addView(status)
        setContentView(root)
        render()
    }
}
