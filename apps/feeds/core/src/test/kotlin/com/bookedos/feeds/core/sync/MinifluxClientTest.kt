// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import com.bookedos.feeds.core.sync.FakeHttp.Companion.fixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MinifluxClientTest {
    private val http = FakeHttp()
    private val api = "https://flux.example.net/v1"

    @Test fun anApiKeyGoesInItsOwnHeaderElseBasic() {
        http.on("GET", "/v1/me", "{\"id\":1,\"username\":\"reader\"}")
        MinifluxClient(http, "flux.example.net", "key-abc").signIn()
        MinifluxClient(http, "https://flux.example.net/", "", "reader", "pw").signIn()
        val (key, basic) = http.requests
        assertEquals("$api/me", key.url)
        assertEquals("key-abc", key.headers["X-Auth-Token"]); assertNull(key.headers["Authorization"])
        assertEquals(Web.basic("reader", "pw"), basic.headers["Authorization"]); assertNull(basic.headers["X-Auth-Token"])
    }

    @Test fun readsFeedsWithCategoriesButNotTheDefaultOne() {
        http.on("GET", "/v1/feeds", fixture("miniflux/feeds.json")).on("GET", "/v1/categories", fixture("miniflux/categories.json"))
        val s = MinifluxClient(http, "flux.example.net", "k").subscriptions()
        assertEquals(listOf("Tech", "Empty shelf"), s.folders)
        assertEquals(listOf("Tech"), s.feeds.first { it.remoteId == "42" }.folders)
        assertEquals(emptyList<String>(), s.feeds.first { it.remoteId == "43" }.folders)
        assertEquals("https://slowcooking.example/rss", s.feeds.first { it.remoteId == "43" }.url)
    }

    @Test fun theFirstSyncTakesTheNewestById() {
        http.on("GET", "/v1/entries?order=id&direction=desc", fixture("miniflux/entries-desc.json"))
        val b = MinifluxClient(http, "flux.example.net", "k").newEntries("", 1000)
        assertEquals("$api/entries?order=id&direction=desc&limit=100&offset=0", http.requests.single().url)
        assertEquals(listOf("1002", "1001"), b.entries.map { it.remoteId })
        assertEquals("1002", b.cursor)
        val grey = b.entries[0]
        assertEquals("42", grey.feedRemoteId)
        assertEquals("https://paperscreens.example/grey.jpg", grey.imageUrl)
        assertEquals(Instant.parse("2026-12-01T09:00:00Z").toEpochMilli(), grey.published)
        assertEquals(Instant.parse("2026-11-30T23:00:00Z").toEpochMilli(), b.entries[1].published)
        assertEquals("", b.entries[1].imageUrl)
    }

    @Test fun laterSyncsAskAfterTheCursorOldestFirst() {
        http.on("GET", "after_entry_id=", fixture("miniflux/entries-unread.json"))
        val b = MinifluxClient(http, "flux.example.net", "k").newEntries("1000", 1000)
        assertEquals("$api/entries?order=id&direction=asc&limit=100&after_entry_id=1000", http.requests.single().url)
        assertEquals("1002", b.cursor)
    }

    @Test fun statesComeWithTheirArticles() {
        http.on("GET", "status=unread", fixture("miniflux/entries-unread.json")).on("GET", "starred=true", fixture("miniflux/entries-starred.json"))
        val s = MinifluxClient(http, "flux.example.net", "k").states()
        assertEquals(setOf("1002"), s.unread)
        assertEquals(setOf("1001", "700"), s.starred)
        assertTrue(s.unreadComplete && s.starredComplete)
        assertEquals(setOf("1002", "1001", "700"), s.entries.map { it.remoteId }.toSet())
        assertTrue(http.requests.first().url.contains("limit=250&offset=0"))
    }

    @Test fun aLongListIsMarkedIncomplete() {
        http.on("GET", "status=unread") { r ->
            val offset = r.url.substringAfter("offset=").toInt()
            HttpResponse(200, "{\"total\":99999,\"entries\":[" + (0 until 250).joinToString(",") { "{\"id\":${offset + it + 1},\"feed_id\":42}" } + "]}")
        }
        http.on("GET", "starred=true", "{\"total\":0,\"entries\":[]}")
        val s = MinifluxClient(http, "flux.example.net", "k").states()
        assertFalse(s.unreadComplete)
        assertEquals(MinifluxClient.STATE_CAP, s.unread.size)
    }

    @Test fun marksReadWithOnePut() {
        http.on("PUT", "/v1/entries", "", status = 204)
        MinifluxClient(http, "flux.example.net", "k").setRead(listOf("1002", "1001"), true)
        val r = http.requests.single()
        assertEquals("$api/entries", r.url)
        assertEquals("{\"entry_ids\":[1002,1001],\"status\":\"read\"}", r.body)
        assertEquals("application/json", r.headers["Content-Type"])
    }

    @Test fun starringTogglesOnlyWhatDiffers() {
        http.on("GET", "/v1/entries/1002", fixture("miniflux/entry-1002.json"))                     // not starred
        http.on("GET", "/v1/entries/1001", "{\"id\":1001,\"feed_id\":43,\"starred\":true}")                       // already starred
        http.on("PUT", "/bookmark", "", status = 204)
        MinifluxClient(http, "flux.example.net", "k").setStarred(listOf("1002", "1001"), true)
        assertEquals(listOf("$api/entries/1002/bookmark"), http.only("PUT", "/bookmark").map { it.url })
    }
}
