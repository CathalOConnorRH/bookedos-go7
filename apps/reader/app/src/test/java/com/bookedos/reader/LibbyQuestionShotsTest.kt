// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.view.View
import com.bookedos.reader.plugin.libby.LibbyReadActivity
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.Modal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities

/** Pictures of the Libby window's two questions in the app's card, light and dark (app/build/shots). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibbyQuestionShotsTest {
    @After fun light() {
        Design.setDark(false); FakeLibby.reset()
        com.bookedos.reader.plugin.libby.LibbyPlugin.http = { com.bookedos.reader.plugin.libby.UrlHttp(com.bookedos.reader.plugin.libby.LibbyPlugin.USER_AGENT) }
        com.bookedos.reader.plugin.libby.LibbyStore(androidx.test.core.app.ApplicationProvider.getApplicationContext()).identity = ""
    }

    private fun shoot(dark: Boolean, name: String, show: (Activity) -> Unit) {
        Design.setDark(dark)
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        show(a)
        val d = ShadowDialog.getLatestDialog()
        val card = d.window!!.decorView
        val f = Shots.save(card, name, w = 1100, h = 0, paper = if (dark) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        assertTrue(f.length() > 0)
        assertTrue("the card has both buttons", listOf("Try again", "Go to page 174").any { t -> all(card).any { it is android.widget.TextView && it.text.toString() == t } })
    }

    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is android.view.ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }

    @Test fun theQuestions() {
        val now = System.currentTimeMillis()
        for (dark in listOf(false, true)) {
            val suffix = if (dark) "dark" else "light"
            shoot(dark, "libby-offer-$suffix") { a ->
                val o = LibbyReadActivity.offerText(174, "35", now - 5 * 3_600_000L, 10, "1", now)
                Modal.ask(a, o.title, o.body, o.stay, o.go, onYes = {})
            }
            shoot(dark, "libby-trouble-$suffix") { a ->
                val t = LibbyReadActivity.troubleText(true)
                Modal.ask(a, t.first, t.second, "Close the book", "Try again", onYes = {})
            }
        }
    }

    /**
     * The search bar at the foot of the Libby window, on the Go 7's glass, for each way a search can end: hits, hits from
     * a search that did not finish or whose pass skipped chapters, no answer while offline (two lines) and online, and
     * the list of hits so far.
     */
    @Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi", shadows = [FakeLibbyWebView::class])
    @Test fun theSearchBar() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val a = FakeLibby.open(ctx).get()
        fun idle(ms: Long) = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        fun online(on: Boolean) {
            val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
            val caps = ShadowNetworkCapabilities.newInstance()
            if (on) shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        }
        fun tapText(t: String) { var v: View = all(a.window.decorView).last { it is android.widget.TextView && it.text.toString() == t }; while (!v.hasOnClickListeners()) v = v.parent as View; v.performClick() }
        fun bar(): View {
            val root = a.window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup
            return (0 until root.childCount).map { root.getChildAt(it) }.first { v -> all(v).any { it is android.widget.TextView && it.text.toString() == "Next" } }
        }
        fun search(found: String, name: String, q: String = "tiger"): String {
            FakeLibby.found = found
            a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MENU)); tapText("Search")
            val d = ShadowAlertDialog.getLatestAlertDialog()
            all(d.window!!.decorView).filterIsInstance<android.widget.EditText>().single().setText(q)
            d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            idle(LibbyReadActivity.SEARCH_POLL_MS * LibbyReadActivity.SEARCH_TRIES + 3_000)
            val b = bar()
            val f = Shots.save(b, name, w = 1264, h = b.layoutParams.height)
            assertTrue(f.length() > 0)
            val label = (b as android.view.ViewGroup).getChildAt(0) as android.widget.TextView
            assertTrue("$name: two lines at most beside the buttons", label.lineCount in 1..2)
            assertEquals("$name: nothing cut", 0, label.layout.getEllipsisCount(label.lineCount - 1))
            return label.text.toString()
        }
        val hit = """{"i": 0, "excerpt": "the tiger swam out to the boat", "hitStart": 4, "hitEnd": 9, "chapter": "35", "spine": 3}"""
        online(true)
        assertEquals("\"tiger\"  1 of 12", search("""{"done":true,"server":true,"results":[${List(12) { hit }.joinToString(",")}]}""", "libby-search-hits"))
        assertEquals("\"tiger\"  1 of 2 so\u00A0far", search("""{"done":false,"results":[$hit, $hit]}""", "libby-search-so-far"))
        tapText("\"tiger\"  1 of 2 so\u00A0far"); idle(500)
        val sheet = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
        Shots.save(sheet, "libby-search-so-far-list", w = 1264, h = 0)
        a.onBackPressed(); idle(500)
        assertEquals("\"Richard Parker\"  not found in this book", search("""{"done":true,"server":true,"results":[]}""", "libby-search-not-found", q = "Richard Parker"))
        assertEquals("Libby's search did not finish. Try again.", search("""{"done":true,"results":[]}""", "libby-search-no-answer"))
        assertEquals("Libby's search did not finish. Try again.", search("""{"done":true,"spider":true,"skipped":7,"results":[]}""", "libby-search-skipped", q = "Richard Parker"))
        assertEquals("\"Richard Parker\"  1 of 2 so\u00A0far", search("""{"done":true,"spider":true,"skipped":7,"results":[$hit, $hit]}""", "libby-search-skipped-hits", q = "Richard Parker"))
        assertEquals("Libby's reader could not search. Try again.", search("null", "libby-search-failed"))
        online(false)
        assertEquals("Not connected, so Libby could not search it all.", search("""{"done":true,"spider":true,"skipped":7,"results":[]}""", "libby-search-offline"))
        assertEquals("every chapter fetched before: Libby's own pass is the whole book", "\"tiger\"  not found in this book", search("""{"done":true,"spider":true,"skipped":0,"results":[]}""", "libby-search-offline-cached"))
    }
}
