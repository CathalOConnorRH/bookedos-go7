// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.bookedos.feeds.core.sync.FeedbinClient
import com.bookedos.feeds.core.sync.RemoteStates
import com.bookedos.feeds.data.AccountStore
import com.bookedos.feeds.data.Db
import com.bookedos.feeds.data.Scope
import com.bookedos.feeds.data.Store
import com.bookedos.feeds.sync.accounts.AccountSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Account sync against a Feedbin server in memory: the four steps, their invariants, failures and repeats. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccountSyncTest {
    private lateinit var db: SQLiteDatabase
    private lateinit var store: Store
    private lateinit var accounts: AccountStore
    private lateinit var server: FakeFeedbin
    private var account = 0L
    private var now = 1_795_000_000_000L

    @Before fun setUp() {
        db = Db.memory(ApplicationProvider.getApplicationContext()).writableDatabase
        store = Store(db); accounts = AccountStore(db)
        server = FakeFeedbin().seed(now)
        account = accounts.ensureAccount("feedbin", "Feedbin", FeedbinClient.DEFAULT_SERVER, "reader@example.org", now)
    }

    private fun sync(firstMax: Int = 1000, s: FakeFeedbin = server, id: Long = account) =
        AccountSync(store, accounts, FeedbinClient(s, "reader@example.org", "secret"), { now }, firstMax = firstMax).run(id)

    private class Art(val id: Long, val read: Boolean, val starred: Boolean, val dirty: Boolean, val feedId: Long)
    private fun art(remoteId: Long): Art? = db.rawQuery("SELECT id, read, starred, state_dirty, feed_id FROM articles WHERE remote_id = ?", arrayOf(remoteId.toString())).use {
        if (it.moveToFirst()) Art(it.getLong(0), it.getInt(1) != 0, it.getInt(2) != 0, it.getInt(3) != 0, it.getLong(4)) else null
    }
    private fun count(sql: String, vararg a: String) = db.rawQuery(sql, a).use { it.moveToFirst(); it.getInt(0) }
    private fun snapshot(): String = listOf("SELECT id, account_id, url, title, remote_id, folder_id FROM feeds ORDER BY id",
        "SELECT id, account_id, name FROM folders ORDER BY id",
        "SELECT id, feed_id, guid, remote_id, title, read, starred, state_dirty, summary, content FROM articles ORDER BY id",
        "SELECT docid, title FROM search ORDER BY docid").joinToString("\n") { sql ->
        db.rawQuery(sql, null).use { c -> buildString { while (c.moveToNext()) { for (i in 0 until c.columnCount) append(c.getString(i)).append('|'); append('\n') } } }
    }

    @Test fun theFirstSyncBringsFeedsFoldersArticlesAndStates() {
        val r = sync()
        assertNotNull(r); assertEquals(3, r!!.added); assertEquals(5, r.fresh)
        val feeds = accounts.feeds(account)
        assertEquals(setOf("47", "135", "212"), feeds.map { it.remoteId }.toSet())
        val folders = accounts.folders(account)
        assertEquals(setOf("Tech", "Food"), folders.keys)
        assertEquals(folders["Tech"], feeds.first { it.remoteId == "47" }.folderId)
        assertNull(feeds.first { it.remoteId == "212" }.folderId)
        assertEquals("Paper Screens Weekly", store.feed(feeds.first { it.remoteId == "47" }.id)!!.title)
        assertFalse(art(4091)!!.read); assertFalse(art(4089)!!.read)
        assertTrue(art(4090)!!.read); assertTrue(art(4090)!!.starred)
        assertTrue(art(4088)!!.read); assertFalse(art(4088)!!.starred)
        assertEquals(2, store.counts(now).unread)
        assertEquals(1, store.ids(Scope.Search("grey"), false, false, now).size)
        assertNull(accounts.meta(AccountStore.errorKey(account)))
        assertEquals((now - FakeFeedbin.DAY).toString(), accounts.meta(AccountStore.cursorKey(account)))
        assertTrue("nothing to push on the first sync", server.writes().isEmpty())
    }

    @Test fun theFirstSyncTakesOnlyTheNewestThenFillsInUnreadAndStarred() {
        server.perPage = 2
        val r = sync(firstMax = 2)!!
        assertEquals(2, r.fresh)                       // 4091 and 4090, the newest two
        assertEquals(1, r.filled)                      // 4089 is unread: fetched by id
        assertNotNull(art(4089)); assertNull(art(4088)); assertNull(art(4087))
        assertTrue(server.log.any { "ids=4089" in it.url })
        assertEquals("one page was enough", 1, server.log.count { "entries.json?per_page" in it.url })
    }

    @Test fun aLocalReadIsPushedThenAcknowledged() {
        sync()
        store.setRead(listOf(art(4091)!!.id), true, now + 1)
        assertTrue(art(4091)!!.dirty)
        val r = sync()!!
        assertEquals(1, r.pushed)
        val w = server.writes().single()
        assertEquals("https://api.feedbin.com/v2/unread_entries/delete.json", w.url)
        assertEquals("{\"unread_entries\":[4091]}", w.body)
        assertFalse(4091L in server.unread)
        assertFalse(art(4091)!!.dirty); assertTrue(art(4091)!!.read)
    }

    @Test fun onlyStarChangesAreSentAsStars() {
        sync()
        store.setStarred(art(4091)!!.id, true, now + 1)
        store.setRead(listOf(art(4089)!!.id), true, now + 1)
        sync()
        val urls = server.writes().map { it.url.substringAfter("/v2/") }
        assertEquals(listOf("unread_entries/delete.json", "unread_entries.json", "starred_entries.json"), urls)
        assertEquals("{\"unread_entries\":[4091]}", server.writes()[1].body)     // 4091's read state (unread) sent as it is
        assertEquals("{\"starred_entries\":[4091]}", server.writes()[2].body)
        assertTrue(4091L in server.starred); assertFalse(4089L in server.unread)
        assertTrue(art(4091)!!.starred)
    }

    @Test fun serverChangesApplyToArticlesWithoutLocalChanges() {
        sync()
        server.unread -= 4091L; server.unread += 4088L; server.starred += 4089L; server.starred -= 4090L
        val r = sync()!!
        assertEquals(4, r.changed)
        assertTrue(art(4091)!!.read); assertFalse(art(4088)!!.read)
        assertTrue(art(4089)!!.starred); assertFalse(art(4090)!!.starred)
    }

    @Test fun aNewerLocalChangeWinsOverTheServer() {
        sync()
        store.setRead(listOf(art(4091)!!.id), true, now + 1)            // read here, still unread on the server
        val changed = accounts.applyStates(account, RemoteStates(setOf("4091", "4089"), setOf("4090")))
        assertEquals(0, changed)
        assertTrue(art(4091)!!.read); assertTrue(art(4091)!!.dirty)
        server.failWrites = 500                                          // the push fails: the change stays and wins
        assertNull(sync())
        assertTrue(art(4091)!!.read); assertTrue(art(4091)!!.dirty)
        server.failWrites = null
        assertNotNull(sync())
        assertTrue(art(4091)!!.read); assertFalse(art(4091)!!.dirty)
        assertFalse(4091L in server.unread)
    }

    @Test fun aChangeMadeDuringThePushStaysDirty() {
        sync()
        val id = art(4091)!!.id
        store.setRead(listOf(id), true, now + 1)
        val pushed = accounts.dirty(account)
        store.setRead(listOf(id), false, now + 2)                        // changed again before the reply came
        accounts.acknowledge(account, pushed)
        assertTrue(art(4091)!!.dirty)
    }

    @Test fun aRemovedSubscriptionRemovesItsFeedArticlesAndFolder() {
        sync()
        val searchBefore = count("SELECT COUNT(*) FROM search")
        server.subs.removeAll { it.feedId == 135L }; server.tags.remove(135L)
        val r = sync()!!
        assertEquals(1, r.removed)
        assertEquals(setOf("47", "212"), accounts.feeds(account).map { it.remoteId }.toSet())
        assertNull(art(4090)); assertNull(art(4087))
        assertEquals(searchBefore - 2, count("SELECT COUNT(*) FROM search"))
        assertEquals(setOf("Tech"), accounts.folders(account).keys)
    }

    @Test fun renamedAndRefiledSubscriptionsAreUpdated() {
        sync()
        server.subs.first { it.feedId == 212L }.title = "Trail Reports (North)"
        server.tags[212] = "Outdoors"; server.tags.remove(47L)
        val r = sync()!!
        assertEquals(2, r.updated)
        val feeds = accounts.feeds(account).associateBy { it.remoteId }
        assertEquals("Trail Reports (North)", feeds["212"]!!.title)
        assertEquals(accounts.folders(account)["Outdoors"], feeds["212"]!!.folderId)
        assertNull(feeds["47"]!!.folderId)
    }

    @Test fun aFailingServerRecordsTheErrorAndLeavesDataIntact() {
        sync()
        store.setStarred(art(4088)!!.id, true, now + 1)
        val before = snapshot()
        server.failWith = 500
        assertNull(sync())
        assertTrue(accounts.meta(AccountStore.errorKey(account))!!.contains("500"))
        assertEquals(before, snapshot())
        server.failWith = null
        assertNotNull(sync())
        assertNull(accounts.meta(AccountStore.errorKey(account)))
        assertTrue(4088L in server.starred)
    }

    @Test fun aRefusedPasswordIsRecorded() {
        server.failWith = 401
        assertNull(sync())
        assertTrue(accounts.meta(AccountStore.errorKey(account))!!.contains("sign-in"))
        assertTrue(accounts.feeds(account).isEmpty())
    }

    @Test fun repeatingASyncChangesNothing() {
        sync()
        val before = snapshot()
        server.log.clear()
        val r = sync()!!
        assertEquals(AccountSync.Result(0, 0, 0, 0, 0, 0, 0), r)
        assertEquals(before, snapshot())
        assertTrue(server.writes().isEmpty())
        assertTrue("nothing fetched by id", server.log.none { "ids=" in it.url })
    }

    @Test fun laterSyncsAskOnlySinceTheCursor() {
        sync()
        server.entries += FakeFeedbin.Entry(4092, 212, "Snow on the pass", now + 1000)
        server.unread += 4092L
        server.log.clear()
        val r = sync()!!
        assertEquals(1, r.fresh)
        val ask = server.log.first { "entries.json?per_page" in it.url }.url
        assertTrue(ask, ask.contains("since="))
        assertFalse(art(4092)!!.read)
        assertEquals((now + 1000).toString(), accounts.meta(AccountStore.cursorKey(account)))
    }

    @Test fun theSameAddressLocallyAndInAServiceIsTwoFeeds() {
        val local = store.addFeed("https://paperscreens.example/feed.xml", "Mine", now = now)
        sync()
        assertEquals(2, count("SELECT COUNT(*) FROM feeds WHERE url = ?", "https://paperscreens.example/feed.xml"))
        assertEquals(listOf(local), store.due(now, all = true).map { it.id })        // the local refresh fetches only its own
    }

    @Test fun oneFailingAccountDoesNotStopTheOthers() {
        val other = FakeFeedbin().seed(now)
        val second = accounts.ensureAccount("miniflux", "Second", "https://flux.example.net", "reader", now)
        server.failWith = 503
        val results = Accounts.syncEach(store, listOf(account to FeedbinClient(server, "u", "p"), second to FeedbinClient(other, "u", "p")), { now })
        assertNull(results[0]); assertNotNull(results[1])
        assertNotNull(accounts.meta(AccountStore.errorKey(account)))
        assertEquals(3, accounts.feeds(second).size)
    }

    @Test fun signingOutRemovesTheAccountAndEverythingInIt() {
        sync()
        accounts.deleteAccount(account)
        assertEquals(0, count("SELECT COUNT(*) FROM feeds WHERE kind = 'feed'"))
        assertEquals(0, count("SELECT COUNT(*) FROM articles WHERE remote_id != ''"))
        assertEquals(0, count("SELECT COUNT(*) FROM search"))
        assertNull(accounts.meta(AccountStore.cursorKey(account)))
        assertEquals(1, count("SELECT COUNT(*) FROM accounts"))                  // the local one stays
    }
}
