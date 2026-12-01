// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.content.Context
import android.text.format.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How times, dates and lengths of time read everywhere in the app. Follows the device's 12 or 24 hour setting. */
object Format {

    fun is24(ctx: Context): Boolean = DateFormat.is24HourFormat(ctx)

    /** "8:30 AM" or "08:30". */
    fun time(ctx: Context, hour: Int, minute: Int): String =
        if (is24(ctx)) String.format(Locale.US, "%02d:%02d", hour, minute)
        else String.format(Locale.US, "%d:%02d %s", h12(hour), minute, if (hour < 12) "AM" else "PM")

    fun time(ctx: Context, epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).let { time(ctx, it.hour, it.minute) }

    /** The digits alone, "8:30" or "08:30", for the big faces where AM and PM are set smaller beside them. */
    fun digits(ctx: Context, hour: Int, minute: Int): String =
        if (is24(ctx)) String.format(Locale.US, "%02d:%02d", hour, minute) else String.format(Locale.US, "%d:%02d", h12(hour), minute)

    /** "AM", "PM", or "" on a 24 hour clock. */
    fun meridiem(ctx: Context, hour: Int): String = if (is24(ctx)) "" else if (hour < 12) "AM" else "PM"

    fun h12(hour: Int): Int = if (hour % 12 == 0) 12 else hour % 12

    /** "Wednesday, September 23". */
    fun longDate(t: ZonedDateTime): String = t.format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.getDefault()))

    /** "Thu 8:30 AM" when [at] is not today, else just the time. */
    fun dayAndTime(ctx: Context, at: Long, nowMs: Long = System.currentTimeMillis()): String {
        val zone = ZoneId.systemDefault()
        val a = Instant.ofEpochMilli(at).atZone(zone)
        val n = Instant.ofEpochMilli(nowMs).atZone(zone)
        val t = time(ctx, a.hour, a.minute)
        return when (a.toLocalDate()) {
            n.toLocalDate() -> "Today $t"
            n.toLocalDate().plusDays(1) -> "Tomorrow $t"
            else -> a.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault())) + " " + t
        }
    }

    /** A countdown or a stopwatch reading in whole seconds, "4:05", "1:02:09": nothing under a second, anywhere. */
    fun clock(ms: Long): String {
        val s = ms.coerceAtLeast(0L) / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
    }

    /**
     * A lap time in whole seconds, "00:42", "12:10", "1:02:03" (2026-09-23: "for stopwatch, don't show anything
     * under a second"; it overrides the plan's hundredths, 2026-11-15). Laps are still measured to the millisecond on the
     * since-boot clock and stored that way; only the shown text is cut to the second, so a split and the totals agree.
     */
    fun lap(ms: Long): String {
        val s = ms.coerceAtLeast(0L) / 1000L; val h = s / 3600L; val m = (s / 60L) % 60L; val sec = s % 60L
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    /** A countdown shown while it runs, rounded up: a timer with 4.2 s left reads 0:05, and reads 0:00 only when it rings. */
    fun countdown(ms: Long): String = clock(((ms.coerceAtLeast(0L) + 999L) / 1000L) * 1000L)

    /**
     * The running timer's chip: under how many whole minutes are left, "<4m" with 3:22 left, "<1h 5m", "<1m" in the last
     * minute. Minutes because a chip counting seconds makes this panel flash its last digit every few seconds; "less
     * than" because a bare rounded "4m" read as four minutes (2026-09-23).
     */
    fun chip(minutes: Long): String {
        val h = minutes / 60; val m = minutes % 60
        return "<" + when { h == 0L -> "${m}m"; m == 0L -> "${h}h"; else -> "${h}h ${m}m" }
    }

    /**
     * Time left as SystemUI's status bar chip counts it ("03:42", "1:02:09"; DateUtils.formatElapsedTime's formats), for
     * a paused timer's chip, so it reads as the running one did. Rounded up, as this app's countdown is.
     */
    fun elapsed(ms: Long): String {
        val s = (ms.coerceAtLeast(0L) + 999L) / 1000L; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    /** "5 min", "1 h 30 min", "45 s": a length of time in words. */
    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0L); val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return listOfNotNull(h.takeIf { it > 0 }?.let { "$it h" }, m.takeIf { it > 0 }?.let { "$it min" },
            sec.takeIf { it > 0 }?.let { "$it s" }).joinToString(" ").ifEmpty { "0 s" }
    }
}
