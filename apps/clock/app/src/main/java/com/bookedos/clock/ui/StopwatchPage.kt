// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.clock.engine.Clocks
import com.bookedos.clock.engine.Stopwatches
import com.bookedos.clock.model.StopwatchState
import java.time.LocalDate

/**
 * The stopwatch (plan section 6 and R2). The reading in whole seconds in its display, redrawn once a second while it runs
 * (as fast as this panel can show a number changing without smearing it). Laps are taken from the since-boot clock and
 * listed in whole seconds (2026-09-23) in a paged table, Lap, Split, Total, oldest first, up to 1,000. A page stays as it is when a lap
 * is added: the new row appears only if it falls on the page shown, otherwise "New laps" takes you to it. Start, then
 * Pause and Lap, then Resume and Reset; Reset asks first. After a restart it shows Interrupted, stopped at its last
 * checkpoint. The laps go out as a CSV file through the system's create-document screen (the header's export icon).
 */
class StopwatchPage(host: MainActivity) : MainActivity.Page(host) {

    override val title = "Stopwatch"
    private val ctx = host
    private val main = Handler(Looper.getMainLooper())
    private var shown = false
    private var confirming = false
    /** What the last export did, shown until the laps change. */
    private var exportNote = ""
    private var actionMode = ""
    private var lapsSeen = -1

    private fun sw(): StopwatchState = host.store.stopwatch

    // ------------------------------------------------------------------ display (the free height with no laps, 260 dp with them)

    /** The reading, sized to fill its display: as wide as "0:00:00" can go between the margins (2026-11-17: "the
     *  font numbers can be made bigger, plenty of screen space"). */
    private val reading = Design.digits(ctx, "", 76f, 400).apply { gravity = Gravity.CENTER; maxLines = 1 }
    private val status = Design.text(ctx, "", 17f, 700).apply { gravity = Gravity.CENTER; setPadding(0, Design.dp(ctx, 8f), 0, 0) }

    // ------------------------------------------------------------------ the laps

    private val lapCount = Design.text(ctx, "", 16f, 700).apply { layoutParams = Design.weighted() }
    private val newLaps = Design.text(ctx, "New laps", 16f, 700).apply {
        gravity = Gravity.CENTER
        setPadding(Design.dp(ctx, 12f), 0, 0, 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Design.dp(ctx, Design.TAP_DP))
        isClickable = true
        setOnClickListener { list.lastPage(); lapsSeen = sw().laps.size; render() }
    }
    private val lapHead = Design.vertical(ctx).apply {
        addView(Design.horizontal(ctx).apply {
            setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, Design.TAP_DP))
            addView(lapCount); addView(newLaps)
        })
        addView(columns("Lap", "Split", "Total", head = true))
        addView(Design.hairline(ctx))
    }
    private val rows = HashMap<Int, LapRow>()
    private val list = Design.PagedList(ctx, 48f) { i -> rows.getOrPut(i) { LapRow() }.also { it.bind(i, sw().laps) }.view }.apply {
        onResize = { lastPage(); this@StopwatchPage.render() }
        onPage = { this@StopwatchPage.render() }
    }

    private val face = Design.vertical(ctx).apply {
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        addView(reading); addView(status)
        addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob -> if (r - l != or_ - ol || b - t != ob - ot) fitReading(r - l, b - t) }
    }

    private var fittedLong = false
    private fun refitIfLonger(total: Long) { if ((total >= 3_600_000L) != fittedLong) fitReading(face.width, face.height) }

    /** The largest size at which "0:00:00" fits the display's width less the margins, and 55% of its height. */
    private fun fitReading(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val p = android.graphics.Paint(reading.paint).apply { textSize = 100f }
        fittedLong = sw().total(Clocks.now(ctx)) >= 3_600_000L
        val sample = if (fittedLong) "0:00:00" else "00:00"
        val byWidth = (w - Design.dp(ctx, 40f)) * 100f / p.measureText(sample)
        val byHeight = h * 0.55f / (p.fontMetrics.descent - p.fontMetrics.ascent) * 100f
        val px = minOf(byWidth, byHeight, Design.dp(ctx, 200f).toFloat())
        if (kotlin.math.abs(reading.textSize - px) > 1f) reading.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
    }

    override val view: View = Design.vertical(ctx).apply {
        addView(face)
        addView(Design.hairline(ctx))
        addView(lapHead, Design.matchWrap())
        addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override val action: LinearLayout = Design.actionRow(ctx)

    private val export = Design.iconButton(ctx, Design.Icon.EXPORT, 22f) {
        val s = sw()
        if (s.laps.isNotEmpty()) host.exportLaps("laps-${LocalDate.now()}.csv")
    }.apply { contentDescription = "Export laps" }

    override fun actions(bar: LinearLayout) { (export.parent as? ViewGroup)?.removeView(export); bar.addView(export) }

    override fun pageBy(d: Int): Boolean = list.pageBy(d)

    override fun onShow() { shown = true; list.setCount(sw().laps.size); list.lastPage(); lapsSeen = sw().laps.size; render() }
    override fun onHide() { shown = false; main.removeCallbacks(tick) }

    private fun set(v: TextView, s: String) { if (v.text.toString() != s) v.text = s }

    override fun render() {
        main.removeCallbacks(tick)
        val s = sw()
        val now = Clocks.now(ctx)
        if (s.zero) { confirming = false; list.page = 0 }
        set(reading, Format.clock(s.total(now)))

        // laps: a new one shows in place only if it is on the page shown
        if (lapsSeen < 0) lapsSeen = s.laps.size
        if (s.laps.size < lapsSeen) { lapsSeen = s.laps.size; rows.clear(); exportNote = "" }
        list.setCount(s.laps.size)
        if (s.laps.size > lapsSeen) {
            exportNote = ""
            if (list.pageOf(s.laps.size - 1) == list.page) lapsSeen = s.laps.size
        }
        newLaps.visibility = if (s.laps.size > lapsSeen) View.VISIBLE else View.GONE
        lapHead.visibility = if (s.laps.isEmpty()) View.GONE else View.VISIBLE
        val lp = face.layoutParams as LinearLayout.LayoutParams
        val want = if (s.laps.isEmpty()) 0 else Design.dp(ctx, 260f)
        if (lp.height != want) { lp.height = want; lp.weight = if (want == 0) 1f else 0f; face.layoutParams = lp }
        refitIfLonger(s.total(now))
        list.visibility = lapHead.visibility
        set(lapCount, when (s.laps.size) { 0 -> ""; 1 -> "1 lap"; else -> "%,d laps".format(s.laps.size) } +
            if (s.full) ", the most kept" else "")
        list.render()
        export.visibility = if (s.laps.isEmpty()) View.GONE else View.VISIBLE

        set(status, when {
            confirming -> if (s.laps.isEmpty()) "Reset the stopwatch?" else "Reset the stopwatch and its laps?"
            exportNote.isNotEmpty() -> exportNote
            s.interrupted -> "Interrupted by a restart"
            else -> ""
        })
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        renderActions(s)
        if (shown && s.running) schedule(now)
    }

    private fun renderActions(s: StopwatchState) {
        val mode = when {
            confirming -> "confirm"
            s.running -> "running:${s.full}"
            s.zero -> "zero"
            else -> "stopped"
        }
        if (mode == actionMode) return
        actionMode = mode
        when {
            confirming -> Design.setActions(action,
                Design.pill(ctx, "Keep", false, null) { confirming = false; render() },
                Design.pill(ctx, "Reset", true, Design.Icon.RESET) { confirming = false; Stopwatches.reset(ctx) })
            s.running -> Design.setActions(action,
                Design.pill(ctx, "Pause", true, Design.Icon.PAUSE) { Stopwatches.pause(ctx) },
                Design.pill(ctx, "Lap", false, Design.Icon.LAP, enabled = !s.full) { Stopwatches.lap(ctx) })
            s.zero -> Design.setActions(action, Design.pill(ctx, "Start", true, Design.Icon.PLAY) { Stopwatches.start(ctx) })
            else -> Design.setActions(action,
                Design.pill(ctx, "Resume", true, Design.Icon.PLAY) { Stopwatches.resume(ctx) },
                // Reset asks whenever there is time or a lap to lose (plan section 8)
                Design.pill(ctx, "Reset", false, Design.Icon.RESET) { confirming = true; render() })
        }
    }

    /** The laps file: one line a lap, in whole seconds, as on the page. */
    fun csv(laps: List<Long>): String = buildString {
        append("Lap,Split,Total\n")
        laps.forEachIndexed { i, t -> append("${i + 1},${Format.lap(split(laps, i))},${Format.lap(t)}\n") }
    }

    /** The create-document screen came back with [uri] (null: it could not be opened). */
    fun exported(uri: Uri?) {
        exportNote = try {
            if (uri == null) error("no file")
            ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(csv(sw().laps).toByteArray()) }
            "Laps saved"
        } catch (_: Exception) { "Could not save the laps" }
        render()
    }

    // ------------------------------------------------------------------ rows

    /** A lap's split: its total less the one before, both cut to the whole second first, so the column adds up. */
    private fun split(laps: List<Long>, i: Int): Long = laps[i] / 1000L * 1000L - (if (i > 0) laps[i - 1] / 1000L * 1000L else 0L)

    private fun columns(a: String, b: String, c: String, head: Boolean): LinearLayout = Design.horizontal(ctx).apply {
        setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, if (head) 32f else 48f))
        val w = if (head) 700 else 500
        addView(Design.text(ctx, a, 15f, w).apply { layoutParams = Design.weighted(0.6f) })
        addView((if (head) Design.text(ctx, b, 15f, w) else Design.digits(ctx, b, 18f, w)).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL; layoutParams = Design.weighted(1f) })
        addView((if (head) Design.text(ctx, c, 15f, w) else Design.digits(ctx, c, 18f, 400)).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL; layoutParams = Design.weighted(1f) })
    }

    private inner class LapRow {
        val view: LinearLayout = columns("", "", "", head = false).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Design.dp(ctx, 48f * maxOf(1f, ctx.resources.configuration.fontScale)))
            background = Design.BottomRule()
        }
        fun bind(i: Int, laps: List<Long>) {
            if (i >= laps.size) return
            set(view.getChildAt(0) as TextView, "${i + 1}")
            set(view.getChildAt(1) as TextView, Format.lap(split(laps, i)))
            set(view.getChildAt(2) as TextView, Format.lap(laps[i]))
        }
    }

    // ------------------------------------------------------------------ the seconds

    /** Once a second, through [Panel] so every second reaches the panel (see TimerPage's tick). */
    private val tick = Runnable {
        if (!shown || !sw().running) return@Runnable
        val now = Clocks.now(ctx)
        refitIfLonger(sw().total(now))   // an hour in: "0:00:00" needs a smaller size, once
        host.panel.digits(reading, Format.clock(sw().total(now)))
        schedule(now)
    }

    private fun schedule(now: com.bookedos.clock.model.Now) {
        val into = sw().total(now) % 1000L
        main.postDelayed(tick, 1000L - into + 15L)
    }
}
