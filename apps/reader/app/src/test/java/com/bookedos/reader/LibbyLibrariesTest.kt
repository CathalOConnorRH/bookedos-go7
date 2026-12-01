// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.plugin.libby.LibbyAccountActivity
import com.bookedos.reader.plugin.libby.LibbyApi
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbySignInActivity
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.ui.PanelClean
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.time.Duration
import java.util.Base64

/**
 * Libraries (the account screen, linked) and adding a library with its card, against a fake Libby: the cards as cards,
 * Remove and Rename asking first and sending only on yes, Sign in again opening on the card's library, the whole
 * sign-in from the library search to the shelf, a library shared by several, and Libby's check. Nothing reaches Libby.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-xhdpi")
class LibbyLibrariesTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val http = LibbyTest.FakeHttp()
    private lateinit var store: LibbyStore

    @Before fun setUp() {
        store = LibbyStore(ctx); store.unlink(); store.enabled = true; store.slowUntil = 0L
        LibbyPlugin.http = { http }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
    }

    @After fun tearDown() {
        PanelClean.sink = null; store.unlink(); store.enabled = false; store.slowUntil = 0L
        LibbyPlugin.http = { com.bookedos.reader.plugin.libby.UrlHttp(LibbyPlugin.USER_AGENT) }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 8_000
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for $what: ${http.paths()} ${http.unexpected}"); Thread.sleep(15); idle() }
    }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    /** The view that takes a tap on [label]: the words' own, or the nearest one around them that does. */
    private fun tap(a: android.app.Activity, label: String) {
        val t = all(a.window.decorView).first { v -> (v is TextView && v.text.toString() == label) || v.contentDescription?.toString() == label }
        generateSequence(t) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick(); idle()
    }
    private fun nextDialog(before: android.app.Dialog?): android.app.AlertDialog {
        waitFor("the dialog") { ShadowDialog.getLatestDialog().let { it != null && it !== before && it.isShowing } }
        return ShadowDialog.getLatestDialog() as android.app.AlertDialog
    }

    private fun jwt(chip: String): String {
        val b64 = Base64.getUrlEncoder().withoutPadding()
        return "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", chip)).put("exp", System.currentTimeMillis() / 1000 + 7 * 86_400).toString().toByteArray()) + ".s"
    }
    private fun link() { store.identity = jwt("abcd1234-1") }

    private val poudre = "Riverside Public Library District"
    private val frontRange = "Lakeside Downloadable Library"
    private val card1 = """{"cardId":"111","advantageKey":"poudre","cardName":"$poudre","username":"20000000004821","ilsName":"poudreriver",
        "library":{"name":"$poudre","websiteId":"443"},"counts":{"loan":1,"hold":1}}"""
    private val card2 = """{"cardId":"222","advantageKey":"frontrange","cardName":"$frontRange","username":"2000000000077","ilsName":"brookfield",
        "library":{"name":"$frontRange","websiteId":"114"},"counts":{"loan":0,"hold":2}}"""
    private fun shelf(vararg cards: String) = """{"result":"synchronized","cards":[${cards.joinToString(",")}],"loans":[],"holds":[]}"""

    private val poudreForms = """{"forms":[{"type":"Local","ilsName":"poudreriver","displayName":"Riverside Library District",
        "local":{"username":{"enabled":true},"password":{"enabled":true}},"pinHelpUrl":"https://www.poudrelibraries.org/borrow/pins"}],"captcha":{"key":"site-key-1","enabled":true}}"""
    private val frontRangeForms = """{"forms":[
        {"type":"Local","ilsName":"hillview","displayName":"Hillview Public Library","local":{"username":{"enabled":true,"key":"CardNumber"},"password":{"enabled":true}}},
        {"type":"Local","ilsName":"brookfield","displayName":"Brookfield Public Library","local":{"username":{"enabled":true},"password":{"enabled":true,"key":"PhoneLast4Digits"}}}],
        "captcha":{"key":"site-key-2"}}"""
    private val found = """{"branches":[
        {"city":"Fort Collins","regionCode":"CO","systems":[{"websiteId":443,"name":"$poudre","fulfillmentId":"poudreriver"}]},
        {"city":"Hillview","regionCode":"CO","systems":[{"websiteId":114,"name":"$frontRange","fulfillmentId":"hillview"}]}]}"""

    private fun libraries(): LibbyAccountActivity = Robolectric.buildActivity(LibbyAccountActivity::class.java).setup().windowFocusChanged(true).get()

    // ------------------------------------------------------------------ Libraries

    @Test fun theLibrariesAreCardsSayingWhatEachNeeds() {
        link(); store.shelfJson = shelf(card1, card2); store.refuse("222")
        val a = libraries()
        val t = texts(a)
        for (s in listOf("Your libraries", poudre, frontRange, "Card ending 4821", "Card ending 0077", "1 loan, 1 hold", "0 loans, 2 holds", "Needs signing in again", "Find your library", "Import from another device", "Unlink this reader"))
            assertTrue("$s: $t", s in t)
        assertEquals("once: only the card the library refused", 1, t.count { it == "Needs signing in again" })
        assertTrue(all(a.window.decorView).any { it.contentDescription == "$frontRange, Card ending 0077, 0 loans, 2 holds, needs signing in again" })
        assertTrue("nothing asked by showing them", http.sent.isEmpty())
    }

    @Test fun removeAsksFirstAndSendsOnlyOnRemove() {
        link(); store.shelfJson = shelf(card1, card2)
        val a = libraries()
        var before = ShadowDialog.getLatestDialog()
        tap(a, poudre)
        val menu = nextDialog(before)
        before = menu
        shadowOf(menu).clickOnItem(2); idle()
        val ask = nextDialog(before)
        assertEquals("Remove $poudre?", shadowOf(ask).title.toString())
        assertTrue(shadowOf(ask).message.toString(), shadowOf(ask).message.toString().contains("every other device where you use Libby"))
        ask.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick(); idle()
        assertTrue("Keep sends nothing", http.sent.isEmpty())
        before = ShadowDialog.getLatestDialog()
        tap(a, poudre)
        val menu2 = nextDialog(before)
        shadowOf(menu2).clickOnItem(2); idle()
        val ask2 = nextDialog(menu2)
        http.on("DELETE", "/card/111", 200, """{"card_ids":["111"]}""")
        http.on("GET", "/chip/sync", 200, shelf(card2))
        ask2.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        waitFor("the shelf without it") { "$poudre removed." in texts(a) }
        assertEquals(listOf("DELETE /card/111", "GET /chip/sync"), http.paths())
        assertFalse("its tile is gone", texts(a).contains("Card ending 4821"))
    }

    @Test fun renameSendsTheNewNameOnSave() {
        link(); store.shelfJson = shelf(card1)
        val a = libraries()
        val before = ShadowDialog.getLatestDialog()
        tap(a, poudre)
        val menu = nextDialog(before)
        shadowOf(menu).clickOnItem(1); idle()
        val d = nextDialog(menu)
        val input = all(d.window!!.decorView).filterIsInstance<EditText>().single()
        assertEquals("the card's own name to start from", poudre, input.text.toString())
        input.setText("Home card")
        http.on("PUT", "/card/111", 200, """{"cardName":"Home card"}""")
        http.on("GET", "/chip/sync", 200, shelf(card1.replace("\"cardName\":\"$poudre\"", "\"cardName\":\"Home card\"")))
        d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        waitFor("renamed") { "Renamed to \"Home card\"." in texts(a) }
        assertEquals("${LibbyApi.SENTRY}/card/111?card_name=Home+card", http.sent.first().url)
        assertTrue("the tile names the card: ${texts(a)}", "\"Home card\"  ·  Card ending 4821" in texts(a))
    }

    @Test fun signInAgainOpensOnTheCardsLibraryWithItsNumber() {
        link(); store.shelfJson = shelf(card1, card2)
        val a = libraries()
        val before = ShadowDialog.getLatestDialog()
        tap(a, frontRange)
        shadowOf(nextDialog(before)).clickOnItem(0); idle()
        val i = shadowOf(a).nextStartedActivity
        assertEquals(LibbySignInActivity::class.java.name, i.component?.className)
        assertEquals("114", i.getStringExtra(LibbySignInActivity.EXTRA_WEBSITE)); assertEquals("brookfield", i.getStringExtra(LibbySignInActivity.EXTRA_ILS))
        assertEquals("2000000000077", i.getStringExtra(LibbySignInActivity.EXTRA_USER))
        assertTrue(http.sent.isEmpty())
    }

    /** Settings, Libby, Libraries while not linked: Import from another device, then Find your library. */
    @Test fun theLinkingScreenOffersImportThenFindYourLibrary() {
        val a = libraries()
        val t = texts(a)
        assertTrue(t.toString(), "Add your libraries" in t)
        assertTrue("Import first, then Find: $t", t.indexOf("Import from another device") in 0 until t.indexOf("Find your library"))
        tap(a, "Import from another device")
        assertTrue("the setup code's steps: ${texts(a)}", "Show a setup code" in texts(a))
        assertTrue("and the other way from there", "Find your library instead" in texts(a))
        tap(a, "Find your library instead")
        assertEquals(LibbySignInActivity::class.java.name, shadowOf(a).nextStartedActivity.component?.className)
        assertTrue("nothing asked of Libby by choosing", http.sent.isEmpty())
    }

    // ------------------------------------------------------------------ adding a library

    /** Linked: found by name, its form, number and PIN, Sign in; the card joins the account and the screen closes. */
    @Test fun aLibraryIsFoundAndItsCardSignedIn() {
        link(); store.shelfJson = shelf(card2)
        val ctl = Robolectric.buildActivity(LibbySignInActivity::class.java).setup().windowFocusChanged(true)
        val a = ctl.get()
        assertTrue(texts(a).toString(), "Find your library" in texts(a))
        http.on("GET", "/autocomplete/", 200, found)
        all(a.window.decorView).filterIsInstance<EditText>().first().setText("poudre")
        tap(a, "Search")
        waitFor("the libraries") { poudre in texts(a) && "Fort Collins, CO" in texts(a) }
        http.on("GET", "/auth/forms/443", 200, poudreForms)
        tap(a, poudre)
        waitFor("the card's fields") { "Card number" in texts(a) && "PIN" in texts(a) }
        assertTrue("where the PIN can be found: ${texts(a)}", "Forgot it? The library can help: poudrelibraries.org" in texts(a))
        val fields = all(a.window.decorView).filterIsInstance<EditText>().filter { it.isShown }
        assertEquals(2, fields.size)
        assertFalse("the PIN is never saved with the screen", fields[1].isSaveEnabled)
        // an empty PIN is said, and nothing sent
        fields[0].setText("20000000004821")
        tap(a, "Sign in")
        assertTrue(texts(a).toString(), "Type the PIN too." in texts(a))
        assertEquals(listOf("GET /autocomplete/poudre", "GET /auth/forms/443"), http.paths())
        fields[1].setText("4321")
        http.on("POST", "/auth/link/443", 200, """{"cards":[{"cardId":"222","authorizeDate":"2026-09-01T00:00:00Z"},{"cardId":"111","authorizeDate":"2026-09-24T12:00:00Z"}]}""")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("abcd1234-2")}"}""")
        http.on("GET", "/chip/sync", 200, shelf(card1, card2))
        ShadowToast.reset()
        tap(a, "Sign in")
        waitFor("done") { a.isFinishing }
        assertEquals(listOf("GET /autocomplete/poudre", "GET /auth/forms/443", "POST /auth/link/443", "POST /chip", "GET /chip/sync"), http.paths())
        assertEquals("4321", JSONObject(http.sent[2].json!!).getString("password"))
        assertEquals("$poudre added. Its loans and holds are on your shelf.", ShadowToast.getTextOfLatestToast()?.toString())
        // with Libby switched off (a library added from Settings), it says how to see them (review R13; the toast itself:
        // aLibraryAddedWithLibbyOffSaysHowToSeeIt)
        store.enabled = false
        assertEquals("on your shelf once Show Libby on the shelf is on (Settings, Libby)", LibbyAccountActivity.whereShown(store))
        assertEquals("the PIN field is cleared", "", fields[1].text.toString())
        assertTrue(http.unexpected.isEmpty())
    }

    /**
     * Added from Settings with Libby switched off: the toast says how to see the loans, and stays long enough to read
     * (review R13; review 2, S12: the test never showed that toast).
     */
    @Test fun aLibraryAddedWithLibbyOffSaysHowToSeeIt() {
        link(); store.shelfJson = shelf(card2); store.enabled = false
        val a = Robolectric.buildActivity(LibbySignInActivity::class.java).setup().windowFocusChanged(true).get()
        http.on("GET", "/autocomplete/", 200, found)
        all(a.window.decorView).filterIsInstance<EditText>().first().setText("poudre")
        tap(a, "Search")
        waitFor("the libraries") { poudre in texts(a) }
        http.on("GET", "/auth/forms/443", 200, poudreForms)
        tap(a, poudre)
        waitFor("the card's fields") { "PIN" in texts(a) }
        val fields = all(a.window.decorView).filterIsInstance<EditText>().filter { it.isShown }
        fields[0].setText("20000000004821"); fields[1].setText("4321")
        http.on("POST", "/auth/link/443", 200, """{"cards":[{"cardId":"111","authorizeDate":"2026-09-24T12:00:00Z"}]}""")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("abcd1234-2")}"}""")
        http.on("GET", "/chip/sync", 200, shelf(card1, card2))
        ShadowToast.reset()
        tap(a, "Sign in")
        waitFor("done") { a.isFinishing }
        assertEquals("$poudre added. Its loans and holds are on your shelf once Show Libby on the shelf is on (Settings, Libby).", ShadowToast.getTextOfLatestToast()?.toString())
        assertEquals(android.widget.Toast.LENGTH_LONG, ShadowToast.getLatestToast().duration)
    }

    /**
     * Linked, but the sync after the link did not come (an import whose shelf failed): Libraries says so and points at
     * Refresh, not "No library cards yet" and Find your library; Settings does not say "Add a library" (review 2, S5).
     */
    @Test fun aLinkWhoseShelfHasNotComeSaysTapRefresh() {
        link()
        val a = libraries()
        assertTrue(texts(a).toString(), "Linked. Libby has not sent your libraries yet: tap Refresh." in texts(a))
        assertFalse(texts(a).toString(), texts(a).any { it.startsWith("No library cards yet") })
        store.shelfJson = shelf()
        val b = libraries()
        assertTrue("a shelf with no cards: ${texts(b)}", texts(b).any { it.startsWith("No library cards yet") })
    }

    /** A library shared by several: which member gave the card, then that member's own fields; Back returns to the choice. */
    @Test fun aSharedLibraryAsksWhichMemberGaveTheCard() {
        link(); store.shelfJson = shelf(card1)
        val a = Robolectric.buildActivity(LibbySignInActivity::class.java).setup().windowFocusChanged(true).get()
        http.on("GET", "/autocomplete/", 200, found)
        all(a.window.decorView).filterIsInstance<EditText>().first().setText("front range")
        tap(a, "Search")
        waitFor("the libraries") { frontRange in texts(a) }
        http.on("GET", "/auth/forms/114", 200, frontRangeForms)
        tap(a, frontRange)
        waitFor("the members") { "Which library gave you your card?" in texts(a) }
        assertTrue("Hillview Public Library" in texts(a) && "Brookfield Public Library" in texts(a))
        tap(a, "Brookfield Public Library")
        assertTrue(texts(a).toString(), "Last 4 digits of your phone number" in texts(a) && "Part of $frontRange." in texts(a))
        @Suppress("DEPRECATION") a.onBackPressed(); idle()
        assertTrue("Back: the members again", "Which library gave you your card?" in texts(a))
        assertEquals("nothing sent but the look-ups", listOf("GET /autocomplete/front%20range", "GET /auth/forms/114"), http.paths())
    }

    /**
     * Libby asks for its check: its own page opens in the screen for the person to use, and its answer goes with the
     * card when Libby sends them back. Opened from Sign in again, with the number filled in.
     */
    @Test fun libbysCheckOpensItsPageAndItsAnswerGoesWithTheCard() {
        link(); store.shelfJson = shelf(card1)
        http.on("GET", "/auth/forms/443", 200, poudreForms)
        val intent = Intent(ctx, LibbySignInActivity::class.java).putExtra(LibbySignInActivity.EXTRA_WEBSITE, "443")
            .putExtra(LibbySignInActivity.EXTRA_LIBRARY, poudre).putExtra(LibbySignInActivity.EXTRA_ILS, "poudreriver").putExtra(LibbySignInActivity.EXTRA_USER, "20000000004821")
        val a = Robolectric.buildActivity(LibbySignInActivity::class.java, intent).setup().windowFocusChanged(true).get()
        waitFor("the card's fields") { "PIN" in texts(a) }
        assertTrue("Sign in again" in texts(a))
        val fields = all(a.window.decorView).filterIsInstance<EditText>().filter { it.isShown }
        assertEquals("the number filled in", "20000000004821", fields[0].text.toString())
        fields[1].setText("4321")
        http.on("POST", "/auth/link/443", 401, """{"result":"captcha_required","upstream":{"errorCode":"CaptchaRequired","service":"OPAS"}}""")
        tap(a, "Sign in")
        waitFor("Libby's check") { all(a.window.decorView).any { it is WebView } }
        val web = all(a.window.decorView).filterIsInstance<WebView>().single()
        assertEquals(LibbyApi.checkPage("site-key-1"), shadowOf(web).lastLoadedUrl)
        assertTrue("Libby's check" in texts(a))
        http.on("POST", "/auth/link/443", 200, """{"cards":[{"cardId":"111","authorizeDate":"2026-09-24T12:00:00Z"}]}""")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("abcd1234-2")}"}""")
        http.on("GET", "/chip/sync", 200, shelf(card1))
        // Libby sends the person back with its answer: stopped at, never loaded
        shadowOf(web).webViewClient.onPageStarted(web, LibbyApi.SIGN_IN_RETURN + "?captcha=tok-9", null); idle()
        waitFor("done") { a.isFinishing }
        val bodies = http.sent.filter { it.url.contains("/auth/link/") }.map { JSONObject(it.json!!) }
        assertEquals(2, bodies.size)
        assertFalse(bodies[0].has("captcha")); assertEquals("tok-9", bodies[1].getString("captcha"))
        assertEquals("the same PIN, typed once", "4321", bodies[1].getString("password"))
    }
}
