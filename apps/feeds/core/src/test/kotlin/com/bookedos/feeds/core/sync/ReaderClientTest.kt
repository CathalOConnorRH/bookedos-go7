// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import com.bookedos.feeds.core.sync.FakeHttp.Companion.fixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ReaderIdsTest {
    @Test fun longFormBecomesDecimal() {
        assertEquals("1733080442093572", ReaderIds.toShort("tag:google.com,2005:reader/item/0006283a3c1e4004"))
        assertEquals("1733080442093572", ReaderIds.toShort("1733080442093572"))
    }

    @Test fun decimalBecomesPaddedLongForm() {
        assertEquals("tag:google.com,2005:reader/item/0006283a3c1e4004", ReaderIds.toLong("1733080442093572"))
        assertEquals("tag:google.com,2005:reader/item/000000000000000a", ReaderIds.toLong("10"))
        assertEquals("tag:google.com,2005:reader/item/0006283a3c1e4004", ReaderIds.toLong("tag:google.com,2005:reader/item/0006283a3c1e4004"))
    }

    @Test fun signedAndTopBitIdsReadAsUnsigned() {
        assertEquals("18446744073709551615", ReaderIds.toShort("-1"))
        assertEquals("18446744073709551615", ReaderIds.toShort("tag:google.com,2005:reader/item/ffffffffffffffff"))
        assertEquals("tag:google.com,2005:reader/item/ffffffffffffffff", ReaderIds.toLong("-1"))
        assertEquals("tag:google.com,2005:reader/item/8000000000000000", ReaderIds.toLong("9223372036854775808"))
    }

    @Test fun longerHexIdsAreKeptAsText() {
        val oldReader = "tag:google.com,2005:reader/item/5d2b7e1a9f8c3b0012a4e6f1"
        assertEquals("5d2b7e1a9f8c3b0012a4e6f1", ReaderIds.toShort(oldReader))
        assertEquals(oldReader, ReaderIds.toLong("5d2b7e1a9f8c3b0012a4e6f1"))
    }

    @Test fun roundTrips() {
        for (n in listOf("1", "255", "1733080442093569", "9223372036854775807", "18446744073709551615")) {
            assertEquals(n, ReaderIds.toShort(ReaderIds.toLong(n)))
        }
    }
}

class ReaderClientTest {
    private val http = FakeHttp()
    private val base = "https://rss.example.org/api/greader.php"
    private val api = "$base/reader/api/0"
    private val auth = "GoogleLogin auth=reader/8e6845e089457af25303abc6f53356eb60bdb5f8"

    private fun client(session: String = "") = ReaderClient(http, "rss.example.org/api/greader.php/", "reader", "pa ss&word", session)

    private fun withLogin(): FakeHttp = http.on("POST", "/accounts/ClientLogin", fixture("greader/clientlogin.txt")).on("GET", "/reader/api/0/token", "tok-123\n")

    @Test fun signsInWithClientLoginAndSendsTheAuthHeader() {
        withLogin().on("GET", "/subscription/list", fixture("greader/subscription-list.json")).on("GET", "/tag/list", fixture("greader/tag-list.json"))
        val c = client()
        c.signIn()
        val login = http.requests[0]
        assertEquals("$base/accounts/ClientLogin", login.url)
        assertTrue(login.body!!.startsWith("Email=reader&Passwd=pa+ss%26word"))
        assertEquals("application/x-www-form-urlencoded", login.headers["Content-Type"])
        assertEquals("reader/8e6845e089457af25303abc6f53356eb60bdb5f8", c.session)
        c.subscriptions()
        assertEquals(auth, http.only("GET", "/subscription/list").single().headers["Authorization"])
    }

    @Test fun aRefusedLoginIsAnAuthError() {
        http.on("POST", "/accounts/ClientLogin", "Error=BadAuthentication", status = 401)
        try { client().signIn(); fail() } catch (_: AuthException) {}
    }

    @Test fun aRefusedSavedSessionSignsInAgain() {
        withLogin().on("GET", "/user-info", "", status = 401)
        val c = client("old-session")
        c.signIn()
        assertEquals("GoogleLogin auth=old-session", http.requests[0].headers["Authorization"])
        assertEquals(2, http.requests.size)
        assertEquals("reader/8e6845e089457af25303abc6f53356eb60bdb5f8", c.session)
    }

    @Test fun aWorkingSavedSessionSkipsTheLogin() {
        http.on("GET", "/user-info", "{\"userId\":\"1\"}")
        client("saved").signIn()
        assertTrue(http.only("POST", "ClientLogin").isEmpty())
    }

    @Test fun readsSubscriptionsLabelsAndEmptyFolders() {
        withLogin().on("GET", "/subscription/list", fixture("greader/subscription-list.json")).on("GET", "/tag/list", fixture("greader/tag-list.json"))
        val s = client().subscriptions()
        assertEquals(listOf("Tech", "Food", "Archive"), s.folders)
        val byId = s.feeds.associateBy { it.remoteId }
        assertEquals(listOf("Tech"), byId["feed/https://paperscreens.example/feed.xml"]!!.folders)
        assertEquals(listOf("Food"), byId["feed/2"]!!.folders)                                   // label from the id alone
        assertEquals("https://slowcooking.example/rss", byId["feed/2"]!!.url)
        assertEquals("https://trails.example/atom.xml", byId["feed/https://trails.example/atom.xml"]!!.url) // url from the id
    }

    @Test fun aServerWithoutTagListStillSyncs() {
        withLogin().on("GET", "/subscription/list", fixture("greader/subscription-list.json")).on("GET", "/tag/list", "", status = 404)
        val s = client().subscriptions()
        assertEquals(3, s.feeds.size)
        assertEquals(listOf("Tech", "Food"), s.folders)
    }

    @Test fun pagesTheReadingListWithContinuation() {
        withLogin()
        http.on("GET", "/stream/contents/user/-/state/com.google/reading-list", fixture("greader/stream-contents-1.json"))
        http.on("GET", "&c=1764499000000000", fixture("greader/stream-contents-2.json"))
        val b = client().newEntries("", 1000)
        assertEquals(listOf("1733080442093572", "1733080442093571", "1733080442093570"), b.entries.map { it.remoteId })
        assertEquals("1764583200", b.cursor)
        val first = http.only("GET", "/stream/contents/").first().url
        assertTrue(first, first.startsWith("$api/stream/contents/user/-/state/com.google/reading-list?output=json&n=100"))
        assertFalse(first.contains("ot="))
        val grey = b.entries[0]
        assertEquals("feed/https://paperscreens.example/feed.xml", grey.feedRemoteId)
        assertEquals("https://paperscreens.example/grey", grey.url)
        assertEquals("<p>Sixteen levels of grey.</p>", grey.contentHtml)
        assertEquals("https://paperscreens.example/grey.jpg", grey.imageUrl)
        assertEquals(1764583000_000L, grey.published)
        val beans = b.entries[1]
        assertEquals("<p>Soak them first, then simmer.</p>", beans.contentHtml)
        assertEquals("Soak them.", beans.summaryHtml)
        assertEquals("https://slowcooking.example/beans", beans.url)
    }

    @Test fun laterSyncsAskForOlderTimeAndHonourTheLimit() {
        withLogin().on("GET", "/stream/contents/", fixture("greader/stream-contents-2.json"))
        val b = client().newEntries("1764300000", 1000)
        assertTrue(http.only("GET", "/stream/contents/").single().url.contains("&ot=1764300000"))
        assertEquals("1764400000", b.cursor)
        http.requests.clear()
        http.on("GET", "/stream/contents/", fixture("greader/stream-contents-1.json"))
        assertEquals(2, client().newEntries("", 2).entries.size)
        assertTrue(http.only("GET", "/stream/contents/").single().url.contains("&n=2"))
    }

    @Test fun readsUnreadAndStarredIds() {
        withLogin()
        http.on("GET", "xt=user/-/state/com.google/read", fixture("greader/items-ids-unread.json"))
        http.on("GET", "s=user/-/state/com.google/starred", fixture("greader/items-ids-starred.json"))
        val s = client().states()
        assertEquals(setOf("1733080442093572", "1733080442093570"), s.unread)
        assertEquals(setOf("1733080442093571"), s.starred)
        assertTrue(s.unreadComplete)
        assertTrue(http.only("GET", "/stream/items/ids").all { "n=10000" in it.url })
    }

    @Test fun editTagSendsLongIdsTheTagAndTheToken() {
        withLogin().on("POST", "/edit-tag", "OK")
        val c = client()
        c.setRead(listOf("1733080442093572", "10"), true)
        c.setStarred(listOf("1733080442093571"), false)
        val (read, unstar) = http.only("POST", "/edit-tag")
        assertEquals("$api/edit-tag", read.url)
        assertEquals("i=tag%3Agoogle.com%2C2005%3Areader%2Fitem%2F0006283a3c1e4004&i=tag%3Agoogle.com%2C2005%3Areader%2Fitem%2F000000000000000a" +
            "&a=user%2F-%2Fstate%2Fcom.google%2Fread&T=tok-123", read.body)
        assertTrue(unstar.body!!.contains("&r=user%2F-%2Fstate%2Fcom.google%2Fstarred&T=tok-123"))
        assertEquals(1, http.only("GET", "/token").size)               // the token is fetched once
        assertEquals(auth, read.headers["Authorization"])
    }

    @Test fun aBadTokenIsFetchedAgainOnce() {
        withLogin()
        var calls = 0
        http.on("POST", "/edit-tag") { calls++; if (calls == 1) HttpResponse(401, "", mapOf("X-Reader-Google-Bad-Token" to listOf("true"))) else HttpResponse(200, "OK") }
        client().setRead(listOf("1"), false)
        assertEquals(2, calls)
        assertEquals(2, http.only("GET", "/token").size)
    }

    @Test fun fetchesItemsByIdWithPost() {
        withLogin().on("POST", "/stream/items/contents", fixture("greader/stream-contents-2.json"))
        val e = client().entries(listOf("1733080442093570"))
        assertEquals("1733080442093570", e.single().remoteId)
        assertTrue(http.only("POST", "/stream/items/contents").single().body!!.startsWith("i=tag%3Agoogle.com%2C2005%3Areader%2Fitem%2F0006283a3c1e4002"))
    }
}
