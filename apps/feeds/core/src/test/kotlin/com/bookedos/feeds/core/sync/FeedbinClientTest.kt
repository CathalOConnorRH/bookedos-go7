// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import com.bookedos.feeds.core.sync.FakeHttp.Companion.fixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant

class FeedbinClientTest {
    private val http = FakeHttp()
    private val client = FeedbinClient(http, "reader@example.org", "secret")
    private val api = "https://api.feedbin.com/v2"

    @Test fun signsInWithBasicAuth() {
        http.on("GET", "/authentication.json", "")
        client.signIn()
        val r = http.requests.single()
        assertEquals("$api/authentication.json", r.url)
        assertEquals(Web.basic("reader@example.org", "secret"), r.headers["Authorization"])
    }

    @Test fun aWrongPasswordIsAnAuthError() {
        http.on("GET", "/authentication.json", "", status = 401)
        try { client.signIn(); fail() } catch (e: AuthException) { assertEquals(401, e.status) }
    }

    @Test fun readsSubscriptionsWithTheirTagsAsFolders() {
        http.on("GET", "/subscriptions.json", fixture("feedbin/subscriptions.json")).on("GET", "/taggings.json", fixture("feedbin/taggings.json"))
        val s = client.subscriptions()
        assertEquals(listOf("Tech", "Food", "Reading"), s.folders)
        assertEquals(3, s.feeds.size)
        val paper = s.feeds.first { it.remoteId == "47" }
        assertEquals("https://paperscreens.example/feed.xml", paper.url)
        assertEquals("Paper Screens Weekly", paper.title)
        assertEquals("https://paperscreens.example/", paper.siteUrl)
        assertEquals(listOf("Tech", "Reading"), paper.folders)
        assertEquals(emptyList<String>(), s.feeds.first { it.remoteId == "212" }.folders)
    }

    @Test fun theFirstSyncPagesThroughByTheLinkHeader() {
        val next = "$api/entries.json?page=2&per_page=100&mode=extended"
        http.on("GET", "entries.json?per_page=100", fixture("feedbin/entries-page1.json"),
            headers = mapOf("Link" to listOf("<$next>; rel=\"next\", <$next>; rel=\"last\"")))
        http.on("GET", "entries.json?page=2", fixture("feedbin/entries-page2.json"))
        val b = client.newEntries("", 1000)
        assertEquals(listOf("4091", "4090", "4089", "4088"), b.entries.map { it.remoteId })
        assertEquals(Instant.parse("2026-12-01T09:05:10.123Z").toEpochMilli().toString(), b.cursor)
        assertTrue("no since on the first sync", http.requests.none { "since=" in it.url })
        val e = b.entries.first()
        assertEquals("47", e.feedRemoteId)
        assertEquals("<p>Sixteen levels of grey and a lot of patience.</p>", e.contentHtml)
        assertEquals("Sixteen levels and a lot of patience.", e.summaryHtml)
        assertEquals("https://images.feedbin.example/grey-542.jpg", e.imageUrl)
        assertEquals(Instant.parse("2026-12-01T09:00:00Z").toEpochMilli(), e.published)
        val blank = b.entries.last()
        assertEquals("", blank.title); assertEquals("", blank.author); assertEquals("", blank.contentHtml)
    }

    @Test fun theFirstSyncStopsAtItsLimit() {
        http.on("GET", "entries.json?per_page=100", fixture("feedbin/entries-page1.json"),
            headers = mapOf("Link" to listOf("<$api/entries.json?page=2>; rel=\"next\"")))
        assertEquals(2, client.newEntries("", 2).entries.size)
        assertEquals(1, http.requests.size)
    }

    @Test fun laterSyncsAskSinceTheCursor() {
        http.on("GET", "entries.json?per_page=100", fixture("feedbin/entries-page2.json"))
        val cursor = Instant.parse("2026-11-28T00:00:00Z").toEpochMilli()
        val b = client.newEntries(cursor.toString(), 1000)
        assertTrue(http.requests.single().url.endsWith("&since=2026-11-28T00%3A00%3A00Z"))
        assertEquals(Instant.parse("2026-11-29T07:31:00Z").toEpochMilli().toString(), b.cursor)
    }

    @Test fun readsUnreadAndStarredIds() {
        http.on("GET", "/unread_entries.json", fixture("feedbin/unread_entries.json")).on("GET", "/starred_entries.json", fixture("feedbin/starred_entries.json"))
        val s = client.states()
        assertEquals(setOf("4091", "4089", "4088"), s.unread)
        assertEquals(setOf("4090"), s.starred)
        assertTrue(s.unreadComplete && s.starredComplete)
    }

    @Test fun fetchesEntriesByIdA100AtATime() {
        http.on("GET", "&ids=", fixture("feedbin/entries-by-id.json"))
        val ids = (1..150).map { it.toString() }
        client.entries(ids)
        val reqs = http.only("GET", "&ids=")
        assertEquals(2, reqs.size)
        assertEquals(100, reqs[0].url.substringAfter("ids=").split(',').size)
        assertEquals(50, reqs[1].url.substringAfter("ids=").split(',').size)
    }

    @Test fun marksReadUnreadStarredAndUnstarred() {
        http.on("POST", "/v2/", "[]")
        client.setRead(listOf("4091", "4089"), true)
        client.setRead(listOf("4090"), false)
        client.setStarred(listOf("4091"), true)
        client.setStarred(listOf("4090"), false)
        val r = http.requests
        assertEquals("$api/unread_entries/delete.json", r[0].url); assertEquals("{\"unread_entries\":[4091,4089]}", r[0].body)
        assertEquals("$api/unread_entries.json", r[1].url); assertEquals("{\"unread_entries\":[4090]}", r[1].body)
        assertEquals("$api/starred_entries.json", r[2].url); assertEquals("{\"starred_entries\":[4091]}", r[2].body)
        assertEquals("$api/starred_entries/delete.json", r[3].url)
        assertTrue(r.all { it.headers["Content-Type"]!!.startsWith("application/json") })
    }

    @Test fun marksInBatchesOf1000() {
        http.on("POST", "/v2/", "[]")
        client.setRead((1..2500).map { it.toString() }, true)
        assertEquals(3, http.requests.size)
    }
}
