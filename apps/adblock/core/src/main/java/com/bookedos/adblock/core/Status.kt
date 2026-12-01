// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the filter is actually doing, not only whether it runs (the ESP32 AdBlocker app's away states, without the home
 * blocker): ON = every lookup checked against the list; NO_LIST = running with no list yet, lookups pass unchecked
 * until one arrives; LIMITED = Android's Private DNS names a server, so Android sends lookups there encrypted and this
 * filter never sees them (never replaced with plain lookups); PAUSED = paused by you, lookups pass unchecked;
 * OFF = not running (with why, when Android stopped it).
 */
enum class Mode { OFF, ON, NO_LIST, LIMITED, PAUSED }

object Status {
    fun mode(running: Boolean, pausedUntil: Long, now: Long, privateDns: String?, listSize: Int): Mode = when {
        !running -> Mode.OFF
        pausedUntil > now -> Mode.PAUSED
        privateDns != null -> Mode.LIMITED
        listSize == 0 -> Mode.NO_LIST
        else -> Mode.ON
    }

    /** The page's heading and the line under it. [offWhy]: set when Android stopped the filter (another VPN). */
    fun words(m: Mode, listSize: Int, pausedUntil: Long, privateDns: String?, offWhy: String?, zone: ZoneId = ZoneId.systemDefault()): Pair<String, String> = when (m) {
        Mode.OFF -> "Off" to (offWhy ?: "Turn on to block ads and trackers on this device.")
        Mode.ON -> "On" to "Blocking ads and trackers on this device."
        Mode.NO_LIST -> "Getting ready" to "Downloading the block lists. Nothing is blocked until they arrive."
        Mode.LIMITED -> "Limited" to "Private DNS is set to ${privateDns ?: "a named server"}, so Blocker cannot check lookups. Set it to Automatic or Off in Settings > Network & internet."
        Mode.PAUSED -> "Paused until ${time(pausedUntil, zone)}" to "Nothing is blocked until then."
    }

    fun count(n: Long): String = String.format(Locale.US, "%,d", n)
    fun count(n: Int): String = count(n.toLong())

    fun time(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofPattern("h:mm a", Locale.US).format(Instant.ofEpochMilli(ms).atZone(zone))

    /** "today 8:12 AM", "yesterday 8:12 AM", "Nov 14" */
    fun whenShort(ms: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when (d) {
            today -> "today ${time(ms, zone)}"
            today.minusDays(1) -> "yesterday ${time(ms, zone)}"
            else -> DateTimeFormatter.ofPattern("MMM d", Locale.US).format(d)
        }
    }

    fun epochDay(ms: Long, zone: ZoneId = ZoneId.systemDefault()): Long = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()

}
