// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import java.time.ZoneId

/**
 * One reading of a saved forecast for every surface that shows a place's temperature (Now, the switcher, Places and the
 * widgets): the agreed plan of 2026-11-30, "Presentation selector" and "B Estimate age".
 *
 * - At most 24 hours after it was saved: the provider's current value when it is valid now and has a temperature,
 *   else the hour that holds now (labelled "Forecast for 9 AM"). Over 6 hours old it is an "Older forecast".
 * - Over 24 hours and up to exactly 72 hours: the covering hour, when it has a temperature, as a labelled estimate:
 *   "Forecast for 9 AM" and "Saved Sun 7:41 AM", always together.
 * - Beyond 72 hours: only the saved age; the dated future periods and valid alerts stay on their own pages.
 * - The hour is chosen by its valid time (time <= now < time + 1 h), never the nearest one.
 */
object Present {
    const val ESTIMATE_MS = 72 * 3_600_000L

    enum class Kind {
        /** Current conditions, or the hour holding now, from a forecast at most 6 hours old. */
        CURRENT,
        /** The same, from a forecast over 6 and at most 24 hours old. */
        OLDER,
        /** Over 24 and at most 72 hours old: the covering hour, labelled with its hour and the saved time. */
        ESTIMATE,
        /** Over 72 hours old: the saved age, no number. */
        TOO_OLD,
        /** The forecast covers later periods but has no temperature for this hour. */
        NO_HOUR,
        /** The saved forecast has ended. */
        ENDED,
        /** Nothing saved, or it no longer reads. */
        NONE,
    }

    /**
     * What to show for [kind]. [conditions] is set when there is a number to show; [fromHour] when it is a forecast
     * hour rather than the provider's current value (then it carries "Forecast for 9 AM").
     */
    data class Headline(val kind: Kind, val conditions: Freshness.Conditions?, val savedAt: Long?, val fromHour: Boolean) {
        val temp: Double? get() = conditions?.temp
        val hasNumber: Boolean get() = conditions?.temp != null
        /** An estimate is shown smaller (44 sp on Now) with both of its labels. */
        val estimate: Boolean get() = kind == Kind.ESTIMATE
    }

    fun of(f: Forecast?, savedAt: Long?, now: Long): Headline {
        if (f == null || savedAt == null) return Headline(Kind.NONE, null, savedAt, false)
        if (f.end <= now) return Headline(Kind.ENDED, null, savedAt, false)
        // a clock set back behind the save reads as just saved
        val age = maxOf(0L, now - savedAt)
        val hour = f.hourAt(now)?.takeIf { it.temp != null }
        if (age > ESTIMATE_MS) return Headline(Kind.TOO_OLD, null, savedAt, false)
        if (age > Freshness.STALE_MS)
            return if (hour != null) Headline(Kind.ESTIMATE, Freshness.ofHour(hour), savedAt, true) else Headline(Kind.NO_HOUR, null, savedAt, false)
        val kind = if (age > Freshness.OLDER_MS) Kind.OLDER else Kind.CURRENT
        Freshness.current(f, now)?.let { return Headline(kind, it, savedAt, false) }
        if (hour != null) return Headline(kind, Freshness.ofHour(hour), savedAt, true)
        return Headline(Kind.NO_HOUR, null, savedAt, false)
    }

    /** "Forecast for 9 AM" (in the place's zone), for a number taken from an hour. */
    fun forLabel(h: Headline, zone: ZoneId): String? =
        if (h.fromHour) h.conditions?.let { "Forecast for ${Times.hour(it.validAt, zone)}" } else null

    /** "Saved Sun 7:41 AM" (the device's clock), which always travels with an estimate. */
    fun savedLabel(h: Headline, deviceZone: ZoneId, now: Long): String? =
        h.savedAt?.let { "Saved ${Times.stamp(it, deviceZone, now)}" }

    /** The words in place of a number: "Saved forecast is 4 days old", "Forecast has ended", "No forecast saved yet". */
    fun noNumber(h: Headline, now: Long): String = when (h.kind) {
        Kind.TOO_OLD -> "Saved forecast is ${ageWords(now - (h.savedAt ?: now))} old"
        Kind.NO_HOUR -> "No temperature for this hour"
        Kind.ENDED -> "Forecast has ended"
        Kind.NONE -> "No forecast saved yet"
        else -> if (h.hasNumber) "" else "No temperature for this hour"
    }

    /** A short state for a row in Places and the switcher (the number sits beside it). */
    fun rowState(h: Headline, deviceZone: ZoneId, now: Long): String = when (h.kind) {
        Kind.CURRENT -> h.savedAt?.let { "As of ${Times.stamp(it, deviceZone, now)}" } ?: "Now"
        Kind.OLDER, Kind.ESTIMATE -> savedLabel(h, deviceZone, now) ?: "Saved forecast"
        Kind.TOO_OLD -> "Saved ${ageWords(now - (h.savedAt ?: now))} ago"
        Kind.NO_HOUR -> "No temperature now"
        Kind.ENDED -> "Forecast ended"
        Kind.NONE -> "No saved forecast"
    }

    /** "4 days", "3 days": whole days, never fewer than 3 (only said beyond 72 hours). */
    fun ageWords(ms: Long): String {
        val d = maxOf(3L, ms / (24 * 3_600_000L))
        return "$d days"
    }

    /**
     * The status line under the headline. [stampShown]: the headline already carries "Saved ..." (an estimate), so the
     * line says only what is happening. [waiting]: no usable network yet after waking; a static line, never a timeout.
     * [attemptAt]: when this screen last asked for an update of the place; "No internet" and "Update failed" are said
     * only for a failure from that attempt or later, never for an old one found on waking.
     */
    fun status(s: Snapshot?, now: Long, deviceZone: ZoneId, updating: Boolean, waiting: Boolean, stampShown: Boolean, attemptAt: Long?): String {
        if (updating) return "Updating"
        val at = s?.forecastAt
        val failedAt = s?.failedAt
        val failed = failedAt != null && attemptAt != null && failedAt >= attemptAt && (at == null || failedAt > at)
        val offline = s?.offline == true
        if (at == null) return when {
            failed && offline -> "No internet. No forecast saved yet."
            failed -> "Update failed. No forecast saved yet."
            waiting -> "Waiting for Wi-Fi"
            else -> "No forecast saved yet."
        }
        val stamp = Times.stamp(at, deviceZone, now)
        if (stampShown) return when {
            failed && offline -> "No internet"
            failed -> "Update failed"
            waiting -> "Waiting for Wi-Fi"
            else -> ""
        }
        return when {
            failed && offline -> "No internet. Showing the forecast from $stamp."
            failed -> "Update failed. Showing the forecast from $stamp."
            waiting -> "Waiting for Wi-Fi. Showing the forecast from $stamp."
            Freshness.age(at, now) != Freshness.Age.FRESH -> "Older forecast, from $stamp."
            else -> "As of $stamp"
        }
    }

    /** The alert line beside the status when alerts were not checked recently: never a box that looks like an alert. */
    fun alertLine(a: AlertState?, deviceZone: ZoneId, now: Long): String? = when (a) {
        is AlertState.NotChecked -> a.lastAt?.let { "Alerts not checked since ${Times.stamp(it, deviceZone, now)}" } ?: "Alerts not checked yet"
        // a warning still in force from an old check keeps its bar, and says when it was checked
        is AlertState.Active -> if (now - a.checkedAt > Policy.ALERTS_FRESH_MS) "Alerts last checked ${Times.stamp(a.checkedAt, deviceZone, now)}" else null
        else -> null
    }
}
