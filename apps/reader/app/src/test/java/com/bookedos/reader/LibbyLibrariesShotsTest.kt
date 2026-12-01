// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.plugin.libby.LibbyAccountActivity
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbySignInActivity
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.plugin.libby.SearchFilters
import com.bookedos.reader.ui.Design
import com.bookedos.reader.plugin.libby.LibbyActivity
import com.bookedos.reader.ui.PanelClean
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowApplication
import java.time.Duration
import java.util.Base64

/**
 * Pictures (app/build/shots), light and dark, of the Libby tab's filter button and its panel, Libraries with two cards
 * (one to sign in again), the not-linked tab, and the sign-in screen's three steps: the library search, the members of a
 * shared library, and a card's number and PIN.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibbyLibrariesShotsTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val http = LibbyTest.FakeHttp()
    private lateinit var store: LibbyStore
    private val poudre = "Riverside Public Library District"
    private val frontRange = "Lakeside Downloadable Library"
    private val card1 = """{"cardId":"111","advantageKey":"poudre","cardName":"$poudre","username":"20000000004821","ilsName":"poudreriver",
        "library":{"name":"$poudre","websiteId":"443"},"counts":{"loan":1,"hold":1}}"""
    private val card2 = """{"cardId":"222","advantageKey":"frontrange","cardName":"$frontRange","username":"2000000000077","ilsName":"brookfield",
        "library":{"name":"$frontRange","websiteId":"114"},"counts":{"loan":0,"hold":2}}"""
    private val shelf = """{"result":"synchronized","cards":[$card1,$card2],
      "loans":[{"id":"9001","cardId":"111","title":"In Dubious Battle","firstCreatorName":"John Steinbeck","expireDate":"${java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 20 * 86_400_000L)}","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}]}],
      "holds":[{"id":"9002","cardId":"111","title":"Iron Flame","firstCreatorName":"Rebecca Yarros","type":{"id":"ebook"},"isAvailable":false,"holdListPosition":3,"estimatedWaitDays":27}]}"""

    @Before fun setUp() {
        store = LibbyStore(ctx); store.unlink(); store.enabled = true; store.slowUntil = 0L; store.filters = SearchFilters()
        LibbyPlugin.http = { http }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
    }

    @After fun tearDown() {
        PanelClean.sink = null; store.unlink(); store.enabled = false; store.filters = SearchFilters(); Prefs(ctx).darkMode = false
        Design.setDark(false)
        LibbyPlugin.http = { com.bookedos.reader.plugin.libby.UrlHttp(LibbyPlugin.USER_AGENT) }
    }

    private fun link() {
        val b64 = Base64.getUrlEncoder().withoutPadding()
        store.identity = "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd1234-1")).put("exp", System.currentTimeMillis() / 1000 + 7 * 86_400).toString().toByteArray()) + ".s"
    }
    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 8_000
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for $what"); Thread.sleep(15); idle() }
    }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun tap(a: android.app.Activity, label: String) {
        val t = all(a.window.decorView).first { v -> (v is TextView && v.text.toString() == label) || v.contentDescription?.toString() == label }
        generateSequence(t) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick(); idle()
    }
    private fun paper(dark: Boolean) = if (dark) Color.BLACK else Color.WHITE
    private fun screen(a: android.app.Activity, name: String, dark: Boolean) =
        assertTrue(Shots.save(a.window.decorView, name, w = 1190, h = 1580, paper = paper(dark)).length() > 0)

    @Test fun theFilterAndLibraries() {
        for (dark in listOf(false, true)) {
            val s = if (dark) "dark" else "light"
            Prefs(ctx).darkMode = dark
            // the tab: the filter button beside Refresh, then the panel under it, one library and a filter chosen
            link(); store.shelfJson = shelf          // fetched just now: the tab shows it and asks nothing
            val a = Robolectric.buildActivity(LibbyActivity::class.java).setup().windowFocusChanged(true).get()
            waitFor("the shelf") { "Iron Flame" in texts(a.window.decorView) }
            settle()
            screen(a, "libby-filter-tab-$s", dark)
            all(a.window.decorView).first { it.contentDescription?.toString()?.startsWith("Filter") == true }.performClick(); idle()
            val pop = ShadowApplication.getInstance().latestPopupWindow
            assertTrue(Shots.save(pop.contentView, "libby-filter-panel-$s", w = pop.width, h = 0, paper = paper(dark)).length() > 0)
            for (label in listOf("$poudre", "Available now")) generateSequence(all(pop.contentView).first { v -> v.contentDescription?.toString()?.startsWith(label) == true }) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick()
            idle()
            assertTrue(Shots.save(pop.contentView, "libby-filter-panel-chosen-$s", w = pop.width, h = 0, paper = paper(dark)).length() > 0)
            pop.dismiss(); settle()
            screen(a, "libby-filter-tab-on-$s", dark)
            a.finish(); idle()
            store.filters = SearchFilters(); store.searchIn = LibbyStore.ALL

            // Libraries: two cards, the second to sign in again
            store.shelfJson = shelf; store.refuse("222")
            val l = Robolectric.buildActivity(LibbyAccountActivity::class.java).setup().windowFocusChanged(true).get()
            settle()
            screen(l, "libby-libraries-$s", dark)
            l.finish(); idle()
            store.confirmed("222")

            // not linked: the tab's two ways in
            store.unlink()
            val n = Robolectric.buildActivity(LibbyActivity::class.java).setup().windowFocusChanged(true).get()
            settle()
            screen(n, "libby-notlinked-$s", dark)
            n.finish(); idle()
            // Settings, the Libby section: the libraries and both ways to add them, each a row (linked, two cards)
            link(); store.shelfJson = shelf
            val st = Robolectric.buildActivity(com.bookedos.reader.ui.SettingsActivity::class.java).setup().windowFocusChanged(true).get()
            settle()
            val label = all(st.window.decorView).filterIsInstance<TextView>().first { it.text == "LIBBY" }
            val sv = generateSequence(label as View) { it.parent as? View }.first { it is android.widget.ScrollView } as android.widget.ScrollView
            st.window.decorView.measure(View.MeasureSpec.makeMeasureSpec(1190, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1580, View.MeasureSpec.EXACTLY))
            st.window.decorView.layout(0, 0, 1190, 1580)
            var top = 0; var v: View = label; while (v !== sv) { top += v.top; v = v.parent as View }
            sv.scrollTo(0, top - 40)
            assertTrue(Shots.save(st.window.decorView, "libby-settings-$s", w = 1190, h = 1580, paper = paper(dark)).length() > 0)
            st.finish(); idle()
            // the Libby tab scrolled to its foot: the libraries and both ways to add them
            store.refuse("222")
            val ft = Robolectric.buildActivity(LibbyActivity::class.java).setup().windowFocusChanged(true).get()
            settle()
            ft.window.decorView.measure(View.MeasureSpec.makeMeasureSpec(1190, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1580, View.MeasureSpec.EXACTLY))
            ft.window.decorView.layout(0, 0, 1190, 1580)
            all(ft.window.decorView).filterIsInstance<android.widget.ScrollView>().first().let { it.scrollTo(0, it.getChildAt(0).height) }
            assertTrue(Shots.save(ft.window.decorView, "libby-tab-foot-$s", w = 1190, h = 1580, paper = paper(dark)).length() > 0)
            ft.finish(); idle()
            store.confirmed("222")
            store.unlink()
            // and the linking screen itself (Settings, Libby, Libraries): the same two ways
            val k = Robolectric.buildActivity(LibbyAccountActivity::class.java).setup().windowFocusChanged(true).get()
            settle()
            screen(k, "libby-linking-$s", dark)
            k.finish(); idle()
        }
    }

    @Test fun theSignInSteps() {
        val found = """{"branches":[
            {"city":"Fort Collins","regionCode":"CO","systems":[{"websiteId":443,"name":"$poudre","fulfillmentId":"poudreriver"}]},
            {"city":"Hillview","regionCode":"CO","systems":[{"websiteId":114,"name":"$frontRange","fulfillmentId":"hillview"}]},
            {"city":"Brookfield","regionCode":"CO","systems":[{"websiteId":114,"name":"$frontRange","fulfillmentId":"hillview"}]},
            {"city":"Denver","regionCode":"CO","systems":[{"websiteId":110621,"name":"State Community Colleges System","fulfillmentId":"statecc"}]}]}"""
        for (dark in listOf(false, true)) {
            val s = if (dark) "dark" else "light"
            Prefs(ctx).darkMode = dark
            link(); store.shelfJson = """{"result":"synchronized","cards":[$card2],"loans":[],"holds":[]}"""
            val a = Robolectric.buildActivity(LibbySignInActivity::class.java).setup().windowFocusChanged(true).get()
            http.on("GET", "/autocomplete/", 200, found)
            all(a.window.decorView).filterIsInstance<EditText>().first().setText("state")
            tap(a, "Search")
            waitFor("the libraries") { poudre in texts(a.window.decorView) }
            settle()
            screen(a, "libby-signin-find-$s", dark)
            http.on("GET", "/auth/forms/114", 200, """{"forms":[
                {"type":"Local","ilsName":"hillview","displayName":"Hillview Public Library","local":{"username":{"enabled":true,"key":"CardNumber"},"password":{"enabled":true}}},
                {"type":"Local","ilsName":"broomfield","displayName":"Broomfield Public Library","local":{"username":{"enabled":true},"password":{"enabled":true,"key":"PhoneLast4Digits"}}},
                {"type":"Local","ilsName":"longmont","displayName":"Fairview Public Library","local":{"username":{"enabled":true},"password":{"enabled":true}}},
                {"type":"Local","ilsName":"brookfield","displayName":"Brookfield Public Library","local":{"username":{"enabled":true},"password":{"enabled":true,"key":"PhoneLast4Digits"}}}],"captcha":{"key":"k"}}""")
            tap(a, frontRange)
            waitFor("the members") { "Which library gave you your card?" in texts(a.window.decorView) }
            settle()
            screen(a, "libby-signin-choose-$s", dark)
            @Suppress("DEPRECATION") a.onBackPressed(); idle()       // back to the libraries found
            http.on("GET", "/auth/forms/443", 200, """{"forms":[{"type":"Local","ilsName":"poudreriver","displayName":"Riverside Library District",
                "local":{"username":{"enabled":true},"password":{"enabled":true}},"pinHelpUrl":"https://www.poudrelibraries.org/borrow/pins"}],"captcha":{"key":"k"}}""")
            tap(a, poudre)
            waitFor("the card") { "Card number" in texts(a.window.decorView) }
            all(a.window.decorView).filterIsInstance<EditText>().filter { it.isShown }.let { it[0].setText("20000000004821"); it[1].setText("4321") }
            settle()
            screen(a, "libby-signin-card-$s", dark)
            a.finish(); idle()
        }
    }
}
