// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.clock.engine.Notices
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.Schedule
import java.time.Instant
import java.time.ZoneId

/**
 * The alarms (plan section 6): a summary of the next one at the top, then the alarms, earliest in the day first, 88 dp
 * rows in pages, each with its own On/Off. Add alarm is in the action area. With no alarms the page says "No alarms" once
 * and shows the action, nothing else.
 *
 * Rows are kept by alarm id and updated in place; switching one on or off restyles its On/Off and its lines, and the
 * order (by time of day, then id) does not depend on it, so nothing moves.
 */
class AlarmsPage(host: MainActivity) : MainActivity.Page(host) {

    override val title = "Alarms"
    private val ctx = host

    // ------------------------------------------------------------------ the summary (100 to 120 dp)

    private val nextLabel = Design.text(ctx, "NEXT ALARM", 13f, 700).apply { letterSpacing = 0.06f }
    private val nextWhen = Design.digits(ctx, "", 28f, 500)
    private val nextIn = Design.text(ctx, "", 17f, 500).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    private val nextName = Design.text(ctx, "", 16f).apply { setPadding(0, Design.dp(ctx, 6f), 0, 0) }
    /** The alarm volume can be turned all the way off on this device (the volume panel mutes it); say so here. */
    private val silent = Design.text(ctx, "Alarm volume is off. Alarms will light the screen but make no sound.", 16f, 700).apply {
        setPadding(0, Design.dp(ctx, 8f), 0, 0)
        setLineSpacing(Design.dpf(ctx, 4f), 1f)
    }
    private val summary = Design.vertical(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Design.dp(ctx, 20f), Design.dp(ctx, 12f), Design.dp(ctx, 20f), Design.dp(ctx, 12f))
        minimumHeight = Design.dp(ctx, 110f)
        addView(nextLabel)
        addView(Design.horizontal(ctx).apply {
            setPadding(0, Design.dp(ctx, 6f), 0, 0)
            addView(nextWhen.apply { layoutParams = Design.weighted() })
            addView(nextIn)
        })
        addView(nextName)
        addView(silent)
    }
    private val summaryRule = Design.hairline(ctx)

    // ------------------------------------------------------------------ the list

    private var alarms: List<Alarm> = emptyList()
    private val rows = HashMap<Long, Row>()
    private val list = Design.PagedList(ctx, 88f) { i -> row(alarms[i]).view }
    private val empty = Design.text(ctx, "No alarms", 20f, 500).apply {
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }

    override val view: View = Design.vertical(ctx).apply {
        addView(summary, Design.matchWrap())
        addView(summaryRule)
        addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(empty)
    }

    override val action: LinearLayout = Design.actionRow(ctx).also {
        Design.setActions(it, Design.pill(ctx, "Add alarm", true, Design.Icon.ADD) { host.openSheet(AlarmEditor(host, null)) })
    }

    override fun pageBy(d: Int): Boolean = list.pageBy(d)

    /** Redraws when a skipped occurrence passes, so its "Skipping" line and Undo do not stay behind. */
    private val expire = Runnable { render() }

    override fun onHide() { view.removeCallbacks(expire) }

    override fun render() {
        view.removeCallbacks(expire)
        val store = host.store
        val now = System.currentTimeMillis()
        alarms = store.alarms.sortedWith(compareBy({ it.hour }, { it.minute }, { it.id }))
        rows.keys.retainAll(alarms.map { it.id }.toSet())

        val none = alarms.isEmpty()
        summary.visibility = if (none) View.GONE else View.VISIBLE
        summaryRule.visibility = summary.visibility
        list.visibility = if (none) View.GONE else View.VISIBLE
        empty.visibility = if (none) View.VISIBLE else View.GONE

        if (!none) {
            val next = Scheduler.next(store, now)
            if (next != null) {
                val (a, at) = next
                set(nextLabel, "NEXT ALARM")
                set(nextWhen, Format.dayAndTime(ctx, at, now))
                set(nextIn, Schedule.untilText(now, at))
                set(nextName, a.label)
            } else {
                set(nextLabel, "NEXT ALARM")
                set(nextWhen, "None on")
                set(nextIn, "")
                set(nextName, "")
            }
            nextName.visibility = if (nextName.text.isEmpty()) View.GONE else View.VISIBLE
            val muted = (ctx.getSystemService(android.media.AudioManager::class.java)?.getStreamVolume(android.media.AudioManager.STREAM_ALARM) ?: 1) == 0
            silent.visibility = if (muted) View.VISIBLE else View.GONE
        }

        list.setCount(alarms.size)
        for (a in alarms) row(a).update(a, now)
        list.render()
        alarms.mapNotNull { Schedule.skipped(it, Instant.ofEpochMilli(now), ZoneId.systemDefault())?.toInstant()?.toEpochMilli() }
            .minOrNull()?.let { view.postDelayed(expire, it - now + 1_000L) }
    }

    private fun set(v: TextView, s: String) { if (v.text.toString() != s) v.text = s }

    private fun row(a: Alarm): Row = rows.getOrPut(a.id) { Row(a) }

    /** One alarm's 88 dp row: the time, its days and label (or its snooze or skip), and its own On/Off. */
    private inner class Row(first: Alarm) {
        private var a = first
        private val time = Design.digits(ctx, "", 38f, 500)
        private val meridiem = Design.text(ctx, "", 17f, 500).apply { setPadding(Design.dp(ctx, 6f), 0, 0, Design.dp(ctx, 5f)) }
        private val line = Design.text(ctx, "", 15f).apply { setPadding(0, Design.dp(ctx, 4f), 0, 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        private val undo = Design.pill(ctx, "Undo", false, null, 40f, 15f) { Notices.unskip(ctx, a.id, null); render() }.apply {
            layoutParams = LinearLayout.LayoutParams(Design.dp(ctx, 84f), Design.dp(ctx, 40f)).apply { rightMargin = Design.dp(ctx, 10f) }
        }
        // Off also drops a pending snooze: a switched-off alarm must not ring in ten minutes' time.
        private val onOff = Design.OnOff(ctx, false) { on ->
            Scheduler.save(ctx, if (on) a.copy(enabled = true) else a.copy(enabled = false, snoozedUntil = 0L))
        }
        val view: LinearLayout = Design.horizontal(ctx).apply {
            setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 16f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Design.dp(ctx, 88f * maxOf(1f, ctx.resources.configuration.fontScale)))
            background = Design.BottomRule()     // its hairline inside its 88 dp, so a page is exactly its rows
            isClickable = true
            setOnClickListener { host.openSheet(AlarmEditor(host, a)) }
            addView(Design.vertical(ctx).apply {
                layoutParams = Design.weighted()
                addView(Design.horizontal(ctx).apply { gravity = Gravity.BOTTOM; addView(time); addView(meridiem) })
                addView(line)
            })
            addView(undo)
            addView(onOff)
        }
        fun update(next: Alarm, now: Long) {
            a = next
            val t = Format.digits(ctx, a.hour, a.minute)
            if (time.text.toString() != t) time.text = t
            val m = Format.meridiem(ctx, a.hour)
            if (meridiem.text.toString() != m) meridiem.text = m
            meridiem.visibility = if (m.isEmpty()) View.GONE else View.VISIBLE
            val skip = Schedule.skipped(a, Instant.ofEpochMilli(now), ZoneId.systemDefault())
            val snoozed = a.snoozedUntil > now
            val text = when {
                snoozed -> "Snoozed until ${Format.time(ctx, a.snoozedUntil)}"
                skip != null -> "Skipping " + Format.dayAndTime(ctx, skip.toInstant().toEpochMilli(), now)
                    .replaceFirst("Today", "today").replaceFirst("Tomorrow", "tomorrow")
                else -> listOf(Days.summary(a.days, host.store.settings.weekStart), a.label).filter { it.isNotEmpty() }.joinToString(" · ")
            }
            if (line.text.toString() != text) line.text = text
            line.typeface = if (snoozed || skip != null) Design.BOLD else Design.REGULAR
            undo.visibility = if (skip != null && !snoozed) View.VISIBLE else View.GONE
            val on = a.enabled || snoozed
            if (onOff.on != on) onOff.on = on
            time.typeface = if (on) Design.MEDIUM else Design.REGULAR
            view.contentDescription = "${Format.time(ctx, a.hour, a.minute)}, $text, ${if (on) "on" else "off"}"
        }
    }
}
