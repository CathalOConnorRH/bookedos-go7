// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import com.bookedos.feeds.core.sync.FakeHttp.Companion.fixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NewsBlurClientTest {
    private val http = FakeHttp()
    private val base = "https://www.newsblur.com"
    private val cookie = mapOf("Set-Cookie" to listOf("csrftoken=x; Path=/", "newsblur_sessionid=s3ss10n; Domain=.newsblur.com; HttpOnly; Path=/; Secure"))

    private fun withLogin() = http.on("POST", "/api/login", fixture("newsblur/login.json"), headers = cookie)

    @Test fun signsInAndKeepsTheSessionCookie() {
        withLogin().on("GET", "/reader/feeds", fixture("newsblur/feeds-flat.json"))
        val c = NewsBlurClient(http, "reader", "pw&1")
        c.signIn()
        val login = http.requests.single()
        assertEquals("$base/api/login", login.url)
        assertEquals("username=reader&password=pw%261", login.body)
        assertEquals("s3ss10n", c.session)
        c.subscriptions()
        assertEquals("newsblur_sessionid=s3ss10n", http.only("GET", "/reader/feeds").single().headers["Cookie"])
    }

    @Test fun aRefusedLoginIsAnAuthError() {
        http.on("POST", "/api/login", fixture("newsblur/login-failed.json"))
        try { NewsBlurClient(http, "reader", "wrong").signIn(); fail() } catch (_: AuthException) {}
    }

    @Test fun aSavedSessionIsCheckedAndItsAnswerReused() {
        http.on("GET", "/reader/feeds", fixture("newsblur/feeds-flat.json"))
        val c = NewsBlurClient(http, "reader", "pw", "saved")
        c.signIn()
        assertEquals(3, c.subscriptions().feeds.size)
        assertEquals(1, http.requests.size)
        assertTrue(http.only("POST", "/api/login").isEmpty())
    }

    @Test fun anExpiredSessionSignsInAgain() {
        withLogin()
        http.on("GET", "/reader/feeds") { r -> if ("saved" in r.headers["Cookie"]!!) HttpResponse(403, "") else HttpResponse(200, fixture("newsblur/feeds-flat.json")) }
        val c = NewsBlurClient(http, "reader", "pw", "saved")
        c.signIn()
        assertEquals("s3ss10n", c.session)
    }

    @Test fun readsFeedsAndFlatFolders() {
        withLogin().on("GET", "/reader/feeds", fixture("newsblur/feeds-flat.json"))
        val s = NewsBlurClient(http, "reader", "pw").subscriptions()
        assertEquals(setOf("Tech", "Home - Food"), s.folders.toSet())
        val byId = s.feeds.associateBy { it.remoteId }
        assertEquals(listOf("Tech"), byId["1001"]!!.folders)
        assertEquals(listOf("Home - Food"), byId["1002"]!!.folders)
        assertEquals(emptyList<String>(), byId["1003"]!!.folders)
        assertEquals("https://slowcooking.example/rss", byId["1002"]!!.url)
        assertEquals("https://slowcooking.example", byId["1002"]!!.siteUrl)
    }

    @Test fun readsNestedFoldersWhenFlatOnesAreMissing() {
        withLogin().on("GET", "/reader/feeds", fixture("newsblur/feeds-nested.json"))
        val s = NewsBlurClient(http, "reader", "pw").subscriptions()
        assertEquals(listOf("Tech", "Home", "Home - Food"), s.folders)
        assertEquals(listOf("Home - Food"), s.feeds.first { it.remoteId == "1002" }.folders)
    }

    @Test fun pagesTheRiverUntilItRunsOut() {
        withLogin().on("GET", "/reader/feeds", fixture("newsblur/feeds-flat.json"))
        http.on("GET", "page=1&", fixture("newsblur/river-1.json")).on("GET", "page=2&", fixture("newsblur/river-2.json")).on("GET", "page=3&", fixture("newsblur/river-empty.json"))
        val b = NewsBlurClient(http, "reader", "pw").newEntries("", 1000)
        assertEquals(listOf("1001:6a1f2c", "1002:9b7e11", "1003:c0ffee"), b.entries.map { it.remoteId })
        assertEquals("1764579600", b.cursor)
        val url = http.only("GET", "river_stories").first().url
        assertTrue(url, url.startsWith("$base/reader/river_stories?order=newest&read_filter=all&page=1&feeds=") && "&feeds=1002" in url)
        val grey = b.entries[0]
        assertEquals("1001", grey.feedRemoteId); assertEquals(1764579600_000L, grey.published)
        assertEquals("https://paperscreens.example/grey.jpg", grey.imageUrl); assertEquals("Staff", grey.author)
    }

    @Test fun laterSyncsStopAtTheCursor() {
        withLogin().on("GET", "/reader/feeds", fixture("newsblur/feeds-flat.json"))
        http.on("GET", "page=1&", fixture("newsblur/river-1.json")).on("GET", "page=2&", fixture("newsblur/river-2.json"))
        val b = NewsBlurClient(http, "reader", "pw").newEntries("1764543600", 1000)
        assertEquals(listOf("1001:6a1f2c"), b.entries.map { it.remoteId })
        assertEquals(1, http.only("GET", "river_stories").size)
    }

    @Test fun readsUnreadAndStarredHashes() {
        withLogin().on("GET", "/reader/unread_story_hashes", fixture("newsblur/unread-hashes.json")).on("GET", "/reader/starred_story_hashes", fixture("newsblur/starred-hashes.json"))
        val s = NewsBlurClient(http, "reader", "pw").states()
        assertEquals(setOf("1001:6a1f2c", "1003:c0ffee"), s.unread)
        assertEquals(setOf("1002:9b7e11"), s.starred)
    }

    @Test fun fetchesStarredStoriesByHash() {
        withLogin().on("GET", "/reader/starred_stories", fixture("newsblur/river-1.json"))
        NewsBlurClient(http, "reader", "pw").entries(listOf("1002:9b7e11", "1001:6a1f2c"), starred = true)
        assertEquals("$base/reader/starred_stories?h=1002%3A9b7e11&h=1001%3A6a1f2c", http.only("GET", "starred_stories").single().url)
    }

    @Test fun marksStoriesWithTheirOwnEndpoints() {
        withLogin().on("POST", "/reader/mark_", fixture("newsblur/ok.json"))
        val c = NewsBlurClient(http, "reader", "pw")
        c.setRead(listOf("1001:6a1f2c", "1003:c0ffee"), true)
        c.setRead(listOf("1002:9b7e11"), false)
        c.setStarred(listOf("1001:6a1f2c"), true)
        c.setStarred(listOf("1002:9b7e11"), false)
        val marks = http.only("POST", "/reader/mark_")
        assertEquals(listOf("mark_story_hashes_as_read", "mark_story_hash_as_unread", "mark_story_hash_as_starred", "mark_story_hash_as_unstarred"),
            marks.map { it.url.substringAfterLast('/') })
        assertEquals("story_hash=1001%3A6a1f2c&story_hash=1003%3Ac0ffee", marks[0].body)
        assertEquals("story_hash=1002%3A9b7e11", marks[3].body)
        assertTrue(marks.all { it.headers["Cookie"] == "newsblur_sessionid=s3ss10n" })
    }
}
