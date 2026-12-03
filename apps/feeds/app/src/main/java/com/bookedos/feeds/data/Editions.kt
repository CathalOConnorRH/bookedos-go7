// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.data

import android.content.ContentValues
import java.util.Calendar

/** One issue: when it was meant for, when it was made, and how many articles it holds. */
data class Edition(val id: Long, val target: Long, val made: Long, val count: Int, val unread: Int)

/**
 * The Edition (the Feeds design, finding 4): at a chosen time each day Feeds gathers what
 * arrived since the last issue into one, read front to back like a paper.
 * - The time is a target, not a promise: [due] is the latest target at or before now; an issue for it is made at the
 *   first chance (a refresh, the alarm, opening the app), and says when it was made.
 * - Membership is a snapshot by ingest number: articles ingested after the previous issue's boundary and up to this
 *   one's, unread, not muted, from feeds (not Saved). The boundary is taken once and kept, so a retry after a crash
 *   makes the same issue; the issue and its items are written in one transaction with ready = 1.
 * - Sections follow folders (feeds in no folder under "More"); within a section, newest first.
 * - Issues older than [KEEP_DAYS] days go; their pictures are then no longer protected from eviction.
 */
class Editions(private val store: Store) {
    private val db = store.db

    /** The latest target time at or before [now] for a daily time of [minutes] after midnight. */
    fun due(now: Long, minutes: Int): Long = Calendar.getInstance().apply {
        timeInMillis = now; set(Calendar.HOUR_OF_DAY, minutes / 60); set(Calendar.MINUTE, minutes % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        if (timeInMillis > now) add(Calendar.DAY_OF_MONTH, -1)
    }.timeInMillis

    /** The next target after [now]. */
    fun next(now: Long, minutes: Int): Long = Calendar.getInstance().apply { timeInMillis = due(now, minutes); add(Calendar.DAY_OF_MONTH, 1) }.timeInMillis

    /**
     * Makes the issue for the target due at [now] if there is none yet. Returns it, or null when it already existed or
     * nothing new arrived (an empty issue is not made, and the next one picks up from the same boundary).
     */
    fun makeIfDue(now: Long, minutes: Int): Edition? {
        val target = due(now, minutes)
        // a target at or before the newest issue's (the time moved earlier in the day, the clock went back) is not made:
        // it would repeat articles already in that issue
        val newest = db.rawQuery("SELECT COALESCE(MAX(target), 0) FROM editions WHERE ready = 1", null).use { it.moveToFirst(); it.getLong(0) }
        if (target <= newest) return null
        // the boundary is taken once and stored before the issue is built, so a retry after a crash makes the same issue
        db.execSQL("INSERT OR IGNORE INTO editions(target, boundary, ready) VALUES (?, ?, 0)", arrayOf<Any>(target, store.meta("seq")?.toLongOrNull() ?: 0L))
        db.beginTransaction()
        try {
            val existing = db.rawQuery("SELECT id, ready, boundary FROM editions WHERE target = ?", arrayOf(target.toString())).use {
                if (it.moveToFirst()) Triple(it.getLong(0), it.getInt(1), it.getLong(2)) else null
            }
            if (existing == null || existing.second == 1) return null
            val prev = db.rawQuery("SELECT COALESCE(MAX(boundary), 0) FROM editions WHERE ready = 1", null).use { it.moveToFirst(); it.getLong(0) }
            val boundary = existing.third
            val items = db.rawQuery("""SELECT a.id, COALESCE(fo.name, '') AS section FROM articles a JOIN feeds f ON f.id = a.feed_id
                LEFT JOIN folders fo ON fo.id = f.folder_id
                WHERE f.kind = 'feed' AND a.read = 0 AND a.muted = 0 AND a.seq > ? AND a.seq <= ?
                ORDER BY CASE WHEN fo.name IS NULL THEN 1 ELSE 0 END, fo.position, fo.name, COALESCE(a.published, a.ingested) DESC""",
                arrayOf(prev.toString(), boundary.toString())).all { it.getLong(0) to it.getString(1).ifEmpty { "More" } }
            if (items.isEmpty()) { db.delete("editions", "id = ?", arrayOf(existing.first.toString())); db.setTransactionSuccessful(); return null }
            val id = existing.first
            db.delete("edition_items", "edition_id = ?", arrayOf(id.toString()))
            items.forEachIndexed { i, (aid, section) ->
                db.insert("edition_items", null, ContentValues().apply { put("edition_id", id); put("article_id", aid); put("position", i); put("section", section) })
            }
            db.update("editions", ContentValues().apply { put("ready", 1); put("made", now) }, "id = ?", arrayOf(id.toString()))
            db.delete("editions", "target < ?", arrayOf((target - KEEP_DAYS * Store.DAY).toString()))
            db.setTransactionSuccessful()
            return latest()
        } finally { db.endTransaction() }
    }

    fun latest(): Edition? = list().firstOrNull()

    fun list(): List<Edition> = db.rawQuery("""SELECT e.id, e.target, e.made, COUNT(i.article_id) AS n, SUM(CASE WHEN a.read = 0 THEN 1 ELSE 0 END) AS u
        FROM editions e JOIN edition_items i ON i.edition_id = e.id JOIN articles a ON a.id = i.article_id WHERE e.ready = 1
        GROUP BY e.id ORDER BY e.target DESC""", null).all { Edition(it.getLong(0), it.getLong(1), it.getLong(2), it.getInt(3), it.getInt(4)) }

    /** The issue's articles by section, in order. */
    fun sections(id: Long): List<Pair<String, List<Long>>> = db.rawQuery("SELECT section, article_id FROM edition_items WHERE edition_id = ? ORDER BY position",
        arrayOf(id.toString())).all { it.getString(0) to it.getLong(1) }.groupBy({ it.first }, { it.second }).toList()

    /** Where the reader left the issue (the article index), apart from read state. */
    fun place(id: Long): Int = db.rawQuery("SELECT place FROM editions WHERE id = ?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    fun setPlace(id: Long, index: Int) { db.execSQL("UPDATE editions SET place = ? WHERE id = ?", arrayOf<Any>(index, id)) }

    companion object { const val KEEP_DAYS = 7L }
}
