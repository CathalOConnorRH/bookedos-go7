// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync

import android.content.Context
import com.bookedos.feeds.Settings
import com.bookedos.feeds.core.sync.SyncClient
import com.bookedos.feeds.data.AccountStore
import com.bookedos.feeds.data.Store
import com.bookedos.feeds.sync.accounts.AccountSync
import com.bookedos.feeds.sync.accounts.AndroidHttp
import com.bookedos.feeds.sync.accounts.Service

/**
 * Sync services (Unread's free accounts; the Feeds design, M7): Feedbin, the Google
 * Reader API (FreshRSS, Inoreader, BazQux, The Old Reader), Miniflux and NewsBlur. Settings lists [ALL]; the refresh
 * calls [syncAll] after the local feeds.
 */
object Accounts {
    val ALL: List<Service> get() = listOf(Service.Feedbin, Service.GoogleReader, Service.Miniflux, Service.NewsBlur)

    /** What a completed sign-in starts: a refresh, which syncs the accounts after the local feeds. Tests replace it. */
    @Volatile internal var afterSave: (Context) -> Unit = { RefreshState.now(it, all = false) }

    /**
     * Syncs every signed-in account in turn, holding the store's refresh lock (so it never overlaps a local refresh or
     * another sync; when the lock is taken it returns at once). An account that fails records its error and the others
     * still sync. Runs off the main thread.
     */
    fun syncAll(ctx: Context, store: Store, progress: (Progress) -> Unit = {}) {
        val signedIn = ALL.filter { it.isSignedIn(ctx) }
        if (signedIn.isEmpty()) return
        val owner = "accounts-" + System.nanoTime()
        if (!store.takeRefresh(owner, System.currentTimeMillis())) return
        try {
            val muted = Settings.muted(ctx)
            val accounts = AccountStore(store.db)
            for (svc in signedIn) {
                progress(Progress(0, 0, "accounts"))
                try {
                    val v: (String) -> String = { svc.value(ctx, it) }
                    val id = accounts.ensureAccount(svc.kind, svc.title, svc.server(v), v("user"), System.currentTimeMillis())
                    val client = svc.client(AndroidHttp, v, svc.session(ctx))
                    AccountSync(store, accounts, client, mutedWords = muted).run(id)
                    if (client.session != svc.session(ctx)) svc.setSession(ctx, client.session)
                } catch (e: Exception) {
                    // a fault outside the sync itself (the database); the next account still runs
                    accounts.account(svc.kind)?.let { accounts.setMeta(AccountStore.errorKey(it.id), (e.message ?: e.javaClass.simpleName).take(200)) }
                }
            }
        } finally {
            store.releaseRefresh(owner)
        }
    }

    /** Syncs [jobs] (account id and its client) in turn; one failing does not stop the rest. Used by tests with recorded servers. */
    internal fun syncEach(store: Store, jobs: List<Pair<Long, SyncClient>>, clock: () -> Long = System::currentTimeMillis): List<AccountSync.Result?> {
        val accounts = AccountStore(store.db)
        return jobs.map { (id, client) -> AccountSync(store, accounts, client, clock).run(id) }
    }

    /** The error the last sync of [kind]'s account recorded, or null. */
    fun error(store: Store, kind: String): String? = AccountStore(store.db).let { a -> a.account(kind)?.let { a.meta(AccountStore.errorKey(it.id)) } }
}
