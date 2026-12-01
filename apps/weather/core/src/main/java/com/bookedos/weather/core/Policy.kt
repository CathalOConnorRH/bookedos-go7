// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/**
 * When the app asks the providers for anything (the design agreed 2026-11-17, "Data and budget"):
 * - on opening a place, only when its forecast is over 30 minutes old (or there is none);
 * - Update asks for that place only; a second tap within 60 s does nothing new, and nothing counts down;
 * - a provider's Retry-After is kept: nothing goes to it before then;
 * - coordinates leave the device rounded to 0.01°; the user agent is "BookedWeather", with no cookies or ids;
 * - widgets: each distinct widget place once per pass, however many widgets show it.
 */
object Policy {
    const val OPEN_AFTER_MS = 30 * 60_000L
    const val COOLDOWN_MS = 60_000L
    const val TIMEOUT_MS = 10_000
    const val MAX_BYTES = 2 * 1024 * 1024
    const val USER_AGENT = "BookedWeather"
    const val POINTS_TTL_MS = 30L * 24 * 3_600_000
    /** An alert check older than this cannot say "No active alerts". */
    const val ALERTS_FRESH_MS = 3_600_000L
    const val MAX_PLACES = 10

    /** A coordinate as sent: rounded to 0.01°, dot decimal, no "-0.00". */
    fun coord(v: Double): String {
        val r = (v * 100).roundToLong() / 100.0
        val s = String.format(Locale.US, "%.2f", r)
        return if (s == "-0.00") "0.00" else s
    }

    /** Open fetches when there is no forecast, it is over 30 min old, or the clock went back past it. */
    fun dueOnOpen(fetchedAt: Long?, now: Long): Boolean =
        fetchedAt == null || now - fetchedAt > OPEN_AFTER_MS || now < fetchedAt - 5 * 60_000

    fun pointsDue(checkedAt: Long?, now: Long): Boolean = checkedAt == null || now - checkedAt > POINTS_TTL_MS || now < checkedAt

    /** The Update button's 60 s: [tap] says whether a tap starts a new update. Taps inside the window do nothing. */
    class Cooldown(private val ms: Long = COOLDOWN_MS) {
        private val last = HashMap<String, Long>()
        @Synchronized fun tap(key: String, now: Long): Boolean {
            val l = last[key]
            if (l != null && now - l in 0 until ms) return false
            last[key] = now; return true
        }
        @Synchronized fun clear() = last.clear()
    }

    /** A Retry-After header (seconds, or an HTTP date) as the instant to wait for; null when absent or unreadable. */
    fun retryAfter(header: String?, now: Long): Long? {
        val h = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        h.toLongOrNull()?.let { return now + it.coerceIn(0, 24 * 3600) * 1000 }
        return runCatching { ZonedDateTime.parse(h, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
            ?.coerceAtMost(now + 24 * 3_600_000L)
    }

    /**
     * The places one widget pass fetches: each distinct place on a widget, once. A widget that follows the default
     * place counts as the default; a widget whose place was removed fetches nothing.
     */
    fun widgetPlaces(bindings: Collection<WidgetBinding>, places: PlaceList): List<Place> =
        bindings.mapNotNull { places.resolve(it) }.distinctBy { it.id }

    /**
     * Requests a day for the widget places at one pass every [everyHours]: a forecast and an air quality request per
     * place, plus an alert check for a US place (24 passes: 72 for one US place, 288 for four, 720 for ten).
     */
    fun dailyRequests(places: List<Place>, everyHours: Int): Int {
        if (everyHours <= 0) return 0
        val passes = 24 / everyHours
        return places.sumOf { passes * (2 + if (it.us) 1 else 0) }
    }
}

/** How often the widgets update: every hour (the default), every 3 hours, or off. */
enum class WidgetUpdates(val label: String, val hours: Int) {
    HOURLY("Every hour", 1), THREE_HOURS("Every 3 hours", 3), OFF("Off", 0);
    companion object { fun of(s: String?) = entries.firstOrNull { it.name == s } ?: HOURLY }
}
