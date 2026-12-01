// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.plugin.libby.LibbyPlugin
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
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.util.Base64

/**
 * Pictures of what renewing and the lending period add to the Libby tab, light and dark (app/build/shots/libby-later-*):
 * a loan in its renewal window on the shelf and in its details, the Renew question with a choice of periods and with
 * one, the Borrow question with three periods and with five, a loan before its window, and a renewal Libby turned down.
 * Each question is drawn at the dialog's widest (1100 px) and at its narrowest (780 px, 65% of the screen).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibbyLaterShotsTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val http = LibbyTest.FakeHttp()
    private lateinit var store: LibbyStore
    private val day = 86_400_000L
    private val now = System.currentTimeMillis()
    private fun iso(ms: Long) = java.time.Instant.ofEpochMilli(ms).toString()

    /** The owner's library (its long name, to see it wrap), a loan in its renewal window, one before it, and a hold. */
    private val shelf get() = """{"result":"synchronized",
      "cards":[{"cardId":"111","advantageKey":"poudre","library":{"name":"Riverside Public Library District"},"lendingPeriods":{"book":{"preference":[14,"days"]}}}],
      "loans":[{"id":"9001","cardId":"111","title":"Circe","firstCreatorName":"Madeline Miller","expireDate":"${iso(now + 3 * day)}","renewableOn":"${iso(now - 3_600_000L)}","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}]},
               {"id":"9003","cardId":"111","title":"The Midnight Library","firstCreatorName":"Matt Haig","expireDate":"${iso(now + 12 * day)}","renewableOn":"${iso(now + 9 * day)}","type":{"id":"ebook"},"formats":[{"id":"ebook-epub-open","fileSize":480000}]}],
      "holds":[{"id":"9002","cardId":"111","title":"Fourth Wing","firstCreatorName":"Rebecca Yarros","type":{"id":"ebook"},"isAvailable":false,"holdListPosition":3,"estimatedWaitDays":27}]}"""

    @Before fun setUp() {
        store = LibbyStore(ctx)
        link()
        LibbyPlugin.http = { http }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
    }

    /** A linked reader with no shelf yet, so the tab fetches it. */
    private fun link() {
        store.unlink(); store.enabled = true; store.slowUntil = 0L; store.filters = SearchFilters()
        val b64 = Base64.getUrlEncoder().withoutPadding()
        store.identity = "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd-1")).put("exp", now / 1000 + 7 * 86_400).toString().toByteArray()) + ".s"
    }

    @After fun tearDown() {
        PanelClean.sink = null; store.unlink(); store.enabled = false; store.slowUntil = 0L; Prefs(ctx).darkMode = false
        Design.setDark(false)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 8_000
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for $what"); Thread.sleep(15); idle() }
    }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun row(a: LibbyActivity, title: String) = all(a.window.decorView).filterIsInstance<TextView>().first { it.text == title }.parent.parent as View
    private fun nextDialog(before: android.app.Dialog?): android.app.AlertDialog {
        waitFor("the dialog") { ShadowDialog.getLatestDialog().let { it != null && it !== before && it.isShowing } }
        return ShadowDialog.getLatestDialog() as android.app.AlertDialog
    }
    private fun android.app.AlertDialog.yes() = getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
    private fun android.app.AlertDialog.no() = getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
    private fun pick(d: android.app.Dialog, label: String) { all(d.window!!.decorView).filterIsInstance<TextView>().first { it.contentDescription != null && it.text == label }.performClick(); idle() }

    private fun screen(a: LibbyActivity, name: String, dark: Boolean) =
        Shots.save(a.window.decorView, name, w = 1190, h = 1580, paper = if (dark) Color.BLACK else Color.WHITE).also { assertTrue(it.length() > 0) }

    /** A question or a details dialog, at the dialog's widest and, with [narrow], at its narrowest too. */
    private fun dialog(d: android.app.Dialog, name: String, dark: Boolean, narrow: Boolean = false) {
        val paper = if (dark) Color.BLACK else Color.WHITE
        assertTrue(Shots.save(d.window!!.decorView, name, w = 1100, h = 0, paper = paper).length() > 0)
        if (narrow) assertTrue(Shots.save(d.window!!.decorView, "$name-narrow", w = 780, h = 0, paper = paper).length() > 0)
    }

    private fun shoot(dark: Boolean) {
        val s = if (dark) "dark" else "light"
        link()
        Prefs(ctx).darkMode = dark
        http.on("GET", "/chip/sync", 200, shelf)
        val a = Robolectric.buildActivity(LibbyActivity::class.java).setup().get()
        waitFor("the shelf") { "Fourth Wing" in texts(a.window.decorView) }
        screen(a, "libby-later-shelf-$s", dark)

        // the loan in its window: details, then the Renew question with three periods, then with 21 chosen
        http.on("GET", "/libraries/poudre/media/9001", 200, """{"id":"9001","title":"Circe","firstCreatorName":"Madeline Miller","type":{"id":"ebook"},"publishDateText":"04/10/2018","description":"In the house of Helios, god of the sun, a daughter is born."}""")
        http.on("GET", "/card/111/loan/9001/periods", 200, """{"options":[[7,"days"],[14,"days"],[21,"days"]],"preference":[14,"days"]}""")
        var before = ShadowDialog.getLatestDialog()
        row(a, "Circe").performClick(); idle()
        val d = nextDialog(before)
        dialog(d, "libby-later-renew-details-$s", dark)
        d.yes(); idle()
        val ask = nextDialog(d)
        dialog(ask, "libby-later-renew-question-$s", dark, narrow = true)
        pick(ask, "21 days")
        dialog(ask, "libby-later-renew-question-21-$s", dark)
        ask.no(); idle()

        // the Renew question with the one period Libby names
        http.on("GET", "/card/111/loan/9001/periods", 200, """{"preference":[14,"days"]}""")
        before = ShadowDialog.getLatestDialog()
        row(a, "Circe").performClick(); idle()
        val d1 = nextDialog(before)
        d1.yes(); idle()
        val one = nextDialog(d1)
        dialog(one, "libby-later-renew-one-$s", dark)
        one.no(); idle()

        // a loan before its window
        http.on("GET", "/libraries/poudre/media/9003", 200, """{"id":"9003","title":"The Midnight Library","firstCreatorName":"Matt Haig","type":{"id":"ebook"},"description":"Between life and death there is a library."}""")
        before = ShadowDialog.getLatestDialog()
        row(a, "The Midnight Library").performClick(); idle()
        val early = nextDialog(before)
        assertTrue(texts(early.window!!.decorView).toString(), texts(early.window!!.decorView).any { it.contains("Can be renewed from") })
        dialog(early, "libby-later-renew-before-$s", dark)
        early.no(); idle()

        // the Borrow question with three periods and with five
        http.on("GET", "/libraries/poudre/media", 200, """{"totalItems":2,"items":[
            {"id":"77","title":"Emma","firstCreatorName":"Jane Austen","type":{"id":"ebook"},"formats":[{"id":"ebook-epub-open","fileSize":1234567}],"isAvailable":true,"ownedCopies":2,"availableCopies":1},
            {"id":"78","title":"Persuasion","firstCreatorName":"Jane Austen","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}],"isAvailable":true,"ownedCopies":1,"availableCopies":1}]}""")
        all(a.window.decorView).filterIsInstance<EditText>().single().apply { setText("austen"); onEditorAction(EditorInfo.IME_ACTION_SEARCH) }
        waitFor("the results") { "Persuasion" in texts(a.window.decorView) }
        http.on("POST", "/libraries/poudre/media/availability", 200, """{"items":[{"id":"77","isAvailable":true,"ownedCopies":2,"availableCopies":1}]}""")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"options":[[7,"days"],[14,"days"],[21,"days"]],"preference":[21,"days"]}""")
        before = ShadowDialog.getLatestDialog()
        all(a.window.decorView).filterIsInstance<TextView>().filter { it.text == "Borrow" }[0].performClick(); idle()
        val b3 = nextDialog(before)
        dialog(b3, "libby-later-borrow-3-$s", dark, narrow = true)
        b3.no(); idle()
        http.on("POST", "/libraries/poudre/media/availability", 200, """{"items":[{"id":"78","isAvailable":true,"ownedCopies":1,"availableCopies":1}]}""")
        http.on("GET", "/card/111/loan/78/periods", 200, """{"options":[[3,"days"],[7,"days"],[14,"days"],[21,"days"],[28,"days"]],"preference":[14,"days"]}""")
        before = ShadowDialog.getLatestDialog()
        all(a.window.decorView).filterIsInstance<TextView>().filter { it.text == "Borrow" }[1].performClick(); idle()
        val b5 = nextDialog(before)
        dialog(b5, "libby-later-borrow-5-$s", dark, narrow = true)
        b5.no(); idle()

        // a renewal Libby turns down because others wait: the heading says so, and the details offer a hold
        http.on("GET", "/card/111/loan/9001/periods", 200, """{"preference":[14,"days"]}""")
        before = ShadowDialog.getLatestDialog()
        row(a, "Circe").performClick(); idle()
        val d2 = nextDialog(before)
        d2.yes(); idle()
        val renew = nextDialog(d2)
        http.on("PUT", "/card/111/loan/9001", 400, """{"result":"upstream_failure"}""")
        http.on("POST", "/libraries/poudre/media/availability", 200, """{"items":[{"id":"9001","isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":12}]}""")
        renew.yes()
        waitFor("the message") { texts(a.window.decorView).any { it.startsWith("\"Circe\" was not renewed") } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        screen(a, "libby-later-refused-$s", dark)
        before = ShadowDialog.getLatestDialog()
        row(a, "Circe").performClick(); idle()
        val refused = nextDialog(before)
        dialog(refused, "libby-later-refused-details-$s", dark)
        refused.no(); idle()
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
        a.finish(); idle()
    }

    @Test fun lightAndDark() {
        shoot(dark = false)
        shoot(dark = true)
    }
}
