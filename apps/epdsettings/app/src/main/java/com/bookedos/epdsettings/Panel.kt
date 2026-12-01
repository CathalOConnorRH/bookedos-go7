// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.io.File

/**
 * The control panel that opens over the pull-down shade from the E-Ink tile
 * (TileService.showDialog). Classic views, black on white, big touch targets.
 * Every change is written to the config file at once; the bridge applies it within a second.
 */
object Panel {
    private fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun build(ctx: Context, onOpenApp: () -> Unit): Dialog {
        var config = ConfigStore.load(ctx)
        fun save(c: Config) { config = c; ConfigStore.save(ctx, c) }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ink.bg(ctx))
            setPadding(dp(ctx, 24), dp(ctx, 20), dp(ctx, 24), dp(ctx, 16))
        }
        fun title(text: String, size: Float = 20f) = TextView(ctx).apply {
            this.text = text; textSize = size; setTextColor(Ink.fg(ctx)); typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(ctx, 10), 0, dp(ctx, 4))
        }.also { root.addView(it) }
        fun note(text: String) = TextView(ctx).apply {
            this.text = text; textSize = 14f; setTextColor(Ink.fg(ctx))
        }.also { root.addView(it) }

        // header row: title left, close X right
        val header = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(ctx).apply {
            text = "E-Ink"; textSize = 24f; setTextColor(Ink.fg(ctx)); typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val closeButton = Button(ctx).apply {
            text = "\u2715"; textSize = 22f; isAllCaps = false; setTextColor(Ink.fg(ctx)); setBackgroundColor(Ink.bg(ctx))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 64), dp(ctx, 56))
            contentDescription = "Close"
        }
        header.addView(closeButton)
        root.addView(header)

        // Refresh mode: one row of four buttons, the current one filled.
        title("Refresh mode")
        val modeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        // Mode.shown, not Mode.entries: "Web browser" is marked hidden because it is a per-app
        // experiment, not something to run the whole reader in, and every other screen honours that.
        // This dialog was offering it as a system-wide default and squeezing five buttons into a row.
        var modeNote: TextView? = null
        Mode.shown.forEach { m ->
            Button(ctx).apply {
                text = m.title; isAllCaps = false; textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(ctx, 6) }
                // The description under the buttons was built once and never updated, so after a tap
                // it described a different mode from the one highlighted.
                setOnClickListener { save(config.copy(mode = m)); paintModes(modeRow, config.mode); modeNote?.text = m.blurb }
                tag = m
            }.also { modeRow.addView(it) }
        }
        root.addView(modeRow)
        paintModes(modeRow, config.mode)
        modeNote = note(config.mode.blurb)

        // Sliders write straight through; the label shows the live value.
        fun slider(label: String, initial: Int, max: Int, onValue: (Int) -> Unit) {
            val t = title(label, 18f)
            // The bar follows the finger; the file is written at most every 150 ms while dragging, and once
            // more when the finger lifts, and only on a real integer change.
            var lastSaved = initial
            lateinit var bar: SeekBar
            val debounce = android.os.Handler(ctx.mainLooper)
            fun commit(v: Int) { debounce.removeCallbacksAndMessages(null); if (v != lastSaved) { lastSaved = v; onValue(v) } }
            fun set(v: Int) { val c = v.coerceIn(0, max); bar.progress = c; commit(c) }
            fun step(text: String, tap: () -> Unit, hold: () -> Unit) = Button(ctx).apply {
                this.text = text; textSize = 22f; isAllCaps = false; setTextColor(Ink.fg(ctx)); setBackgroundColor(Ink.bg(ctx))
                layoutParams = LinearLayout.LayoutParams(dp(ctx, 56), dp(ctx, 56))
                setOnClickListener { tap() }; setOnLongClickListener { hold(); true }
            }
            bar = SeekBar(ctx).apply {
                this.max = max; progress = initial
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                        if (fromUser) { debounce.removeCallbacksAndMessages(null); debounce.postDelayed({ commit(p) }, 150) }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar) {}
                    override fun onStopTrackingTouch(sb: SeekBar) { commit(sb.progress) }
                })
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            /* [-] bar [+]: tap steps by one, hold - is off, hold + is the maximum */
            root.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(step("\u2212", { set(bar.progress - 1) }, { set(0) })); addView(bar); addView(step("+", { set(bar.progress + 1) }, { set(max) }))
            })
        }
        val ls = shownLightScope(ctx)
        slider("Brightness", config.lightOf(ls).first, 32) { save(config.withLight(ls, c = it)) }
        slider("Warmth", config.lightOf(ls).second, 32) { save(config.withLight(ls, w = it)) }

        // Actions.
        val actions = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(0, dp(ctx, 12), 0, 0) }
        actions.addView(Button(ctx).apply {
            text = "Clean screen"; isAllCaps = false; textSize = 16f
            setOnClickListener {
                Store.touchRefresh(ctx)
            }
        })
        actions.addView(Button(ctx).apply {
            text = "All settings"; isAllCaps = false; textSize = 16f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(ctx, 8) }
            setOnClickListener { onOpenApp() }
        })
        root.addView(actions)

        val dialog = Dialog(ctx, android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar).apply {
            setContentView(root)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        closeButton.setOnClickListener { dialog.dismiss() }
        return dialog
    }

    private fun paintModes(row: LinearLayout, current: Mode) {
        for (i in 0 until row.childCount) {
            val b = row.getChildAt(i) as Button
            val selected = b.tag == current
            b.setBackgroundColor(if (selected) Ink.fg(b.context) else Ink.bg(b.context))
            b.setTextColor(if (selected) Ink.bg(b.context) else Ink.fg(b.context))
        }
    }
}
