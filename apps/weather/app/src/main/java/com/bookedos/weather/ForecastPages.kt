// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.ui.Icon
import com.bookedos.ui.IconDrawable
import com.bookedos.ui.PagedListView
import com.bookedos.ui.Palette
import com.bookedos.ui.Rows
import com.bookedos.ui.Sheet
import com.bookedos.ui.Ui
import com.bookedos.weather.core.AlertState
import com.bookedos.weather.core.Day
import com.bookedos.weather.core.Forecast
import com.bookedos.weather.core.Freshness
import com.bookedos.weather.core.Hour
import com.bookedos.weather.core.Outlook
import com.bookedos.weather.core.Place
import com.bookedos.weather.core.Present
import com.bookedos.weather.core.Times
import com.bookedos.weather.core.Units
import com.bookedos.weather.core.Wmo
import java.time.LocalDate
import java.time.ZoneId

/*
 * Now, Hours and Days (agreed plan 2026-11-30, sections C, Hours, D and Day sheet): built from the saved forecast as
 * the presentation selector reads it, so every page and widget says the same thing about the same hour.
 */

private val deviceZone: ZoneId get() = ZoneId.systemDefault()

/** The status line: under Now's headline, or under the header on Hours and Days. Changed alone when an update starts. */
private fun MainActivity.status(p: Place, topDp: Float): TextView =
    line(statusFor(p), Ui.SMALL_SP, 500, topDp).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        if (text.isEmpty()) visibility = View.GONE
        statusView = this
    }

/** The alert line ("Alerts not checked since Sun 7:41 AM"): text beside the status, never a box that looks like an alert. */
private fun MainActivity.alertNote(p: Place, now: Long): TextView? {
    val a = Weather.snapshot(p.id)?.alertState(p, now)
    return Present.alertLine(a, deviceZone, now)?.let { line(it, Ui.SMALL_SP, 400, 2f) }
}

// ------------------------------------------------------------------ Now

/**
 * Now, top to bottom: a warning; the present hour (icon, the number at 80 sp when the page fits, else 64 sp; a saved
 * estimate at 44 sp between "Forecast for 9 AM" and "Saved Sun 7:41 AM"; condition, feels like, high and low); the
 * status directly under it; one "Next change" line; six aligned next hours whose heading opens Hours; the details
 * 2 x 4; and Tomorrow, which opens its day. At large type the details and Tomorrow page under their headings.
 */
internal fun MainActivity.nowPage(p: Place, f: Forecast?, now: Long) {
    val u = Weather.units
    val s = Weather.snapshot(p.id)
    val blocks = ArrayList<Pager.Block>()
    val large = fs > 1.15f
    // the Palma's width: two columns of details, as at large type
    val twoCols = large || resources.displayMetrics.widthPixels / resources.displayMetrics.density < 480f
    // 1. the warning: alerts are read apart from the forecast, so a warning shows even with no forecast saved
    (s?.alertState(p, now) as? AlertState.Active)?.let { blocks += Pager.Block(alertBar(it, f?.zone ?: deviceZone, now)) }
    // 2. the present hour, with its status under it
    val h = Present.of(f, s?.forecastAt, now)
    val today = f?.day(Freshness.today(f, now))
    blocks += Pager.Block(Ui.vertical(this).apply {
        layoutParams = Ui.matchWrap()
        addView(headline(p, f, h, today, u, now))
        addView(status(p, 8f))
        alertNote(p, now)?.let { addView(it) }
    })
    if (f == null) {
        if (Weather.isUpdating(p.id)) blocks += Pager.Block(line("Getting the forecast for ${p.name}.", Ui.BODY_SP, 400, 14f))
        else blocks += Pager.Block(line("Tap the Update button at the top right to get it.", Ui.BODY_SP, 400, 14f))
        showBlocks(blocks, now = true); return
    }
    // beyond 72 hours nothing about the present hour is taken from the saved forecast; its dated hours and days stay
    val tooOld = h.kind == Present.Kind.TOO_OLD
    // 3. the next change
    if (!tooOld) Outlook.nextChange(f, now, h.conditions?.code ?: f.hourAt(now)?.code, u)?.let {
        blocks += Pager.Block(line(it, 18f, 700, 16f))
    }
    // 4. the next 12 hours, six cells on one axis; the heading opens Hours
    val next = Freshness.nextHours(f, now, 6, 2)
    if (next.isNotEmpty()) blocks += Pager.Block(Ui.vertical(this).apply {
        layoutParams = Ui.matchWrap(); setPadding(0, Ui.dp(context, 10f), 0, 0)
        addView(sectionLink("Next 12 hours", "Next 12 hours. Open Hours") { openTab(MainActivity.Tab.HOURS) })
        addView(Ui.horizontal(context).apply {
            setPadding(m, Ui.dp(context, 2f), m, 0)
            for (hr in next) addView(hourCell(hr, f.zone, u), Ui.weighted())
        })
    })
    // 5. the details, from the hour shown (or the covering hour), with the day's sun times and air quality
    val c = h.conditions ?: f.hourAt(now)?.takeIf { !tooOld }?.let { Freshness.ofHour(it) }
    val air = s?.airOrNull(now)
    val cells = listOf(
        Triple("Wind", u.wind(c?.windSpeed, c?.windDir), u.gusts(c?.gusts, c?.windSpeed)),
        Triple("Humidity", Units.percent(c?.humidity).replace("--", "Not available"), ""),
        Triple("UV", Units.uv(c?.uv), ""),
        Triple("Air quality", Units.aqi(air?.usAqi), ""),
        Triple("Sunrise", today?.sunrise?.let { Times.clock(it, f.zone) } ?: "Not available", ""),
        Triple("Sunset", today?.sunset?.let { Times.clock(it, f.zone) } ?: "Not available", ""),
        Triple("Pressure", u.pressure(c?.pressure), ""),
        Triple("Visibility", u.visibility(c?.visibility), ""),
    )
    // each row of the details its own block, so a page that cannot hold them all fills with what fits
    if (large) blocks += Pager.Block(line("Details", 18f, 700, 18f).apply { isAccessibilityHeading = true }, keepWithNext = true)
    cells.chunked(if (twoCols) 2 else 4).forEachIndexed { i, row ->
        blocks += Pager.Block(if (i == 0 && !large) Ui.vertical(this).apply {
            layoutParams = Ui.matchWrap(); setPadding(0, Ui.dp(context, 14f), 0, 0)
            addView(Ui.hairline(context).apply { (layoutParams as? ViewGroup.MarginLayoutParams)?.setMargins(m, 0, m, 0) })
            addView(detailsRow(row))
        } else detailsRow(row))
    }
    // 6. tomorrow, one row that opens its day
    val tomorrow = f.day(Freshness.today(f, now).plusDays(1))
    if (tomorrow != null) blocks += Pager.Block(Ui.vertical(this).apply {
        layoutParams = Ui.matchWrap(); setPadding(0, Ui.dp(context, 10f), 0, 0)
        addView(Ui.hairline(context))
        addView(tomorrowRow(f, tomorrow, u))
    })
    showBlocks(blocks, now = true)
}

/** Lay [blocks] on the body's pager; on Now, a page that would not fit at standard type tries the 64 sp number once. */
private fun MainActivity.showBlocks(blocks: List<Pager.Block>, now: Boolean) {
    val pg = newPager().apply { layoutParams = FrameLayout.LayoutParams(-1, -1) }
    if (now && fs <= 1.15f && nowTempSp > 64f) pg.onPacked = { n -> if (n > 1) { nowTempSp = 64f; pg.post { render() } } }
    body.addView(pg)
    pg.setBlocks(blocks)
}

/** The present hour: its drawing, the number and what it is. */
private fun MainActivity.headline(p: Place, f: Forecast?, h: Present.Headline, today: Day?, u: Units, now: Long): View {
    val c = h.conditions
    val zone = f?.zone ?: deviceZone
    val hiLo = today?.let { "High ${u.t(it.high)}  Low ${u.t(it.low)}" }
    if (c == null || !h.hasNumber) return Ui.vertical(this).apply {
        layoutParams = Ui.matchWrap(); setPadding(m, Ui.dp(context, 16f), m, 0)
        addView(txt(Present.noNumber(h, now), 24f, 700).apply { isAccessibilityHeading = true })
        hiLo?.let { addView(Ui.digits(context, "Today: $it", 18f).apply { setPadding(0, Ui.dp(context, 6f), 0, 0) }) }
    }
    val words = Wmo.words(c.code)
    val forLabel = Present.forLabel(h, zone)
    if (h.estimate) return Ui.vertical(this).apply {
        // a saved estimate: smaller, with its hour and its saved time attached, always together
        layoutParams = Ui.matchWrap(); setPadding(m, Ui.dp(context, 14f), m, 0)
        contentDescription = listOfNotNull(forLabel, u.tFull(c.temp), words, Present.savedLabel(h, deviceZone, now)).joinToString(", ")
        addView(txt(forLabel ?: "", 18f, 700).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        addView(Ui.horizontal(context).apply {
            setPadding(0, Ui.dp(context, 4f), 0, 0)
            addView(icon(Wmo.icon(c.code, c.isDay), 56f, 3f))
            addView(Ui.digits(context, u.t(c.temp), 44f, 700).apply { setPadding(Ui.dp(context, 12f), 0, Ui.dp(context, 16f), 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            addView(Ui.vertical(context).apply {
                layoutParams = Ui.weighted()
                addView(txt(words, 22f, 700).apply { maxLines = 2; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
                addView(txt("Feels like ${u.t(c.feels)}", 18f).apply { setPadding(0, Ui.dp(context, 2f), 0, 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
                hiLo?.let { addView(Ui.digits(context, it, 18f).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }) }
            })
        })
        addView(txt(Present.savedLabel(h, deviceZone, now) ?: "", 18f, 700).apply { setPadding(0, Ui.dp(context, 4f), 0, 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
    }
    val big = if (fs > 1.15f) 64f else nowTempSp
    return Ui.horizontal(this).apply {
        layoutParams = Ui.matchWrap(); setPadding(m, Ui.dp(context, 14f), m, 0)
        gravity = Gravity.CENTER_VERTICAL
        addView(icon(Wmo.icon(c.code, c.isDay), if (big >= 80f) 76f else 64f, 3.2f))
        addView(Ui.digits(context, u.t(c.temp), big, 700).apply {
            setPadding(Ui.dp(context, 10f), 0, Ui.dp(context, 16f), 0)
            contentDescription = listOfNotNull(forLabel, "Temperature ${u.tFull(c.temp)}").joinToString(", ")
        })
        addView(Ui.vertical(context).apply {
            layoutParams = Ui.weighted()
            forLabel?.let { addView(txt(it, Ui.SMALL_SP, 700)) }
            addView(txt(words, 22f, 700).apply { maxLines = 2 })
            addView(txt("Feels like ${u.t(c.feels)}", 18f).apply { setPadding(0, Ui.dp(context, 4f), 0, 0) })
            hiLo?.let { addView(Ui.digits(context, it, 18f).apply { setPadding(0, Ui.dp(context, 2f), 0, 0) }) }
        })
    }
}

/** A heading that is also a 48 dp way to its page ("Next 12 hours" opens Hours). */
private fun MainActivity.sectionLink(label: String, spoken: String, onTap: () -> Unit): View = Ui.horizontal(this).apply {
    layoutParams = LinearLayout.LayoutParams(-1, Ui.dpText(context, 48f))
    setPadding(m, 0, Ui.dp(context, 12f), 0)
    gravity = Gravity.CENTER_VERTICAL
    isClickable = true; isFocusable = true; contentDescription = spoken
    setOnClickListener { onTap() }
    addView(txt(label, 18f, 700).apply { layoutParams = Ui.weighted(); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; isAccessibilityHeading = true })
    addView(chevron())
}

/** One of Now's next hours: time, drawing, temperature and a chance of 20% or more, all on one centre line. */
private fun MainActivity.hourCell(h: Hour, zone: ZoneId, u: Units): View = Ui.vertical(this).apply {
    gravity = Gravity.CENTER_HORIZONTAL
    contentDescription = "${Times.hour(h.time, zone)}, ${Wmo.words(h.code)}, ${u.t(h.temp)}${h.chance?.takeIf { it >= 20 }?.let { ", chance ${Units.percent(it)}" } ?: ""}"
    fun centred(v: TextView) = v.apply { gravity = Gravity.CENTER_HORIZONTAL; layoutParams = Ui.matchWrap(); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    addView(centred(Ui.digits(context, Times.hour(h.time, zone), Ui.SMALL_SP, 500)))
    addView(icon(Wmo.icon(h.code, h.isDay ?: true), 32f).apply { (layoutParams as LinearLayout.LayoutParams).setMargins(0, Ui.dp(context, 6f), 0, Ui.dp(context, 4f)) })
    addView(centred(Ui.digits(context, u.t(h.temp), 22f, 700)))
    addView(centred(Ui.digits(context, h.chance?.takeIf { it >= 20 }?.let { Units.percent(it) } ?: " ", Ui.SMALL_SP)))
}

/** A row of the details: label over value, the same column widths in every row. */
private fun MainActivity.detailsRow(row: List<Triple<String, String, String>>): View = Ui.horizontal(this).apply {
    layoutParams = Ui.matchWrap()
    gravity = Gravity.TOP
    setPadding(m, Ui.dp(context, 12f), m, 0)
    for ((label, value, sub) in row) addView(Ui.vertical(context).apply {
        layoutParams = Ui.weighted()
        contentDescription = "$label, $value${if (sub.isNotEmpty()) ", $sub" else ""}"
        addView(txt(label, Ui.SMALL_SP).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        addView(Ui.digits(context, value, 18f, 700).apply { maxLines = 2; setPadding(0, Ui.dp(context, 3f), Ui.dp(context, 6f), 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        if (sub.isNotEmpty()) addView(txt(sub, Ui.SMALL_SP).apply { maxLines = 2; setPadding(0, Ui.dp(context, 2f), Ui.dp(context, 6f), 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
    })
}

/** Tomorrow on Now: its drawing, "Tomorrow" over the condition, low to high over a known chance; opens its day. */
private fun MainActivity.tomorrowRow(f: Forecast, d: Day, u: Units): View = Ui.horizontal(this).apply {
    layoutParams = Ui.matchWrap()
    minimumHeight = Ui.dpText(context, 56f)
    setPadding(m, Ui.dp(context, 8f), Ui.dp(context, 12f), Ui.dp(context, 8f))
    gravity = Gravity.CENTER_VERTICAL
    isClickable = true; isFocusable = true
    val chance = d.chanceMax?.let { Units.percent(it) }
    contentDescription = listOfNotNull("Tomorrow", Wmo.words(d.code), "low ${u.t(d.low)}", "high ${u.t(d.high)}", chance?.let { "chance $it" }, "Open the day").joinToString(", ")
    setOnClickListener { daySheet(f, d) }
    addView(icon(Wmo.icon(d.code), 36f).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = Ui.dp(context, 12f) })
    addView(Ui.vertical(context).apply {
        layoutParams = Ui.weighted()
        addView(txt("Tomorrow", 18f, 700))
        addView(txt(Wmo.words(d.code), Ui.SMALL_SP).apply { maxLines = 2; setPadding(0, Ui.dp(context, 2f), Ui.dp(context, 8f), 0) })
    })
    addView(Ui.vertical(context).apply {
        gravity = Gravity.END
        setPadding(0, 0, Ui.dp(context, 8f), 0)
        addView(Ui.digits(context, "${u.t(d.low)} to ${u.t(d.high)}", 18f, 700).apply { gravity = Gravity.END })
        chance?.let { addView(Ui.digits(context, "Chance $it", Ui.SMALL_SP).apply { gravity = Gravity.END }) }
    })
    addView(chevron())
    for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun MainActivity.alertBar(a: AlertState.Active, zone: ZoneId, now: Long): View {
    val first = a.alerts[0]
    val more = a.alerts.size - 1
    val words = first.event + (first.until?.let { " until ${Times.until(it, zone, now)}" } ?: "") + if (more > 0) ", and $more more" else ""
    return Ui.vertical(this).apply {
        layoutParams = Ui.matchWrap(); setPadding(m, Ui.dp(context, 10f), m, 0)
        addView(Ui.horizontal(context).apply {
            minimumHeight = Ui.dpText(context, Ui.TAP_DP)
            setPadding(Ui.dp(context, 14f), Ui.dp(context, 8f), Ui.dp(context, 8f), Ui.dp(context, 8f))
            background = Ui.rounded(context, Palette.INK, null, 10f)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true; contentDescription = "$words. Open the alert"
            setOnClickListener { alertSheet(a, zone) }
            addView(Ui.text(context, words, Ui.BODY_SP, 700, Palette.PAPER).apply { layoutParams = Ui.weighted(); maxLines = 3; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            addView(ImageView(context).apply { setImageDrawable(IconDrawable(Icon.NEXT, Ui.dp(context, 22f), Palette.PAPER)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        }, Ui.matchWrap())
    }
}

/** The alerts' full text, paged: severity and times, what, where, what to do, and who sent it. */
private fun MainActivity.alertSheet(a: AlertState.Active, zone: ZoneId) {
    val now = Weather.clock()
    val s = Sheet(this, if (a.alerts.size == 1) a.alerts[0].event else "${a.alerts.size} alerts", scrolls = false, onCloseTap = { host.close() })
    val blocks = ArrayList<Pager.Block>()
    for (al in a.alerts) {
        if (a.alerts.size > 1) blocks += Pager.Block(line(al.event, 20f, 700, 16f))
        val times = listOfNotNull(al.effective?.let { "From ${Times.stamp(it, zone, now)}" }, al.until?.let { "until ${Times.stamp(it, zone, now)}" }).joinToString(" ")
        blocks += Pager.Block(line("${al.severity}. $times.", Ui.BODY_SP, 700, 14f))
        if (al.area.isNotEmpty()) blocks += Pager.Block(line(al.area, Ui.BODY_SP, 400, 8f))
        for (para in paragraphs(al.description)) blocks += Pager.Block(line(para, Ui.BODY_SP, 400, 12f))
        if (al.instruction.isNotEmpty()) {
            blocks += Pager.Block(line("What to do", Ui.BODY_SP, 700, 16f), keepWithNext = true)
            for (para in paragraphs(al.instruction)) blocks += Pager.Block(line(para, Ui.BODY_SP, 400, 8f))
        }
        blocks += Pager.Block(line("From ${al.sender.ifEmpty { "the National Weather Service" }}. Checked ${Times.stamp(a.checkedAt, deviceZone, now)}.", Ui.SMALL_SP, 400, 14f))
    }
    s.body.addView(Pager(this).apply { layoutParams = Ui.fill(); setPadding(0, 0, 0, Ui.dp(context, 8f)); setBlocks(blocks) })
    host.open(s)
}

/**
 * Text split at blank lines, each paragraph one line of words (the NWS wraps its lines at 70 characters). A very long
 * paragraph is cut at sentence ends, so no single block is taller than a page and every word is reachable.
 */
private fun paragraphs(t: String): List<String> =
    t.split(Regex("\\n\\s*\\n")).map { it.replace(Regex("\\s*\\n\\s*"), " ").trim() }.filter { it.isNotEmpty() }.flatMap { p ->
        if (p.length <= 600) listOf(p) else {
            val out = ArrayList<String>(); val cur = StringBuilder()
            for (sentence in p.split(Regex("(?<=[.!?])\\s+"))) {
                if (cur.isNotEmpty() && cur.length + sentence.length > 500) { out += cur.toString(); cur.clear() }
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(sentence)
            }
            if (cur.isNotEmpty()) out += cur.toString()
            out
        }
    }

// ------------------------------------------------------------------ Hours

/** Nothing saved for the forecast tabs: the place, the status and the way to get one. */
private fun MainActivity.nothingSaved(p: Place) {
    body.addView(Ui.vertical(this).apply {
        addView(line(if (Weather.isUpdating(p.id)) "Getting the forecast for ${p.name}." else "No forecast saved yet.", 22f, 700, 24f))
        addView(status(p, 12f))
        if (!Weather.isUpdating(p.id)) addView(line("Tap the Update button at the top right to get it.", Ui.BODY_SP, 400, 12f))
    }, FrameLayout.LayoutParams(-1, -1))
}

/**
 * Hours: two views under a 48 dp switch. Chart, the next 24 hours as a trend with its high, low and chance said in
 * words under it; Table, the next 48 hours with the date and column names repeated on every page, numbers aligned.
 */
internal fun MainActivity.hoursPage(p: Place, f: Forecast?, now: Long) {
    if (f == null) { nothingSaved(p); return }
    val u = Weather.units
    val col = Ui.vertical(this)
    col.addView(status(p, 8f))
    col.addView(Ui.horizontal(this).apply {
        layoutParams = Ui.matchWrap(); setPadding(m, Ui.dp(context, 8f), m, Ui.dp(context, 4f))
        for (v in MainActivity.HoursView.entries) addView(Ui.button(context, if (v == MainActivity.HoursView.CHART) "Chart" else "Table", hoursView == v, heightDp = 48f, labelSp = 16f) {
            if (hoursView != v) { hoursView = v; render() }
        }.apply {
            if (v != MainActivity.HoursView.CHART) (layoutParams as LinearLayout.LayoutParams).leftMargin = Ui.dp(context, 12f)
            contentDescription = (if (v == MainActivity.HoursView.CHART) "Chart" else "Table") + if (hoursView == v) ", shown" else ""
        })
    })
    if (hoursView == MainActivity.HoursView.CHART) {
        val hours = Freshness.hoursFrom(f, now, 24)
        val blocks = ArrayList<Pager.Block>()
        val span = if (hours.size < 24) "The next ${hours.size} hours" else "Next 24 hours"
        blocks += Pager.Block(Ui.vertical(this).apply {
            setPadding(0, Ui.dp(context, 6f), 0, Ui.dp(context, 6f))
            addView(line(span, 20f, 700).apply { isAccessibilityHeading = true })
            addView(ChartView(context, hours, u, f.zone).apply { setPadding(m, 0, m, 0) }, Ui.fill().apply { topMargin = Ui.dp(context, 6f) })
            for (s in chartSummary(hours, u, f.zone)) addView(line(s, 18f, 500, 6f))
        }, whole = true)
        val pg = newPager().apply { layoutParams = Ui.fill() }
        col.addView(pg)
        body.addView(col, FrameLayout.LayoutParams(-1, -1))
        pg.setBlocks(blocks)
        return
    }
    // the table: every hour a block keyed by its time, so an update shows the same hour again
    val today = Freshness.today(f, now)
    val hours = Freshness.hoursFrom(f, now, 48)
    val blocks = ArrayList<Pager.Block>()
    var lastDate: LocalDate? = null
    val dateOf = HashMap<Int, LocalDate>()
    for (h in hours) {
        val d = Times.date(h.time, f.zone)
        if (d != lastDate && lastDate != null) blocks += Pager.Block(dateHeading(d, today), keepWithNext = true)
        lastDate = d
        dateOf[blocks.size] = d
        blocks += Pager.Block(tableRow(h, f.zone, u), key = h.time)
    }
    val pg = newPager().apply { layoutParams = Ui.fill() }
    // every page starts with its date (unless a date heading starts it) and the column names
    pg.pageHeader = { first ->
        Ui.vertical(this).apply {
            layoutParams = Ui.matchWrap()
            dateOf[first]?.let { addView(dateHeading(it, today)) }
            addView(tableHeadings())
        }
    }
    col.addView(pg)
    body.addView(col, FrameLayout.LayoutParams(-1, -1))
    pg.setBlocks(blocks)
}

/** Under the chart: the high and low with their times, and the chance in words. */
private fun chartSummary(hours: List<Hour>, u: Units, zone: ZoneId): List<String> {
    val out = ArrayList<String>()
    Outlook.extremes(hours, u)?.let { (hi, lo) ->
        out += "High ${hi.second}° at ${Times.hour(hi.first.time, zone)}. Low ${lo.second}° at ${Times.hour(lo.first.time, zone)}."
    }
    out += Outlook.chanceWords(Outlook.chance(hours), zone) + "."
    return out
}

private fun MainActivity.dateHeading(d: LocalDate, today: LocalDate): TextView =
    txt(Times.dayLabel(d, today).let { if (it == "Today" || it == "Tomorrow") "$it, ${Times.dayLong(d)}" else Times.dayLong(d) }, 18f, 700).apply {
        setPadding(m, Ui.dp(context, 10f), m, Ui.dp(context, 2f)); layoutParams = Ui.matchWrap(); isAccessibilityHeading = true
    }

/** The table's columns: Time 15%, Conditions 31%, Temp 13%, Chance 15%, Wind 26% of the width. */
private val TABLE = floatArrayOf(15f, 31f, 13f, 15f, 26f)

private fun MainActivity.tableHeadings(): View = Ui.horizontal(this).apply {
    layoutParams = Ui.matchWrap(); setPadding(m, Ui.dp(context, 4f), m, Ui.dp(context, 4f))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    val names = listOf("Time", "Conditions", "Temp", "Chance", "Wind")
    for ((i, n) in names.withIndex()) addView(txt(n, Ui.SMALL_SP, 700).apply {
        layoutParams = Ui.weighted(TABLE[i])
        gravity = if (i == 2 || i == 3) Gravity.END else Gravity.START
        if (i == 3) setPadding(0, 0, Ui.dp(context, 10f), 0)
        if (i == 4) setPadding(Ui.dp(context, 10f), 0, 0, 0)
    })
}

private fun MainActivity.tableRow(h: Hour, zone: ZoneId, u: Units): View = Ui.horizontal(this).apply {
    layoutParams = Ui.matchWrap()
    minimumHeight = Ui.dpText(context, 48f)
    setPadding(m, Ui.dp(context, 2f), m, Ui.dp(context, 2f))
    gravity = Gravity.CENTER_VERTICAL
    val exact = h.chance?.let { Units.percent(it) } ?: "Not available"
    contentDescription = "${Times.hour(h.time, zone)}, ${Wmo.words(h.code)}, ${u.t(h.temp)}, chance $exact, wind ${u.wind(h.windSpeed, h.windDir)}"
    addView(Ui.digits(context, Times.hour(h.time, zone), 18f).apply { layoutParams = Ui.weighted(TABLE[0]) })
    addView(Ui.horizontal(context).apply {
        layoutParams = Ui.weighted(TABLE[1]); gravity = Gravity.CENTER_VERTICAL
        addView(icon(Wmo.icon(h.code, h.isDay ?: true), 28f))
        addView(txt(Wmo.words(h.code), Ui.SMALL_SP).apply { maxLines = 2; setPadding(Ui.dp(context, 8f), 0, Ui.dp(context, 4f), 0) })
    })
    addView(Ui.digits(context, u.t(h.temp), 20f, 700).apply { layoutParams = Ui.weighted(TABLE[2]); gravity = Gravity.END })
    addView(Ui.digits(context, h.chance?.let { Units.percent(it) } ?: "--", 18f).apply { layoutParams = Ui.weighted(TABLE[3]); gravity = Gravity.END; setPadding(0, 0, Ui.dp(context, 10f), 0) })
    addView(Ui.digits(context, u.wind(h.windSpeed, h.windDir), Ui.SMALL_SP).apply { layoutParams = Ui.weighted(TABLE[4]); maxLines = 2; setPadding(Ui.dp(context, 10f), 0, 0, 0) })
    for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

// ------------------------------------------------------------------ Days

/**
 * Days: aligned columns under one heading row: day, drawing and condition, low, a range bar on one scale shared by
 * every day, high, and the chance with any amount under it. As many whole rows as the page holds; the bar goes first
 * when a row is too narrow for it.
 */
internal fun MainActivity.daysPage(p: Place, f: Forecast?, now: Long) {
    if (f == null) { nothingSaved(p); return }
    val u = Weather.units
    val today = Freshness.today(f, now)
    val days = Freshness.days(f, now)
    val lows = days.mapNotNull { u.degrees(it.low) }; val highs = days.mapNotNull { u.degrees(it.high) }
    val min = (lows + highs).minOrNull() ?: 0; val max = (lows + highs).maxOrNull() ?: 1
    val inner = resources.displayMetrics.widthPixels / resources.displayMetrics.density - 2 * Ui.MARGIN_DP
    val bar = inner >= 480f
    // the room left for the condition's words; too little (the Palma at large type): the words go under the day instead
    val wordsRoom = inner - fs * (DayCols.DAY + DayCols.LOW + DayCols.HIGH + DayCols.CHANCE) - DayCols.ICON - (if (bar) 120f else 8f)
    val narrow = wordsRoom < 110f
    val col = Ui.vertical(this)
    col.addView(status(p, 8f))
    col.addView(daysHeadings(bar, narrow))
    col.addView(Ui.hairline(this))
    val list = PagedListView<Day>(this, if (narrow && fs > 1.15f) 62f else 52f) { d, _ -> dayRow(f, d, today, u, if (bar) min to max else null, narrow) }.apply {
        hideSinglePage = true; compactBar(); layoutParams = Ui.fill()
    }
    paged = list
    col.addView(list)
    body.addView(col, FrameLayout.LayoutParams(-1, -1))
    list.setItems(days, PagedListView.Place.FIRST)
}

/** Days' columns, as fixed widths so every row lines up: day, drawing, condition (with the bar, the rest), low, high, chance. */
private object DayCols { const val DAY = 74f; const val ICON = 40f; const val LOW = 44f; const val HIGH = 48f; const val CHANCE = 70f }

private fun MainActivity.daysHeadings(bar: Boolean, narrow: Boolean): View = Ui.horizontal(this).apply {
    layoutParams = Ui.matchWrap(); setPadding(m, Ui.dp(context, 8f), m, Ui.dp(context, 4f))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    fun h(s: String, lp: LinearLayout.LayoutParams, end: Boolean = false) = addView(txt(s, Ui.SMALL_SP, 700).apply { layoutParams = lp; if (end) gravity = Gravity.END })
    if (narrow) h("Day and conditions", Ui.weighted(1f).apply { leftMargin = Ui.dp(context, DayCols.ICON) })
    else {
        h("Day", LinearLayout.LayoutParams(Ui.dpText(context, DayCols.DAY), -2))
        h("Conditions", Ui.weighted(1f).apply { leftMargin = Ui.dp(context, DayCols.ICON) })
    }
    h("Low", LinearLayout.LayoutParams(Ui.dpText(context, DayCols.LOW), -2), end = true)
    if (bar) addView(View(context), LinearLayout.LayoutParams(0, 1, 0.9f))
    h("High", LinearLayout.LayoutParams(Ui.dpText(context, DayCols.HIGH), -2).apply { leftMargin = Ui.dp(context, if (bar) 0f else 8f) })
    h("Chance", LinearLayout.LayoutParams(Ui.dpText(context, DayCols.CHANCE), -2), end = true)
}

private fun MainActivity.dayRow(f: Forecast, d: Day, today: LocalDate, u: Units, scale: Pair<Int, Int>?, narrow: Boolean): View = Ui.horizontal(this).apply {
    setPadding(m, 0, m, 0)
    gravity = Gravity.CENTER_VERTICAL
    isClickable = true; isFocusable = true
    setOnClickListener { daySheet(f, d) }
    val label = Times.dayLabel(d.date, today)
    val amount = dayAmount(d, u)
    contentDescription = listOfNotNull(label, Wmo.words(d.code), "low ${u.t(d.low)}", "high ${u.t(d.high)}",
        d.chanceMax?.let { "chance ${Units.percent(it)}" }, amount).joinToString(", ")
    val date = when (label) { "Today", "Tomorrow" -> label; else -> "${d.date.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)} ${d.date.dayOfMonth}" }
    if (narrow) {
        // narrow and large: the drawing, then the day over its condition
        addView(icon(Wmo.icon(d.code), 32f).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = Ui.dp(context, 8f) })
        addView(Ui.vertical(context).apply {
            layoutParams = Ui.weighted(1f); setPadding(0, 0, Ui.dp(context, 6f), 0)
            addView(txt(if (label == "Today" || label == "Tomorrow") label else "${Times.weekday(d.date)} ${d.date.dayOfMonth}", 18f, 700))
            addView(txt(Wmo.words(d.code), Ui.SMALL_SP).apply { maxLines = 2 })
        })
    } else {
        addView(Ui.vertical(context).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dpText(context, DayCols.DAY), -2)
            addView(txt(Times.weekday(d.date), 18f, 700))
            addView(txt(date, Ui.SMALL_SP))
        })
        addView(icon(Wmo.icon(d.code), 32f).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = Ui.dp(context, 8f) })
        addView(txt(Wmo.words(d.code), Ui.SMALL_SP).apply { layoutParams = Ui.weighted(1f); maxLines = 2; setPadding(0, 0, Ui.dp(context, 6f), 0) })
    }
    addView(Ui.digits(context, u.t(d.low), 20f, 500).apply { layoutParams = LinearLayout.LayoutParams(Ui.dpText(context, DayCols.LOW), -2); gravity = Gravity.END })
    if (scale != null) addView(RangeBar(context, u.degrees(d.low), u.degrees(d.high), scale.first, scale.second).apply {
        setPadding(Ui.dp(context, 10f), 0, Ui.dp(context, 10f), 0)
    }, LinearLayout.LayoutParams(0, Ui.dp(context, 20f), 0.9f))
    addView(Ui.digits(context, u.t(d.high), 20f, 700).apply { layoutParams = LinearLayout.LayoutParams(Ui.dpText(context, DayCols.HIGH), -2).apply { leftMargin = Ui.dp(context, if (scale != null) 0f else 8f) } })
    addView(Ui.vertical(context).apply {
        layoutParams = LinearLayout.LayoutParams(Ui.dpText(context, DayCols.CHANCE), -2); gravity = Gravity.END
        addView(Ui.digits(context, d.chanceMax?.let { Units.percent(it) } ?: "--", 18f, 700).apply { gravity = Gravity.END })
        amount?.let { addView(Ui.digits(context, it, Ui.SMALL_SP).apply { gravity = Gravity.END; maxLines = 1 }) }
    })
    for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** A day's amount worth printing under its chance: snow from 0.1 in (2.5 mm), else rain from 0.01 in; nothing otherwise. */
private fun dayAmount(d: Day, u: Units): String? {
    val snow = d.snowSum; val rain = d.precipSum
    return when {
        snow != null && snow >= 0.25 -> u.snow(snow)
        rain != null && rain >= 0.254 -> u.rain(rain)
        else -> null
    }
}

/** A day: its hours as a compact chart (23, 24 or 25 of them), then wind, chance, the amounts apart, UV and sun times. */
internal fun MainActivity.daySheet(f: Forecast, d: Day) {
    val u = Weather.units
    val s = Sheet(this, Times.dayLong(d.date), scrolls = false, onCloseTap = { host.close() })
    val blocks = ArrayList<Pager.Block>()
    blocks += Pager.Block(line("${Wmo.words(d.code)}. High ${u.t(d.high)}, low ${u.t(d.low)}.", 18f, 700, 14f))
    val hours = f.hoursOf(d.date)
    if (hours.isNotEmpty()) {
        blocks += Pager.Block(ChartView(this, hours, u, f.zone).apply {
            layoutParams = LinearLayout.LayoutParams(-1, Ui.dpText(context, 230f))
            setPadding(m, Ui.dp(context, 12f), m, 0)
        })
        blocks += Pager.Block(line(chartSummary(hours, u, f.zone).joinToString(" "), Ui.BODY_SP, 400, 6f))
    }
    fun row(label: String, value: String) { blocks += Pager.Block(Rows.row(this, label, "", txt(value, Ui.BODY_SP, 700).apply { gravity = Gravity.END })) }
    row("Wind", listOf(u.wind(d.windMax, d.windDir), u.gusts(d.gustMax, d.windMax).lowercase()).filter { it.isNotEmpty() }.joinToString(", "))
    row("Chance of rain or snow", d.chanceMax?.let { Units.percent(it) } ?: "Not available")
    row("Rain and melted snow", u.rainAmount(d.precipSum))
    row("Snowfall", u.snowAmount(d.snowSum))
    row("UV", Units.uv(d.uvMax))
    row("Sunrise", d.sunrise?.let { Times.clock(it, f.zone) } ?: "Not available")
    row("Sunset", d.sunset?.let { Times.clock(it, f.zone) } ?: "Not available")
    s.body.addView(Pager(this).apply { layoutParams = Ui.fill(); setBlocks(blocks) })
    host.open(s)
}
