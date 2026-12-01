// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.plugin.libby.Card
import com.bookedos.reader.plugin.libby.Covers
import com.bookedos.reader.plugin.libby.Entry
import com.bookedos.reader.plugin.libby.Format
import com.bookedos.reader.plugin.libby.Found
import com.bookedos.reader.plugin.libby.Hit
import com.bookedos.reader.plugin.libby.Http
import com.bookedos.reader.plugin.libby.LibbyApi
import com.bookedos.reader.plugin.libby.LibbyDownload
import com.bookedos.reader.plugin.libby.LibbyJson
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.plugin.libby.OfflineOpen
import com.bookedos.reader.plugin.libby.LibbyText
import com.bookedos.reader.plugin.libby.Period
import com.bookedos.reader.plugin.libby.Periods
import com.bookedos.reader.plugin.libby.SearchFilters
import com.bookedos.reader.plugin.libby.Soonest
import com.bookedos.reader.plugin.libby.Subject
import com.bookedos.reader.plugin.libby.TitleInfo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import com.bookedos.reader.plugin.libby.LibbyKeepLinked
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64

/**
 * The Libby plugin's talk with Libby, against a fake: what is sent (method, path, body, the bearer token) and what is
 * made of the answers. Nothing here reaches the real service. The answers are written for these tests from the field
 * lists in docs/plugin-research-api.md.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibbyTest {

    /** Answers by method and path prefix, in order; records every request. */
    class FakeHttp : Http {
        val sent: MutableList<Http.Request> = java.util.Collections.synchronizedList(mutableListOf())
        private val answers = mutableListOf<Triple<String, String, Http.Response>>()
        /** Requests nothing was set up for; the screens' workers swallow the thrown error, so the tests look here too. */
        val unexpected: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        @Synchronized fun on(method: String, pathPrefix: String, code: Int, body: String, location: String? = null) { answers += Triple(method, pathPrefix, Http.Response(code, body, location)) }
        /** The next such request finds no network. */
        fun offline(method: String, pathPrefix: String) = on(method, pathPrefix, OFFLINE, "")
        private val holds = mutableListOf<Triple<String, String, java.util.concurrent.CountDownLatch>>()
        /** The next such request waits, as a slow network would, until the latch returned is counted down. */
        @Synchronized fun hold(method: String, pathPrefix: String) = java.util.concurrent.CountDownLatch(1).also { holds += Triple(method, pathPrefix, it) }
        /** Forget the answers still set up for these requests. */
        @Synchronized fun drop(method: String, pathPrefix: String) { answers.removeAll { it.first == method && it.second == pathPrefix } }
        override fun send(r: Http.Request): Http.Response {
            val path = r.url.removePrefix(LibbyApi.SENTRY).removePrefix(LibbyApi.THUNDER).removePrefix(LibbyApi.LOCATE)
            val (a, gate) = synchronized(this) {
                sent += r
                val i = answers.indexOfFirst { it.first == r.method && path.startsWith(it.second) }
                if (i < 0) { unexpected += "${r.method} $path"; throw AssertionError("unexpected ${r.method} $path") }
                val h = holds.indexOfFirst { it.first == r.method && path.startsWith(it.second) }
                answers.removeAt(i).third to (if (h >= 0) holds.removeAt(h).third else null)
            }
            // interrupted while held (the tab closed): as Android's connection says it, an InterruptedIOException with
            // the thread's flag cleared, which reads as one request failing unless the tab stops the job itself
            try { gate?.await(10, java.util.concurrent.TimeUnit.SECONDS) } catch (_: InterruptedException) { throw java.io.InterruptedIOException("interrupted") }
            if (a.code == OFFLINE) throw java.io.IOException("no network")
            return a
        }
        companion object { const val OFFLINE = -1 }
        /** What every download writes: each test chooses its file (a minimal EPUB, an Adobe license page). */
        @Volatile var file: ByteArray = "book".toByteArray()
        /** The addresses downloaded, covers included. */
        val downloaded: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        override fun download(url: String, dest: File, progress: (Long, Long) -> Unit) {
            downloaded += url
            java.io.ByteArrayInputStream(file).use { Http.save(it, dest, file.size.toLong(), progress) }
        }
        fun paths() = synchronized(sent) { sent.toList() }.map { it.method + " " + it.url.removePrefix(LibbyApi.SENTRY).removePrefix(LibbyApi.THUNDER).removePrefix(LibbyApi.LOCATE).substringBefore('?') }
    }

    private lateinit var store: LibbyStore
    private lateinit var http: FakeHttp
    private var clock = 1_790_000_000_000L
    private lateinit var api: LibbyApi

    /** An identity: an unsigned JWT with the chip id and the expiry the client reads. */
    private fun jwt(chip: String, expSeconds: Long): String {
        val b64 = Base64.getUrlEncoder().withoutPadding()
        return b64.encodeToString("""{"alg":"none"}""".toByteArray()) + "." +
            b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", chip)).put("exp", expSeconds).toString().toByteArray()) + ".sig"
    }
    private val week get() = clock / 1000 + 7 * 86_400L

    private val shelfJson = """{"result":"synchronized",
      "cards":[{"cardId":"111","advantageKey":"lapl","cardName":"LAPL card","library":{"name":"Los Angeles Public Library","websiteId":"80"},
                "limits":{"loan":10,"hold":15},"counts":{"loan":1,"hold":1},
                "lendingPeriods":{"book":{"preference":[14,"days"],"options":[[7,"days"],[14,"days"],[21,"days"]]}}}],
      "loans":[{"id":"9001","cardId":"111","title":"Pride and Prejudice","firstCreatorName":"Jane Austen","expireDate":"2026-10-07T16:00:00Z",
                "type":{"id":"ebook"},"formats":[{"id":"ebook-epub-adobe","name":"EPUB"},{"id":"ebook-epub-open","name":"Open EPUB"}],
                "covers":{"cover150Wide":{"href":"https://img1.od-cdn.com/c150.jpg"},"cover300Wide":{"href":"https://img1.od-cdn.com/c300.jpg"}}}],
      "holds":[{"id":"9002","cardId":"111","title":"Circe","firstCreatorName":"Madeline Miller","type":{"id":"ebook"},
                "formats":[{"id":"ebook-kindle","name":"Kindle"},{"id":"ebook-epub-adobe","name":"EPUB"}],
                "isAvailable":false,"holdListPosition":3,"holdsCount":40,"ownedCopies":12,"estimatedWaitDays":21}]}"""

    private val card get() = LibbyJson.shelf(shelfJson).cards.single()

    @org.junit.After fun tearDown() { com.bookedos.reader.plugin.libby.LibbyPlugin.now = System::currentTimeMillis }

    @Before fun setUp() {
        com.bookedos.reader.plugin.libby.LibbyPlugin.now = { clock }      // the store's clock too (whether a link has run out)
        store = LibbyStore(ApplicationProvider.getApplicationContext())
        store.unlink(); store.enabled = false; store.filters = SearchFilters()
        http = FakeHttp()
        api = LibbyApi(http, store) { clock }
    }

    // ------------------------------------------------------------------ the reader's own copy, for reading offline

    /** The person's choice, whether the reader said its copy is complete, and the way back in: kept whole, per loan. */
    @Test fun theOfflineRecordIsKeptPerLoanAndGoesWithTheLoan() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val store = LibbyStore(ctx)
        assertNull(store.offline("9001"))
        val o = LibbyStore.Offline("111", wanted = true, stored = false, url = "https://libbyapp.com/open/loan/111/9001?m=1", expires = 1_700_000_000_000L, at = 5L)
        store.setOffline("9001", o)
        val back = store.offline("9001")!!
        assertEquals("111", back.cardId); assertTrue(back.wanted); assertFalse(back.stored); assertEquals(o.url, back.url); assertEquals(o.expires, back.expires); assertEquals(5L, back.at)
        store.setOffline("9001", back.copy(stored = true, at = 6L))
        assertTrue(store.offline("9001")!!.stored)
        store.setOffline("9002", LibbyStore.Offline("111", wanted = true, stored = true, url = "u", expires = 0L, at = 7L))
        assertEquals(setOf("9001", "9002"), store.offlineTitles())
        // the shelf after a sync without 9002: its record goes, as the loan did in Libby
        store.dropOfflineExcept(setOf("9001"))
        assertEquals(setOf("9001"), store.offlineTitles())
        store.setOffline("9001", null)
        assertEquals("nothing left behind", emptySet<String>(), store.offlineTitles())
        assertNull("a record that cannot be read is none", LibbyStore.Offline.fromJson("not json"))
    }

    /** Connected, Libby is asked; not connected, the reader's complete copy is opened, and anything less is said plainly. */
    @Test fun howALoanOpensWithAndWithoutAConnection() {
        val kept = LibbyStore.Offline("111", wanted = true, stored = true, url = "https://libbyapp.com/open/loan/111/9001?m=1", expires = 0L, at = 1L)
        assertEquals("connected: Libby, even with a copy (the pass is renewed on the way)", OfflineOpen.Online, OfflineOpen.decide(true, kept))
        assertEquals("not connected, a complete copy: the copy", OfflineOpen.Offline, OfflineOpen.decide(false, kept))
        assertEquals("no record", OfflineOpen.Online, OfflineOpen.decide(false, null))
        assertEquals("not wanted any more", OfflineOpen.Online, OfflineOpen.decide(false, kept.copy(wanted = false)))
        assertEquals("the reader never said it was complete", OfflineOpen.Online, OfflineOpen.decide(false, kept.copy(stored = false)))
        assertEquals("no address to open", OfflineOpen.Online, OfflineOpen.decide(false, kept.copy(url = "")))
        assertTrue(OfflineOpen.notConnected(null).contains("Download for offline"))
        assertTrue(OfflineOpen.notConnected(kept.copy(stored = false)).contains("did not finish"))
        assertEquals("No connection to Libby. Check Wi-Fi and try again.", OfflineOpen.notConnected(kept))
        for (m in listOf(OfflineOpen.notConnected(null), OfflineOpen.notConnected(kept.copy(stored = false)))) assertFalse("no dashes in the words: $m", m.contains("\u2014") || m.contains("\u2013"))
    }

    // ------------------------------------------------------------------ reading what Libby sends

    @Test fun theShelfIsReadWhole() {
        val s = LibbyJson.shelf(shelfJson)
        val c = s.cards.single()
        assertEquals("lapl", c.libraryKey); assertEquals("Los Angeles Public Library", c.name); assertEquals(15, c.holdLimit)
        assertEquals("the card's preferred lending period, an ebook's under \"book\"", Period(14, "days"), c.period("ebook"))
        val l = s.loans.single()
        assertEquals("Pride and Prejudice", l.info.title); assertEquals("Jane Austen", l.info.author)
        assertEquals("the 300-wide cover", "https://img1.od-cdn.com/c300.jpg", l.info.coverUrl)
        assertEquals("the DRM-free EPUB, not the Adobe one", "ebook-epub-open", l.info.downloadFormat?.id)
        val h = s.holds.single()
        assertEquals(3, h.position); assertEquals(21, h.waitDays)
        assertNull("Kindle and Adobe only: nothing this reader can download", h.info.downloadFormat)
    }

    @Test fun oddAndMissingFieldsDoNotBreakIt() {
        val s = LibbyJson.shelf("""{"result":"synchronized","cards":[{"id":222}],"loans":[{"id":1,"title":null}],"holds":[{}]}""")
        assertEquals("222", s.cards.single().id); assertNull("no made-up period when the card says nothing", s.cards.single().period("ebook"))
        assertEquals("", s.loans.single().info.title); assertEquals(0L, s.loans.single().expires)
        assertEquals(1, s.holds.size)
    }

    @Test fun loanEndsAreRead() {
        assertEquals(java.time.Instant.parse("2026-10-07T16:00:00Z").toEpochMilli(), LibbyJson.expiry("2026-10-07T16:00:00Z"))
        val ny = ZoneId.of("America/New_York")
        assertEquals("a date alone runs to the end of that day", LocalDate.parse("2026-10-07").plusDays(1).atStartOfDay(ny).toInstant().toEpochMilli() - 1,
            LibbyJson.expiry("2026-10-07", ny))
        assertEquals(0L, LibbyJson.expiry("soon"))
    }

    @Test fun aSearchPageIsRead() {
        val body = """{"totalItems":43,"items":[
          {"id":"7","title":"Emma","firstCreatorName":"Jane Austen","type":{"id":"ebook"},"formats":[{"id":"ebook-epub-open"}],
           "isAvailable":true,"isHoldable":true,"ownedCopies":5,"availableCopies":2,"holdsCount":0,"estimatedWaitDays":3},
          {"id":"8","title":"Persuasion","creators":[{"name":"Jane Austen","role":"Author"}],"type":{"id":"ebook"},"formats":[{"id":"ebook-epub-adobe"}],
           "isAvailable":false,"isHoldable":true,"ownedCopies":2,"availableCopies":0,"holdsCount":6,"estimatedWaitDays":28,"luckyDayAvailableCopies":1}]}"""
        val p = LibbyJson.searchPage(body, 1, 24)
        assertEquals(43, p.total); assertTrue(p.hasMore)
        assertTrue(p.hits[0].borrowable)
        assertEquals("the author from the creators when there is no first creator", "Jane Austen", p.hits[1].info.author)
        assertTrue("a Lucky Day copy can be borrowed now", p.hits[1].borrowable)
    }

    @Test fun waitsAndDueDatesInWords() {
        assertNull(LibbyText.wait(0)); assertNull(LibbyText.wait(-3))
        assertEquals("about 1 day", LibbyText.wait(1)); assertEquals("about 5 days", LibbyText.wait(5)); assertEquals("about 20 days", LibbyText.wait(20))
        assertEquals("weeks from three weeks", "about 3 weeks", LibbyText.wait(21))
        assertEquals("rounded up, never shorter than Libby's estimate", "about 4 weeks", LibbyText.wait(22)); assertEquals("about 4 weeks", LibbyText.wait(27))
        assertEquals("about 9 weeks", LibbyText.wait(63)); assertEquals("about 13 weeks", LibbyText.wait(90)); assertEquals("about 13 weeks", LibbyText.wait(91))
        assertEquals("months from three months", "about 4 months", LibbyText.wait(92)); assertEquals("about 4 months", LibbyText.wait(121)); assertEquals("about 5 months", LibbyText.wait(122))
        for (d in 1..400) {
            val w = LibbyText.wait(d)!!
            val n = w.split(' ')[1].toDouble()
            val said = n * when { "month" in w -> 365.25 / 12; "week" in w -> 7.0; else -> 1.0 }
            assertTrue("$d days: $w is not shorter", said >= d)
            assertTrue("$d days: $w is less than a third longer", said < d * 4.0 / 3)
        }
        val now = System.currentTimeMillis()
        assertEquals("Loan ended", LibbyText.due(now - 1000, now)); assertEquals("", LibbyText.due(0, now))
        assertTrue(LibbyText.due(now + 5 * 86_400_000L, now).startsWith("Due in"))
    }

    // ------------------------------------------------------------------ libraries and cards (2026-09-24)

    /** Libby's library search, as seen live for "poudre": each library once, where its first branch is, words not logged. */
    @Test fun librariesAreFoundByNameAndEachIsListedOnce() {
        val logged = mutableListOf<String>()
        val api = LibbyApi(http, store, { logged += it }) { clock }
        http.on("GET", "/autocomplete/", 200, """{"branches":[
          {"id":1,"name":"Old Town Library","city":"Fort Collins","regionCode":"CO","systems":[{"websiteId":443,"name":"Riverside Public Library District","fulfillmentId":"poudreriver"}]},
          {"id":2,"name":"Council Tree Library","city":"Fort Collins","regionCode":"CO","systems":[{"websiteId":443,"name":"Riverside Public Library District","fulfillmentId":"poudreriver"}]},
          {"id":3,"name":"Main","city":"Hillview","regionCode":"CO","systems":[{"websiteId":114,"name":"Lakeside Downloadable Library","fulfillmentId":"hillview"}]}],"total":3}""")
        val hits = api.findLibraries("  poudre river ")
        assertEquals(listOf("443", "114"), hits.map { it.websiteId })
        assertEquals("Riverside Public Library District", hits[0].name); assertEquals("Fort Collins, CO", hits[0].place); assertEquals("poudreriver", hits[0].key)
        assertTrue(http.sent.single().url, http.sent.single().url == LibbyApi.LOCATE + "/autocomplete/poudre%20river")
        assertFalse("no token to a public service", http.sent.single().headers.containsKey("Authorization"))
        assertEquals(listOf("GET /autocomplete 200"), logged)
        assertTrue("nothing asked for nothing", api.findLibraries(" ").isEmpty())
    }

    private val poudreForms = """{"websiteId":443,"forms":[{"type":"Local","ilsName":"poudreriver","displayName":"Riverside Library District",
        "local":{"username":{"enabled":true},"password":{"enabled":true}},"pinHelpUrl":"https://www.poudrelibraries.org/borrow/pins","alwaysRequireCaptcha":false}],
        "captcha":{"key":"site-key-1","enabled":true}}"""

    /** A library's forms in plain words: the member libraries of a shared one, each field named, the ways not offered left out. */
    @Test fun signInFormsAreReadInPlainWords() {
        val fs = com.bookedos.reader.plugin.libby.LibraryJson.forms("114", """{"forms":[
          {"type":"Local","ilsName":"hillview","displayName":"Hillview Public Library","local":{"username":{"enabled":true,"key":"CardNumber"},"password":{"enabled":true}},"pinHelpUrl":"http://ask.hillviewlibrary.org/"},
          {"type":"Local","ilsName":"brookfield","displayName":"Brookfield Public Library","local":{"username":{"enabled":true},"password":{"enabled":true,"key":"PhoneLast4Digits"}}},
          {"type":"Local","ilsName":"westminster","displayName":"Westminster Public Library","local":{"username":{"enabled":true},"password":{"enabled":true,"label":"PIN (TRY THE LAST 4 DIGITS OF YOUR PHONE NUMBER)"}}},
          {"type":"Local","ilsName":"nopin","displayName":"No PIN Library","local":{"username":{"enabled":true,"key":"LibraryCardOrUsername"},"password":{"enabled":false}}},
          {"type":"External","ilsName":"statecc","displayName":"State Community Colleges System","local":null},
          {"type":"MobileCode","ilsName":"instant","displayName":"Get a card"},
          {"type":"Local","ilsName":"visitor","displayName":"Visitors","visitorHomeWebsiteId":443,"local":{"username":{"enabled":true}}},
          {"type":"Local","ilsName":"ghost","displayName":"Ghost","isGhost":true}],"captcha":{"key":"k-114"}}""")
        assertEquals(listOf("hillview", "brookfield", "westminster", "nopin", "statecc"), fs.forms.map { it.ils })
        assertEquals("k-114", fs.captchaKey); assertEquals(listOf("MobileCode"), fs.others)
        val (hillview, brookfield, westminster, nopin, college) = fs.forms
        assertEquals("Card number", hillview.userLabel); assertEquals("PIN", hillview.pinLabel)
        assertEquals("Printed on the card, often beneath its barcode.", hillview.userHint)
        assertEquals("a help link goes over https", "https://ask.hillviewlibrary.org/", hillview.pinHelp)
        assertEquals("Last 4 digits of your phone number", brookfield.pinLabel)
        assertEquals("PIN (try the last 4 digits of your phone number)", westminster.pinLabel)
        assertEquals("Card number or username", nopin.userLabel); assertNull("no PIN asked", nopin.pinLabel)
        assertTrue(college.external); assertFalse(college.local)
        assertEquals("phone-last-4-digits", com.bookedos.reader.plugin.libby.LibraryJson.dashed("PhoneLast4Digits"))
    }

    /**
     * Linked: the card goes in with its number and PIN, as the account's, then the identity is made again (so it carries
     * the card) and the shelf fetched. Neither the number nor the PIN is logged, and the PIN is sent only in the body.
     */
    @Test fun aCardIsSignedInWithItsNumberAndPinAndTheIdentityIsMadeAgain() {
        val mine = jwt("mine5678-2", week); val again = jwt("mine5678-3", week)
        store.identity = mine; store.shelfJson = shelfJson; store.refuse("333")
        val logged = mutableListOf<String>()
        val api = LibbyApi(http, store, { logged += it }) { clock }
        http.on("GET", "/auth/forms/443", 200, poudreForms)
        http.on("POST", "/auth/link/443", 200, """{"cards":[{"cardId":"111","authorizeDate":"2026-09-01T00:00:00Z"},{"cardId":"333","authorizeDate":"2026-09-24T10:00:00Z"}]}""")
        http.on("POST", "/chip?", 200, """{"identity":"$again"}""")
        http.on("GET", "/chip/sync", 200, shelfJson.replace("\"cards\":[", """"cards":[{"cardId":"333","advantageKey":"poudre","library":{"name":"Riverside Public Library District","websiteId":"443"},"ilsName":"poudreriver","username":"20000000004821"},"""))
        val s = api.beginSignIn()
        assertFalse(s.fresh)
        val fs = api.signInForms(s, "443")
        val added = api.signIn(s, fs, fs.forms.single(), " 20000000004821 ", "4321")
        assertEquals(listOf("GET /auth/forms/443", "POST /auth/link/443", "POST /chip", "GET /chip/sync"), http.paths())
        val link = http.sent[1]
        assertEquals("Bearer $mine", link.headers["Authorization"])
        val body = JSONObject(link.json!!)
        assertEquals("poudreriver", body.getString("ils")); assertEquals("20000000004821", body.getString("username")); assertEquals("4321", body.getString("password"))
        assertFalse("no check answer when none was asked for", body.has("captcha"))
        assertEquals("the new card", "333", added.card?.id)
        assertEquals("the identity made again is the account's", again, store.identity)
        assertFalse("signed in again: no longer said to need it", "333" in store.refused)
        assertTrue(logged.toString(), logged.none { it.contains("4321") || it.contains("20000000004821") })
        assertTrue(http.sent.none { it.url.contains("4321") || it.url.contains("20000000004821") })
        assertEquals("443", added.shelf.cards.first().websiteId); assertEquals("poudreriver", added.shelf.cards.first().ilsName)
    }

    /** Not linked: a new identity for the sign-in, kept only once a card is in; a refusal keeps nothing and says what the library said. */
    @Test fun aFreshSignInKeepsNothingUntilACardIsIn() {
        val anon = jwt("anon1234-1", week)
        http.on("POST", "/chip?", 200, """{"identity":"$anon"}""")
        http.on("GET", "/auth/forms/443", 200, poudreForms)
        val s = api.beginSignIn()
        assertTrue(s.fresh)
        val fs = api.signInForms(s, "443")
        assertEquals("nothing kept yet", "", store.identity)
        http.on("POST", "/auth/link/443", 401, """{"result":"credentials_rejected","upstream":{"service":"OPAS","userExplanation":"Invalid <b>PIN</b>. Please try again."}}""")
        val e = try { api.signIn(s, fs, fs.forms.single(), "123456", "0000"); null } catch (x: LibbyApi.LibbyError) { x }
        assertEquals("The library did not accept that card and PIN. Check both and try again. It said: \"Invalid PIN. Please try again.\"", e?.message)
        assertEquals("still nothing kept", "", store.identity)
        // the right PIN: kept, as the account's
        val kept = jwt("anon1234-2", week)
        http.on("POST", "/auth/link/443", 200, """{"cards":[{"cardId":"111"}]}""")
        http.on("POST", "/chip?", 200, """{"identity":"$kept"}""")
        http.on("GET", "/chip/sync", 200, shelfJson)
        val added = api.signIn(s, fs, fs.forms.single(), "123456", "1234")
        assertEquals(kept, store.identity); assertTrue(store.linked)
        assertEquals("111", added.card?.id)
        assertEquals("the sign-in went as the new identity", "Bearer $anon", http.sent.last { it.url.contains("/auth/link/") }.headers["Authorization"])
    }

    /** Libby asking for its check first, and the library not answering, are each said as such; the check's answer then goes with the card. */
    @Test fun libbysCheckAndALibraryNotAnsweringAreSaidAsSuch() {
        store.identity = jwt("mine5678-2", week)
        http.on("GET", "/auth/forms/443", 200, poudreForms)
        val s = api.beginSignIn(); val fs = api.signInForms(s, "443")
        http.on("POST", "/auth/link/443", 401, """{"result":"captcha_required","upstream":{"errorCode":"CaptchaRequired","service":"OPAS"}}""")
        val check = try { api.signIn(s, fs, fs.forms.single(), "123456", "1234"); null } catch (x: LibbyApi.CaptchaNeeded) { x }
        assertEquals("site-key-1", check?.key)
        assertEquals("${LibbyApi.SENTRY}/auth/captcha?key=site-key-1&continuation=https%3A%2F%2Flibbyapp.com%2Finterview%2Fauthenticate%2Fcard", LibbyApi.checkPage("site-key-1"))
        http.on("POST", "/auth/link/443", 502, """{"result":"communication_failure"}""")
        val comms = try { api.signIn(s, fs, fs.forms.single(), "123456", "1234", captcha = "tok-1"); null } catch (x: LibbyApi.LibbyError) { x }
        assertEquals("the check's answer goes with the card", "tok-1", JSONObject(http.sent.last().json!!).getString("captcha"))
        assertEquals(LibbyApi.NO_LIBRARY, comms?.message)
        http.on("POST", "/auth/link/443", 400, """{"result":"communication_failure"}""")
        val comms2 = try { api.signIn(s, fs, fs.forms.single(), "123456", "1234"); null } catch (x: LibbyApi.LibbyError) { x }
        assertEquals(LibbyApi.NO_LIBRARY, comms2?.message)
        assertTrue("nothing changed on the account's identity", store.identity == jwt("mine5678-2", week))
    }

    /** A card signed in again that Libby merged into a new one: the old one is taken off, as Libby's app does, and only that one. */
    @Test fun aCardSignedInAgainTakesTheMergedCopyOff() {
        store.identity = jwt("mine5678-2", week); store.shelfJson = shelfJson
        http.on("GET", "/auth/forms/443", 200, poudreForms)
        http.on("POST", "/auth/link/443", 200, """{"cards":[{"cardId":"111","authorizeDate":"2026-01-01T00:00:00Z"},{"cardId":"444","authorizeDate":"2026-05-01T00:00:00Z"},
            {"cardId":"333","authorizeDate":"2026-09-24T10:00:00Z","mergedCardIds":["111","999"]}]}""")
        http.on("DELETE", "/card/111", 200, """{"card_ids":["111"]}""")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("mine5678-3", week)}"}""")
        http.on("GET", "/chip/sync", 200, shelfJson.replace("\"cardId\":\"111\"", "\"cardId\":\"333\""))
        val s = api.beginSignIn(); val fs = api.signInForms(s, "443")
        api.signIn(s, fs, fs.forms.single(), "123456", "1234")
        assertEquals(listOf("GET /auth/forms/443", "POST /auth/link/443", "DELETE /card/111", "POST /chip", "GET /chip/sync"), http.paths())
    }

    @Test fun renameAndRemoveAreOneCallEach() {
        store.identity = jwt("mine5678-2", week); store.refuse("111")
        http.on("PUT", "/card/111", 200, """{"cardName":"Kids' card"}""")
        http.on("DELETE", "/card/111", 200, """{"card_ids":["111"]}""")
        api.renameCard("111", " Kids' card ")
        assertEquals("${LibbyApi.SENTRY}/card/111?card_name=Kids%27+card", http.sent[0].url)
        api.removeCard("111")
        assertEquals(listOf("PUT /card/111", "DELETE /card/111"), http.paths())
        assertFalse("a card taken off no longer needs signing in", "111" in store.refused)
    }

    /** What a library's page sends back is only ever sent on to Libby's /auth/, whatever address it came with. */
    @Test fun aLibrarySignInGoesOnlyToLibbysAuth() {
        assertEquals("/auth/link/443/finish?t=1", LibbyApi.continuationPath("https://sentry.libbyapp.com/auth/link/443/finish?t=1"))
        assertEquals("/auth/link/443/finish", LibbyApi.continuationPath("/auth/link/443/finish"))
        assertEquals("/auth/link/443", LibbyApi.continuationPath("auth/link/443"))
        assertNull("another host", LibbyApi.continuationPath("https://example.com/auth/link/443"))
        assertNull("not a sign-in", LibbyApi.continuationPath("/card/111/loan/77"))
        assertNull(LibbyApi.continuationPath("/auth/../card/111"))
        assertTrue(LibbyApi.isSignInReturn(LibbyApi.SIGN_IN_RETURN + "?captcha=x")); assertFalse(LibbyApi.isSignInReturn(LibbyApi.SIGN_IN_RETURN + "x"))
        store.identity = jwt("mine5678-2", week)
        http.on("POST", "/auth/link/110621/complete", 200, """{"cards":[{"cardId":"555"}]}""")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("mine5678-3", week)}"}""")
        http.on("GET", "/chip/sync", 200, shelfJson)
        api.completeExternal(api.beginSignIn(), "https://sentry.libbyapp.com/auth/link/110621/complete?x=1")
        assertEquals("${LibbyApi.SENTRY}/auth/link/110621/complete?x=1", http.sent[0].url)
    }

    /**
     * A renewal of the old account's identity, still out when a new link lands (Import from another device, over a link),
     * is not written back over the new one; with nothing else kept meanwhile, a renewal is kept as ever.
     */
    @Test fun aRenewalNeverWritesAnOldAccountOverANewLink() {
        val old = jwt("mine5678-1", clock / 1000 + 86_400)          // a day left: refreshIfOld renews it
        val renewed = jwt("mine5678-2", week); val other = jwt("anon1234-1", week)
        store.identity = old
        http.on("POST", "/chip?", 200, """{"identity":"$renewed"}""")
        val gate = http.hold("POST", "/chip?")
        val t = Thread { api.refreshIfOld() }.apply { start() }
        val until = System.currentTimeMillis() + 5_000
        while (http.sent.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(5)
        store.identity = other                                      // the new link lands while the renewal is out
        gate.countDown(); t.join(5_000)
        assertEquals("the new link stands", other, store.identity)
        // nothing kept meanwhile: the renewal is kept
        store.identity = old
        http.on("POST", "/chip?", 200, """{"identity":"$renewed"}""")
        api.refreshIfOld()
        assertEquals(renewed, store.identity)
        assertFalse(store.swapIdentity(old, other)); assertTrue(store.swapIdentity(renewed, other)); assertEquals(other, store.identity)
    }

    /**
     * The daily background look (LibbyKeepLinked, the owner 2026-10-17: "libby signs out every 7 days"): a link with three days
     * left is renewed there for a fresh week, one with five left is not touched (no request), and the sync's own two-day
     * rule still leaves three days alone.
     */
    @Test fun theDailyLookRenewsALinkWithUnderFourDaysLeft() {
        val three = jwt("mine5678-1", clock / 1000 + 3 * 86_400); val five = jwt("mine5678-1", clock / 1000 + 5 * 86_400)
        val renewed = jwt("mine5678-2", week)
        store.identity = five
        api.refreshIfOld(LibbyKeepLinked.WITHIN_MS)
        assertEquals("five days left: nothing asked", 0, http.sent.size); assertEquals(five, store.identity)
        store.identity = three
        api.refreshIfOld()
        assertEquals("the sync's rule: three days left are left alone", three, store.identity)
        http.on("POST", "/chip?", 200, """{"identity":"$renewed"}""")
        api.refreshIfOld(LibbyKeepLinked.WITHIN_MS)
        assertEquals("the daily look: renewed for a fresh week", renewed, store.identity)
    }

    @Test fun aCardsLineShowsOnlyTheLastFourDigits() {
        val c = card
        assertNull(LibbyText.cardLine(c.copy(cardName = c.libraryName)))
        assertEquals("Card ending 4821", LibbyText.cardLine(c.copy(cardName = c.libraryName, username = "20000000004821")))
        assertEquals("\"Kids' card\"  ·  Card ending 4821", LibbyText.cardLine(c.copy(cardName = "Kids' card", username = "2000 0000 004821")))
        assertEquals("Signed in as reader42", LibbyText.cardLine(c.copy(cardName = "", username = "reader42")))
        assertEquals("Libby's own name for a card, its number, is left out", "Card ending 4567", LibbyText.cardLine(c.copy(cardName = "1234567", username = "21234567")))
        val two = listOf(c.copy(id = "1", libraryKey = "lapl"), c.copy(id = "2", libraryKey = "poudre"))
        assertEquals("2 libraries, 1 to sign in again", LibbyText.librariesLine(two, 1))
        assertEquals("1 library", LibbyText.librariesLine(listOf(c), 0))
        assertEquals("two cards at one library are one library", "1 library, 2 cards", LibbyText.librariesLine(listOf(c.copy(id = "1"), c.copy(id = "2")), 0))
        assertEquals("Add a library", LibbyText.librariesLine(emptyList(), 0))
    }

    // ------------------------------------------------------------------ linking

    @Test fun linkingShowsACodeThenCollectsTheAccount() {
        val anon = jwt("anon1234-1", week); val mine = jwt("mine5678-2", week)
        http.on("POST", "/chip", 200, """{"identity":"$anon"}""")
        http.on("GET", "/chip/clone/code", 200, """{"code":"12345678"}""")
        val c = api.startLink()
        assertEquals("1234 5678", c.shown)
        assertEquals(clock + LibbyApi.CODE_LIFE_MS, c.expiresAt)
        assertEquals("the anonymous identity is not kept as the account's", "", store.identity)
        assertFalse("the first identity is asked for without a token", http.sent[0].headers.containsKey("Authorization"))
        assertEquals("with the check value for no token", "bh", http.sent[0].headers["Accept-Language"])
        assertEquals("dressed as Libby's web app", "cors", http.sent[0].headers["Sec-Fetch-Mode"])
        assertEquals("Bearer $anon", http.sent[1].headers["Authorization"])
        assertTrue(http.sent[1].url.contains("role=pointer"))

        // not typed in yet
        http.on("GET", "/chip/clone/code", 200, """{"result":"pending"}""")
        assertTrue(api.checkLink(c) is LibbyApi.LinkState.Waiting)

        // typed in: clone, a fresh identity for the account, then the shelf
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"b-1"}""")
        http.on("POST", "/chip/clone", 200, "{}")
        http.on("POST", "/chip", 200, """{"identity":"$mine"}""")
        http.on("GET", "/chip/sync", 200, shelfJson)
        val s = api.checkLink(c)
        assertTrue(s is LibbyApi.LinkState.Linked)
        assertEquals(mine, store.identity)
        assertEquals("b-1", JSONObject(http.sent.first { it.url.endsWith("/chip/clone") }.json!!).getString("blessing"))
        val remint = http.sent.last { it.method == "POST" && it.url.contains("/chip?") }
        assertTrue("the renewal names the chip: ${remint.url}", remint.url.contains("v=anon1234"))
        assertEquals("the renewal carries the check value of the token it renews", LibbyApi.checkValue(anon), remint.headers["Accept-Language"])
        assertEquals("Bearer $anon", remint.headers["Authorization"])
        assertEquals(1, store.shelf().cards.size)
    }

    /** What went wrong on the device on 2026-09-23: the clone answered "missing_chip", and linking stopped there. */
    @Test fun aCloneAnsweredWithALostChipIsRenewedAndTriedAgain() {
        val anon = jwt("anon1234-1", week); val fresh = jwt("anon1234-1", week + 5); val mine = jwt("anon1234-1", week + 9)
        val c = LibbyApi.LinkCode("12345678", anon, clock + 60_000L)
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"b-1"}""")
        http.on("POST", "/chip/clone", 403, """{"result":"missing_chip"}""")
        http.on("POST", "/chip?", 200, """{"identity":"$fresh"}""")
        http.on("POST", "/chip/clone", 200, "{}")
        http.on("POST", "/chip?", 200, """{"identity":"$mine"}""")
        http.on("GET", "/chip/sync", 200, shelfJson)
        assertTrue(api.checkLink(c) is LibbyApi.LinkState.Linked)
        assertEquals(listOf("GET /chip/clone/code", "POST /chip/clone", "POST /chip", "POST /chip/clone", "POST /chip", "GET /chip/sync"), http.paths())
        assertEquals("the renewal is made with the old token and its check value", LibbyApi.checkValue(anon), http.sent[2].headers["Accept-Language"])
        assertEquals("the clone is tried again with the renewed token", "Bearer $fresh", http.sent[3].headers["Authorization"])
        assertEquals("then a fresh one for the account", "Bearer $fresh", http.sent[4].headers["Authorization"])
        assertEquals(mine, store.identity)
    }

    @Test fun aRefusedLinkSaysSoRatherThanPointingToSettings() {
        val c = LibbyApi.LinkCode("12345678", jwt("anon1234-1", week), clock + 60_000L)
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"b-1"}""")
        http.on("POST", "/chip/clone", 403, """{"result":"missing_chip"}""")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon1234-1", week + 5)}"}""")
        http.on("POST", "/chip/clone", 403, """{"result":"missing_chip"}""")
        try { api.checkLink(c); fail() } catch (e: LibbyApi.LibbyError) { assertEquals(LibbyApi.LINK_REFUSED, e.message) }
        assertEquals("nothing kept", "", store.identity)
    }

    @Test fun aLinkWithNoLibraryCardIsNotKept() {
        val c = LibbyApi.LinkCode("12345678", jwt("anon1234-1", week), clock + 60_000L)
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"b-1"}""")
        http.on("POST", "/chip/clone", 200, "{}")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon1234-1", week + 9)}"}""")
        http.on("GET", "/chip/sync", 200, """{"result":"synchronized","cards":[],"loans":[],"holds":[]}""")
        try { api.checkLink(c); fail() } catch (e: LibbyApi.LibbyError) { assertEquals(LibbyApi.NO_CARDS, e.message) }
        assertEquals("", store.identity)
        assertFalse(store.linked)
    }

    @Test fun aCodeCheckedAfterItsMinuteStillLinksIfLibbyHadIt() {
        val c = LibbyApi.LinkCode("12345678", jwt("anon1234-1", week), clock + 60_000L)
        clock += 90_000L
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"b-1"}""")
        http.on("POST", "/chip/clone", 200, "{}")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon1234-1", week + 9)}"}""")
        http.on("GET", "/chip/sync", 200, shelfJson)
        assertTrue(api.checkLink(c) is LibbyApi.LinkState.Linked)
    }

    @Test fun aCodeLibbyNeverHadRunsOutAfterItsMinute() {
        val c = LibbyApi.LinkCode("12345678", jwt("anon1234-1", week), clock + 60_000L)
        http.on("GET", "/chip/clone/code", 200, """{"result":"retained","code":"12345678"}""")
        assertTrue("inside the minute: still waiting", api.checkLink(c) is LibbyApi.LinkState.Waiting)
        clock += 61_000L
        http.on("GET", "/chip/clone/code", 200, """{"result":"retained","code":"12345678"}""")
        assertTrue(api.checkLink(c) is LibbyApi.LinkState.Expired)
        http.on("GET", "/chip/clone/code", 404, """{"result":"not_found"}""")
        assertTrue("a refusal once the minute is up reads as run out", api.checkLink(c) is LibbyApi.LinkState.Expired)
    }

    @Test fun aLoanOpensInLibbysOwnReaderWithItsSignedPass() {
        store.identity = jwt("abcd-1", week)
        http.on("GET", "/open/book/card/111/title/9001", 200,
            """{"urls":{"web":"https://dewey-abc123.read.libbyapp.com/"},"message":"m=signed%2Fpass&x=1","expires":"2099-10-07T16:00:00Z","bankscope":{}}""")
        val pass = api.openLoan("111", "9001", "ebook")
        assertEquals("https://dewey-abc123.read.libbyapp.com/?m=signed%2Fpass&x=1", pass.url)
        assertTrue(pass.expires > clock)
        assertEquals("Bearer ${store.identity}", http.sent.single().headers["Authorization"])
    }

    @Test fun onlyLibbysOwnHostsAreOpened() {
        store.identity = jwt("abcd-1", week)
        for (web in listOf("http://dewey-abc.read.libbyapp.com/", "https://evil.example.com/", "https://libbyapp.com.evil.com/", "")) {
            http.on("GET", "/open/book/", 200, JSONObject().put("urls", JSONObject().put("web", web)).put("message", "m=1").toString())
            try { api.openLoan("111", "9001"); fail(web) } catch (e: LibbyApi.LibbyError) { assertTrue(e.message!!.contains("did not open")) }
        }
        assertTrue(LibbyApi.isLibbyHost("https://libbyapp.com/shelf"))
        assertEquals("book", LibbyApi.openKind("ebook")); assertEquals("audiobook", LibbyApi.openKind("audiobook"))
    }

    @Test fun aProtectedEbookReadsHereUnlessItWentToAnotherFormat() {
        fun info(vararg f: Pair<String, Boolean>, locked: Boolean = false, kind: String = "ebook") =
            TitleInfo("1", "T", "", "", kind, f.map { Format(it.first, "", lockedIn = it.second) }, locked)
        assertTrue("Libby's web reader is offered", info("ebook-kindle" to false, "ebook-overdrive" to false, "ebook-epub-adobe" to false).readable)
        assertFalse("sent to Kindle: it stays there", info("ebook-kindle" to true, "ebook-overdrive" to false).readable)
        assertTrue("locked to Libby's reader is still Libby's reader", info("ebook-overdrive" to true).readable)
        assertFalse("no web reader format", info("ebook-epub-adobe" to false).readable)
        assertFalse("an audiobook", info("ebook-overdrive" to false, kind = "audiobook").readable)
        assertFalse("locked, format unknown", info("ebook-overdrive" to false, locked = true).readable)
    }

    @Test fun theReadingScreensTypographyInThePagesPixels() {
        val t = com.bookedos.reader.data.Typography(fontSize = 11f, font = "serif", lineHeight = 1.35f, marginH = 34f, marginV = 30f, align = "justify")
        val o = JSONObject(com.bookedos.reader.plugin.libby.LibbyReadActivity.skinOptions(t, 2.125f, 340))
        // 11 pt on this 340 ppi panel is 51.9 pixels, 24.4 of the page's CSS pixels at density 2.125
        assertEquals(24.44, o.getDouble("fontPx"), 0.01)
        assertEquals("\"Noto Serif\", serif", o.getString("font"))
        assertEquals(75, o.getJSONObject("margins").getInt("x"))
        assertEquals(66, o.getJSONObject("margins").getInt("t"))
        assertEquals("justify", o.getString("align"))
        assertEquals("the book's own font when none is chosen", "", JSONObject(com.bookedos.reader.plugin.libby.LibbyReadActivity.skinOptions(t.copy(font = ""), 2.125f, 340)).getString("font"))
        // the person's typography goes to Libby's page as it is: no caps, the mono face kept (2026-09-29 evening: caps
        // put in that afternoon silently ignored sizes above 10 pt and spacing above 1.4, and swapped Mono for Sans)
        val wide = JSONObject(com.bookedos.reader.plugin.libby.LibbyReadActivity.skinOptions(t.copy(font = "monospace", lineHeight = 1.9f, paragraphSpacing = 0.6f, fontSize = 14f), 2.125f, 340))
        assertEquals(1.9, wide.getDouble("lineHeight"), 0.001)
        assertEquals("\"Droid Sans Mono\", monospace", wide.getString("font"))
        assertEquals(0.6, wide.getDouble("paragraphSpacing"), 0.001)
        assertEquals(31.11, wide.getDouble("fontPx"), 0.01)
        assertEquals(20.0, JSONObject(com.bookedos.reader.plugin.libby.LibbyReadActivity.skinOptions(t.copy(fontSize = 9f), 2.125f, 340)).getDouble("fontPx"), 0.01)
        // the palette goes with the options: dark pages are the page's own colours flipped by the skin, not a colour
        // filter over the web view (2026-09-30: the filter made the web engine leave spreads undrawn, the black page)
        assertFalse(o.getBoolean("dark"))
        assertTrue(JSONObject(com.bookedos.reader.plugin.libby.LibbyReadActivity.skinOptions(t, 2.125f, 340, dark = true)).getBoolean("dark"))
    }

    @Test fun theCheckValue() {
        assertEquals("before a token: from the fixed word", "bh", LibbyApi.checkValue(null))
        assertEquals("bh", LibbyApi.checkValue(""))
        assertEquals("lowercase letters only, read backwards, fifth and sixth", "dc", LibbyApi.checkValue("aB1b.c-d_E9e.fgh"))
        assertEquals("short tokens give what there is", "", LibbyApi.checkValue("abc"))
    }

    @Test fun theLogNamesStepsButNeverTokensOrCodes() {
        val lines = mutableListOf<String>()
        val logged = LibbyApi(http, store, { lines += it }) { clock }
        val c = LibbyApi.LinkCode("12345678", jwt("anon1234-1", week), clock + 60_000L)
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"secret-blessing"}""")
        http.on("POST", "/chip/clone", 403, """{"result":"missing_chip"}""")
        http.on("POST", "/chip?", 500, "")
        try { logged.checkLink(c); fail() } catch (_: LibbyApi.LibbyError) {}
        assertEquals(listOf("GET /chip/clone/code 200 fulfilled", "POST /chip/clone 403 missing_chip", "POST /chip 500"), lines)
        assertTrue(lines.none { "12345678" in it || "secret" in it || "anon1234" in it })
    }

    // ------------------------------------------------------------------ the identity

    @Test fun aLostChipIsRenewedOnceAndTheCallTriedAgain() {
        store.identity = jwt("abcd-1", week)
        http.on("GET", "/chip/sync", 403, """{"result":"missing_chip"}""")
        http.on("POST", "/chip", 200, """{"identity":"${jwt("abcd-2", week)}"}""")
        http.on("GET", "/chip/sync", 200, shelfJson)
        api.sync()
        assertEquals(listOf("GET /chip/sync", "POST /chip", "GET /chip/sync"), http.paths())
    }

    @Test fun aSecondLossSaysToLinkAgain() {
        store.identity = jwt("abcd-1", week)
        http.on("GET", "/chip/sync", 403, """{"result":"missing_chip"}""")
        http.on("POST", "/chip", 200, """{"identity":"${jwt("abcd-2", week)}"}""")
        http.on("GET", "/chip/sync", 403, """{"result":"missing_chip"}""")
        try { api.sync(); fail() } catch (e: LibbyApi.LibbyError) { assertEquals(LibbyApi.NOT_LINKED, e.message) }
    }

    @Test fun anIdentityNearItsEndIsRenewedFirst() {
        store.identity = jwt("abcd-1", clock / 1000 + 86_400L)            // a day left
        http.on("POST", "/chip", 200, """{"identity":"${jwt("abcd-3", week)}"}""")
        http.on("GET", "/chip/sync", 200, shelfJson)
        api.sync()
        assertEquals(listOf("POST /chip", "GET /chip/sync"), http.paths())
        http.sent.clear()
        store.identity = jwt("abcd-3", week)                               // a week left
        http.on("GET", "/chip/sync", 200, shelfJson)
        api.sync()
        assertEquals(listOf("GET /chip/sync"), http.paths())
    }

    @Test fun beingToldToSlowDownStopsWithASentence() {
        store.identity = jwt("abcd-1", week)
        http.on("GET", "/chip/sync", 403, """{"result":"whoa"}""")
        try { api.sync(); fail() } catch (e: LibbyApi.LibbyError) { assertTrue(e.message!!.contains("slow down")); assertEquals(1, http.sent.size) }
    }

    @Test fun notLinkedAsksNothing() {
        try { api.sync(); fail() } catch (e: LibbyApi.LibbyError) { assertEquals(LibbyApi.NOT_LINKED, e.message) }
        assertTrue(http.sent.isEmpty())
    }

    // ------------------------------------------------------------------ the catalog, holds and loans

    @Test fun searchAsksTheCardsLibrary() {
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":0,"items":[]}""")
        val narrowed = SearchFilters(availableOnly = true, sort = "newlyadded")
        val p = api.search(card, "jane austen", 2, narrowed)
        val u = http.sent.single().url
        assertTrue(u, u.startsWith("${LibbyApi.THUNDER}/libraries/lapl/media?query=jane+austen"))
        assertTrue(u, u.contains("page=2") && u.contains("mediaTypes=ebook") && u.contains("x-client-id=dewey"))
        assertFalse("every ebook alike, no format filter (2026-09-24): $u", u.contains("format="))
        assertTrue("only titles on the shelf now: $u", u.contains("showOnlyAvailable=true"))
        assertTrue("Libby's word for the order: $u", u.contains("sortBy=newlyadded"))
        assertEquals("the page keeps the filters it was asked with", narrowed, p.filters)
        assertFalse("the catalog needs no account", http.sent.single().headers.containsKey("Authorization"))
        // no filters: nothing narrowed, the best match first
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":0,"items":[]}""")
        api.search(card, "emma")
        val plain = http.sent.last().url
        assertFalse(plain, plain.contains("format=") || plain.contains("showOnlyAvailable"))
        assertTrue(plain, plain.contains("sortBy=relevance"))
        for (sort in listOf("relevance", "newlyadded", "mostpopular")) {
            http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":0,"items":[]}""")
            api.search(card, "emma", 1, SearchFilters(sort = sort))
            assertTrue(http.sent.last().url.contains("sortBy=$sort"))
        }
    }

    @Test fun theFiltersAreKeptAndTheSortGoesRound() {
        assertEquals("nothing narrowed until chosen", SearchFilters(), store.filters)
        store.filters = SearchFilters(availableOnly = true, sort = "mostpopular")
        assertEquals(SearchFilters(true, "mostpopular"), store.filters)
        assertEquals("newlyadded", SearchFilters().nextSort().sort); assertEquals("mostpopular", SearchFilters(sort = "newlyadded").nextSort().sort)
        assertEquals("relevance", SearchFilters(sort = "mostpopular").nextSort().sort)
        assertEquals("an order this reader does not offer", "newlyadded", SearchFilters(sort = "title").nextSort().sort)
        assertEquals("Newly added", LibbyText.sortName("newlyadded")); assertEquals("Most popular", LibbyText.sortName("mostpopular")); assertEquals("Relevance", LibbyText.sortName("relevance"))
    }

    // ------------------------------------------------------------------ live availability (S1)

    @Test fun theCatalogsLiveAnswerInAnyOrder() {
        http.on("POST", "/libraries/lapl/media/availability", 200, """{"items":[
          {"id":"8","isAvailable":false,"availableCopies":0,"ownedCopies":2,"luckyDayAvailableCopies":1,"holdsCount":6,"estimatedWaitDays":21,"isHoldable":true},
          {"id":"7","isAvailable":true,"availableCopies":1,"ownedCopies":3,"holdsCount":0,"estimatedWaitDays":4}]}""")
        val a = api.availability("lapl", listOf("7", "8"))
        val r = http.sent.single()
        assertEquals("POST", r.method)
        assertTrue(r.url, r.url.startsWith("${LibbyApi.THUNDER}/libraries/lapl/media/availability") && r.url.contains("x-client-id=dewey"))
        assertEquals("the ids asked about", listOf("7", "8"), JSONObject(r.json!!).getJSONArray("ids").let { ids -> (0 until ids.length()).map { ids.getString(it) } })
        assertFalse("the catalog needs no account", r.headers.containsKey("Authorization"))
        assertEquals("matched on id, not on order", true, a["7"]!!.isAvailable); assertEquals(3, a["7"]!!.ownedCopies)
        val b = a["8"]!!
        assertEquals(1, b.luckyDayCopies); assertEquals(6, b.holdsCount); assertEquals(21, b.waitDays); assertTrue(b.isHoldable)
        assertFalse("a missing isHoldable is no hold", a["7"]!!.isHoldable)
        // out of order, with an id nobody asked about and an entry without an id
        http.on("POST", "/libraries/lapl/media/availability", 200, """{"items":[{"id":9,"isAvailable":true},{"isAvailable":true},{"id":"7","isAvailable":false,"holdsCount":2}]}""")
        val c = api.availability("lapl", listOf("7", "9"))
        assertEquals(setOf("7", "9"), c.keys); assertFalse(c["7"]!!.isAvailable); assertEquals(2, c["7"]!!.holdsCount); assertTrue("a number id is read as text", c["9"]!!.isAvailable)
        // only the shape seen live is read: a bare list is no answer, not a crash
        http.on("POST", "/libraries/lapl/media/availability", 200, """[{"id":"7","isAvailable":true}]""")
        assertTrue(api.availability("lapl", listOf("7")).isEmpty())
        assertTrue("an entry is filed under its own id only", LibbyJson.availability("""{"items":[{"reserveId":"r-7","isAvailable":true}]}""").isEmpty())
    }

    @Test fun manyTitlesAreAskedAHundredAtATime() {
        val ids = (1..150).map { it.toString() }
        http.on("POST", "/libraries/lapl/media/availability", 200, """{"items":[{"id":"1","isAvailable":true}]}""")
        http.on("POST", "/libraries/lapl/media/availability", 200, """{"items":[{"id":"150","isAvailable":true}]}""")
        val a = api.availability("lapl", ids + listOf("1", "2"))
        assertEquals("one call after another", listOf("POST /libraries/lapl/media/availability", "POST /libraries/lapl/media/availability"), http.paths())
        assertEquals(100, JSONObject(http.sent[0].json!!).getJSONArray("ids").length())
        assertEquals("the rest, with no id twice", 50, JSONObject(http.sent[1].json!!).getJSONArray("ids").length())
        assertEquals(setOf("1", "150"), a.keys)
        http.sent.clear()
        assertTrue("nothing to ask", api.availability("lapl", emptyList()).isEmpty()); assertTrue(http.sent.isEmpty())
    }

    @Test fun aRefusedAvailabilityCallIsAFailureNotAnAnswer() {
        http.on("POST", "/libraries/lapl/media/availability", 400, """{"message":"The request is invalid.","errorCode":"BadRequest"}""")
        try { api.availability("lapl", listOf("7")); fail() } catch (e: LibbyApi.LibbyError) { assertEquals(400, e.code) }
    }

    // ------------------------------------------------------------------ the whole record (S2)

    /** A search item as Libby sends it (the fields seen live on 2026-09-23), and one with nearly nothing in it. */
    @Test fun aTitleRecordIsReadWhole() {
        val o = JSONObject("""{"id":"5283981","reserveId":"4da2ca87-0db1-4d4d-b4e6-bc4ebe6106a8","title":"Bridgerton Collection, Volume 1",
          "subtitle":"The Duke and I / The Viscount Who Loved Me","firstCreatorName":"Julia Quinn","type":{"id":"ebook","name":"eBook"},
          "series":"Bridgertons","detailedSeries":{"seriesId":2183975,"seriesName":"Bridgertons","readingOrder":"1-3","rank":22},
          "publishDate":"2020-05-26T00:00:00Z","publishDateText":"05/26/2020","estimatedReleaseDate":"2020-05-26T04:00:00Z","isPreReleaseTitle":false,
          "isOwned":true,"starRating":4.0,"starRatingCount":1849,"publisher":{"id":"248002","name":"Avon"},"publisherAccount":{"id":"436","name":"HarperCollins Publishers Inc."},
          "languages":[{"id":"en","name":"English"}],"subjects":[{"id":"26","name":"Fiction"},{"id":"77","name":"Romance"}],
          "description":"<p><strong>An enchanting collection</strong> of the first three novels&#8212;in one.</p>",
          "formats":[{"id":"ebook-kindle","isbn":null,"identifiers":[{"type":"ASIN","value":"B084VPP41Z"}]},
                     {"id":"ebook-epub-adobe","isbn":"9780063045118","identifiers":[{"type":"ISBN","value":"9780063045118"}],"fileSize":2878977}]}""")
        val t = LibbyJson.info(o)
        assertEquals("5283981", t.id); assertEquals("The Duke and I / The Viscount Who Loved Me", t.subtitle)
        assertEquals("Bridgertons", t.series); assertEquals("1-3", t.seriesOrder); assertEquals("2020", t.year)
        assertEquals(4.0, t.stars, 0.001); assertEquals(1849, t.starCount)
        assertEquals(listOf("Fiction", "Romance"), t.subjects); assertEquals(listOf("English"), t.languages)
        assertEquals("the publisher before its account", "Avon", t.publisher); assertEquals("9780063045118", t.isbn)
        assertEquals(true, t.owned); assertFalse(t.preRelease); assertEquals("2020-05-26", t.releaseDate)
        assertTrue(t.description, t.description.startsWith("An enchanting collection of the first three novels"))
        assertEquals("Books 1-3 of Bridgertons, 2020", LibbyText.about(t))
        assertEquals("4.0 stars from 1,849 ratings", LibbyText.stars(t))

        // nearly nothing: every field has its default, and nothing breaks
        val bare = LibbyJson.info(JSONObject("""{"reserveId":"abc-1","title":"Emma","detailedSeries":{},"starRating":null,"subjects":[{"id":"1"}],
            "publisherAccount":{"name":"Penguin"},"formats":[{"id":"ebook-epub-open","identifiers":[{"type":"ISBN","value":"9780141439587"}]}]}"""))
        assertEquals("the reserve id when there is no id", "abc-1", bare.id)
        assertEquals("", bare.series); assertEquals("", bare.seriesOrder); assertEquals("", bare.year); assertEquals(0.0, bare.stars, 0.0)
        assertTrue("a subject with no name is left out", bare.subjects.isEmpty()); assertEquals("the account when there is no publisher", "Penguin", bare.publisher)
        assertEquals("from the identifiers", "9780141439587", bare.isbn); assertNull("not said", bare.owned); assertEquals("", bare.description)
        assertNull("nothing to say", LibbyText.about(bare)); assertNull(LibbyText.stars(bare))
        // the ISBN of the DRM-free format comes first, and a date as Libby writes it gives the year
        val two = LibbyJson.info(JSONObject("""{"id":"1","publishDateText":"03/31/2019","publishDate":"2020-01-01T00:00:00Z","series":"Poldark",
            "formats":[{"id":"ebook-epub-adobe","isbn":"111"},{"id":"ebook-epub-open","isbn":"222"}]}"""))
        assertEquals("222", two.isbn); assertEquals("2019", two.year); assertEquals("Poldark, 2019", LibbyText.about(two))
    }

    @Test fun aLoanIsFilledFromItsRecordButKeepsItsOwnFormats() {
        val loan = TitleInfo("7", "Emma", "Jane Austen", "", "ebook", listOf(Format("ebook-kindle", "", lockedIn = true)), formatLocked = true, year = "1815")
        val record = LibbyJson.info(JSONObject("""{"id":"7","title":"Emma (Penguin Classics)","firstCreatorName":"Austen, Jane","type":{"id":"ebook"},
            "publishDateText":"01/01/2003","description":"<p>Handsome, clever and rich.</p>","formats":[{"id":"ebook-epub-open"}]}"""))
        val filled = loan.fill(record)
        assertEquals("the loan's own title and year stay", "Emma", filled.title); assertEquals("1815", filled.year)
        assertEquals("Handsome, clever and rich.", filled.description)
        assertEquals("the loan's formats and lock stay", listOf("ebook-kindle"), filled.formats.map { it.id }); assertTrue(filled.formatLocked)
        assertNull("so it still does not download", filled.downloadFormat)
    }

    @Test fun descriptionsLoseTheirHtml() {
        assertEquals("Now a hit series\n\nA best book of the year\n\"Jane fans rejoice!\" Helen Simonson, author of The Summer Before",
            LibbyJson.plain("<p><b>Now a hit series</b></p><p><b>A best book of the year</b><br><b>&#34;Jane fans rejoice!&quot; </b><b>Helen Simonson, </b>author of <i>The Summer Before</i></p>"))
        assertEquals("line breaks and spaces", "One\nTwo three", LibbyJson.plain("One<br/>  Two&nbsp;&nbsp;three  "))
        assertEquals("references read once", "Tom & Jerry <3 &lt; caf\u00E9 \u2019s", LibbyJson.plain("Tom &amp; Jerry &lt;3 &amp;lt; caf&eacute; &#x2019;s"))
        assertEquals("an unknown name is left as written", "a &zork; b", LibbyJson.plain("a &zork; b"))
        assertEquals("many breaks are one blank line", "A\n\nB", LibbyJson.plain("<div>A</div><br><br><br><p>B</p>"))
        assertEquals("", LibbyJson.plain("")); assertEquals("", LibbyJson.plain("<p> </p>"))
        assertEquals("the record's description is read plain", "Bold and brave.", LibbyJson.info(JSONObject("""{"id":"1","description":"<b>Bold</b> and <i>brave</i>."}""")).description)
    }

    // ------------------------------------------------------------------ row words and holds (S4)

    @Test fun rowsSayTheSeriesTheLineAndWhenATitleComes() {
        fun t(series: String = "", order: String = "", year: String = "") = TitleInfo("1", "T", "", "", "ebook", emptyList(), series = series, seriesOrder = order, year = year)
        assertEquals("Book 2 of Bridgerton, 2015", LibbyText.about(t("Bridgerton", "2", "2015")))
        assertEquals("Book 2 of Bridgerton", LibbyText.about(t("Bridgerton", "2")))
        assertEquals("2015", LibbyText.about(t(year = "2015")))
        assertEquals("6 waiting on 2 copies", LibbyText.waiting(6, 2)); assertEquals("1 waiting on 1 copy", LibbyText.waiting(1, 1))
        assertEquals("6 waiting", LibbyText.waiting(6, 0)); assertNull(LibbyText.waiting(0, 3))
        assertEquals("+2 Lucky Day", LibbyText.lucky(2)); assertNull(LibbyText.lucky(0))
        val today = LocalDate.parse("2026-09-23")
        assertEquals("Coming Nov 4", LibbyText.coming("2026-11-04", today)); assertEquals("Coming Jan 12, 2027", LibbyText.coming("2027-01-12", today))
        assertEquals("unknown", "Coming soon", LibbyText.coming("", today)); assertEquals("past", "Coming soon", LibbyText.coming("2026-09-01", today))
        assertEquals("Book 1 of X", LibbyText.clip("Book 1 of X", 20)); assertEquals("A long...", LibbyText.clip("A long, winding description", 9))
    }

    @Test fun aHitWithNoWordOnHoldsTakesNone() {
        val p = LibbyJson.searchPage("""{"items":[{"id":"7","isAvailable":false,"ownedCopies":2},{"id":"8","isHoldable":true,"ownedCopies":0,"isPreReleaseTitle":true,"estimatedReleaseDate":"2026-11-04T04:00:00Z"}]}""", 1, 24)
        assertFalse("a missing isHoldable means no hold", p.hits[0].isHoldable)
        assertTrue(p.hits[1].isHoldable); assertTrue(p.hits[1].info.preRelease); assertEquals("2026-11-04", p.hits[1].info.releaseDate)
    }

    // ------------------------------------------------------------------ paging (S5)

    @Test fun pagesFollowLibbysNextLink() {
        fun page(links: String, items: String = """{"id":"1"}""", total: Int = 542) = LibbyJson.searchPage("""{"totalItems":$total,"items":[$items]$links}""", 1, 24)
        assertTrue("a next link: more", page(""","links":{"self":{"page":1},"next":{"page":2,"pageText":"2"}}""").hasMore)
        assertFalse("links without next: the last page, whatever the count says", page(""","links":{"self":{"page":181},"previous":{"page":180}}""").hasMore)
        assertFalse("a next of null", page(""","links":{"next":null}""").hasMore)
        assertTrue("no links at all: the count decides", page("").hasMore)
        assertFalse(page("", total = 1).hasMore)
        assertFalse("an empty page ends it, next link or not", page(""","links":{"next":{"page":3}}""", items = "").hasMore)
    }

    @Test fun placingAndCancellingAHold() {
        store.identity = jwt("abcd-1", week)
        http.on("POST", "/card/111/hold/9002", 200, "{}")
        api.placeHold(card, "9002")
        val body = JSONObject(http.sent.single().json!!)
        assertEquals(0, body.getInt("days_to_suspend")); assertFalse("no email address, as Libby's web app sends it", body.has("email_address"))
        assertEquals("Bearer ${store.identity}", http.sent.single().headers["Authorization"])
        http.on("DELETE", "/card/111/hold/9002", 200, "{}")
        api.cancelHold("111", "9002")
        assertEquals("DELETE /card/111/hold/9002", http.paths().last())
    }

    @Test fun borrowingForTheCardsPeriod() {
        store.identity = jwt("abcd-1", week)
        val info = TitleInfo("7", "Emma", "Jane Austen", "", "ebook", listOf(Format("ebook-epub-open", "")))
        http.on("GET", "/card/111/loan/7/periods", 200, "{}")
        val period = api.loanPeriod(card, "7", "ebook")
        assertEquals("Libby names none for the title: the card's preference", Period(14, "days"), period)
        http.on("POST", "/card/111/loan/7", 200, "{}")
        api.borrow(card, info, luckyDay = false, period = period)
        val b = JSONObject(http.sent.last().json!!)
        assertEquals(14, b.getInt("period")); assertEquals("days", b.getString("units")); assertEquals("ebook", b.getString("title_format"))
        assertEquals("lucky_day is sent even when not used, as 0", 0, b.getInt("lucky_day"))
        http.on("POST", "/card/111/loan/7", 200, "{}")
        api.borrow(card, info, luckyDay = true, period = period)
        assertEquals(1, JSONObject(http.sent.last().json!!).getInt("lucky_day"))
    }

    @Test fun thePreferenceAndItsUnitAreSent() {
        store.identity = jwt("abcd-1", week)
        val info = TitleInfo("7", "Emma", "Jane Austen", "", "ebook", emptyList())
        http.on("GET", "/card/111/loan/7/periods", 200, """{"options":[[7,"days"],[14,"days"],[21,"days"]],"preference":[3,"weeks"]}""")
        val p = api.loanPeriod(card, "7", "ebook")
        assertEquals("the title's own preference, over the card's 14 days", Period(3, "weeks"), p)
        assertEquals("GET /card/111/loan/7/periods", http.paths().single())
        assertEquals("Bearer ${store.identity}", http.sent.single().headers["Authorization"])
        http.on("POST", "/card/111/loan/7", 200, "{}")
        api.borrow(card, info, false, p)
        val b = JSONObject(http.sent.last().json!!)
        assertEquals(3, b.getInt("period")); assertEquals("weeks", b.getString("units"))
        // no preference: the last option
        http.on("GET", "/card/111/loan/7/periods", 200, """{"options":[[7,"days"],[14,"days"],[21,"days"]]}""")
        assertEquals(Period(21, "days"), api.periods("111", "7").preferred)
        assertEquals("in words", "3 weeks", LibbyText.period(Period(3, "weeks"))); assertEquals("1 day", LibbyText.period(Period(1, "days")))
    }

    @Test fun theCardsPreferenceKeepsItsUnit() {
        store.identity = jwt("abcd-1", week)
        val weeks = LibbyJson.card(JSONObject("""{"cardId":"111","advantageKey":"lapl","lendingPeriods":{
            "book":{"options":[[1,"weeks"],[2,"weeks"],[3,"weeks"]],"preference":[2,"weeks"]},
            "audiobook":{"options":[[7,"days"],[14,"days"]]}}}"""))
        assertEquals("read as a title's periods are: the unit kept", Period(2, "weeks"), weeks.period("ebook"))
        assertEquals("no preference: the last option", Period(14, "days"), weeks.period("audiobook"))
        http.on("GET", "/card/111/loan/7/periods", 200, "{}")
        val offered = api.loanPeriods(weeks, "7", "ebook")
        assertEquals("the title names none: the card's, as it is", Periods.one(Period(2, "weeks")), offered)
        http.on("POST", "/card/111/loan/7", 200, "{}")
        api.borrow(weeks, TitleInfo("7", "Emma", "", "", "ebook", emptyList()), false, offered.preferred)
        val b = JSONObject(http.sent.last().json!!)
        assertEquals("two weeks goes out as two weeks, not two days", 2, b.getInt("period")); assertEquals("weeks", b.getString("units"))
        assertNull("a card with no unit names no period", LibbyJson.card(JSONObject("""{"cardId":"1","lendingPeriods":{"book":{"preference":[14]}}}""")).period("ebook"))
    }

    @Test fun noPeriodsSendsNone() {
        store.identity = jwt("abcd-1", week)
        val bare = LibbyJson.card(JSONObject("""{"cardId":"111","advantageKey":"lapl"}"""))
        val info = TitleInfo("7", "Emma", "", "", "ebook", emptyList())
        http.on("GET", "/card/111/loan/7/periods", 200, """{"options":[]}""")
        assertNull(api.loanPeriod(bare, "7", "ebook"))
        http.on("GET", "/card/111/loan/7/periods", 404, """{"result":"not_found"}""")
        assertNull("a refused periods call falls back the same way", api.loanPeriod(bare, "7", "ebook"))
        http.on("POST", "/card/111/loan/7", 200, "{}")
        api.borrow(bare, info, false, null)
        val b = JSONObject(http.sent.last().json!!)
        assertFalse(b.toString(), b.has("period") || b.has("units"))
        assertEquals("ebook", b.getString("title_format")); assertEquals(0, b.getInt("lucky_day"))
        // a whoa is not fallen back from: it stops there
        http.on("GET", "/card/111/loan/7/periods", 429, """{"result":"whoa"}""")
        try { api.loanPeriod(bare, "7", "ebook"); fail() } catch (e: LibbyApi.LibbyError) { assertEquals("whoa", e.result) }
    }

    @Test fun aBlankKindLooksUpTheType() {
        store.identity = jwt("abcd-1", week)
        val info = TitleInfo("7", "Emma", "", "", "", emptyList())
        http.on("GET", "/libraries/lapl/media/7", 200, """{"id":"7","type":{"id":"audiobook","name":"Audiobook"}}""")
        http.on("POST", "/card/111/loan/7", 200, "{}")
        api.borrow(card, info, false, Period(14, "days"))
        assertEquals(listOf("GET /libraries/lapl/media/7", "POST /card/111/loan/7"), http.paths())
        assertTrue("the catalog, without the account", http.sent[0].url.startsWith(LibbyApi.THUNDER) && http.sent[0].url.contains("x-client-id=dewey"))
        assertFalse(http.sent[0].headers.containsKey("Authorization"))
        assertEquals("the looked-up kind, never a guess", "audiobook", JSONObject(http.sent[1].json!!).getString("title_format"))
        // the lookup fails: a sentence, and nothing borrowed
        http.sent.clear()
        http.on("GET", "/libraries/lapl/media/7", 500, "")
        try { api.borrow(card, info, false, null); fail() } catch (e: LibbyApi.LibbyError) { assertTrue(e.message!!, e.message!!.contains("nothing was borrowed")) }
        http.offline("GET", "/libraries/lapl/media/7")
        try { api.borrow(card, info, false, null); fail() } catch (e: LibbyApi.LibbyError) { assertTrue(e.message!!.contains("nothing was borrowed")) }
        http.on("GET", "/libraries/lapl/media/7", 200, """{"id":"7"}""")
        try { api.kindOf(card, "7"); fail("a record without a type is no answer") } catch (_: LibbyApi.LibbyError) {}
        assertTrue(http.paths().none { it.startsWith("POST") })
    }

    @Test fun returningALoan() {
        store.identity = jwt("abcd-1", week)
        http.on("DELETE", "/card/111/loan/9001", 200, "{}")
        api.returnLoan("111", "9001")
        assertEquals("DELETE /card/111/loan/9001", http.paths().single())
    }

    @Test fun theDownloadAddressFromJsonOrARedirect() {
        store.identity = jwt("abcd-1", week)
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 200, """{"fulfill":{"href":"https://cdn.example/book.epub?sig=1"}}""")
        assertEquals("https://cdn.example/book.epub?sig=1", api.downloadUrl("111", "9001", "ebook-epub-open"))
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 302, "", "https://cdn.example/other.epub")
        assertEquals("https://cdn.example/other.epub", api.downloadUrl("111", "9001", "ebook-epub-open"))
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 200, """{"fulfill":{"href":"http://plain.example/x"}}""")
        try { api.downloadUrl("111", "9001", "ebook-epub-open"); fail("an address that is not https is refused") } catch (_: LibbyApi.LibbyError) {}
    }

    @Test fun aDownloadRenewsALostChipOnceAndSaysWhyItFails() {
        store.identity = jwt("abcd-1", week)
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 403, """{"result":"missing_chip"}""")
        http.on("POST", "/chip", 200, """{"identity":"${jwt("abcd-2", week)}"}""")
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 200, """{"fulfill":{"href":"https://cdn.example/b.epub"}}""")
        assertEquals("https://cdn.example/b.epub", api.downloadUrl("111", "9001", "ebook-epub-open"))
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 403, """{"result":"whoa"}""")
        try { api.downloadUrl("111", "9001", "ebook-epub-open"); fail() } catch (e: LibbyApi.LibbyError) { assertTrue(e.message!!.contains("slow down")) }
        assertTrue("a whoa holds the reader back for a while", store.slowUntil > clock)
    }

    @Test fun aLinkThatHasRunOutAsksNothingAndSaysToLinkAgain() {
        store.identity = jwt("abcd-1", clock / 1000 - 60)
        try { api.sync(); fail() } catch (e: LibbyApi.LibbyError) { assertEquals(LibbyApi.RELINK, e.message) }
        assertTrue(http.sent.isEmpty())
    }

    @Test fun aRenewalNamingAnotherChipIsNotKept() {
        val mine = jwt("abcd-1", clock / 1000 + 86_400L)
        store.identity = mine
        http.on("POST", "/chip", 200, """{"identity":"${jwt("zzzz-9", week)}"}""")
        try { api.sync(); fail() } catch (e: LibbyApi.LibbyError) { assertEquals(LibbyApi.RELINK, e.message) }
        assertEquals("the account's own identity stays", mine, store.identity)
        // Libby no longer knows it: the link reads as run out, so every screen offers the ways in and a card is signed in
        // afresh, not with the same broken identity (review 2, S13); linking again clears it
        assertTrue(store.expired)
        store.identity = jwt("abcd-2", week)
        assertFalse(store.expired)
    }

    /**
     * A card signed in over a link that ran out is another account: the old one's shelf goes, even when the shelf after
     * the sign-in does not come, so its loans never show under the new link (review 2, S9).
     */
    @Test fun aSignInOverALinkThatRanOutKeepsNothingOfTheOldAccount() {
        store.identity = jwt("old9999-1", clock / 1000 - 60); store.shelfJson = shelfJson
        assertTrue(store.expired)
        val anon = jwt("anon1234-1", week); val kept = jwt("anon1234-2", week)
        http.on("POST", "/chip?", 200, """{"identity":"$anon"}""")
        http.on("GET", "/auth/forms/443", 200, poudreForms)
        val s = api.beginSignIn()
        assertTrue("a fresh sign-in", s.fresh)
        val fs = api.signInForms(s, "443")
        http.on("POST", "/auth/link/443", 200, """{"cards":[{"cardId":"333"}]}""")
        http.on("POST", "/chip?", 200, """{"identity":"$kept"}""")
        http.on("GET", "/chip/sync", 503, "")
        val added = api.signIn(s, fs, fs.forms.single(), "123456", "1234")
        assertEquals(kept, store.identity)
        assertTrue("nothing of the old account: ${added.shelf.cards}", added.shelf.cards.isEmpty() && store.shelf().cards.isEmpty())
    }

    /** A shelf is kept only while the identity it was asked with is still the one kept, checked and written together (review 2, S11). */
    @Test fun aShelfIsKeptOnlyForTheLinkItWasAskedFor() {
        store.identity = jwt("abcd-1", week)
        assertFalse(store.putShelfIf("zzzz", shelfJson))
        assertEquals("", store.shelfJson)
        assertTrue(store.putShelfIf("abcd", shelfJson))
        assertEquals(shelfJson, store.shelfJson)
    }

    @Test fun aLoanLockedToAnotherFormatDoesNotDownload() {
        val kindle = TitleInfo("1", "T", "", "", "ebook", listOf(Format("ebook-kindle", "", lockedIn = true), Format("ebook-epub-open", "")))
        assertNull(kindle.downloadFormat)
        val open = TitleInfo("1", "T", "", "", "ebook", listOf(Format("ebook-epub-adobe", ""), Format("ebook-epub-open", "", lockedIn = true)))
        assertEquals("ebook-epub-open", open.downloadFormat?.id)
        val lockedSomewhere = TitleInfo("1", "T", "", "", "ebook", listOf(Format("ebook-epub-open", "")), formatLocked = true)
        assertNull("locked, and not to a format this reader takes", lockedSomewhere.downloadFormat)
        val parsed = LibbyJson.shelf("""{"loans":[{"id":"1","isFormatLockedIn":true,"formats":[{"id":"ebook-kindle","isLockedIn":true},{"id":"ebook-epub-open"}]}]}""")
        assertNull(parsed.loans.single().info.downloadFormat)
    }

    @Test fun refusalsReadAsSentences() {
        store.identity = jwt("abcd-1", week)
        val info = TitleInfo("5", "Emma", "", "", "ebook", emptyList())
        http.on("POST", "/card/111/loan/5", 400, """{"result":"upstream_failure","upstream":{"service":"THUNDER","errorCode":"TitleNoLongerAvailable","userExplanation":"Sorry"}}""")
        try { api.borrow(card, info, false, null); fail() } catch (e: LibbyApi.LibbyError) {
            assertEquals("whether a hold can be placed instead is the tab's to say", "The last copy was just taken.", e.message); assertEquals("TitleNoLongerAvailable", e.upstream)
        }
        http.on("POST", "/card/111/hold/5", 400, """{"result":"hold_limit_reached"}""")
        try { api.placeHold(card, "5"); fail() } catch (e: LibbyApi.LibbyError) { assertEquals("Libby said no: hold limit reached.", e.message) }
        // the service's word in whatever shape, split into plain words
        http.on("POST", "/card/111/hold/5", 400, """{"result":"upstream_failure","upstream":"PatronHasTooManyHolds"}""")
        try { api.placeHold(card, "5"); fail() } catch (e: LibbyApi.LibbyError) { assertEquals("Libby said no: patron has too many holds.", e.message) }
        http.on("POST", "/card/111/hold/5", 400, """{"result":"upstream_failure","upstream":[{"errorCode":"CardExpiredOPAS"}]}""")
        try { api.placeHold(card, "5"); fail() } catch (e: LibbyApi.LibbyError) { assertEquals("Libby said no: card expired opas.", e.message) }
        // a 5xx is Libby failing, not a refusal, whatever word comes with it
        http.on("POST", "/card/111/loan/5", 500, """{"result":"upstream_failure","upstream":{"errorCode":"UnknownError"}}""")
        try { api.borrow(card, info, false, null); fail() } catch (e: LibbyApi.LibbyError) { assertEquals(500, e.code); assertTrue(e.message!!, e.message!!.contains("HTTP 500")) }
        assertEquals("patron has too many loans", LibbyApi.plainWords("PatronHasTooManyLoans"))
        assertEquals("snake case too", "title not found", LibbyApi.plainWords("title_not_found"))
    }

    @Test fun theLogNamesTheServicesWordButNeverTheBody() {
        val lines = mutableListOf<String>()
        val logged = LibbyApi(http, store, { lines += it }) { clock }
        store.identity = jwt("abcd-1", week)
        http.on("POST", "/card/111/loan/5", 400, """{"result":"upstream_failure","upstream":{"errorCode":"TitleNoLongerAvailable","message":"The title jane@example.com wanted is gone"}}""")
        try { logged.borrow(card, TitleInfo("5", "Emma", "", "", "ebook", emptyList()), false, null); fail() } catch (_: LibbyApi.LibbyError) {}
        http.on("POST", "/card/111/hold/5", 400, """{"result":"upstream_failure","upstream":"free text with spaces is not a word"}""")
        try { logged.placeHold(card, "5"); fail() } catch (_: LibbyApi.LibbyError) {}
        assertEquals(listOf("POST /card/111/loan/5 400 upstream_failure TitleNoLongerAvailable", "POST /card/111/hold/5 400 upstream_failure"), lines)
    }

    // ------------------------------------------------------------------ what Libby sends back (S6)

    @Test fun aBorrowAndAHoldSayWhatLibbySentBack() {
        store.identity = jwt("abcd-1", week)
        val info = TitleInfo("7", "Emma", "Jane Austen", "", "ebook", listOf(Format("ebook-epub-open", "", fileSize = 480_000)))
        // the loan record, as the sync has it
        http.on("POST", "/card/111/loan/7", 200, """{"id":"7","cardId":"111","title":"Emma","checkoutId":"c-1","expireDate":"2026-10-07T16:00:00Z","type":{"id":"ebook"}}""")
        val l = api.borrow(card, info, false, Period(14, "days"))!!
        assertEquals(java.time.Instant.parse("2026-10-07T16:00:00Z").toEpochMilli(), l.expires)
        assertEquals("111", l.cardId); assertEquals("7", l.info.id); assertEquals("Jane Austen", l.info.author)
        assertEquals("no formats in the answer: the title's own", "ebook-epub-open", l.info.downloadFormat?.id)
        // under "loan", naming the title another way, with its own formats and no card
        http.on("POST", "/card/111/loan/7", 200, """{"loan":{"reserveId":"4da2-x","expires":"2026-10-08","formats":[{"id":"ebook-kindle","isLockedIn":true}]}}""")
        val m = api.borrow(card, info, false, null)!!
        assertEquals("the title asked for", "7", m.info.id); assertEquals("the card it was borrowed on", "111", m.cardId)
        assertEquals("the loan's formats, as Libby has them", listOf("ebook-kindle"), m.info.formats.map { it.id }); assertNull(m.info.downloadFormat)
        assertEquals("Emma", m.info.title); assertTrue(m.expires > 0)
        // nothing to read
        for (body in listOf("{}", "", "not json", "[]", """{"result":"ok"}""")) {
            http.on("POST", "/card/111/loan/7", 200, body)
            assertNull(body, api.borrow(card, info, false, null))
        }
        // a hold: where it stands in line
        http.on("POST", "/card/111/hold/9002", 200, """{"id":"9002","holdListPosition":3,"holdsCount":40}""")
        assertEquals(3, api.placeHold(card, "9002"))
        http.on("POST", "/card/111/hold/9002", 200, """{"hold":{"holdListPosition":"5"}}""")
        assertEquals(5, api.placeHold(card, "9002"))
        for (body in listOf("{}", "", """{"holdListPosition":0}""")) {
            http.on("POST", "/card/111/hold/9002", 200, body)
            assertNull(body, api.placeHold(card, "9002"))
        }
        // in words
        val now = LibbyJson.expiry("2026-09-23")
        assertEquals("Borrowed, due Oct 7", LibbyText.borrowed(LibbyJson.expiry("2026-10-07"), now))
        assertEquals("across the new year, with the year", "Borrowed, due Jan 5, 2027", LibbyText.borrowed(LibbyJson.expiry("2027-01-05"), now))
        assertEquals("Borrowed", LibbyText.borrowed(0L, now))
        assertEquals("Hold placed, 3rd in line", LibbyText.holdPlaced(3)); assertEquals("Hold placed, next in line", LibbyText.holdPlaced(1))
        assertEquals("Hold placed", LibbyText.holdPlaced(null)); assertEquals("Hold placed", LibbyText.holdPlaced(0))
        assertEquals(listOf("2nd", "3rd", "4th", "11th", "12th", "13th", "21st", "22nd", "23rd", "101st", "111th", "112th"),
            listOf(2, 3, 4, 11, 12, 13, 21, 22, 23, 101, 111, 112).map { LibbyText.ordinal(it) })
        assertNull("no place known", LibbyText.place(0)); assertEquals("next in line", LibbyText.place(1)); assertEquals("40th in line", LibbyText.place(40))
    }

    // ------------------------------------------------------------------ the card's rules (S7)

    @Test fun aCardsRulesAreReadWhateverShapeTheyCome() {
        val c = LibbyJson.card(JSONObject("""{"cardId":"1","limits":{"loan":10,"hold":15},"counts":{"loan":10,"hold":3},"canPlaceHolds":false}"""))
        assertEquals(10, c.loanLimit); assertEquals(15, c.holdLimit); assertEquals(10, c.loanCount); assertEquals(3, c.holdCount); assertFalse(c.canPlaceHolds)
        // limits with no loan entry: the card's own field, not optInt's 0 (the old fallback only ran with no limits at all)
        val flat = LibbyJson.card(JSONObject("""{"cardId":"1","limits":{"hold":5},"loanLimit":8,"holdLimit":99,"loanCount":2}"""))
        assertEquals(8, flat.loanLimit); assertEquals("the one inside limits comes first", 5, flat.holdLimit); assertEquals(2, flat.loanCount)
        // plural names, a number as text
        val plural = LibbyJson.card(JSONObject("""{"cardId":"1","limits":{"loans":6,"holds":"12"},"counts":{"loans":2}}"""))
        assertEquals(6, plural.loanLimit); assertEquals(12, plural.holdLimit); assertEquals(2, plural.loanCount)
        assertNull("a count not sent is not said, never 0", plural.holdCount)
        // a shape not known, or nothing said: no limit known, and holds left to Libby
        val odd = LibbyJson.card(JSONObject("""{"cardId":"1","limits":{"loan":{"ebook":10},"hold":null},"counts":{"loan":-3},"canPlaceHolds":null}"""))
        assertEquals(0, odd.loanLimit); assertEquals(0, odd.holdLimit); assertNull(odd.loanCount); assertTrue(odd.canPlaceHolds)
        assertEquals("0 said is 0", 0, LibbyJson.card(JSONObject("""{"cardId":"1","counts":{"loan":0}}""")).loanCount)
        assertNull(LibbyJson.card(JSONObject("""{"cardId":"1"}""")).loanCount)
        assertTrue(LibbyJson.card(JSONObject("""{"cardId":"1"}""")).canPlaceHolds)
        // in words
        assertEquals("10 of 10 loans on this card", LibbyText.full(10, 10, "loans")); assertEquals("1 of 1 hold on this card", LibbyText.full(1, 1, "holds"))
        assertNull("room left", LibbyText.full(9, 10, "loans")); assertNull("no limit known", LibbyText.full(40, 0, "loans"))
    }

    // ------------------------------------------------------------------ catalog errors and the borrow body (S9)

    @Test fun theBorrowBodyCarriesLibbysReportingContext() {
        store.identity = jwt("abcd-1", week)
        http.on("POST", "/card/111/loan/7", 200, "{}")
        api.borrow(card, TitleInfo("7", "Emma", "", "", "ebook", emptyList()), false, null)
        val rc = JSONObject(http.sent.single().json!!).getJSONObject("reporting_context")
        assertEquals("Dewey", rc.getString("clientName")); assertEquals("charlie", rc.getString("environment"))
        assertEquals("the version the identity call names, without its d:", "22.0.3", rc.getString("clientVersion"))
        assertEquals(LibbyApi.CLIENT, "d:" + rc.getString("clientVersion"))
        // byte for byte what this reader has always sent: the same keys in the same order, and the headers too
        assertEquals("""{"title_format":"ebook","lucky_day":0,"reporting_context":{"clientName":"Dewey","clientVersion":"22.0.3","environment":"charlie"}}""",
            http.sent.single().json)
        assertEquals(listOf("Accept", "Origin", "Referer", "Sec-Fetch-Dest", "Sec-Fetch-Mode", "Sec-Fetch-Site", "Cache-Control", "Pragma", "Authorization"),
            http.sent.single().headers.keys.toList())
        assertEquals(listOf("application/json", "https://libbyapp.com", "https://libbyapp.com/", "empty", "cors", "same-site", "no-cache", "no-cache"),
            http.sent.single().headers.values.toList().dropLast(1))
        http.on("POST", "/card/111/loan/8", 200, "{}")
        api.borrow(card, TitleInfo("8", "Persuasion", "", "", "ebook", emptyList()), true, Period(14, "days"))
        assertEquals("""{"period":14,"units":"days","title_format":"ebook","lucky_day":1,"reporting_context":{"clientName":"Dewey","clientVersion":"22.0.3","environment":"charlie"}}""",
            http.sent.last().json)
        // a hold's body stays as Libby's web app sends it: the suspension alone
        http.on("POST", "/card/111/hold/7", 200, "{}")
        api.placeHold(card, "7")
        assertEquals(setOf("days_to_suspend"), JSONObject(http.sent.last().json!!).keys().asSequence().toSet())
    }

    @Test fun catalogErrorsSayWhatTheCatalogDid() {
        val lines = mutableListOf<String>()
        val logged = LibbyApi(http, store, { lines += it }) { clock }
        fun searchFails(code: Int, body: String): LibbyApi.LibbyError {
            http.on("GET", "/libraries/lapl/media", code, body)
            try { logged.search(card, "emma woodhouse"); throw AssertionError("HTTP $code went through") } catch (e: LibbyApi.LibbyError) { return e }
        }
        assertEquals("The catalog does not know this card's library. Refresh, then search again.", searchFails(404, """{"message":"Library not found.","errorCode":"LibraryNotFound","correlationId":"c30e8b07"}""").message)      // as seen live
        assertEquals("The library's catalog is not answering properly right now (HTTP 503). Try again later.", searchFails(503, "").message)
        val bad = searchFails(400, """{"message":"The request is invalid.","errorCode":"BadRequest"}""")
        assertEquals("The library's catalog could not run that search (HTTP 400).", bad.message); assertEquals("BadRequest", bad.upstream)
        val refused = searchFails(401, """{"result":"missing_chip"}""")
        assertEquals("the catalog has no account, so nothing about linking", "The library's catalog could not run that search (HTTP 401).", refused.message)
        assertEquals("the catalog's word is not taken for the account's", "", refused.result)
        assertEquals("none of these is a pause", 0L, store.slowUntil)
        http.on("GET", "/libraries/lapl/media", 200, "<html>Down for maintenance</html>")
        try { logged.search(card, "emma"); fail() } catch (e: LibbyApi.LibbyError) { assertEquals(LibbyApi.UNREADABLE, e.message) }
        // the title's record and the live numbers
        http.on("GET", "/libraries/lapl/media/7", 404, """{"errorCode":"NotFound"}""")
        try { logged.title(card, "7"); fail() } catch (e: LibbyApi.LibbyError) { assertEquals("The library's catalog does not have this title any more.", e.message) }
        http.on("POST", "/libraries/lapl/media/availability", 500, "")
        try { logged.availability("lapl", listOf("7")); fail() } catch (e: LibbyApi.LibbyError) { assertTrue(e.message!!, e.message!!.startsWith("The library's catalog is not answering")) }
        // a 429 is a slow-down, as a whoa is: it stops everything
        val slow = searchFails(429, "")
        assertEquals("whoa", slow.result); assertTrue(slow.message!!, slow.message!!.contains("slow down")); assertTrue(store.slowUntil > clock)
        store.slowUntil = 0L
        http.on("GET", "/libraries/lapl/media/7", 403, """{"result":"whoa"}""")
        try { logged.kindOf(card, "7"); fail() } catch (e: LibbyApi.LibbyError) { assertEquals("whoa", e.result) }
        assertTrue(store.slowUntil > clock)
        // the log: method, path, status and the catalog's word, never the search words
        assertTrue(lines.toString(), "GET /libraries/lapl/media 404 LibraryNotFound" in lines && "GET /libraries/lapl/media 400 BadRequest" in lines && "GET /libraries/lapl/media 200" in lines)
        assertTrue(lines.toString(), "POST /libraries/lapl/media/availability 500" in lines && "GET /libraries/lapl/media/7 404 NotFound" in lines)
        assertTrue(lines.toString(), lines.none { "emma" in it || "woodhouse" in it || "query" in it || "dewey" in it })
    }

    // ------------------------------------------------------------------ downloads and partial syncs

    @Test fun aDownloadThatStopsShortOfItsLengthIsRefused() {
        val dest = File.createTempFile("libby", ".epub")
        try {
            assertEquals(4L, Http.save("PK..".byteInputStream(), dest, 4, { _, _ -> }))
            assertEquals(4L, Http.save("PK..".byteInputStream(), dest, -1, { _, _ -> }))    // no length said: taken as it comes
            try { Http.save("PK..".byteInputStream(), dest, 1_000, { _, _ -> }); fail("4 bytes of 1000") } catch (e: LibbyApi.LibbyError) { assertTrue(e.message!!.contains("stopped part way")) }
        } finally { dest.delete() }
    }

    @Test fun onlyABookFileGoesIntoTheLibrary() {
        fun f(bytes: ByteArray) = File.createTempFile("libby", ".bin").apply { writeBytes(bytes); deleteOnExit() }
        assertNull(LibbyDownload.refusal(f(byteArrayOf(0x50, 0x4B, 3, 4, 20, 0)), "epub"))
        assertNull(LibbyDownload.refusal(f("%PDF-1.7\n".toByteArray()), "pdf"))
        val acsm = f("<?xml version=\"1.0\"?><fulfillmentToken xmlns=\"http://ns.adobe.com/adept\"/>".toByteArray())
        assertTrue(LibbyDownload.refusal(acsm, "epub")!!.contains("license"))
        assertNotNull("an error page after a byte-order mark and blank lines", LibbyDownload.refusal(f(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "\n <html>".toByteArray()), "pdf"))
        assertNotNull("a PDF is not an EPUB", LibbyDownload.refusal(f("%PDF-1.7".toByteArray()), "epub"))
        assertNotNull(LibbyDownload.refusal(f("PK".toByteArray()), "pdf"))
        assertNotNull("empty", LibbyDownload.refusal(f(ByteArray(0)), "epub"))
    }

    @Test fun aSyncSummarySaysWhichCardsLoansAreWhole() {
        assertTrue("no summary: whole, as before", LibbyJson.shelf(shelfJson).loansComplete("111"))
        assertTrue(LibbyJson.shelf(shelfJson).holdsComplete("111"))
        val s = LibbyJson.shelf(shelfJson.replaceFirst("{\"result\":\"synchronized\",", """{"result":"synchronized","summary":{"111":{"cards":"done","loans":"done","holds":"done"},"222":{"loans":"pending","holds":"done"},"333":"done","555":{"loans":"done","holds":"pending"}},"""))
        assertTrue(s.loansComplete("111")); assertFalse(s.loansComplete("222")); assertTrue("a bare word is taken", s.loansComplete("333"))
        assertFalse("a card the summary leaves out", s.loansComplete("444"))
        // the holds are read the same way, on their own
        assertTrue(s.holdsComplete("111")); assertTrue(s.holdsComplete("222")); assertTrue(s.holdsComplete("333"))
        assertTrue(s.loansComplete("555")); assertFalse(s.holdsComplete("555")); assertFalse(s.holdsComplete("444"))
    }

    @Test fun howATitleReadsAndItsSizeInWords() {
        fun t(vararg ids: String, kind: String = "ebook") = TitleInfo("1", "T", "", "", kind, ids.map { Format(it, "") })
        // every ebook alike, however Libby lends it: nothing said (2026-09-24: no DRM toggle, filter or word)
        for (formats in listOf(arrayOf("ebook-epub-adobe", "ebook-epub-open"), arrayOf("ebook-pdf-open"), arrayOf("ebook-kindle", "ebook-overdrive"), arrayOf("ebook-kindle"), arrayOf()))
            assertNull(formats.toList().toString(), LibbyText.readsAs(t(*formats)))
        assertEquals("what is not a book says so", "audiobook, in Libby", LibbyText.readsAs(t("audiobook-overdrive", kind = "audiobook")))
        assertEquals("about 1.2 MB", LibbyText.size(1_234_567)); assertEquals("about 2 MB", LibbyText.size(2_000_000))
        assertEquals("about 489 KB", LibbyText.size(489_338)); assertNull(LibbyText.size(0))
        val parsed = LibbyJson.searchPage("""{"items":[{"id":"7","formats":[{"id":"ebook-epub-open","fileSize":1913489},{"id":"ebook-kindle","fileSize":null}]}]}""", 1, 24)
        assertEquals(1_913_489L, parsed.hits.single().info.formats[0].fileSize); assertEquals(0L, parsed.hits.single().info.formats[1].fileSize)
    }

    @Test fun unlinkingForgetsTheAccountHere() {
        store.identity = jwt("abcd-1", week); store.shelfJson = shelfJson
        store.unlink()
        assertFalse(store.linked); assertTrue(store.shelf().cards.isEmpty())
    }

    @Test fun theCardIsKeptFromTheShelf() {
        val c: Card = card
        assertEquals("111", c.id)
    }

    // ------------------------------------------------------------------ lending periods and renewing (the Later list)

    private fun periods(json: String) = LibbyJson.periods(JSONObject(json))

    @Test fun periodsReadsOptionsAndPreference() {
        val p = periods("""{"options":[[7,"days"],[14,"days"],[21,"days"]],"preference":[14,"days"]}""")
        assertEquals("Libby's options, in its order", listOf(Period(7, "days"), Period(14, "days"), Period(21, "days")), p.options)
        assertEquals(Period(14, "days"), p.preferred)
        assertEquals("no preference: the last option", Period(21, "days"), periods("""{"options":[[7,"days"],[14,"days"],[21,"days"]]}""").preferred)
        assertEquals("each once, the unreadable left out", listOf(Period(7, "days"), Period(14, "days")),
            periods("""{"options":[[7,"days"],[0,"days"],[7,"days"],[14,""],["x"],null,[14,"days"]]}""").options)
        assertEquals("the one picked when nobody chooses", Period(14, "days"), LibbyJson.period(JSONObject("""{"options":[[7,"days"],[14,"days"]]}""")))
    }

    @Test fun aPreferenceMissingFromOptionsIsAdded() {
        val p = periods("""{"options":[[7,"days"],[21,"days"]],"preference":[14,"days"]}""")
        assertEquals("put in by its length", listOf(Period(7, "days"), Period(14, "days"), Period(21, "days")), p.options)
        assertEquals(Period(14, "days"), p.preferred)
        assertEquals("weeks go among days by their length", listOf(Period(7, "days"), Period(14, "days"), Period(3, "weeks"), Period(28, "days")),
            periods("""{"options":[[7,"days"],[14,"days"],[28,"days"]],"preference":[3,"weeks"]}""").options)
        assertEquals("the longest goes last", listOf(Period(7, "days"), Period(21, "days")), periods("""{"options":[[7,"days"]],"preference":[21,"days"]}""").options)
        assertEquals("a preference alone is the one option", Periods.one(Period(14, "days")), periods("""{"preference":[14,"days"]}"""))
    }

    @Test fun noOptionsReadsEmpty() {
        assertEquals(Periods.NONE, periods("{}"))
        assertEquals(Periods.NONE, periods("""{"options":[],"preference":null}"""))
        assertEquals(Periods.NONE, periods("""{"options":"soon","preference":[0,"days"]}"""))
    }

    @Test fun theCardsPeriodIsOneOptionWithNothingToChoose() {
        store.identity = jwt("abcd-1", week)
        http.on("GET", "/card/111/loan/7/periods", 200, "{}")
        assertEquals("the card's list may not be the title's: its preference alone", Periods.one(Period(14, "days")), api.loanPeriods(card, "7", "ebook"))
        http.on("GET", "/card/111/loan/7/periods", 404, """{"result":"not_found"}""")
        assertEquals(Periods.one(Period(14, "days")), api.loanPeriods(card, "7", "ebook"))
        http.on("GET", "/card/111/loan/7/periods", 200, """{"options":[[7,"days"],[21,"days"]],"preference":[21,"days"]}""")
        assertEquals("the title's own come first", 2, api.loanPeriods(card, "7", "ebook").options.size)
        http.on("GET", "/card/111/loan/7/periods", 403, """{"result":"whoa"}""")
        try { api.loanPeriods(card, "7", "ebook"); fail() } catch (e: LibbyApi.LibbyError) { assertEquals("whoa", e.result) }
    }

    @Test fun renewableOnIsRead() {
        val ny = ZoneId.of("America/New_York")
        val iso = """{"id":"9001","cardId":"111","expireDate":"2026-10-07T16:00:00Z","renewableOn":"2026-10-04T16:00:00Z"}"""
        assertEquals(java.time.Instant.parse("2026-10-04T16:00:00Z").toEpochMilli(), LibbyJson.loan(JSONObject(iso)).renewableOn)
        assertEquals("with an offset", java.time.Instant.parse("2026-10-04T16:00:00Z").toEpochMilli(), LibbyJson.startOf("2026-10-04T12:00:00-04:00"))
        assertEquals("a date alone opens at the start of that day, not its end", LocalDate.parse("2026-10-04").atStartOfDay(ny).toInstant().toEpochMilli(),
            LibbyJson.startOf("2026-10-04", ny))
        assertEquals("epoch seconds", 1_790_000_000_000L, LibbyJson.startOf("1790000000"))
        assertEquals("not said", 0L, LibbyJson.loan(JSONObject("""{"id":"9001","expireDate":"2026-10-07T16:00:00Z"}""")).renewableOn)
        assertEquals(0L, LibbyJson.startOf("soon")); assertEquals(0L, LibbyJson.startOf(""))
        // the window: opened, not ended
        val l = LibbyJson.loan(JSONObject(iso))
        val opens = l.renewableOn
        assertFalse("before it opens", l.renewable(opens - 1)); assertTrue(l.renewable(opens)); assertTrue(l.renewable(l.expires - 1))
        assertFalse("not once the loan has ended", l.renewable(l.expires + 1))
        assertFalse("never when Libby does not say", l.copy(renewableOn = 0L).renewable(opens))
        // what a borrow sends back keeps it
        assertEquals(opens, LibbyJson.lent(iso, TitleInfo("9001", "", "", "", "ebook", emptyList()), "111")!!.renewableOn)
    }

    @Test fun renewSendsTheBorrowBodyByPut() {
        store.identity = jwt("abcd-1", week)
        val info = TitleInfo("9001", "Pride and Prejudice", "Jane Austen", "", "ebook", listOf(Format("ebook-epub-adobe", "")))
        http.on("PUT", "/card/111/loan/9001", 200, """{"id":"9001","cardId":"111","expireDate":"2026-10-21T16:00:00Z"}""")
        val back = api.renew(card, info, Period(21, "days"))
        val r = http.sent.single()
        assertEquals("PUT /card/111/loan/9001", http.paths().single())
        assertEquals("Bearer ${store.identity}", r.headers["Authorization"])
        val b = JSONObject(r.json!!)
        assertEquals(21, b.getInt("period")); assertEquals("days", b.getString("units")); assertEquals("ebook", b.getString("title_format"))
        assertEquals(0, b.getInt("lucky_day")); assertEquals("Dewey", b.getJSONObject("reporting_context").getString("clientName"))
        assertEquals("the new end, from Libby's answer", java.time.Instant.parse("2026-10-21T16:00:00Z").toEpochMilli(), back!!.expires)
        // no period known: none named, as a borrow does
        http.on("PUT", "/card/111/loan/9001", 200, "{}")
        assertNull("an answer that is no loan", api.renew(card, info, null))
        assertFalse(JSONObject(http.sent.last().json!!).has("period"))
        // a record with no kind has it looked up in the catalog first, never guessed
        http.on("GET", "/libraries/lapl/media/9001", 200, """{"id":"9001","type":{"id":"ebook"}}""")
        http.on("PUT", "/card/111/loan/9001", 200, "{}")
        api.renew(card, info.copy(kind = ""), Period(14, "days"))
        assertEquals(listOf("GET /libraries/lapl/media/9001", "PUT /card/111/loan/9001"), http.paths().takeLast(2))
        assertEquals("ebook", JSONObject(http.sent.last().json!!).getString("title_format"))
    }

    @Test fun renewalsInWords() {
        val now = java.time.LocalDate.now().atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val later = now + 7 * 3_600_000L
        assertEquals("today: its time", "Can be renewed from 4pm today", LibbyText.renewFrom(later, now) { "4pm" })
        val inThree = now + 3 * 86_400_000L
        assertEquals("Can be renewed from " + LibbyText.dueOn(inThree, now), LibbyText.renewFrom(inThree, now) { "never used" })
        assertEquals("Renewed, due " + LibbyText.dueOn(inThree, now), LibbyText.renewed(inThree, now))
        assertEquals("Renewed", LibbyText.renewed(0L, now))
    }

    // ------------------------------------------------------------------ browsing and all libraries (the Later list, 3 and 4)

    @Test fun aListSendsNoQueryAndNoFacets() {
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":4961,"items":[]}""")
        val p = api.search(card, "", 3, SearchFilters(sort = "newlyadded"), "77")
        val u = http.sent.single().url
        assertTrue(u, u.startsWith("${LibbyApi.THUNDER}/libraries/lapl/media?mediaTypes=ebook&page=3&perPage=24"))
        assertFalse("no search word at all (seen live: the catalog takes none): $u", u.contains("query"))
        assertTrue(u, u.contains("&subject=77&") && u.contains("sortBy=newlyadded") && u.contains("includeFacets=false"))
        assertEquals(4961, p.total)
        // a search leaves the facets out too, and names no subject
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":0,"items":[]}""")
        api.search(card, "emma")
        val q = http.sent.last().url
        assertTrue(q, q.contains("query=emma&") && q.contains("includeFacets=false"))
        assertFalse(q, q.contains("subject="))
    }

    @Test fun subjectsAreReadFromTheFacetsAndMergedById() {
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":28689,"items":[{"id":"1"}],"facets":{"bisacCodes":{"items":[{"id":"FIC000000"}]},
            "subjects":{"name":"Subject","items":[{"isApplied":false,"totalItems":14034,"totalItemsText":"14,034","id":"26","name":"Fiction"},
            {"id":"77","name":"Romance","totalItems":4961},{"id":"","name":"No id"},{"id":"26","name":"Fiction","totalItems":1}]}}}""")
        val s = api.subjects(card)
        val u = http.sent.single().url
        assertTrue("one title and its facets: $u", u.contains("perPage=1") && !u.contains("includeFacets") && !u.contains("query"))
        assertEquals(listOf(Subject("26", "Fiction", 14034), Subject("77", "Romance", 4961)), s)
        assertEquals("none on a page without them", emptyList<Subject>(), LibbyJson.subjects("""{"items":[]}"""))
        // two libraries: each subject once, its counts added, the largest first
        assertEquals(listOf(Subject("26", "Fiction", 14034), Subject("77", "Romance", 13961), Subject("57", "Mystery", 100)),
            Subject.merge(listOf(s, listOf(Subject("77", "Romance", 9000), Subject("57", "Mystery", 100)))))
        http.on("GET", "/libraries/lapl/media", 404, """{"errorCode":"LibraryNotFound"}""")
        try { api.subjects(card); fail() } catch (e: LibbyApi.LibbyError) { assertEquals("The catalog does not know this card's library. Refresh, then try again.", e.message) }
    }

    private fun hit(id: String, available: Boolean = false, holdable: Boolean = true, owned: Int = 2, copies: Int = 0, holds: Int = 0, wait: Int = 0, lucky: Int = 0) =
        Hit(TitleInfo(id, "Title $id", "", "", "ebook", emptyList()), available, holdable, owned, copies, holds, wait, lucky)

    @Test fun theMergeTakesTurnsAndShowsEachTitleOnce() {
        val e = Found.merge(emptyList(), listOf("A" to listOf(hit("1"), hit("2"), hit("3")), "B" to listOf(hit("2", holds = 5), hit("4"))))
        assertEquals("by rank, the libraries in turn: A's 1, B's 2, A's 2 (known), B's 4, A's 3", listOf("1", "2", "4", "3"), e.map { it.id })
        assertEquals(setOf("A", "B"), e.first { it.id == "2" }.at.keys)
        assertEquals(5, e.first { it.id == "2" }.at["B"]!!.holdsCount)
        // More: a known title gains the library, and a library's own hit already there is kept (it may have been read live)
        val more = Found.merge(e, listOf("B" to listOf(hit("1"), hit("4", holds = 9), hit("5"))))
        assertEquals(listOf("1", "2", "4", "3", "5"), more.map { it.id })
        assertEquals(setOf("A", "B"), more.first { it.id == "1" }.at.keys)
        assertEquals(0, more.first { it.id == "4" }.at["B"]!!.holdsCount)
        assertTrue("a title with no id is left out", Found.merge(emptyList(), listOf("A" to listOf(hit("")))).isEmpty())
    }

    private fun lib(id: String, canHold: Boolean = true) = Card(id, "k$id", "Library $id", "", 0, 0, null, null, emptyMap(), canHold)

    @Test fun whereATitleIsHadSoonest() {
        val two = listOf(lib("A"), lib("B"))
        fun pick(vararg at: Pair<String, Hit>, cards: List<Card> = two, room: (Card, Boolean) -> Boolean = { _, _ -> true }) = Soonest.pick(Entry("9", mapOf(*at)), cards, room)?.card?.id
        assertEquals("a copy at the second library before a wait at the first", "B", pick("A" to hit("9", wait = 3, holds = 1), "B" to hit("9", available = true, copies = 1)))
        assertEquals("copies at both: the first card", "A", pick("A" to hit("9", available = true), "B" to hit("9", available = true)))
        assertEquals("an ordinary copy before a Lucky Day one", "B", pick("A" to hit("9", lucky = 1, holds = 4), "B" to hit("9", available = true)))
        assertEquals("a Lucky Day copy before any wait", "A", pick("A" to hit("9", lucky = 1, holds = 4, wait = 30), "B" to hit("9", wait = 2, holds = 1)))
        assertEquals("the shortest wait", "B", pick("A" to hit("9", wait = 63, holds = 294, owned = 66), "B" to hit("9", wait = 27, holds = 16, owned = 9)))
        assertEquals("a known wait before an unknown one", "B", pick("A" to hit("9", holds = 1), "B" to hit("9", wait = 40, holds = 20)))
        assertEquals("no wait known: fewer waiting per copy", "B", pick("A" to hit("9", holds = 10, owned = 2), "B" to hit("9", holds = 10, owned = 5)))
        assertEquals("the same wait: the first card", "A", pick("A" to hit("9", wait = 7, holds = 1), "B" to hit("9", wait = 7, holds = 1)))
        // a card at its loan limit: a hold with room elsewhere comes first; with nothing else, its copy (Borrow then says the limit)
        val fullA: (Card, Boolean) -> Boolean = { c, loans -> !(loans && c.id == "A") }
        assertEquals("B", pick("A" to hit("9", available = true), "B" to hit("9", wait = 5, holds = 1), room = fullA))
        assertEquals("A", pick("A" to hit("9", available = true), "B" to hit("9", holdable = false, holds = 1), room = fullA))
        // no holds taken at one library, or a card that cannot place them: the other line
        assertEquals("B", pick("A" to hit("9", holdable = false, wait = 2, holds = 1), "B" to hit("9", wait = 50, holds = 9)))
        assertEquals("B", pick("A" to hit("9", wait = 2, holds = 1), "B" to hit("9", wait = 50, holds = 9), cards = listOf(lib("A", canHold = false), lib("B"))))
        // a card at its hold limit: the line at the other, even a longer one
        assertEquals("B", pick("A" to hit("9", wait = 2, holds = 1), "B" to hit("9", wait = 50, holds = 9), room = { c, loans -> loans || c.id != "A" }))
        assertEquals("not owned at the first: the library that owns it, holds or not", "B", pick("A" to hit("9", owned = 0, holdable = false), "B" to hit("9", holdable = false, holds = 3, owned = 1)))
        assertEquals("owned nowhere: still one, for its words", "A", pick("A" to hit("9", owned = 0, holdable = false), "B" to hit("9", owned = 0, holdable = false)))
        assertNull("a library of no card given is not picked", pick("C" to hit("9", available = true)))
    }

    @Test fun liveNumbersSayWhetherTheLibraryOwnsIt() {
        val m = LibbyJson.availability("""{"items":[{"id":"9","isOwned":false,"ownedCopies":0},null,{"id":"8","isAvailable":true,"ownedCopies":2,"availableCopies":1}]}""")
        assertEquals("a null entry (a title the library does not own, seen live) is left out", setOf("9", "8"), m.keys)
        assertEquals(false, m["9"]!!.owned); assertNull(m["8"]!!.owned)
        val h = hit("9", holds = 2, owned = 3).let { it.copy(info = it.info.copy(owned = true)) }
        assertFalse(h.notOwned)
        assertTrue("the live word replaces the record's", h.with(m["9"]!!).notOwned)
        assertEquals("no word: the record's stays", true, h.with(m["8"]!!).info.owned)
    }

    /** A cover is decoded once, a little over the slot's size, and kept across tabs until the account is forgotten. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aCoverIsDecodedOnceAtTheSlotsSize() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val covers = Covers(ctx)
        val f = covers.file("cover-test")
        val src = android.graphics.Bitmap.createBitmap(300, 450, android.graphics.Bitmap.Config.ARGB_8888)
        f.outputStream().use { src.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        com.bookedos.reader.plugin.libby.LibbyPlugin.forget()
        val before = Covers.decodes.get()
        val one = covers.bitmap("cover-test")!!
        val slot = com.bookedos.reader.ui.Design.dp(ctx, 44f)
        assertTrue("${one.width} px for a $slot px slot", one.width >= slot && one.width < 2 * slot)
        assertSame(one, covers.bitmap("cover-test"))
        assertSame("a new tab keeps them", one, Covers(ctx).bitmap("cover-test"))
        assertNull("no file yet: nothing decoded", covers.bitmap("no-such-cover"))
        assertEquals(1, Covers.decodes.get() - before)
        f.writeText("<html>not a picture</html>")
        com.bookedos.reader.plugin.libby.LibbyPlugin.forget()
        assertNull(covers.bitmap("cover-test")); assertNull(covers.bitmap("cover-test"))
        assertEquals("one that is not a picture is tried once", 2, Covers.decodes.get() - before)
        f.delete()
    }

    /**
     * Every row's cover stays decoded across redraws, however many rows: a redraw looks each one up in the same order,
     * and a cache smaller than one pass missed on every row, decoding them all again on the main thread each time. 500
     * rows (two libraries, some pages of More) outgrew the old cache; each cover is now decoded to just cover its slot,
     * a book's shape, and the cache is larger.
     */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun everyRowsCoverStaysDecodedAcrossRedraws() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val covers = Covers(ctx)
        com.bookedos.reader.plugin.libby.LibbyPlugin.forget()
        val slot = com.bookedos.reader.ui.Design.dp(ctx, 44f)
        // a 3:4 cover, as Libby's 300-wide ones are, a little wider than it needs: the old power-of-two step left it near two slots
        val png = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(350, 467, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val ids = (1..500).map { "many-$it" }
        for (id in ids) covers.file(id).writeBytes(png)
        try {
            val before = Covers.decodes.get()
            repeat(2) { for (id in ids) assertNotNull(covers.bitmap(id)) }        // two redraws of 500 rows
            assertEquals("each decoded once, and the second redraw none", ids.size, Covers.decodes.get() - before)
            val one = covers.bitmap(ids[0])!!
            assertTrue("${one.width} x ${one.height} px just covers a $slot x ${slot * 3 / 2} px slot",
                one.width >= slot && one.height >= slot * 3 / 2 && one.width < slot * 3 / 2 && one.height < slot * 2)
        } finally {
            for (id in ids) covers.file(id).delete()
            com.bookedos.reader.plugin.libby.LibbyPlugin.forget()
        }
    }
}
