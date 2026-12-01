// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** The bridge's state file (fg, class, touch_lock, cold, warm, adjust, uinput), one key=value a line. */
fun parseBridgeState(lines: List<String>): Map<String, String> =
    lines.associate { it.substringBefore('=') to it.substringAfter('=', "") }

/** The button test's view of btn_log: the newest 14 lines, newest first. */
fun parseBtnLog(lines: List<String>): List<String> = lines.takeLast(14).reversed()

/**
 * The event feed emptied once it has grown past [limit] bytes, and only when nothing has been written to it for
 * [quietMs]; [idleMs] is how long it has been since the last line. True when the file was emptied.
 *
 * 2026-10-09 audit: the bridge tails the feed from where it last read, and when the file comes back shorter it carries
 * on from the file's new END (epdbridge.c events_tick, as built at b0ce2c1), so whatever was written between the cut
 * and its next look is never read. The cut used to run as the accessibility service started, a moment before it wrote
 * SERVICE_UP, NIGHT, ROTATION and the front window: on a boot that found the feed past the limit the bridge heard none
 * of them, and with Dark theme on it went unnoticed for the whole session (the bridge has no other way to learn it at
 * boot). The file was also never cut while the service stayed up, so it grew for as long as the reader ran. Now the
 * heartbeat cuts it, at a quiet moment, and writes nothing for a second after.
 */
fun trimEventFeed(file: File, limit: Long, idleMs: Long, quietMs: Long): Boolean {
    if (idleMs < quietMs) return false
    return try { if (file.length() > limit) { file.writeText(""); true } else false } catch (_: Exception) { false }
}

/**
 * A small file the bridge writes, read again only when it has changed (2026-09-26 sweep).
 *
 * The settings page re-read the bridge's state file every 2 s and the button log every second while the Buttons tab
 * showed: an open, a read, a split and a map each time, in a debug build that runs interpreted. Measured on an idle
 * page: 0.3 s of CPU a minute, 45 % of it in that reading. One stat now answers "unchanged" and the last result is
 * handed back, which is the same value the page already shows, so nothing on screen changes.
 *
 * The stamp is the file's identity (device and inode), its modification time to the nanosecond and its size. The
 * bridge replaces `state` through a tmp file and a rename, which gives it a new inode on every write, and appends to
 * `btn_log`, which grows it, so a write is seen even when two land inside one clock tick. A missing or unreadable
 * file reads as [empty], as it did before, and is looked at again on the next call.
 */
class ChangedFile<T>(private val file: File, private val empty: T, private val parse: (List<String>) -> T) {
    private var stamp: List<Any?>? = null
    private var last: T = empty

    fun read(): T {
        val now = try {
            val a = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            listOf(a.fileKey(), a.lastModifiedTime(), a.size())
        } catch (_: Exception) { return forget() }
        if (now == stamp) return last
        return try { parse(file.readLines()).also { last = it; stamp = now } } catch (_: Exception) { forget() }
    }

    private fun forget(): T { stamp = null; last = empty; return empty }
}
