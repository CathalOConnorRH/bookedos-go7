// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync.accounts

import com.bookedos.feeds.core.html.Sanitize
import com.bookedos.feeds.core.sync.NEWEST_ID_FIRST
import com.bookedos.feeds.core.sync.RemoteEntry
import com.bookedos.feeds.core.sync.SyncClient
import com.bookedos.feeds.data.AccountStore
import com.bookedos.feeds.data.RemoteFeedRow
import com.bookedos.feeds.data.Store

/**
 * One sync of one service account (the Feeds design, finding 5 and M7). Idempotent and
 * safe to repeat; each step's writes are one transaction, so a failure part way leaves what was done consistent:
 *
 * 1. push: articles with an unacknowledged read or star change are sent (read and unread always; a star change only
 *    when it differs from the starred set the service last reported), and only after the service accepted all of
 *    them are their dirty marks cleared;
 * 2. subscriptions and folders: new ones added, titles and folders updated, feeds no longer subscribed removed;
 * 3. new articles since the cursor (the newest [firstMax] on the first sync), ingested with the cursor in one transaction;
 * 4. the unread and starred id sets: unread or starred articles the account lacks are fetched (at most [missingMax] a
 *    sync, starred first), then the sets are applied to articles with no unacknowledged local change.
 *
 * A failure is recorded under meta `account_error_<id>` and the sync returns null; success clears it.
 */
class AccountSync(
    private val store: Store,
    private val accounts: AccountStore,
    private val client: SyncClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val mutedWords: List<String> = emptyList(),
    private val firstMax: Int = FIRST_SYNC_MAX,
    private val missingMax: Int = MISSING_MAX,
) {
    /** What one sync did. */
    data class Result(val pushed: Int, val added: Int, val updated: Int, val removed: Int, val fresh: Int, val filled: Int, val changed: Int)

    /** Syncs the account [accountId]; null when it failed (the error is in meta). */
    fun run(accountId: Long): Result? = try {
        val r = sync(accountId)
        accounts.clearMeta(AccountStore.errorKey(accountId))
        accounts.setMeta(AccountStore.syncedKey(accountId), clock().toString())
        r
    } catch (e: Exception) {
        accounts.setMeta(AccountStore.errorKey(accountId), (e.message ?: e.javaClass.simpleName).take(200))
        null
    }

    private fun sync(accountId: Long): Result {
        client.signIn()

        // 1. push local changes first
        val dirty = accounts.dirty(accountId)
        if (dirty.isNotEmpty()) {
            val known = accounts.knownStarred(accountId)
            val withId = dirty.filter { it.remoteId.isNotEmpty() }
            withId.filter { it.read }.map { it.remoteId }.takeIf { it.isNotEmpty() }?.let { client.setRead(it, true) }
            withId.filter { !it.read }.map { it.remoteId }.takeIf { it.isNotEmpty() }?.let { client.setRead(it, false) }
            val starChanges = withId.filter { it.starred != (known?.contains(it.remoteId) ?: false) }
            starChanges.filter { it.starred }.map { it.remoteId }.takeIf { it.isNotEmpty() }?.let { client.setStarred(it, true) }
            starChanges.filter { !it.starred }.map { it.remoteId }.takeIf { it.isNotEmpty() }?.let { client.setStarred(it, false) }
            accounts.acknowledge(accountId, dirty)
        }

        // 2. subscriptions and folders
        val subs = accounts.applySubscriptions(accountId, client.subscriptions(), clock())

        // 3. new articles since the cursor
        val skipped = HashSet(accounts.skipped(accountId))
        val cursor = accounts.meta(AccountStore.cursorKey(accountId)).orEmpty()
        val batch = client.newEntries(cursor, firstMax)
        val fresh = ingest(accountId, batch.entries, batch.cursor, skipped)

        // 4. read and star state, filling in unread and starred articles the account lacks
        val states = client.states()
        var have = accounts.remoteIds(accountId)
        var filled = ingest(accountId, states.entries.filter { it.remoteId !in have && it.remoteId !in skipped }, null, skipped)
        if (filled > 0) have = accounts.remoteIds(accountId)
        val wantStarred = (states.starred - have - skipped).sortedWith(NEWEST_ID_FIRST).take(missingMax)
        val wantUnread = (states.unread - have - skipped - wantStarred.toSet()).sortedWith(NEWEST_ID_FIRST).take(missingMax - wantStarred.size)
        if (wantStarred.isNotEmpty()) filled += ingest(accountId, client.entries(wantStarred, starred = true), null, skipped, asked = wantStarred)
        if (wantUnread.isNotEmpty()) filled += ingest(accountId, client.entries(wantUnread), null, skipped, asked = wantUnread)
        accounts.setSkipped(accountId, skipped.intersect(states.unread + states.starred).take(SKIP_MAX))
        val changed = accounts.applyStates(accountId, states)
        return Result(dirty.size, subs.added, subs.updated, subs.removed, fresh, filled, changed)
    }

    /**
     * Ingests [entries]; ids of entries whose feed the account lacks, and ids [asked] for that did not come back, go
     * into [skipped] so later syncs do not ask for them again.
     */
    private fun ingest(accountId: Long, entries: List<RemoteEntry>, cursor: String?, skipped: MutableSet<String>, asked: List<String> = emptyList()): Int {
        if (entries.isEmpty() && cursor == null) { skipped += asked; return 0 }
        val n = accounts.ingest(store, accountId, entries, cursor, clock(), { Sanitize.summary(it) }, { Sanitize.plainText(it) }, ::muted, skipped)
        val came = entries.mapTo(HashSet()) { it.remoteId }
        skipped += asked.filter { it !in came }
        return n
    }

    private fun muted(feed: RemoteFeedRow, text: String): Boolean {
        val words = (mutedWords + feed.muted.split(',')).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val low = text.lowercase()
        return words.any { it in low }
    }

    companion object {
        /** the newest articles the first sync takes */
        const val FIRST_SYNC_MAX = 1000
        /** unread or starred articles the account lacks, fetched per sync at most */
        const val MISSING_MAX = 200
        /** ids remembered as not worth asking for again */
        const val SKIP_MAX = 5000
    }
}
