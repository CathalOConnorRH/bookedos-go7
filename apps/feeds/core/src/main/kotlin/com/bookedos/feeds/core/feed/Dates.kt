// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Reads the dates feeds actually contain into epoch milliseconds.
 *
 * Handles RFC 822 / 1123 (RSS) with the usual mistakes: missing seconds, missing or wrong weekday, named zones (GMT,
 * UT, UTC, Z, the US zones and a few common others), numeric offsets with or without a colon, two-digit years, extra
 * spaces, full month names and "Sept". Handles RFC 3339 / ISO 8601 (Atom, JSON Feed) with or without seconds,
 * fractional seconds, Z or an offset, and date-only forms. Also reads "2026-12-02 14:05:00", "2026/12/02 14:05",
 * asctime / Java style "Wed Dec 2 14:05:00 UTC 2026", "December 2, 2026 2:05 PM" and "2 December 2026".
 *
 * A date without a zone is taken as UTC. A date-only value is midnight UTC.
 */
object Dates {
    /** The instant [s] names, in epoch milliseconds, or null when it is empty or not a date this can read. */
    fun parse(s: String?): Long? {
        if (s == null) return null
        val t = s.replace('\u00A0', ' ').replace(COMMENT, " ").trim().replace(WS, " ")
        if (t.isEmpty()) return null
        return try {
            iso(t) ?: rfc(t) ?: asctime(t) ?: us(t)
        } catch (_: RuntimeException) {
            null
        }
    }

    private val WS = Regex("\\s+")

    // RFC 822 allows a trailing comment such as "(UTC)" or "(Pacific Standard Time)".
    private val COMMENT = Regex("\\([^)]*\\)")

    // 2026-12-02, 2026-12-02T14:05, 2026-12-02T14:05:09.123+01:00, 2026/12/02 14:05:00 Z, 20261202T140509Z
    private val ISO = Regex(
        "(\\d{4})[-/]?(\\d{2})[-/]?(\\d{2})" +
            "(?:[Tt ]\\s*(\\d{1,2}):?(\\d{2})(?::?(\\d{2})(?:[.,](\\d+))?)?)?" +
            "\\s*(Z|z|UTC|GMT|UT|[+-]\\d{1,2}(?::?\\d{2})?)?",
    )

    private fun iso(t: String): Long? {
        val m = ISO.matchEntire(t) ?: return null
        val g = m.groupValues
        val y = g[1].toInt()
        val mo = g[2].toInt()
        val d = g[3].toInt()
        if (g[4].isEmpty()) {
            if (g[8].isNotEmpty() && !g[8].equals("Z", true)) return null
            return LocalDate.of(y, mo, d).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        }
        val nanos = if (g[7].isEmpty()) 0 else (g[7] + "000000000").substring(0, 9).toInt()
        val off = zoneOffset(g[8]) ?: return null
        return build(y, mo, d, g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt(), nanos, off)
    }

    private const val MONTH = "([A-Za-z]{3,9})\\.?"
    private const val TIME = "(\\d{1,2}):(\\d{2})(?::(\\d{2})(?:[.,]\\d+)?)?"
    private const val ZONE = "([A-Za-z]{1,5}(?:\\s*[+-]\\d{1,2}(?::?\\d{2})?)?|[+-]\\d{1,2}(?::?\\d{2})?)"

    // [Weekday,] 2 Dec 2026 [14:05[:09]] [zone]   (also 02-Dec-2026, 2 December, 2026)
    private val RFC = Regex(
        "(?:[A-Za-z]+\\.?,?\\s*)?(\\d{1,2})[\\s-]*$MONTH[\\s,-]*(\\d{2,4})" +
            "(?:\\s*,?\\s*(?:at\\s+)?$TIME\\s*([AaPp]\\.?[Mm]\\.?)?)?\\s*$ZONE?",
    )

    private fun rfc(t: String): Long? {
        val m = RFC.matchEntire(t) ?: return null
        val g = m.groupValues
        val mo = month(g[2]) ?: return null
        return assemble(year(g[3]), mo, g[1].toInt(), g[4], g[5], g[6], g[7], g[8])
    }

    // Wed Dec 2 14:05:09 2026, Wed Dec 02 14:05:09 UTC 2026
    private val ASCTIME = Regex(
        "(?:[A-Za-z]+,?\\s+)?$MONTH\\s+(\\d{1,2})\\s+$TIME(?:\\s+$ZONE)?\\s+(\\d{4})",
    )

    private fun asctime(t: String): Long? {
        val m = ASCTIME.matchEntire(t) ?: return null
        val g = m.groupValues
        val mo = month(g[1]) ?: return null
        return assemble(g[7].toInt(), mo, g[2].toInt(), g[3], g[4], g[5], "", g[6])
    }

    // [Wednesday,] December 2, 2026 [2:05 PM] [zone]
    private val US = Regex(
        "(?:[A-Za-z]+,?\\s+)?$MONTH\\s+(\\d{1,2})(?:st|nd|rd|th)?,?\\s+(\\d{4})" +
            "(?:\\s*,?\\s*(?:at\\s+)?$TIME\\s*([AaPp]\\.?[Mm]\\.?)?)?\\s*$ZONE?",
    )

    private fun us(t: String): Long? {
        val m = US.matchEntire(t) ?: return null
        val g = m.groupValues
        val mo = month(g[1]) ?: return null
        return assemble(g[3].toInt(), mo, g[2].toInt(), g[4], g[5], g[6], g[7], g[8])
    }

    private fun assemble(y: Int, mo: Int, d: Int, h: String, mi: String, sec: String, ampm: String, zone: String): Long? {
        val off = zoneOffset(zone.trim()) ?: return null
        if (h.isEmpty()) {
            return LocalDate.of(y, mo, d).atStartOfDay().toInstant(off).toEpochMilli()
        }
        var hour = h.toInt()
        if (ampm.isNotEmpty()) {
            val pm = ampm[0].lowercaseChar() == 'p'
            if (hour !in 1..12) return null
            hour = when {
                pm && hour != 12 -> hour + 12
                !pm && hour == 12 -> 0
                else -> hour
            }
        }
        return build(y, mo, d, hour, mi.toInt(), sec.ifEmpty { "0" }.toInt(), 0, off)
    }

    private fun build(y: Int, mo: Int, d: Int, h: Int, mi: Int, sec: Int, nanos: Int, off: ZoneOffset): Long {
        // 24:00 means the end of the day; a leap second is read as :59.
        val endOfDay = h == 24 && mi == 0 && sec == 0
        val dt = LocalDateTime.of(y, mo, d, if (endOfDay) 0 else h, mi, sec.coerceAtMost(59), nanos)
        return (if (endOfDay) dt.plusDays(1) else dt).toInstant(off).toEpochMilli()
    }

    private fun year(s: String): Int {
        val y = s.toInt()
        return when (s.length) {
            2 -> if (y < 50) 2000 + y else 1900 + y // RFC 2822 section 4.3
            3 -> 1900 + y // a year from a broken strftime %y
            else -> y
        }
    }

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val MONTH_NAMES = listOf(
        "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december",
    )

    private fun month(s: String): Int? {
        val l = s.lowercase()
        if (l.length < 3) return null
        val i = MONTHS.indexOf(l.substring(0, 3))
        if (i < 0) return null
        // Accept "Dec", "Sept", "Decem" style truncations and the full name, not other words.
        return if (MONTH_NAMES[i].startsWith(l)) i + 1 else null
    }

    private val NAMED = mapOf(
        "z" to 0, "gmt" to 0, "ut" to 0, "utc" to 0, "wet" to 0,
        "est" to -5, "edt" to -4, "cst" to -6, "cdt" to -5, "mst" to -7, "mdt" to -6, "pst" to -8, "pdt" to -7,
        "akst" to -9, "akdt" to -8, "hst" to -10, "ast" to -4, "adt" to -3, "nzst" to 12, "nzdt" to 13,
        "bst" to 1, "cet" to 1, "cest" to 2, "met" to 1, "mest" to 2, "eet" to 2, "eest" to 3, "west" to 1,
        "msk" to 3, "jst" to 9, "kst" to 9, "aest" to 10, "aedt" to 11, "acst" to 9, "awst" to 8,
    )

    private val NUMERIC = Regex("([+-])(\\d{1,2})(?::?(\\d{2}))?")

    private fun zoneOffset(z: String): ZoneOffset? {
        if (z.isEmpty()) return ZoneOffset.UTC
        val l = z.lowercase().replace(" ", "")
        NAMED[l]?.let { return ZoneOffset.ofHours(it) }
        // "GMT+0100", "UTC-5"
        for (p in listOf("gmt", "utc", "ut")) {
            if (l.startsWith(p) && l.length > p.length && (l[p.length] == '+' || l[p.length] == '-')) {
                return numeric(l.substring(p.length))
            }
        }
        numeric(l)?.let { return it }
        // RFC 822 military letters are famously unreliable; any single letter is read as UTC.
        if (l.length == 1 && l[0] in 'a'..'z' && l != "j") return ZoneOffset.UTC
        return null
    }

    private fun numeric(s: String): ZoneOffset? {
        val m = NUMERIC.matchEntire(s) ?: return null
        val sign = if (m.groupValues[1] == "-") -1 else 1
        val h = m.groupValues[2].toInt()
        val mi = m.groupValues[3].ifEmpty { "0" }.toInt()
        if (h > 18 || mi > 59) return null
        return ZoneOffset.ofTotalSeconds(sign * (h * 3600 + mi * 60))
    }
}
