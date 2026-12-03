// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WebTest {
    @Test fun findsTheNextLinkAmongOthers() {
        val link = "<https://api.feedbin.com/v2/entries.json?page=2&per_page=100>; rel=\"next\", <https://api.feedbin.com/v2/entries.json?page=5>; rel=\"last\""
        assertEquals("https://api.feedbin.com/v2/entries.json?page=2&per_page=100", Web.nextLink(link))
        assertNull(Web.nextLink("<https://api.feedbin.com/v2/entries.json?page=1>; rel=\"first\", <https://x.test/?a=1,2>; rel=\"prev\""))
        assertNull(Web.nextLink(null))
        assertEquals("https://x.test/?ids=1,2", Web.nextLink("<https://x.test/?ids=1,2>; rel=next"))
    }

    @Test fun makesServerAddressesUsable() {
        assertEquals("https://rss.example.org/api/greader.php", Web.base("  rss.example.org/api/greader.php/ "))
        assertEquals("http://rss.home.arpa:8080", Web.base("http://rss.home.arpa:8080/"))
    }

    @Test fun writesJsonBodiesAndAuth() {
        assertEquals("[1,22,\"1001:ab\\\"c\"]", Web.idArray(listOf("1", "22", "1001:ab\"c")))
        assertEquals("\"a\\nb\\u0001\"", Web.quote("a\nb\u0001"))
        assertEquals("Basic dXNlckBleGFtcGxlLm9yZzpwYXNz", Web.basic("user@example.org", "pass"))
        assertEquals("Email=a%40b.c&Passwd=p+w%26", Web.form(listOf("Email" to "a@b.c", "Passwd" to "p w&")))
    }

    @Test fun errorsSayWhatWentWrong() {
        try { Web.check(HttpResponse(401, ""), "Feedbin"); fail() } catch (e: AuthException) { assertEquals(401, e.status) }
        try { Web.check(HttpResponse(503, ""), "Feedbin"); fail() } catch (e: SyncException) {
            assertTrue(e !is AuthException); assertTrue(e.message!!.contains("503"))
        }
        assertEquals(204, Web.check(HttpResponse(204, ""), "x").status)
    }

    @Test fun headersMatchWithoutCase() {
        val r = HttpResponse(200, "", mapOf("Set-Cookie" to listOf("a=1", "b=2"), "LINK" to listOf("<x>; rel=next")))
        assertEquals("<x>; rel=next", r.header("link"))
        assertEquals(listOf("a=1", "b=2"), r.headers("set-cookie"))
    }
}
