// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.clock.engine.Clocks
import com.bookedos.clock.engine.Timers
import com.bookedos.clock.model.DurationEntry
import com.bookedos.clock.model.TimerState

/**
 * The countdown timer (plan section 6, and R2 for its states).
 *
 * Idle: its length typed on the keyboard's number pad in three fields, hours, minutes, seconds (2026-09-23:
 * "keyboard entry, not a grid and not on-screen number buttons"; no step buttons), or one of six quick lengths in a 3 x 2
 * grid (1, 3, 5, 10, 15, 30 min, the last custom length in the place of 3 min). Start is in the action area.
 * Running: what is left, large, with "Ends 1:01 PM"; one small panel region a second (see [Panel]). Pause and Cancel.
 * Paused: Resume and Reset. Cancel or Reset with time left asks first, in the action area itself.
 * Finished: "Time is up" (or Expired, when it ran out while the device was off) until Done.
 */
class TimerPage(host: MainActivity) : MainActivity.Page(host) {

    override val title = "Timer"
    private val ctx = host
    private val main = Handler(Looper.getMainLooper())
    private val box = Design.vertical(ctx).apply {
        gravity = Gravity.CENTER
        layoutParams = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    // Scrolls only if the keyboard and the largest type leave too little room; otherwise the content sits centred.
    override val view: View = Design.scroll(ctx, box)
    override val action: LinearLayout = Design.actionRow(ctx)
    private var shown = false
    private var actionMode = ""
    /** Cancel or Reset was tapped with time left: the action area asks before it acts. */
    private var confirming = false

    /** What is being typed. Starts from the last length used; kept here, not in the store, until Start. */
    private var entry = DurationEntry(host.store.timer.durationMs)
    private var wasIdle = true

    override fun render() {
        main.removeCallbacks(tick)
        val t = host.store.timer
        if (!t.active) confirming = false
        if (t.idle) {
            // Back from a run: the fields start again from the length just used.
            if (!wasIdle) entry = DurationEntry(t.durationMs)
            wasIdle = true
            // The setup is built once and kept, so a redraw never takes the keyboard's field away mid-typing.
            if (setup.parent == null) { box.removeAllViews(); box.addView(setup) }
            renderSetup()
        } else {
            wasIdle = false
            host.hideKeyboard()
            if (run.parent == null) { box.removeAllViews(); box.addView(run) }
            renderRun(t)
        }
        renderActions(t)
        if (shown && t.running) schedule()
    }

    override fun onShow() { shown = true; render() }
    override fun onHide() { shown = false; main.removeCallbacks(tick) }

    private fun set(v: TextView, s: String) { if (v.text.toString() != s) v.text = s }

    // ------------------------------------------------------------------ setting it

    private val fields = DurationEntry.Field.entries.associateWith { f ->
        Design.NumberField(ctx, 52f, 92f, when (f) { DurationEntry.Field.HOURS -> "Hours"; DurationEntry.Field.MINUTES -> "Minutes"; else -> "Seconds" },
            last = f == DurationEntry.Field.SECONDS).apply {
            onDigits = { digits ->
                if (entry.field != f) entry.tap(f)
                digits.forEach { entry.digit(it - '0') }
                post { renderSetup(); renderActions(host.store.timer) }
            }
            onDelete = { entry.backspace(); post { renderSetup(); renderActions(host.store.timer) } }
            onPicked = { entry.tap(f) }
            onFocus = { renderSetup() }
            onAction = { if (f == DurationEntry.Field.SECONDS) host.hideKeyboard() else { entry.next(); renderSetup() } }
        }
    }

    /** The 3 x 2 quick lengths, outlined; the one the fields hold now is filled. */
    private val presets = List(6) { i ->
        Design.text(ctx, "", 16f, 500).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, Design.dp(ctx, 52f), 1f).apply { if (i % 3 > 0) leftMargin = Design.dp(ctx, 10f) }
            isClickable = true
            setOnClickListener { entry.set(host.store.timer.presets()[i]); renderSetup(); renderActions(host.store.timer) }
        }
    }

    private val setup: LinearLayout = Design.vertical(ctx).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        layoutParams = Design.matchWrap()
        addView(Design.horizontal(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(0, Design.dp(ctx, 8f), 0, Design.dp(ctx, 28f))
            DurationEntry.Field.entries.forEachIndexed { i, f ->
                if (i > 0) addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(Design.dp(ctx, 10f), 1) })
                addView(fields.getValue(f))
                addView(Design.text(ctx, when (f) { DurationEntry.Field.HOURS -> "h"; DurationEntry.Field.MINUTES -> "m"; else -> "s" }, 22f, 500)
                    .apply { setPadding(Design.dp(ctx, 5f), 0, 0, 0) })
            }
        })
        for (r in 0 until 2) addView(Design.horizontal(ctx).apply {
            setPadding(Design.dp(ctx, 20f), if (r == 0) 0 else Design.dp(ctx, 10f), Design.dp(ctx, 20f), 0)
            layoutParams = Design.matchWrap()
            for (c in 0 until 3) addView(presets[r * 3 + c])
        })
    }

    private fun renderSetup() {
        val typing = fields.values.any { it.hasFocus() }
        if (typing) fields.getValue(entry.field).follow()
        for ((f, v) in fields) v.show(entry.text(f), typing && entry.field == f)
        val lengths = host.store.timer.presets()
        lengths.forEachIndexed { i, ms ->
            val v = presets[i]
            val chosen = ms == entry.ms
            set(v, Format.duration(ms))
            v.contentDescription = Format.duration(ms) + if (chosen) ", chosen" else ""
            v.isSelected = chosen
            v.setTextColor(if (chosen) Design.PAPER else Design.INK)
            v.background = Design.rounded(ctx, if (chosen) Design.INK else Design.PAPER, if (chosen) null else Design.INK, 26f, 1.5f)
        }
    }

    // ------------------------------------------------------------------ running, paused, finished

    private val clock = Design.digits(ctx, "", 84f, 400).apply { gravity = Gravity.CENTER }
    private val status = Design.text(ctx, "", 18f, 500).apply { gravity = Gravity.CENTER; setPadding(0, Design.dp(ctx, 12f), 0, 0) }
    private val note = Design.text(ctx, "", 16f).apply { gravity = Gravity.CENTER; setPadding(0, Design.dp(ctx, 10f), 0, 0) }
    private val run: LinearLayout = Design.vertical(ctx).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), 0)
        layoutParams = Design.matchWrap()
        addView(clock); addView(status); addView(note)
    }

    private fun renderRun(t: TimerState) {
        val now = Clocks.now(ctx)
        val left = t.left(now)
        when {
            t.finished -> {
                clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 48f); clock.typeface = Design.BOLD
                set(clock, if (t.expired) "Expired" else "Time is up")
                set(status, if (t.expired) "Ran out at ${Format.time(ctx, t.finishedAt)} while the device was off"
                    else "Ended ${Format.time(ctx, t.finishedAt)}")
            }
            else -> {
                clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 84f); clock.typeface = Design.REGULAR
                set(clock, Format.countdown(left))
                set(status, when {
                    // a fixed question: the time left is right above it, ticking, and this line stays as drawn
                    confirming -> if (t.running) "Cancel the timer?" else "Reset the timer?"
                    t.running -> "Ends ${Format.time(ctx, t.endAt)}"
                    else -> "Paused"
                })
            }
        }
        set(note, listOfNotNull(t.label.takeIf { it.isNotEmpty() }, "${Format.duration(t.durationMs)} timer",
            "Restored after a restart".takeIf { t.restored && t.running }).joinToString(" · "))
    }

    // ------------------------------------------------------------------ the action area

    private fun renderActions(t: TimerState) {
        val ready = entry.ms > 0L
        val mode = when {
            t.idle -> "idle:$ready"
            t.finished -> "finished"
            confirming -> if (t.running) "confirm-cancel" else "confirm-reset"
            t.running -> "running"
            else -> "paused"
        }
        if (mode == actionMode) return
        actionMode = mode
        val keep = { confirming = false; render() }
        when (mode) {
            "idle:true", "idle:false" -> Design.setActions(action, Design.pill(ctx, "Start", true, Design.Icon.PLAY, enabled = ready) {
                if (entry.ms > 0L) { host.hideKeyboard(); Timers.start(ctx, entry.ms) }
            })
            "running" -> Design.setActions(action,
                Design.pill(ctx, "Pause", true, Design.Icon.PAUSE) { Timers.pause(ctx) },
                Design.pill(ctx, "Cancel", false, Design.Icon.CLOSE) { confirming = true; render() })
            "paused" -> Design.setActions(action,
                Design.pill(ctx, "Resume", true, Design.Icon.PLAY) { Timers.resume(ctx) },
                Design.pill(ctx, "Reset", false, Design.Icon.RESET) { confirming = true; render() })
            "confirm-cancel" -> Design.setActions(action,
                Design.pill(ctx, "Keep", false, null) { keep() },
                Design.pill(ctx, "Cancel timer", true, Design.Icon.CLOSE) { confirming = false; Timers.reset(ctx) })
            "confirm-reset" -> Design.setActions(action,
                Design.pill(ctx, "Keep", false, null) { keep() },
                Design.pill(ctx, "Reset", true, Design.Icon.RESET) { confirming = false; Timers.reset(ctx) })
            "finished" -> Design.setActions(action,
                Design.pill(ctx, "Restart", false, Design.Icon.RESET) { Timers.start(ctx, host.store.timer.durationMs) },
                Design.pill(ctx, "Done", true, Design.Icon.CHECK) { Timers.reset(ctx) })
        }
    }

    // ------------------------------------------------------------------ the seconds

    /**
     * The next redraw lands just after the displayed second changes, and not before. Through [Panel], which asks the
     * panel to paint the digits' box with the frame that draws them: left to the display daemon, seconds were skipped.
     * Only the digits change each second; "Ends" and the rest stay as drawn.
     */
    private val tick = Runnable {
        val t = host.store.timer
        if (!shown || !t.running) return@Runnable
        val left = t.left(Clocks.now(ctx))
        host.panel.digits(clock, Format.countdown(left))
        schedule()
    }

    private fun schedule() {
        val left = host.store.timer.left(Clocks.now(ctx))
        if (left <= 0L) return
        val toNext = (left % 1000L).let { if (it == 0L) 1000L else it }
        main.postDelayed(tick, toNext + 15L)
    }
}
