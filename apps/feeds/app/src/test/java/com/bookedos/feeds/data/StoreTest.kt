// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.data

import androidx.test.core.app.ApplicationProvider
import com.bookedos.feeds.core.ParsedFeed
import com.bookedos.feeds.core.ParsedItem
import com.bookedos.feeds.sync.Answer
import com.bookedos.feeds.sync.Fetcher
import com.bookedos.feeds.sync.NetError
import com.bookedos.feeds.sync.Refresher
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

/** The store's invariants (the Feeds design, finding 5) and the refresh around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StoreTest {
    private lateinit var store: Store
    private var now = 1_795_000_000_000L
    private val H = Store.HOUR

    private fun item(id: String, title: String = "Title $id", published: Long? = now - H, content: String = "<p>" + "Long text. ".repeat(60) + "</p>") =
        ParsedItem(id, "https://site.test/$id", "", title, "Ann Author", published, null, "", content, "", emptyList(), emptyList())
    private fun feed(vararg items: ParsedItem, title: String = "Site") = ParsedFeed(title, "https://site.test/", "", "", "", items.toList(), "rss")
    private fun ingest(feedId: Long, f: ParsedFeed) = store.ingest(feedId, f, "", "", now, { it.take(100) }, { it }, { "banned" in it.lowercase() })

    @Before fun setUp() { store = Store(Db.memory(ApplicationProvider.getApplicationContext()).writableDatabase) }

    @Test fun theSameGuidInTwoFeedsIsTwoArticles() {
        val a = store.addFeed("https://a.test/feed", "A", now = now); val b = store.addFeed("https://b.test/feed", "B", now = now)
        assertEquals(1, ingest(a, feed(item("1")))); assertEquals(1, ingest(b, feed(item("1"))))
        assertEquals(2, store.ids(Scope.All, unreadOnly = true, oldestFirst = false, now = now).size)
    }

    @Test fun aSecondFetchAddsOnlyNewArticlesAndKeepsReadState() {
        val f = store.addFeed("https://a.test/feed", "A", now = now)
        ingest(f, feed(item("1"), item("2")))
        val ids = store.ids(Scope.InFeed(f), unreadOnly = false, oldestFirst = false, now = now)
        store.setRead(listOf(ids.first()), true, now)
        assertEquals(1, ingest(f, feed(item("1", title = "Changed title"), item("2"), item("3"))))
        assertEquals(2, store.ids(Scope.InFeed(f), unreadOnly = true, oldestFirst = false, now = now).size)
        assertTrue(store.rows(store.ids(Scope.InFeed(f), false, false, now)).any { it.title == "Changed title" })
    }

    @Test fun addingTheSameAddressTwiceReturnsTheSameFeed() {
        assertEquals(store.addFeed("https://a.test/feed", "A", now = now), store.addFeed("https://a.test/feed", "Again", now = now))
    }

    @Test fun mutedWordsHideArticles() {
        val f = store.addFeed("https://a.test/feed", "A", now = now)
        ingest(f, feed(item("1", title = "A banned topic"), item("2")))
        assertEquals(1, store.ids(Scope.All, true, false, now).size)
    }

    @Test fun countsAndScopes() {
        val folder = store.folderId("News")
        val f = store.addFeed("https://a.test/feed", "A", folderId = folder, now = now)
        ingest(f, feed(item("old", published = now - 3 * Store.DAY), item("new", published = now - 1000)))
        val c = store.counts(now)
        assertEquals(2, c.unread); assertEquals(1, c.today); assertEquals(2, c.byFolder[folder])
        store.setStarred(store.ids(Scope.All, true, false, now).first(), true, now)
        assertEquals(1, store.counts(now).starred)
        assertEquals(1, store.markOlderRead(Scope.All, now - Store.DAY, now))
        assertEquals(1, store.counts(now).unread)
        assertEquals(1, store.ids(Scope.Recent, false, false, now).size)
    }

    @Test fun searchFindsWordsByPrefix() {
        val f = store.addFeed("https://a.test/feed", "A", now = now)
        ingest(f, feed(item("1", title = "Electronic paper explained"), item("2", title = "Gardening notes")))
        assertEquals(1, store.ids(Scope.Search("electr pap"), false, false, now).size)
        assertEquals(0, store.ids(Scope.Search("nothinghere"), false, false, now).size)
    }

    @Test fun theRefreshLockAllowsOneAtATime() {
        assertTrue(store.takeRefresh("job", now))
        assertFalse(store.takeRefresh("manual", now + 1000))
        store.releaseRefresh("manual")                       // not the owner: nothing happens
        assertFalse(store.takeRefresh("manual", now + 2000))
        store.releaseRefresh("job")
        assertTrue(store.takeRefresh("manual", now + 3000))
        assertTrue("a stale lock lapses", store.takeRefresh("job", now + 3000 + 11 * Store.MINUTE))
    }

    @Test fun aFailingFeedBacksOffAndRecovers() {
        val f = store.addFeed("https://a.test/feed", "A", now = now)
        store.fetched(f, now, "the server answered 500")
        assertTrue(store.due(now, all = false).none { it.id == f })
        assertTrue(store.due(now + 16 * Store.MINUTE, all = false).any { it.id == f })
        assertTrue(store.due(now, all = true).any { it.id == f })
        store.fetched(f, now, null)
        assertEquals("", store.feed(f)!!.error)
    }

    @Test fun summaryOnlyFeedsAreSeen() {
        assertTrue(Store.looksSummaryOnly("<p>A short teaser…</p>"))
        assertTrue(Store.looksSummaryOnly("<p>" + "words ".repeat(100) + "<a href=x>Read more</a></p>"))
        assertFalse(Store.looksSummaryOnly("<p>" + "A full sentence of the article. ".repeat(30) + "</p>"))
    }

    @Test fun theRefresherIngestsAndRecordsFailures() {
        val ok = store.addFeed("https://ok.test/feed", "", now = now)
        val bad = store.addFeed("https://bad.test/feed", "", now = now)
        val rss = """<?xml version="1.0"?><rss version="2.0"><channel><title>Ok Site</title><link>https://ok.test/</link>
            <item><title>First post</title><link>https://ok.test/1</link><guid>1</guid><pubDate>Wed, 02 Dec 2026 10:00:00 GMT</pubDate>
            <description>Hello there.</description></item></channel></rss>"""
        val net = Fetcher { url, _, _ -> if ("ok.test" in url) Answer(200, url, rss.toByteArray(), "application/rss+xml", "\"e1\"", "") else throw NetError(500, "the server answered 500") }
        val r = Refresher(store, net, clock = { now }).run("test", all = true, aheadTexts = false, mutedWords = emptyList())
        assertNotNull(r); assertEquals(1, r!!.fresh); assertEquals(1, r.failed)
        assertEquals("Ok Site", store.feed(ok)!!.title)
        assertEquals("\"e1\"", store.conditional(ok).first)
        assertTrue(store.feed(bad)!!.error.contains("500"))
        assertNull("the lock was released", store.meta("refresh"))
    }
}
