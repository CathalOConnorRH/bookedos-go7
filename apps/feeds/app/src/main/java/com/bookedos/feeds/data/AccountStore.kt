// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.bookedos.feeds.core.ParsedFeed
import com.bookedos.feeds.core.ParsedItem
import com.bookedos.feeds.core.sync.RemoteEntry
import com.bookedos.feeds.core.sync.RemoteStates
import com.bookedos.feeds.core.sync.Subscriptions

/** A sync service account (not the local one). */
data class AccountRow(val id: Long, val kind: String, val name: String, val server: String, val user: String)

/** A feed of a service account, with the service's id for it. */
data class RemoteFeedRow(val id: Long, val remoteId: String, val url: String, val title: String, val siteUrl: String, val folderId: Long?, val muted: String)

/** An article whose read or star change the service has not acknowledged yet. */
data class DirtyState(val id: Long, val remoteId: String, val read: Boolean, val starred: Boolean, val stateAt: Long)

/** What one pull of subscriptions changed. */
data class SubscriptionChanges(val added: Int, val updated: Int, val removed: Int)

/**
 * The database side of account sync (sync/accounts/AccountSync.kt). A service's feeds are rows of `feeds` with its
 * account_id and the service's id in remote_id (the same address in Local and a service stays two feeds); its folders
 * are its own rows of `folders`; its articles carry the service's id in remote_id (and as their guid).
 *
 * Every write that must agree with the server is one transaction: subscriptions, an ingest with its cursor, the
 * acknowledgement of pushed changes, and the server's read and star state (applied only to articles with no
 * unacknowledged local change, so a newer local change wins). Per-account meta keys: [cursorKey], [errorKey],
 * [starredKey] (the starred ids the service last reported) and [skipKey] (ids whose feed is not subscribed).
 */
class AccountStore(val db: SQLiteDatabase) {

    // ------------------------------------------------------------------ accounts

    fun account(kind: String): AccountRow? = db.rawQuery("SELECT * FROM accounts WHERE kind = ? ORDER BY id LIMIT 1", arrayOf(kind)).all(::accountOf).firstOrNull()

    fun accounts(): List<AccountRow> = db.rawQuery("SELECT * FROM accounts WHERE id != ? ORDER BY id", arrayOf(Db.LOCAL.toString())).all(::accountOf)

    private fun accountOf(c: android.database.Cursor) = AccountRow(c.long("id"), c.str("kind"), c.str("name"), c.str("server"), c.str("user"))

    /**
     * The account of [kind], made when there is none. When its server or user changed, it is another account: the old
     * one and everything in it go first.
     */
    fun ensureAccount(kind: String, name: String, server: String, user: String, now: Long): Long = db.tx {
        val existing = account(kind)
        if (existing != null && existing.server == server && existing.user == user) {
            if (existing.name != name) update("accounts", ContentValues().apply { put("name", name) }, "id = ?", arrayOf(existing.id.toString()))
            return@tx existing.id
        }
        if (existing != null) deleteAccount(existing.id)
        insertOrThrow("accounts", null, ContentValues().apply {
            put("kind", kind); put("name", name); put("server", server); put("user", user); put("created", now)
        })
    }

    /** Removes a service account with its folders, feeds, articles, search rows and meta keys. Never the local one. */
    fun deleteAccount(id: Long) {
        if (id == Db.LOCAL) return
        db.tx {
            execSQL("DELETE FROM search WHERE docid IN (SELECT a.id FROM articles a JOIN feeds f ON f.id = a.feed_id WHERE f.account_id = ?)", arrayOf<Any>(id))
            delete("accounts", "id = ?", arrayOf(id.toString()))
            for (k in listOf(cursorKey(id), errorKey(id), starredKey(id), skipKey(id), syncedKey(id))) delete("meta", "key = ?", arrayOf(k))
        }
    }

    // ------------------------------------------------------------------ feeds and folders

    fun feeds(accountId: Long): List<RemoteFeedRow> = db.rawQuery(
        "SELECT id, remote_id, url, title, site_url, folder_id, muted FROM feeds WHERE account_id = ? AND kind = 'feed' ORDER BY id",
        arrayOf(accountId.toString())).all {
        RemoteFeedRow(it.long("id"), it.str("remote_id"), it.str("url"), it.str("title"), it.str("site_url"), it.longOrNull("folder_id"), it.str("muted"))
    }

    fun folders(accountId: Long): Map<String, Long> = db.rawQuery("SELECT id, name FROM folders WHERE account_id = ?", arrayOf(accountId.toString()))
        .all { it.getString(1) to it.getLong(0) }.toMap()

    /**
     * Makes the account's folders and feeds match [subs] in one transaction: new folders and feeds added, titles,
     * addresses and folders updated, and feeds (with their articles) and folders no longer there removed.
     */
    fun applySubscriptions(accountId: Long, subs: Subscriptions, now: Long): SubscriptionChanges = db.tx {
        val wantFolders = LinkedHashSet<String>()
        wantFolders += subs.folders.map { it.trim() }.filter { it.isNotEmpty() }
        subs.feeds.forEach { f -> f.folders.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { wantFolders += it } }
        val folderIds = HashMap(folders(accountId))
        for (name in wantFolders) if (name !in folderIds) {
            folderIds[name] = insertOrThrow("folders", null, ContentValues().apply {
                put("account_id", accountId); put("name", name); put("position", folderIds.size)
            })
        }

        val existing = feeds(accountId)
        val byRemote = existing.associateBy { it.remoteId }
        val byUrl = existing.associateBy { it.url }
        var added = 0; var updated = 0; var removed = 0
        val kept = HashSet<Long>()
        val seenUrls = HashSet<String>()
        for (f in subs.feeds) {
            if (!seenUrls.add(f.url)) continue                                         // the same address twice: keep the first
            val folderId = f.folders.firstOrNull()?.trim()?.let { folderIds[it] }
            val row = byRemote[f.remoteId] ?: byUrl[f.url]?.takeIf { it.id !in kept }
            if (row == null) {
                val id = insertWithOnConflict("feeds", null, ContentValues().apply {
                    put("account_id", accountId); put("url", f.url); put("title", f.title); put("site_url", f.siteUrl)
                    put("remote_id", f.remoteId); if (folderId != null) put("folder_id", folderId); put("added", now)
                }, SQLiteDatabase.CONFLICT_IGNORE)
                if (id > 0) { kept += id; added++ }
            } else {
                kept += row.id
                if (row.remoteId != f.remoteId || row.url != f.url || (f.title.isNotEmpty() && row.title != f.title) || row.siteUrl != f.siteUrl || row.folderId != folderId) {
                    updateWithOnConflict("feeds", ContentValues().apply {
                        put("remote_id", f.remoteId); put("url", f.url); if (f.title.isNotEmpty()) put("title", f.title); put("site_url", f.siteUrl)
                        if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
                    }, "id = ?", arrayOf(row.id.toString()), SQLiteDatabase.CONFLICT_IGNORE)
                    updated++
                }
            }
        }
        for (row in existing) if (row.id !in kept) {
            execSQL("DELETE FROM search WHERE docid IN (SELECT id FROM articles WHERE feed_id = ?)", arrayOf<Any>(row.id))
            delete("feeds", "id = ?", arrayOf(row.id.toString()))
            removed++
        }
        for ((name, id) in folderIds) if (name !in wantFolders) delete("folders", "id = ?", arrayOf(id.toString()))
        SubscriptionChanges(added, updated, removed)
    }

    // ------------------------------------------------------------------ articles

    /**
     * Ingests [entries] into their feeds (entries of feeds the account does not have are skipped and returned in
     * [skipped]) and, in the same transaction, saves [cursor] under [cursorKey] when one is given. Each article's
     * remote_id is its service id. Returns how many articles were new.
     */
    fun ingest(store: Store, accountId: Long, entries: List<RemoteEntry>, cursor: String?, now: Long,
               toSummary: (String) -> String, toText: (String) -> String, isMuted: (RemoteFeedRow, String) -> Boolean,
               skipped: MutableCollection<String>? = null): Int = db.tx {
        val feeds = feeds(accountId).associateBy { it.remoteId }
        var fresh = 0
        for ((feedRemoteId, items) in entries.filter { it.remoteId.isNotEmpty() }.groupBy { it.feedRemoteId }) {
            val feed = feeds[feedRemoteId]
            if (feed == null) { skipped?.addAll(items.map { it.remoteId }); continue }
            val parsed = ParsedFeed(feed.title, feed.siteUrl, "", "", "", items.distinctBy { it.remoteId }.map(::itemOf), "remote")
            fresh += store.ingest(feed.id, parsed, "", "", now, toSummary, toText) { isMuted(feed, it) }
            execSQL("UPDATE articles SET remote_id = guid WHERE feed_id = ? AND remote_id = ''", arrayOf<Any>(feed.id))
        }
        if (cursor != null) setMeta(cursorKey(accountId), cursor)
        fresh
    }

    private fun itemOf(e: RemoteEntry) = ParsedItem(
        id = e.remoteId, url = e.url, externalUrl = "", title = e.title, author = e.author, published = e.published, updated = null,
        summaryHtml = e.summaryHtml, contentHtml = e.contentHtml, imageUrl = e.imageUrl, enclosures = emptyList(), categories = emptyList(),
    )

    /** The service ids of every article the account has. */
    fun remoteIds(accountId: Long): Set<String> = db.rawQuery(
        "SELECT a.remote_id FROM articles a JOIN feeds f ON f.id = a.feed_id WHERE f.account_id = ? AND a.remote_id != ''",
        arrayOf(accountId.toString())).all { it.getString(0) }.toHashSet()

    /** Articles of the account with a read or star change the service has not acknowledged. */
    fun dirty(accountId: Long): List<DirtyState> = db.rawQuery(
        """SELECT a.id, a.remote_id, a.read, a.starred, a.state_at FROM articles a JOIN feeds f ON f.id = a.feed_id
        WHERE f.account_id = ? AND a.state_dirty = 1""", arrayOf(accountId.toString())).all {
        DirtyState(it.getLong(0), it.getString(1), it.getInt(2) != 0, it.getInt(3) != 0, it.getLong(4))
    }

    /**
     * The service accepted [pushed]: their dirty marks are cleared, unless the article changed again since it was read
     * for the push (its state_at moved on), and the remembered starred set follows what was sent. One transaction.
     */
    fun acknowledge(accountId: Long, pushed: List<DirtyState>) = db.tx {
        for (d in pushed) execSQL("UPDATE articles SET state_dirty = 0 WHERE id = ? AND state_at = ? AND state_dirty = 1", arrayOf<Any>(d.id, d.stateAt))
        val known = knownStarred(accountId)
        if (known != null) {
            val now = HashSet(known)
            for (d in pushed) if (d.remoteId.isNotEmpty()) { if (d.starred) now += d.remoteId else now -= d.remoteId }
            setMeta(starredKey(accountId), now.joinToString("\n"))
        }
    }

    /**
     * Applies the service's read and star state to the account's articles that have no unacknowledged local change.
     * An id missing from a set that is not complete changes nothing. Remembers the starred set. Returns how many
     * articles changed.
     */
    fun applyStates(accountId: Long, states: RemoteStates): Int = db.tx {
        class Row(val id: Long, val remoteId: String, val read: Boolean, val starred: Boolean)
        var changed = 0
        val rows = rawQuery("""SELECT a.id, a.remote_id, a.read, a.starred FROM articles a JOIN feeds f ON f.id = a.feed_id
            WHERE f.account_id = ? AND a.state_dirty = 0 AND a.remote_id != ''""", arrayOf(accountId.toString()))
            .all { Row(it.getLong(0), it.getString(1), it.getInt(2) != 0, it.getInt(3) != 0) }
        for (r in rows) {
            val read = when { r.remoteId in states.unread -> false; states.unreadComplete -> true; else -> r.read }
            val starred = when { r.remoteId in states.starred -> true; states.starredComplete -> false; else -> r.starred }
            if (read != r.read) {
                if (read) execSQL("UPDATE articles SET read = 1 WHERE id = ?", arrayOf<Any>(r.id))
                else execSQL("UPDATE articles SET read = 0, read_at = NULL WHERE id = ?", arrayOf<Any>(r.id))
            }
            if (starred != r.starred) execSQL("UPDATE articles SET starred = ? WHERE id = ?", arrayOf<Any>(if (starred) 1 else 0, r.id))
            if (read != r.read || starred != r.starred) changed++
        }
        if (states.starredComplete) setMeta(starredKey(accountId), states.starred.joinToString("\n"))
        changed
    }

    /** The starred ids the service last reported (as a complete set), or null before the first sync. */
    fun knownStarred(accountId: Long): Set<String>? = meta(starredKey(accountId))?.split('\n')?.filter { it.isNotEmpty() }?.toHashSet()

    fun skipped(accountId: Long): Set<String> = meta(skipKey(accountId))?.split('\n')?.filter { it.isNotEmpty() }?.toHashSet() ?: emptySet()
    fun setSkipped(accountId: Long, ids: Collection<String>) = setMeta(skipKey(accountId), ids.joinToString("\n"))

    // ------------------------------------------------------------------ meta

    fun meta(key: String): String? = db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }
    fun setMeta(key: String, value: String) { db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", key); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE) }
    fun clearMeta(key: String) { db.delete("meta", "key = ?", arrayOf(key)) }

    companion object {
        fun cursorKey(id: Long) = "account_cursor_$id"
        fun errorKey(id: Long) = "account_error_$id"
        fun starredKey(id: Long) = "account_starred_$id"
        fun skipKey(id: Long) = "account_skip_$id"
        fun syncedKey(id: Long) = "account_synced_$id"
    }
}
