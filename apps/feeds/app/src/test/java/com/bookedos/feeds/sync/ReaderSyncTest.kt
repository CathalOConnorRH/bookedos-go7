// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bookedos.feeds.core.sync.Http
import com.bookedos.feeds.core.sync.HttpRequest
import com.bookedos.feeds.core.sync.HttpResponse
import com.bookedos.feeds.core.sync.ReaderClient
import com.bookedos.feeds.data.AccountStore
import com.bookedos.feeds.data.Db
import com.bookedos.feeds.data.Store
import com.bookedos.feeds.sync.accounts.AccountSync
import com.bookedos.feeds.sync.accounts.Service
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A Google Reader API account end to end on the recorded FreshRSS-style answers, Settings' sign-in, and the schema upgrade. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReaderSyncTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val now = 1_795_000_000_000L

    private fun fixture(p: String) = javaClass.getResource("/sync/$p")!!.readText()

    /** Answers by the first matching piece of the address; records every request. */
    private class Recorded(val routes: List<Pair<String, () -> String>>) : Http {
        val log = ArrayList<HttpRequest>()
        override fun send(request: HttpRequest): HttpResponse {
            log += request
            val r = routes.firstOrNull { it.first in request.url } ?: return HttpResponse(404, "")
            return HttpResponse(200, r.second())
        }
    }

    @After fun tearDown() { Db.resetForTest(); Accounts.afterSave = { RefreshState.now(it, all = false) } }

    @Test fun aReaderApiAccountSyncsAndPushesWithLongIds() {
        val db = Db.memory(ctx).writableDatabase
        val store = Store(db); val accounts = AccountStore(db)
        val http = Recorded(listOf(
            "/accounts/ClientLogin" to { fixture("greader/clientlogin.txt") },
            "/reader/api/0/token" to { "tok-1" },
            "/subscription/list" to { fixture("greader/subscription-list.json") },
            "/tag/list" to { fixture("greader/tag-list.json") },
            "&c=1764499000000000" to { fixture("greader/stream-contents-2.json") },
            "/stream/contents/" to { fixture("greader/stream-contents-1.json") },
            "xt=user/-/state/com.google/read" to { fixture("greader/items-ids-unread.json") },
            "s=user/-/state/com.google/starred" to { fixture("greader/items-ids-starred.json") },
            "/edit-tag" to { "OK" },
        ))
        val id = accounts.ensureAccount("greader", "Google Reader API", "https://rss.example.org/api/greader.php", "reader", now)
        fun sync() = AccountSync(store, accounts, ReaderClient(http, "https://rss.example.org/api/greader.php", "reader", "pw"), { now }).run(id)

        assertNotNull(sync())
        assertEquals(setOf("Tech", "Food", "Archive"), accounts.folders(id).keys)
        assertEquals(3, accounts.feeds(id).size)
        assertEquals(setOf("1733080442093572", "1733080442093571", "1733080442093570"), accounts.remoteIds(id))
        fun state(rid: String) = db.rawQuery("SELECT id, read, starred FROM articles WHERE remote_id = ?", arrayOf(rid)).use { it.moveToFirst(); Triple(it.getLong(0), it.getInt(1) == 1, it.getInt(2) == 1) }
        assertFalse(state("1733080442093572").second)
        assertTrue(state("1733080442093571").second); assertTrue(state("1733080442093571").third)
        assertEquals("1764583200", accounts.meta(AccountStore.cursorKey(id)))

        store.setRead(listOf(state("1733080442093572").first), true, now + 1)
        assertNotNull(sync())
        val edit = http.log.single { "/edit-tag" in it.url }
        assertEquals("i=tag%3Agoogle.com%2C2005%3Areader%2Fitem%2F0006283a3c1e4004&a=user%2F-%2Fstate%2Fcom.google%2Fread&T=tok-1", edit.body)
        assertTrue(http.log.last { "/stream/contents/" in it.url }.url.contains("&ot=1764583200"))
    }

    @Test fun settingsSignInMakesTheAccountAndSignOutRemovesIt() {
        Accounts.afterSave = {}
        val svc = Service.Miniflux
        assertFalse(svc.isSignedIn(ctx))
        svc.save(ctx, mapOf("server" to "flux.example.net/", "token" to "key-1", "user" to "", "password" to ""))
        assertTrue(svc.isSignedIn(ctx))
        val accounts = AccountStore(Db.get(ctx).writableDatabase)
        val row = accounts.account("miniflux")!!
        assertEquals("https://flux.example.net", row.server)
        assertEquals("key-1", svc.value(ctx, "token"))
        svc.save(ctx, mapOf("server" to "", "token" to "", "user" to "", "password" to ""))      // blank keeps what was there
        assertEquals(row.id, accounts.account("miniflux")!!.id)
        svc.save(ctx, mapOf("server" to "other.example.net"))                                       // another server: another account
        assertEquals("https://other.example.net", accounts.account("miniflux")!!.server)
        assertEquals(1, accounts.accounts().size)
        svc.signOut(ctx)
        assertFalse(svc.isSignedIn(ctx))
        assertNull(accounts.account("miniflux"))
        assertEquals(listOf("Feedbin", "Google Reader API", "Miniflux", "NewsBlur"), Accounts.ALL.map { it.title })
        assertEquals("FreshRSS, Inoreader, BazQux, The Old Reader", Service.GoogleReader.blurb)
    }

    @Test fun aVersion1DatabaseGainsRemoteIds() {
        val file = ctx.getDatabasePath("feeds.db").apply { parentFile!!.mkdirs(); delete() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            old.execSQL("CREATE TABLE accounts(id INTEGER PRIMARY KEY, kind TEXT NOT NULL, name TEXT NOT NULL, server TEXT NOT NULL DEFAULT '', user TEXT NOT NULL DEFAULT '', created INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE feeds(id INTEGER PRIMARY KEY, account_id INTEGER NOT NULL, url TEXT NOT NULL)")
            old.execSQL("CREATE TABLE articles(id INTEGER PRIMARY KEY, feed_id INTEGER NOT NULL, guid TEXT NOT NULL)")
            old.execSQL("INSERT INTO feeds(id, account_id, url) VALUES (5, 1, 'https://a.test/feed')")
            old.version = 1
        }
        val db = Db.get(ctx).writableDatabase
        fun columns(t: String) = db.rawQuery("PRAGMA table_info($t)", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
        assertTrue("remote_id" in columns("feeds")); assertTrue("remote_id" in columns("articles"))
        assertEquals("", db.rawQuery("SELECT remote_id FROM feeds WHERE id = 5", null).use { it.moveToFirst(); it.getString(0) })
        assertTrue(db.rawQuery("PRAGMA index_list(articles)", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }.contains("articles_remote"))
        assertEquals(Db.VERSION, db.version)
    }
}
