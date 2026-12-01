// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock.core

/**
 * The domains blocked lately, each once, with how often and when last: what the Recently blocked page lists, newest
 * first. Bounded (the oldest go first), safe to feed from the DNS threads while the page reads it.
 */
class Recent(private val capacity: Int = 300) {
    data class Entry(val name: String, val count: Int, val last: Long)

    private val map = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > capacity
    }

    @Synchronized fun add(name: String, at: Long) {
        val n = BlockList.normalize(name)
        val old = map[n]
        map[n] = Entry(n, (old?.count ?: 0) + 1, at)
    }

    /** Newest first. */
    @Synchronized fun list(): List<Entry> = map.values.sortedByDescending { it.last }

    @Synchronized fun forget(name: String) { map.remove(name) }
    @Synchronized fun clear() = map.clear()
    @Synchronized fun size() = map.size

    /** One line per entry, "name\tcount\tlast", for keeping across a restart of the filter. */
    @Synchronized fun encode(): String = map.values.joinToString("\n") { "${it.name}\t${it.count}\t${it.last}" }

    @Synchronized fun decodeInto(s: String?) {
        if (s.isNullOrBlank()) return
        for (line in s.split('\n')) {
            val f = line.split('\t'); if (f.size != 3) continue
            val c = f[1].toIntOrNull() ?: continue; val t = f[2].toLongOrNull() ?: continue
            map[f[0]] = Entry(f[0], c, t)
        }
    }
}

/** Blocked and allowed lookups of one day (local calendar day, by its epoch day number); a new day starts at zero. */
data class DayCounts(val day: Long = 0, val blocked: Long = 0, val allowed: Long = 0) {
    fun on(today: Long): DayCounts = if (today == day) this else DayCounts(today)
    fun block(today: Long) = on(today).let { it.copy(blocked = it.blocked + 1) }
    fun allow(today: Long) = on(today).let { it.copy(allowed = it.allowed + 1) }
}

/** The downloadable lists. Fetched straight from their publishers on this device; nothing of theirs ships in the image. */
data class Source(val id: String, val name: String, val url: String, val byDefault: Boolean)

object Sources {
    // the ESP32 AdBlocker's two lists (its primary and its second list), the same URLs
    val ALL = listOf(
        Source("hagezi-pro", "HaGeZi Pro", "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/adblock/pro.txt", true),
        Source("stevenblack", "StevenBlack Unified hosts", "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts", true),
    )
    fun byId(id: String) = ALL.firstOrNull { it.id == id }
}
