// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.epd.UpdateQuality
import com.bookedos.reader.plugin.libby.LibbyAccountActivity
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.ui.PanelClean
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.Base64

/**
 * The link screen on its own: a code, a live 60 second countdown, and polling Libby with nothing to tap (the owner,
 * 2026-09-23). Against a fake Libby, on Robolectric's clock (the screen's clock is read from it, so a step of the looper
 * is a step of the countdown), with every panel request recorded.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibbyLinkTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val http = LibbyTest.FakeHttp()
    private lateinit var store: LibbyStore
    private val requests: MutableList<Pair<Rect, UpdateQuality>> = java.util.Collections.synchronizedList(mutableListOf())
    private lateinit var ctl: ActivityController<LibbyAccountActivity>
    private val base = 1_790_000_000_000L

    private fun jwt(chip: String): String {
        val b64 = Base64.getUrlEncoder().withoutPadding()
        return b64.encodeToString("""{"alg":"none"}""".toByteArray()) + "." +
            b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", chip)).put("exp", base / 1000 + 7 * 86_400).toString().toByteArray()) + ".sig"
    }
    private val shelf = """{"result":"synchronized","cards":[{"cardId":"111","advantageKey":"lapl","library":{"name":"Los Angeles Public Library"}}],"loans":[],"holds":[]}"""

    @Before fun setUp() {
        store = LibbyStore(ctx); store.unlink(); store.enabled = true; store.slowUntil = 0L
        LibbyPlugin.http = { http }
        LibbyPlugin.now = { base + SystemClock.uptimeMillis() }
        PanelClean.reset(); PanelClean.sink = { _, r, q -> requests += Rect(r) to q }
    }

    @After fun tearDown() {
        if (::ctl.isInitialized) runCatching { if (!ctl.get().isDestroyed) ctl.pause().stop().destroy() }
        settle()
        PanelClean.sink = null; LibbyPlugin.now = System::currentTimeMillis
        store.unlink(); store.enabled = false; store.slowUntil = 0L
    }

    // ------------------------------------------------------------------ driving it

    private val looper get() = shadowOf(Looper.getMainLooper())
    /** Answers from the worker thread reach the screen. */
    private fun settle() = repeat(4) { Thread.sleep(10); looper.idle() }
    /** [ms] of the screen's time, a quarter second at a time, letting each poll's answer land. */
    private fun step(ms: Long) { var d = 0L; while (d < ms) { val s = minOf(250L, ms - d); looper.idleFor(Duration.ofMillis(s)); settle(); d += s } }
    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for $what; sent ${http.paths()}; unexpected ${http.unexpected}; showing ${texts()}"); settle() }
    }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts() = all(ctl.get().window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun view(text: String) = all(ctl.get().window.decorView).filterIsInstance<TextView>().first { it.text.toString() == text }
    private fun tap(label: String) { (view(label).parent as View).performClick(); settle() }
    private fun polls() = http.paths().count { it == "GET /chip/clone/code" } - 1          // the first one fetched the code
    private fun ticks() = requests.count { it.second == UpdateQuality.TICK }
    private fun cleans() = requests.count { it.second == UpdateQuality.CLEAN }

    /** The link screen, a code showing, its countdown at 1:00. */
    private fun showCode(): TextView {
        ctl = Robolectric.buildActivity(LibbyAccountActivity::class.java, android.content.Intent(ApplicationProvider.getApplicationContext(), LibbyAccountActivity::class.java).putExtra(LibbyAccountActivity.EXTRA_CODE, true)).setup().windowFocusChanged(true)
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon1234-1")}"}""")
        http.on("GET", "/chip/clone/code", 200, """{"result":"regenerated","code":"12345678"}""")
        tap("Show a setup code")
        waitFor("the code") { "1234 5678" in texts() }
        return view("1:00")
    }
    private fun waiting(n: Int) = repeat(n) { http.on("GET", "/chip/clone/code", 200, """{"result":"retained","code":"12345678"}""") }
    private fun typedIn() {
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"b-1"}""")
        http.on("POST", "/chip/clone", 200, """{"result":"cloned"}""")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon1234-1")}"}""")
        http.on("GET", "/chip/sync", 200, shelf)
    }

    // ------------------------------------------------------------------ importing over a link (2026-09-24)

    /** Libraries while linked: the two ways to add libraries, and Import from another device's code over the link. */
    private fun importOverLink(mine: String) {
        store.identity = mine; store.shelfJson = shelf
        ctl = Robolectric.buildActivity(LibbyAccountActivity::class.java).setup().windowFocusChanged(true)
        assertTrue(texts().toString(), "Your libraries" in texts() && "Find your library" in texts() && "Import from another device" in texts())
        tap("Import from another device")
        assertTrue("the code's steps, over the link: ${texts()}", "Show a setup code" in texts() && "Back to your libraries" in texts())
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon1234-1")}"}""")
        http.on("GET", "/chip/clone/code", 200, """{"result":"regenerated","code":"12345678"}""")
        tap("Show a setup code")
        waitFor("the code") { "1234 5678" in texts() }
        assertEquals("the old link stands while the code shows", mine, store.identity)
    }

    @Test fun importFromAnotherDeviceReplacesTheLinkOnlyOnceTheCodeGoesThrough() {
        importOverLink(jwt("mine5678-1"))
        LibbyPlugin.renewRefused["111/5/0"] = LibbyPlugin.now()
        // the tab renewing the identity meanwhile (the same chip, a new token) is not a link
        store.identity = jwt("mine5678-2")
        waiting(1)
        step(4_500)
        assertTrue("still the code: ${texts()}", "1234 5678" in texts())
        typedIn()
        step(5_500)                                        // four seconds after the last answer, on the next tick
        waitFor("the new link") { "Your libraries" in texts() }
        assertEquals(jwt("anon1234-1"), store.identity)
        assertTrue("the old account's refused renewals go with it", LibbyPlugin.renewRefused.isEmpty())
    }

    @Test fun anImportThatBringsNoCardsKeepsTheLinkItWouldHaveReplaced() {
        val mine = jwt("mine5678-1")
        importOverLink(mine)
        LibbyPlugin.renewRefused["111/5/0"] = LibbyPlugin.now()
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"b-1"}""")
        http.on("POST", "/chip/clone", 200, """{"result":"cloned"}""")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon1234-1")}"}""")
        http.on("GET", "/chip/sync", 200, """{"result":"synchronized","cards":[],"loans":[],"holds":[]}""")
        step(4_500)
        waitFor("the answer") { com.bookedos.reader.plugin.libby.LibbyApi.NO_CARDS in texts() }
        assertEquals("the link it would have replaced is back", mine, store.identity)
        assertEquals("and its shelf", "111", store.shelf().cards.single().id)
        assertEquals("and what the tab held for it, a renewal Libby turned down (review 2, S10)", setOf("111/5/0"), LibbyPlugin.renewRefused.keys.toSet())
        tap("Back to your libraries")
        assertTrue(texts().toString(), "Your libraries" in texts() && "Los Angeles Public Library" in texts())
    }

    // ------------------------------------------------------------------ the countdown

    @Test fun theCountdownTicksInPlaceWithoutAFlash() {
        val countdown = showCode()
        waiting(1)
        // the code replacing the steps is a page swapped for another: one clean, as the code's end gets (review 2, S4)
        step(PanelClean.AFTER_DIALOG_MS + 50)
        assertEquals(1, cleans())
        requests.clear()
        step(600)                                          // each tick lands just past the second
        assertEquals("0:59", countdown.text.toString())
        step(1_000)
        assertEquals("0:58", countdown.text.toString())
        assertSame("the same line, its text changed, not a new page", countdown, view("0:58"))
        assertEquals("one Regal box a second: ${requests.map { it.second }}", 2, ticks())
        assertEquals("no flash while counting", 0, cleans())
        val box = requests.last { it.second == UpdateQuality.TICK }.first
        val xy = IntArray(2); countdown.getLocationOnScreen(xy)
        assertTrue("the box spans the countdown's line: $box", box.top <= xy[1] && box.bottom >= xy[1] + countdown.height && box.height() < 200)
        assertTrue("centred on it, a few characters wide, not the page: $box", kotlin.math.abs(box.centerX() - (xy[0] + countdown.width / 2)) <= 2 && box.width() < countdown.width / 2)
        assertFalse("nothing to tap: ${texts()}", texts().any { it == "Check" || it.contains("tap Check") })
        assertFalse("no 'about a minute'", texts().any { it.contains("about a minute") || it.contains("Works until") })
    }

    @Test fun theCountdownIsWholeSecondsRoundedUp() {
        assertEquals("1:00", LibbyAccountActivity.clockText(60_000))
        assertEquals("1:00", LibbyAccountActivity.clockText(59_001))
        assertEquals("0:59", LibbyAccountActivity.clockText(59_000))
        assertEquals("0:01", LibbyAccountActivity.clockText(1))
        assertEquals("0:00", LibbyAccountActivity.clockText(0))
        assertEquals("0:00", LibbyAccountActivity.clockText(-3_000))
    }

    // ------------------------------------------------------------------ polling

    @Test fun libbyIsAskedEveryFourSecondsAndTheReaderLinksWithoutATap() {
        showCode()
        waiting(1)
        step(3_500)
        assertEquals("nothing asked in the first seconds", 0, polls())
        assertEquals("one clean as the code replaced the steps (review 2, S4)", 1, cleans())
        requests.clear()
        step(1_000)
        waitFor("the first ask at four seconds") { polls() == 1 }
        typedIn()
        step(5_500)                                        // four seconds after the last answer, on the next tick
        waitFor("the link") { "Your libraries" in texts() }
        assertEquals(2, polls())
        assertTrue("the card is listed", "Los Angeles Public Library" in texts())
        step(PanelClean.AFTER_DIALOG_MS + 100)
        assertEquals("one clean once the code screen has gone", 1, cleans())
        val sent = http.sent.size
        step(10_000)
        assertEquals("nothing asked once linked", sent, http.sent.size)
        assertFalse("the screen may sleep again", ctl.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
    }

    @Test fun atZeroOneLastAskThenTheCodeHasRunOut() {
        showCode()
        assertTrue("awake while counting", ctl.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        waiting(20)
        step(59_500)
        val before = polls()
        assertTrue("every four seconds or so after each answer: $before", before in 10..15)
        step(1_500)
        waitFor("run out") { texts().any { it.startsWith("That code ran out") } }
        assertEquals("one ask after the minute", before + 1, polls())
        assertTrue("back to a new code", "Show a setup code" in texts())
        val sent = http.sent.size
        step(10_000)
        assertEquals("nothing more asked", sent, http.sent.size)
        assertFalse(ctl.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
    }

    @Test fun awayFromTheScreenNothingIsAskedAndBackItAsksAtOnce() {
        showCode()
        waiting(3)
        ctl.pause()
        val ticksBefore = ticks()
        step(10_000)
        assertEquals("no poll while away", 0, polls())
        assertEquals("no repaint while away", ticksBefore, ticks())
        ctl.resume()
        waitFor("an ask at once on return") { polls() == 1 }
    }

    @Test fun noConnectionKeepsTrying() {
        showCode()
        http.offline("GET", "/chip/clone/code")
        waiting(1)
        step(4_500)
        waitFor("the line saying so") { "No answer from Libby yet. Still trying." in texts() }
        assertEquals(1, polls())
        assertTrue("still counting", "Type this code in Libby" in texts())
        step(5_500)
        waitFor("the line to clear once Libby answers") { "No answer from Libby yet. Still trying." !in texts() }
        assertEquals(2, polls())
    }

    @Test fun beingToldToSlowDownStopsAsking() {
        showCode()
        http.on("GET", "/chip/clone/code", 403, """{"result":"whoa"}""")
        step(4_500)
        waitFor("the pause") { texts().any { it.startsWith("Libby asked for a pause") } }
        val sent = http.sent.size
        step(10_000)
        assertEquals(sent, http.sent.size)
        assertTrue(store.slowUntil > 0)
    }

    // ------------------------------------------------------------------ what the review asked for

    @Test fun aServerErrorSlowsTheAsking() {
        showCode()
        http.on("GET", "/chip/clone/code", 503, "")
        waiting(3)
        step(4_500)
        waitFor("the first ask") { polls() == 1 }
        step(6_000)
        assertEquals("twice the wait after a failure on Libby's side", 1, polls())
        step(4_000)
        waitFor("the second ask") { polls() == 2 }
    }

    @Test fun libbyFailingOnTheLastAskOffersCheckAgainAndThatLinks() {
        showCode()
        waiting(20)
        step(59_500)
        http.drop("GET", "/chip/clone/code")
        repeat(2) { http.on("GET", "/chip/clone/code", 503, "") }
        requests.clear()
        step(1_500)
        waitFor("the choice") { "Check again" in texts() }
        assertTrue(texts().toString(), LibbyAccountActivity.UNSURE in texts())
        // a lone frame after a still minute: the screen asks for it (review 2, S4)
        assertTrue("the choice is painted: $requests", requests.any { it.second == UpdateQuality.TEXT })
        assertTrue("Show a new code" in texts())
        assertFalse("no stale line", texts().any { it.startsWith("No answer from Libby") })
        val sent = http.sent.size
        step(10_000)
        assertEquals("no asking by itself any more", sent, http.sent.size)
        http.drop("GET", "/chip/clone/code")                          // the spare failure, never asked for
        typedIn()
        requests.clear()
        tap("Check again")
        waitFor("the link") { "Your libraries" in texts() }
        step(PanelClean.AFTER_DIALOG_MS + 100)
        assertEquals("the same one clean as an automatic link", 1, cleans())
    }

    @Test fun leavingInTheMiddleOfALinkStillKeepsIt() {
        showCode()
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"b-1"}""")
        http.on("POST", "/chip/clone", 200, """{"result":"cloned"}""")
        val gate = http.hold("POST", "/chip/clone")                 // Libby has spent the code; its answer is on the way
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon1234-1")}"}""")
        http.on("GET", "/chip/sync", 200, shelf)
        step(4_500)
        waitFor("the clone going out") { http.paths().contains("POST /chip/clone") }
        ctl.pause().stop().destroy()                                   // back, in the middle of it
        gate.countDown()
        // linked is set as soon as the account is kept; its shelf is written a moment later on the same worker
        waitFor("the account kept, with its shelf") { store.linked && store.shelf().cards.isNotEmpty() }
    }

    @Test fun aNewCodeWhileAnAskIsOutDropsItsAnswer() {
        showCode()
        waiting(1)
        val gate = http.hold("GET", "/chip/clone/code")
        step(4_500)
        waitFor("the ask going out") { polls() == 1 }
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon5678-1")}"}""")
        http.on("GET", "/chip/clone/code", 200, """{"result":"regenerated","code":"87654321"}""")
        tap("New code")
        gate.countDown()
        waitFor("the new code") { "8765 4321" in texts() }
        assertTrue("its countdown starts again: ${texts()}", "1:00" in texts())
        assertFalse("the old code has gone", "1234 5678" in texts())
    }

    @Test fun aRefusedLinkStopsWithTheReason() {
        showCode()
        http.on("GET", "/chip/clone/code", 200, """{"result":"fulfilled","blessing":"b-1"}""")
        http.on("POST", "/chip/clone", 403, """{"result":"missing_chip"}""")
        http.on("POST", "/chip?", 200, """{"identity":"${jwt("anon1234-1")}"}""")
        http.on("POST", "/chip/clone", 403, """{"result":"missing_chip"}""")
        step(4_500)
        waitFor("the reason") { com.bookedos.reader.plugin.libby.LibbyApi.LINK_REFUSED in texts() }
        assertTrue("a new code offered", "Show a setup code" in texts())
        assertFalse(store.linked)
        val sent = http.sent.size
        step(10_000)
        assertEquals(sent, http.sent.size)
    }
}
