// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.model.Cities
import com.bookedos.clock.model.Schedule
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The time, large and centred in its display with the date and the next alarm under it, and the world clocks below as
 * paged rows (plan section 6). Add city is in the action area; a tap on a row opens its sheet (zone, Remove).
 *
 * Once a minute, on the system's own minute tick, one Instant is read and every line is worked out from it; only text
 * that changed is set, and the rows are kept by zone, never rebuilt. So an idle clock costs the panel the few
 * characters that changed each minute and nothing in between.
 */
class ClockPage(host: MainActivity) : MainActivity.Page(host) {

    override val title = "Clock"
    private val ctx = host
    private val time = Design.digits(ctx, "", 84f, 400)
    private val meridiem = Design.text(ctx, "", 26f, 500).apply { setPadding(Design.dp(ctx, 10f), 0, 0, Design.dp(ctx, 14f)) }
    private val date = Design.text(ctx, "", 20f).apply { gravity = Gravity.CENTER; setPadding(0, Design.dp(ctx, 6f), 0, 0) }
    private val next = Design.text(ctx, "", 16f, 500).apply { gravity = Gravity.CENTER; setPadding(0, Design.dp(ctx, 10f), 0, 0) }

    private var zones: List<String> = emptyList()
    private val rows = HashMap<String, Row>()
    private var instant: Instant = Instant.now()
    private val list = Design.PagedList(ctx, 80f) { i -> row(zones[i]).view }
    private val empty = Design.text(ctx, "No world clocks", 18f, 500).apply {
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }

    override val view: View = Design.vertical(ctx).apply {
        // the display: 204 dp, the time and AM centred as one group, the date and the next alarm under them
        addView(Design.vertical(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, 204f))
            addView(Design.horizontal(ctx).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; addView(time); addView(meridiem) })
            addView(date)
            addView(next)
        })
        addView(Design.hairline(ctx))
        addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(empty)
    }

    override val action: LinearLayout = Design.actionRow(ctx).also {
        Design.setActions(it, Design.pill(ctx, "Add city", true, Design.Icon.ADD) { host.openSheet(CitySheet(host)) })
    }

    override fun pageBy(d: Int): Boolean = list.pageBy(d)

    private val tick = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = render() }
    private var ticking = false

    override fun onShow() {
        if (ticking) return
        ctx.registerReceiver(tick, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK); addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, Context.RECEIVER_NOT_EXPORTED)
        ticking = true
        render()
    }

    override fun onHide() {
        if (ticking) { try { ctx.unregisterReceiver(tick) } catch (_: Exception) {}; ticking = false }
    }

    private fun set(v: TextView, s: String) { if (v.text.toString() != s) v.text = s }

    override fun render() {
        instant = Instant.now()                                   // the one reading every line below is worked out from
        val nowMs = instant.toEpochMilli()
        val here = instant.atZone(ZoneId.systemDefault())
        set(time, Format.digits(ctx, here.hour, here.minute))
        set(meridiem, Format.meridiem(ctx, here.hour))
        meridiem.visibility = if (meridiem.text.isEmpty()) View.GONE else View.VISIBLE
        set(date, Format.longDate(here))
        set(next, Scheduler.next(host.store, nowMs)?.let { (_, at) -> "Next alarm ${Format.dayAndTime(ctx, at, nowMs)}" } ?: "No alarm on")

        zones = host.store.cities.filter { z -> try { ZoneId.of(Cities.entry(z).zone); true } catch (_: Exception) { false } }
        rows.keys.retainAll(zones.toSet())
        list.visibility = if (zones.isEmpty()) View.GONE else View.VISIBLE
        empty.visibility = if (zones.isEmpty()) View.VISIBLE else View.GONE
        list.setCount(zones.size)
        for (z in zones) row(z).update(instant, here)
        list.render()
    }

    private fun row(zone: String): Row = rows.getOrPut(zone) { Row(zone) }

    /** One world clock, 80 dp: the city and its day and offset on the left, its time on the right. Kept, and updated in place. */
    private inner class Row(val stored: String) {
        private val entry = Cities.entry(stored)
        private val zone = entry.zone
        private val name = Design.text(ctx, entry.name, 19f, 500).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        private val sub = Design.text(ctx, "", 15f).apply { setPadding(0, Design.dp(ctx, 5f), 0, 0) }
        private val clock = Design.digits(ctx, "", 26f, 500)
        val view: LinearLayout = Design.horizontal(ctx).apply {
            setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Design.dp(ctx, 80f * maxOf(1f, ctx.resources.configuration.fontScale)))
            background = Design.BottomRule()
            isClickable = true
            setOnClickListener { host.openSheet(CityRowSheet(host, stored)) }
            addView(Design.vertical(ctx).apply { layoutParams = Design.weighted(); addView(name); addView(sub) })
            addView(clock)
        }

        fun update(at: Instant, here: ZonedDateTime) {
            val there = at.atZone(ZoneId.of(zone))
            val today = here.toLocalDate()
            val day = when (there.toLocalDate()) {
                today -> "Today"
                today.plusDays(1) -> "Tomorrow"
                today.minusDays(1) -> "Yesterday"
                else -> there.format(java.time.format.DateTimeFormatter.ofPattern("EEE", java.util.Locale.getDefault()))
            }
            set(sub, "$day · ${Cities.offsetShort(zone, at)}")
            set(clock, Format.time(ctx, there.hour, there.minute))
            view.contentDescription = "${entry.name}, ${clock.text}, ${sub.text}"
        }
    }
}

/** A world clock's sheet: where it is, its zone, and Remove. */
class CityRowSheet(private val host: MainActivity, stored: String, private val entry: Cities.Entry = Cities.entry(stored)) :
    Design.Sheet(host, entry.name, { host.closeSheet() }) {
    init {
        val now = Instant.now()
        val zone = entry.zone
        body.addView(Design.row(host, "Where", entry.region))
        body.addView(Design.hairline(host))
        val tz = java.util.TimeZone.getTimeZone(zone)
        body.addView(Design.row(host, "Time zone", tz.getDisplayName(tz.inDaylightTime(java.util.Date()), java.util.TimeZone.LONG, java.util.Locale.getDefault())))
        body.addView(Design.hairline(host))
        body.addView(Design.row(host, "From here", Cities.offsetText(zone, now)))
        body.addView(Design.hairline(host))
        footer(Design.pill(host, "Remove", false, Design.Icon.DELETE) {
            host.store.setCities(host.store.cities - stored)
            host.closeSheet()
        }, Design.pill(host, "Done", true, Design.Icon.CHECK) { host.closeSheet() })
    }
}

/**
 * Adding a world clock: type a city, tap it. Searches the built-in list of cities of 15,000 people or more (Cities.places),
 * the six best matches, each with its state or province and country, so a Springfield is plain.
 */
class CitySheet(private val host: MainActivity) : Design.Sheet(host, "Add a city", { host.closeSheet() }) {
    private val ctx = host
    private val results = Design.vertical(ctx)
    private val field = EditText(ctx).apply {
        hint = "City"
        setHintTextColor(Design.HINT)
        setTextColor(Design.INK)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        background = null
        layoutParams = Design.weighted()
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = list(s?.toString() ?: "")
        })
    }

    init {
        body.addView(Design.horizontal(ctx).apply {
            setPadding(Design.dp(ctx, 20f), Design.dp(ctx, 14f), Design.dp(ctx, 20f), Design.dp(ctx, 6f))
            addView(Design.icon(ctx, Design.Icon.SEARCH, 22f).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = Design.dp(ctx, 12f) })
            addView(field)
        })
        body.addView(Design.hairline(ctx))
        body.addView(results)
        list("")
        // Straight to typing: the sheet is for searching, so the field has the focus and the keyboard is up.
        field.post {
            field.requestFocus()
            ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(field, 0)
        }
    }

    private fun list(q: String) {
        results.removeAllViews()
        if (q.isBlank()) return
        val have = host.store.cities.map { Cities.entry(it).let { e -> e.name + "|" + e.zone } }.toSet()
        val found = Cities.searchPlaces(ctx, q).filter { it.name + "|" + it.zone !in have }
        if (found.isEmpty()) {
            results.addView(Design.text(ctx, "No city by that name. Try the nearest larger city.", 16f).apply { setPadding(Design.dp(ctx, 20f), Design.dp(ctx, 20f), Design.dp(ctx, 20f), 0) })
            return
        }
        val now = Instant.now()
        for (c in found) {
            results.addView(Design.row(ctx, c.name, c.region + " · " + Cities.offsetText(c.zone, now)) {
                host.store.setCities(host.store.cities + Cities.entry(c).key)
                host.closeSheet()
            })
            results.addView(Design.hairline(ctx))
        }
    }
}
