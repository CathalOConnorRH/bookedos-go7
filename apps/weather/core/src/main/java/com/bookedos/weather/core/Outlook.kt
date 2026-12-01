// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * What the pages say about the hours ahead, worked out from the saved hourly forecast (agreed plan 2026-11-30, Now
 * "Next change" and Hours "Chance"), and the chart's scale. Pure: the pages only print it.
 */
object Outlook {
    /** Weather codes grouped by what falls: dry (sky, fog), rain, snow, mixed (freezing), thunder; unknown codes apart. */
    enum class Group(val noun: String) { DRY(""), RAIN("Rain"), SNOW("Snow"), MIXED("Freezing rain or sleet"), THUNDER("Thunderstorms"), UNKNOWN("") }

    fun group(code: Int?): Group = when (code) {
        0, 1, 2, 3, 45, 48 -> Group.DRY
        51, 53, 55, 61, 63, 65, 80, 81, 82 -> Group.RAIN
        71, 73, 75, 77, 85, 86 -> Group.SNOW
        56, 57, 66, 67 -> Group.MIXED
        95, 96, 99 -> Group.THUNDER
        else -> Group.UNKNOWN
    }

    /**
     * Now's one "Next change" line from the next 12 elapsed hours, or null when nothing can be said for sure:
     * - the earliest hour whose weather turns wet and differs from now: "Snow forecast at 5 PM, 61%";
     * - all 12 hours present, known and dry, and dry now: the daytime high and its first hour ("High of 57° at 1 PM"),
     *   or overnight the low ("Low of 28° at 6 AM");
     * - gaps, unknown codes, or already wet with no new kind coming: nothing (a daily chance never sets an hour).
     */
    fun nextChange(f: Forecast, now: Long, currentCode: Int?, units: Units): String? {
        val hours = f.hours.filter { it.time > now && it.time <= now + 12 * Forecast.HOUR_MS }
        if (hours.isEmpty()) return null
        val cur = group(currentCode)
        for (h in hours) {
            val g = group(h.code)
            if (g == Group.UNKNOWN) return null                     // the onset could be in this hour
            if (g != Group.DRY && g != cur) {
                val chance = h.chance?.let { ", ${it.roundToInt()}%" } ?: ""
                return "${g.noun} forecast at ${Times.hour(h.time, f.zone)}$chance"
            }
        }
        val complete = hours.size >= 12 && hours.zipWithNext().all { (a, b) -> b.time - a.time == Forecast.HOUR_MS }
        if (!complete || cur != Group.DRY || hours.any { group(it.code) != Group.DRY || it.temp == null }) return null
        val day = hours.filter { it.isDay == true }
        return if (day.isNotEmpty()) {
            val top = day.maxOf { units.degrees(it.temp)!! }
            val at = day.first { units.degrees(it.temp) == top }
            "High of $top° at ${Times.hour(at.time, f.zone)}"
        } else {
            val low = hours.minOf { units.degrees(it.temp)!! }
            val at = hours.first { units.degrees(it.temp) == low }
            "Low of $low° at ${Times.hour(at.time, f.zone)}"
        }
    }

    /** How the chance of rain or snow is shown over some hours. */
    sealed class Chance {
        /** No hour has a chance. */
        object Unavailable : Chance()
        /** Every hour known and all under 10%: a sentence, not a plot. */
        data class Low(val max: Int) : Chance()
        /** Its own 0 to 100% plot; [partial] when some hours have none (gaps kept, and said). */
        data class Plot(val partial: Boolean, val max: Int, val maxAt: Long) : Chance()
    }

    fun chance(hours: List<Hour>): Chance {
        val known = hours.filter { it.chance != null }
        if (known.isEmpty()) return Chance.Unavailable
        val top = known.maxByOrNull { it.chance!! }!!
        val max = top.chance!!.roundToInt()
        if (known.size == hours.size && top.chance < 10) return Chance.Low(max)
        return Chance.Plot(known.size < hours.size, max, top.time)
    }

    /** The chance in words: "Highest chance of rain or snow 1%", "Chance of rain or snow 0% throughout", "Chance unavailable". */
    fun chanceWords(c: Chance, zone: ZoneId): String = when (c) {
        Chance.Unavailable -> "Chance unavailable"
        is Chance.Low -> if (c.max == 0) "Chance of rain or snow 0% throughout" else "Highest chance of rain or snow ${c.max}%"
        is Chance.Plot -> "Highest chance of rain or snow ${c.max}% at ${Times.hour(c.maxAt, zone)}" + if (c.partial) ". Some hours unavailable" else ""
    }

    /**
     * Three to five tick values for a temperature scale over [lo]..[hi] (display degrees): steps of 1, 2 or 5 times a
     * power of ten, the range widened to at least 4 degrees so a flat day is not drawn as a cliff.
     */
    fun ticks(lo: Int, hi: Int): List<Int> {
        var a = minOf(lo, hi).toDouble(); var b = maxOf(lo, hi).toDouble()
        if (b - a < 4) { val mid = (a + b) / 2; a = floor(mid - 2); b = a + 4 }
        var p = 1
        while (true) {
            for (m in intArrayOf(1, 2, 5)) {
                val step = m * p
                val start = (floor(a / step) * step).toInt(); val end = (ceil(b / step) * step).toInt()
                if ((end - start) / step + 1 <= 5) return (start..end step step).toList()
            }
            p *= 10
        }
    }

    /** The runs of night ([Hour.isDay] false) as (first hour's time, the end of the last), in order. */
    fun nights(hours: List<Hour>): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        var start: Long? = null; var end = 0L
        for (h in hours) {
            if (h.isDay == false) { if (start == null) start = h.time; end = h.time + Forecast.HOUR_MS }
            else if (start != null) { out += start to end; start = null }
        }
        start?.let { out += it to end }
        return out
    }

    /** The first highest and first lowest hour with a temperature, in display degrees. */
    fun extremes(hours: List<Hour>, units: Units): Pair<Pair<Hour, Int>, Pair<Hour, Int>>? {
        val known = hours.filter { it.temp != null }
        if (known.isEmpty()) return null
        val hi = known.maxOf { units.degrees(it.temp)!! }; val lo = known.minOf { units.degrees(it.temp)!! }
        return (known.first { units.degrees(it.temp) == hi } to hi) to (known.first { units.degrees(it.temp) == lo } to lo)
    }
}
