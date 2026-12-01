// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.content.Intent
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.plugin.libby.LibbyReadActivity
import android.os.Handler
import android.os.Looper
import android.webkit.ValueCallback
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.epd.UpdateQuality
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyReadActivity.Reach
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PageView
import com.bookedos.reader.ui.PanelClean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowWebView
import org.xmlpull.v1.XmlPullParser
import java.time.Duration

/** The Libby reading window's own guarantees that hold without a live Libby: keys, focus, menus, what leaves the device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibbyReadTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }

    @Test fun libbysPageNeverTakesTheKeysOrTheFocus() {
        val intent = Intent(ctx, LibbyReadActivity::class.java).putExtra("card", "111").putExtra("title", "9001").putExtra("kind", "ebook").putExtra("name", "A Book")
        val a = Robolectric.buildActivity(LibbyReadActivity::class.java, intent).create().get()
        val web = all(a.window.decorView).filterIsInstance<WebView>().single()
        assertFalse("never focusable, or the side buttons' keys would go to Libby's page", web.isFocusable)
        assertFalse(web.isFocusableInTouchMode)
        for (key in listOf(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_SPACE)) {
            assertTrue("the window takes key $key itself", a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
            assertTrue(a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
        }
    }

    /** Libby's reader session (cookies, storage in app_webview) stays on the device, as the account pass does. */
    @Test fun backupsAndDeviceTransferLeaveLibbysReaderSessionBehind() {
        fun excludes(xml: Int): List<String> {
            val p = ctx.resources.getXml(xml); val out = mutableListOf<String>()
            while (p.next() != XmlPullParser.END_DOCUMENT) if (p.eventType == XmlPullParser.START_TAG && p.name == "exclude") out += p.getAttributeValue(null, "domain") + ":" + p.getAttributeValue(null, "path")
            return out
        }
        val full = excludes(R.xml.backup_rules)
        assertTrue(full.toString(), "root:app_webview/" in full && "sharedpref:plugin_libby.xml" in full)
        val modern = excludes(R.xml.data_extraction_rules)
        assertTrue("cloud backup and device transfer both: $modern", modern.count { it == "root:app_webview/" } == 2)
    }

    private fun open(): LibbyReadActivity {
        val intent = Intent(ctx, LibbyReadActivity::class.java).putExtra("card", "111").putExtra("title", "9001").putExtra("kind", "ebook").putExtra("name", "A Book")
        return Robolectric.buildActivity(LibbyReadActivity::class.java, intent).create().get()
    }
    private fun texts(a: LibbyReadActivity) = all(a.window.decorView).filterIsInstance<android.widget.TextView>().map { it.text.toString() }

    /** The reading screen's menu: the same five actions, with search and notes over Libby's own; the bookmark is the pin in the top bar. */
    @Test fun aBundledFontReachesLibbysPageAndNothingElseIsServed() {
        val o = org.json.JSONObject(LibbyReadActivity.skinOptions(com.bookedos.reader.data.Typography(font = "Merriweather"), 2f, 300))
        assertTrue(o.getString("font"), o.getString("font").startsWith("\"Merriweather\""))
        val faces = o.getString("faces")
        for (f in listOf("Regular", "Bold", "Italic", "BoldItalic")) assertTrue(faces, "/__booked/fonts/Merriweather-$f.ttf" in faces)
        for (f in listOf("Regular", "Bold", "Italic", "BoldItalic")) assertTrue(f, ctx.assets.open("fonts/reading/Merriweather-$f.ttf").use { it.read() } >= 0)
        assertEquals("Merriweather-Regular.ttf", LibbyReadActivity.fontAsset("/__booked/fonts/Merriweather-Regular.ttf"))
        assertNull(LibbyReadActivity.fontAsset("/__booked/fonts/../../shared_prefs/reader.xml"))
        assertNull(LibbyReadActivity.fontAsset("/__booked/fonts/libby_skin.js"))
        assertNull(LibbyReadActivity.fontAsset("/c90.xhtml"))
        assertEquals("", org.json.JSONObject(LibbyReadActivity.skinOptions(com.bookedos.reader.data.Typography(font = "serif"), 2f, 300)).getString("faces"))
    }

    @Test fun theMenuHasTheReadingScreensActions() {
        val a = open()
        val t = texts(a)
        for (label in listOf("Text", "Contents", "Search", "Notes", "More")) assertTrue("$label in $t", label in t)
        assertFalse("no Bookmarks action (2026-09-28)", "Bookmarks" in t)
        assertTrue("the pin in the top bar", all(a.window.decorView).any { it.contentDescription == "Bookmark this page" })
    }

    /** Highlight, Note and Define over a selection, and no Copy: the book's text stays in Libby's reader. */
    @Test fun theSelectionBarHasNoCopy() {
        val t = texts(open())
        assertTrue("Highlight" in t && "Note" in t && "Define" in t)
        assertFalse("no Copy anywhere in the window: $t", t.any { it.equals("Copy", ignoreCase = true) })
    }

    @Test fun libbysRectanglesLandOnThisWindowsPixels() {
        val r = LibbyReadActivity.rectsOf(JSONArray("[[10, 20, 110, 40], [0, 0, 0, 5], [1, 2], \"x\"]"), 2f, 84f)
        assertEquals("the empty and the malformed are dropped", 1, r.size)
        assertEquals(20f, r[0].left); assertEquals(124f, r[0].top); assertEquals(220f, r[0].right); assertEquals(164f, r[0].bottom)
        assertTrue(LibbyReadActivity.rectsOf(null, 2f, 0f).isEmpty())
    }

    @Test fun marksAreReadInReadingOrderAndAnythingWithoutAnIdIsDropped() {
        val m = LibbyReadActivity.marksOf(JSONArray("""[
            {"uuid": "b", "quote": "later words", "note": "", "chapter": "Two", "percent": 0.5},
            {"uuid": "a", "quote": "early words", "note": "why", "chapter": "One", "percent": 0.1},
            {"quote": "no id"}, 7]"""))
        assertEquals(listOf("a", "b"), m.map { it.uuid })
        assertEquals("why", m[0].note); assertEquals("One", m[0].chapter)
    }

    @Test fun searchHitsAndWhereToStart() {
        val h = LibbyReadActivity.hitsOf(JSONArray("""[
            {"i": 0, "excerpt": "  the tiger swam  ", "hitStart": 6, "hitEnd": 11, "chapter": "One", "spine": 3},
            {"i": 2, "excerpt": "a tiger", "hitStart": 2, "hitEnd": 99, "spine": 8},
            {"i": 3, "excerpt": "   "}, {"excerpt": "no index"}]"""))
        assertEquals("an empty hit, and one Libby's list has no place for, are dropped", 2, h.size)
        assertEquals("a hit keeps its place in Libby's list, which the jump uses", 2, h[1].index)
        assertEquals("the tiger swam", h[0].excerpt)
        assertEquals("the match moves with the trimmed spaces", "tiger", h[0].excerpt.substring(h[0].hitStart, h[0].hitEnd))
        assertEquals("a match past the end is cut to it", 7, h[1].hitEnd); assertEquals("", h[1].chapter)
        assertEquals("the first hit from the chapter the search began in", 1, LibbyReadActivity.firstHitFrom(h, 5))
        assertEquals(0, LibbyReadActivity.firstHitFrom(h, 3))
        assertEquals("the first in the book when none follows", 0, LibbyReadActivity.firstHitFrom(h, 9))
    }

    @Test fun aPlaceInTheBookIsAPageAsTheStatusLineCountsThem() {
        assertEquals(1, LibbyReadActivity.pageOf(0f, 346))
        assertEquals(314, LibbyReadActivity.pageOf(0.905f, 346))
        assertEquals("the last page, never one past it", 346, LibbyReadActivity.pageOf(1f, 346))
        assertEquals(0, LibbyReadActivity.pageOf(0.5f, 0))
    }

    @Test fun listLinesNameChaptersAndCountHitsPlainly() {
        assertEquals("Chapter 12", LibbyReadActivity.chapterName(" 12 "))
        assertEquals("Toronto and Pondicherry", LibbyReadActivity.chapterName("Toronto and Pondicherry"))
        assertEquals("", LibbyReadActivity.chapterName(""))
        assertEquals("98", LibbyReadActivity.count(98)); assertEquals("Libby stopped looking", "99+", LibbyReadActivity.count(99))
    }

    /** An open search bar never covers the menu: it sits under it, as on the reading screen. */
    @Test fun theSearchBarSitsUnderTheMenu() {
        val a = open()
        val root = a.window.decorView.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        val kids = (0 until root.childCount).map { root.getChildAt(it) }
        val bar = kids.indexOfFirst { v -> all(v).any { it is android.widget.TextView && it.text.toString() == "Next" } }
        val menu = kids.indexOfFirst { v -> all(v).any { it is android.widget.TextView && it.text.toString() == "Contents" } }
        assertTrue("search bar at $bar, menu at $menu", bar in 0 until menu)
    }

    /** While Libby has asked for a pause, the window asks it for nothing and closes with the time to try again. */
    @Test fun aPauseFromLibbyOpensNothing() {
        val http = LibbyTest.FakeHttp()
        com.bookedos.reader.plugin.libby.LibbyPlugin.http = { http }
        val store = com.bookedos.reader.plugin.libby.LibbyStore(ctx)
        store.slowUntil = System.currentTimeMillis() + 600_000L
        try {
            val a = open()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertTrue("the window closes", a.isFinishing)
            assertTrue("nothing was asked of Libby: ${http.paths()}", http.paths().isEmpty())
        } finally { store.slowUntil = 0L; com.bookedos.reader.plugin.libby.LibbyPlugin.http = { com.bookedos.reader.plugin.libby.UrlHttp(com.bookedos.reader.plugin.libby.LibbyPlugin.USER_AGENT) } }
    }

    // ------------------------------------------------------------------ the reader's own copy, for reading offline

    private fun webOf(a: LibbyReadActivity) = all(a.window.decorView).filterIsInstance<WebView>().single()

    /**
     * The owner, 2026-10-02: "libby allows you to download books not needing a wifi connection. Presently it's asking
     * you for a wifi connection to open a book. Add the option for it to be downloaded." More > Download for offline
     * asks Libby's reader for its copy once the page is ours, and the record says so once the reader says it is kept.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun downloadForOfflineAsksLibbysReaderForItsCopyAndRecordsIt() {
        FakeLibby.reset()
        online(true)
        val ctl = openSkinned(); val a = ctl.get(); val store = LibbyStore(ctx)
        assertEquals("nothing kept before it is asked for", null, store.offline("9001"))
        FakeLibby.offlineStates.addAll(listOf("""{"stored":false,"progress":40,"error":""}""", """{"stored":true,"progress":100,"error":""}"""))
        menu(a, "More"); tap(a, "Download for offline")
        idle(10)
        assertTrue("the reader is asked for its copy at once, the book being open with a connection: ${FakeLibby.scripts}", "offline(true)" in FakeLibby.scripts)
        val k0 = store.offline("9001")!!
        assertTrue("wanted, not yet stored", k0.wanted && !k0.stored)
        assertEquals("the way back in: the reader's address of this opening", "https://libbyapp.com/open/loan/111/9001?m=1", k0.url)
        idle(LibbyReadActivity.OFFLINE_LOOK_MS + 10)
        assertFalse("after one look, still downloading", store.offline("9001")!!.stored)
        idle(LibbyReadActivity.OFFLINE_LOOK_MS + 10)
        assertTrue("the reader said its copy is complete: recorded", store.offline("9001")!!.stored)
        assertEquals("the reader was asked twice how far it was: ${FakeLibby.scripts}", 2, FakeLibby.scripts.count { it == "offlineState()" })
        val web = webOf(a)
        ctl.pause().stop().destroy()
        assertFalse("the web engine's cache, which is the copy, stays at close while a loan is kept", shadowOf(web).wasClearCacheCalled())
    }

    /**
     * Audit 2026-10-09: the watch on the copy's progress asked the page every OFFLINE_LOOK_MS whether the window could be
     * seen or not. Behind the home screen, or with the screen off, the page's timers are paused (pauseWeb) and the copy
     * cannot move, so each look only spent the 15 minutes' worth of looks (on the cable the Go 7 stays awake: all of them
     * went, and the copy was never recorded). The watch waits for the window to be started again.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun theCopysProgressIsNotAskedWhileTheWindowIsOutOfSight() {
        FakeLibby.reset()
        online(true)
        val ctl = openSkinned(); val a = ctl.get(); val store = LibbyStore(ctx)
        menu(a, "More"); tap(a, "Download for offline")
        idle(10)
        assertTrue("asked for", store.offline("9001")!!.wanted)
        ctl.pause().stop()
        FakeLibby.scripts.clear()
        idle(LibbyReadActivity.OFFLINE_LOOKS * LibbyReadActivity.OFFLINE_LOOK_MS)
        assertEquals("a page that cannot move is not asked: ${FakeLibby.scripts}", 0, FakeLibby.scripts.count { it == "offlineState()" })
        // back in sight: the watch goes on where it was, and the copy is recorded when the reader says it is whole
        FakeLibby.offlineStates.add("""{"stored":true,"progress":100,"error":""}""")
        ctl.restart().start().resume()
        idle(LibbyReadActivity.OFFLINE_LOOK_MS + 10)
        assertTrue("the reader said its copy is complete: recorded", store.offline("9001")!!.stored)
        ctl.pause().stop().destroy()
    }

    /** The copy let go and asked for again before the first look is due is watched by one look at a time, not two. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aCopyAskedForAgainQuicklyIsWatchedOnce() {
        FakeLibby.reset()
        online(true)
        val ctl = openSkinned(); val a = ctl.get()
        menu(a, "More"); tap(a, "Download for offline"); idle(10)
        menu(a, "More"); tap(a, "Downloading for offline"); idle(10)      // let go
        menu(a, "More"); tap(a, "Download for offline"); idle(10)         // and asked for again
        FakeLibby.scripts.clear()
        idle(3 * LibbyReadActivity.OFFLINE_LOOK_MS + 500)
        assertEquals("one look every ${LibbyReadActivity.OFFLINE_LOOK_MS} ms: ${FakeLibby.scripts}", 3, FakeLibby.scripts.count { it == "offlineState()" })
        ctl.pause().stop().destroy()
    }

    /**
     * Audit 2026-10-09: each part's answer in the skin's walk counted on whatever walk was current. Let go while a part was
     * in flight, the walk was null and the answer threw inside Libby's own callback chain; let go and asked for again, the
     * old part's answer counted for the new walk and started a second walker (run against a fake spine by
     * reports/audit-2026-10-09/reader-walk-harness.js). Each walk's steps now hold that walk, and stop when it is not current.
     */
    @Test fun theCopysWalkAnswersToItsOwnWalkAndStopsWhenItIsLetGo() {
        val skin = ctx.assets.open("libby_skin.js").bufferedReader().use { it.readText() }
        val walkOn = skin.substringAfter("function walkOn(").substringBefore("B.offline = function")
        assertTrue("a step is given its walk", skin.contains("function walkOn(w)"))
        assertTrue("and stops when that is not the current one", walkOn.contains("walk !== w"))
        assertFalse("no step reads the current walk's counts: $walkOn", Regex("""\bwalk\.(at|parts|done|failed|error|running)\b""").containsMatchIn(walkOn))
    }

    /**
     * One page across the screen in landscape too, as local books have (2026-10-02): the skin sets Libby's own
     * page-spread setting to one page each time it puts our typography on. Seen on the Go 7; this keeps the call there.
     */
    @Test fun theSkinAsksLibbyForOnePageAcrossTheScreen() {
        val skin = ctx.assets.open("libby_skin.js").bufferedReader().use { it.readText() }
        val apply = skin.substringAfter("B.apply = function (o) {")
        assertTrue("apply sets one page before its reflow", apply.indexOf("onePage();") in 0 until apply.indexOf("rm.commit()"))
        assertTrue("through Libby's own layout manager", skin.contains("lm.spread(false)") && skin.contains("BIF.state.spread !== 1"))
    }

    /** With no loan kept for offline, the web engine's cache goes with the window, as it did since 2026-09-23. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun withNoLoanKeptTheCacheGoesWithTheWindow() {
        FakeLibby.reset()
        online(true)
        val ctl = openSkinned(); val web = webOf(ctl.get())
        ctl.pause().stop().destroy()
        assertTrue(shadowOf(web).wasClearCacheCalled())
    }

    /**
     * A kept loan opened again with a connection gets a new pass, whose address the parts' addresses go with: the reader
     * is asked for its copy again (quick, the parts being in the cache already) and the record takes the new address.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aKeptLoanOpenedWithAConnectionIsFetchedAgainAtItsNewAddress() {
        FakeLibby.reset()
        online(true)
        LibbyStore(ctx).setOffline("9001", LibbyStore.Offline("111", wanted = true, stored = true, url = "https://libbyapp.com/open/loan/111/9001?m=old", expires = 0L, at = 1L))
        FakeLibby.offlineStates.add("""{"stored":true,"progress":100,"error":""}""")
        val ctl = openSkinned(); val a = ctl.get()
        assertEquals("the new pass's address, as soon as the page is ours", "https://libbyapp.com/open/loan/111/9001?m=1", LibbyStore(ctx).offline("9001")!!.url)
        idle(LibbyReadActivity.OFFLINE_START_MS + LibbyReadActivity.OFFLINE_LOOK_MS + 100)
        assertTrue("asked again: ${FakeLibby.scripts}", "offline(true)" in FakeLibby.scripts)
        assertTrue(LibbyStore(ctx).offline("9001")!!.stored)
        ctl.pause().stop().destroy()
    }

    /** With no connection, a kept loan opens at the reader's own address, with nothing asked of Libby's servers. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aKeptLoanOpensWithNoConnectionAtTheReadersOwnAddress() {
        FakeLibby.reset()
        LibbyStore(ctx).setOffline("9001", LibbyStore.Offline("111", wanted = true, stored = true, url = "https://libbyapp.com/open/loan/111/9001?m=1", expires = 0L, at = 1L))
        online(false)
        val http = LibbyTest.FakeHttp(); LibbyPlugin.http = { http }
        val intent = Intent(ctx, LibbyReadActivity::class.java).putExtra("card", "111").putExtra("title", "9001").putExtra("kind", "ebook").putExtra("name", "A Book")
        val ctl = Robolectric.buildActivity(LibbyReadActivity::class.java, intent).setup(); val a = ctl.get()
        idle(50)
        assertFalse("the window stays open", a.isFinishing)
        assertEquals("the reader's address, straight away", "https://libbyapp.com/open/loan/111/9001?m=1", shadowOf(webOf(a)).lastLoadedUrl)
        assertTrue("nothing asked of Libby: ${http.paths()}", http.paths().isEmpty())
        assertEquals("the reader's own page from the web view's storage", android.webkit.WebSettings.LOAD_CACHE_ELSE_NETWORK, webOf(a).settings.cacheMode)
        shadowOf(webOf(a)).webViewClient.onPageFinished(webOf(a), "https://libbyapp.com/open/loan/111/9001")
        idle(LibbyReadActivity.REFLOW_MS + LibbyReadActivity.PULL_SETTLE_MS + LibbyReadActivity.OFFLINE_START_MS + 500)
        assertTrue("the page is ours", ShadowLog.getLogsForTag("LibbyRead").any { it.msg == "open: the page is ours" })
        assertFalse("no download is asked for from the copy itself: ${FakeLibby.scripts}", FakeLibby.scripts.any { it.startsWith("offline") })
        ctl.pause().stop().destroy()
        LibbyPlugin.http = { com.bookedos.reader.plugin.libby.UrlHttp(LibbyPlugin.USER_AGENT) }
    }

    /** A loan not kept says what to do with no connection, in place of the plain "No connection". */
    @Test fun aLoanNotKeptSaysHowToKeepItWhenThereIsNoConnection() {
        online(false)
        val http = LibbyTest.FakeHttp(); http.offline("GET", "/open/book/card/111/title/9001"); LibbyPlugin.http = { http }
        val b64 = java.util.Base64.getUrlEncoder().withoutPadding()
        LibbyStore(ctx).identity = b64.encodeToString("{\"alg\":\"none\"}".toByteArray()) + "." +
            b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd-1")).put("exp", System.currentTimeMillis() / 1000 + 7 * 86_400L).toString().toByteArray()) + ".sig"
        try {
            ShadowLog.clear()
            val a = open()
            val t0 = System.currentTimeMillis()
            while (!a.isFinishing && System.currentTimeMillis() - t0 < 5_000) { Thread.sleep(5); idle(0) }
            assertTrue("the window closes", a.isFinishing)
            val toast = org.robolectric.shadows.ShadowToast.getTextOfLatestToast() ?: ""
            assertTrue("how to keep it, not just no connection: $toast", "Download for offline" in toast && "No connection" in toast)
        } finally { LibbyPlugin.http = { com.bookedos.reader.plugin.libby.UrlHttp(LibbyPlugin.USER_AGENT) } }
    }

    /** Libby's "another device" question names both places as the status line does, and when the other was read. */
    @Test fun theOtherDeviceQuestionSaysWhatLibbySaid() {
        val zone = java.util.TimeZone.getTimeZone("America/Denver")
        val now = java.util.GregorianCalendar(zone).apply { set(2026, 8, 23, 21, 0) }.timeInMillis
        val at = java.util.GregorianCalendar(zone).apply { set(2026, 8, 23, 15, 42) }.timeInMillis
        java.util.TimeZone.setDefault(zone)
        val o = LibbyReadActivity.offerText(174, "35", at, 10, "1", now)
        assertEquals("Continue from your other device?", o.title)
        assertEquals("Your most recent place in Libby is page 174 (Chapter 35), read on another device today at 3:42 PM.\n\nThis reader is on page 10 (Chapter 1).", o.body.toString())
        assertEquals("Go to page 174", o.go); assertEquals("Stay on page 10", o.stay)
        val back = LibbyReadActivity.offerText(3, "Author's Note", 0L, 40, "8", now)
        assertEquals("the other device's page can be behind: said as going back", "Go back to your other device's page?", back.title)
        assertTrue(back.body.toString(), back.body.toString().startsWith("Your most recent place in Libby is page 3 (Author's Note), from another device."))
        assertEquals("yesterday at 3:42 PM", LibbyReadActivity.whenText(at - 86_400_000L, now, zone))
        assertEquals("on Sep 20 at 3:42 PM", LibbyReadActivity.whenText(at - 3 * 86_400_000L, now, zone))
        assertEquals("on Sep 23, 2025 at 3:42 PM", LibbyReadActivity.whenText(at - 365 * 86_400_000L, now, zone))
        assertTrue(LibbyReadActivity.troubleText(false).second.contains("not connected"))
        assertFalse(LibbyReadActivity.troubleText(true).second.contains("not connected"))
    }

    // ------------------------------------------------------------------ with a fake Libby page (FakeLibby, below)

    @After fun putBack() {
        Design.setDark(false)
        FakeLibby.reset()
        PanelClean.sink = null; PanelClean.reset()
        LibbyPlugin.http = { com.bookedos.reader.plugin.libby.UrlHttp(LibbyPlugin.USER_AGENT) }
        LibbyStore(ctx).identity = ""
    }

    private fun idle(ms: Long = 0) = if (ms > 0) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) else shadowOf(Looper.getMainLooper()).idle()
    private fun logs(prefix: String) = ShadowLog.getLogsForTag("LibbyRead").map { it.msg }.filter { it.startsWith(prefix) }
    private fun cleans() = logs("clean:")
    private fun viewWith(a: LibbyReadActivity, text: String): View {
        var v: View = all(a.window.decorView).last { it is android.widget.TextView && it.text.toString() == text }
        while (!v.hasOnClickListeners()) v = v.parent as View
        return v
    }
    private fun tap(a: LibbyReadActivity, text: String) { viewWith(a, text).performClick() }
    private fun key(a: LibbyReadActivity, code: Int, repeat: Int = 0) {
        a.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, repeat)); a.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0))
    }
    private fun menu(a: LibbyReadActivity, action: String) { key(a, KeyEvent.KEYCODE_MENU); tap(a, action) }
    private fun online(on: Boolean) {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        if (on) shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    private fun openSkinned(): ActivityController<LibbyReadActivity> = FakeLibby.open(ctx).also { assertFalse(it.get().isFinishing) }

    /** What the window asked of the panel itself, from [openWatched] on. */
    private val panel = PanelRecorder()
    /** The cleans a card asked for once it had gone (PanelClean), from [openWatched] on. */
    private val cardCleans = mutableListOf<UpdateQuality>()

    /** The window as it is on the device: in front with its window's focus, its panel and the cards' cleans recorded. */
    private fun openWatched(): ActivityController<LibbyReadActivity> {
        PanelClean.reset(); PanelClean.sink = { _, _, q -> cardCleans += q }
        return FakeLibby.open(ctx, panel).windowFocusChanged(true).also { assertFalse(it.get().isFinishing); panel.requests.clear(); cardCleans.clear() }
    }
    /** Every whole-screen clean on the panel so far: the window's own and the cards'. */
    private fun flashes() = panel.cleans() + cardCleans.count { it == UpdateQuality.CLEAN }
    private fun press(card: android.app.Dialog, prefix: String) =
        all(card.window!!.decorView).first { it is android.widget.TextView && it.text.toString().startsWith(prefix) }.performClick()

    /**
     * A second press while the first turn is still settling turns too (the old gate dropped it), and the burst settles
     * once: the place read once, every turn counted towards the next clean, one pace sample for the page read before it.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aPressWhileATurnSettlesStillTurns() {
        Prefs(ctx).cleanEvery = 3
        val a = openSkinned().get()
        val paceKey = -(kotlin.math.abs("libby:9001".hashCode().toLong()) + 1)
        val start = FakeLibby.page
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)                // the first turn ever: no reading time before it
        assertEquals(start + 1, FakeLibby.page)
        idle(60_000)                                                   // a minute on that page
        FakeLibby.scripts.clear(); ShadowLog.clear()
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(250); key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(250)
        key(a, KeyEvent.KEYCODE_PAGE_UP); idle(100); key(a, KeyEvent.KEYCODE_PAGE_DOWN)
        idle(2_000)
        assertEquals("every press reached Libby, in order", listOf("turn(1, false)", "turn(1, false)", "turn(-1, false)", "turn(1, false)"), FakeLibby.scripts.filter { it.startsWith("turn(") })
        assertEquals(start + 3, FakeLibby.page)
        assertEquals("the place is read once for the burst", 1, FakeLibby.scripts.count { it == "where()" })
        assertEquals("a status line that says so", listOf("turned 4: page ${start + 3} of 300, a clean"), logs("turned"))
        assertEquals("the fifth turn since the open's clean: one clean", listOf("clean: every 3 turns"), cleans())
        assertEquals("a burst with a backward turn is not reading pace", 0, Prefs(ctx).pace(paceKey).second)

        // a minute on the page, then two quick presses: the time on that page is one sample, the second press none
        idle(60_000); key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(250); key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(2_000)
        val (sec, n) = Prefs(ctx).pace(paceKey)
        assertEquals(1, n)
        assertEquals("62 s on a page of 300 (the press 250 ms later was skimming)", 62f * 300, sec, 30f)
    }

    /** A held key turns as fast as Libby's page moves: its repeats say so, and the skin takes one only when none is waiting. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aHeldKeysRepeatsAreMarkedAsHeld() {
        val a = openSkinned().get()
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); key(a, KeyEvent.KEYCODE_PAGE_DOWN, repeat = 1); key(a, KeyEvent.KEYCODE_PAGE_DOWN, repeat = 2)
        FakeLibby.refuseHeld = true
        key(a, KeyEvent.KEYCODE_PAGE_DOWN, repeat = 3)
        idle(2_000)
        assertEquals(listOf("turn(1, false)", "turn(1, true)", "turn(1, true)", "turn(1, true)"), FakeLibby.scripts.filter { it.startsWith("turn(") })
        assertEquals("a repeat the skin did not take is not counted", listOf("turned 3: page ${FakeLibby.page} of 300, left to the settle"), logs("turned"))
    }

    /** While the skin still has turns to make, the settle waits for them, so the place and the count are the burst's. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun theSettleWaitsForTheSkinsLastTurn() {
        val a = openSkinned().get()
        FakeLibby.turningFor = 2
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); key(a, KeyEvent.KEYCODE_PAGE_DOWN)
        idle(3_000)
        assertEquals("asked until the skin was done", 3, FakeLibby.scripts.count { it == "where()" })
        assertEquals(1, logs("turned").size)
    }

    /**
     * Taps in the Text sheet: one layout by Libby for a quick burst, and each tap after a pause laid out as soon as the
     * pause is TYPE_SETTLE_MS long, even while Libby is still laying out the last (the page under the sheet follows every
     * choice); no clean while the sheet is up; one clean when it closes.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aBurstOfTextChangesIsOneLayoutAndOneClean() {
        val a = openSkinned().get()
        menu(a, "Text")
        tap(a, "Bold"); idle(100); tap(a, "Regular"); idle(100); tap(a, "Bold")
        idle(LibbyReadActivity.TYPE_SETTLE_MS + LibbyReadActivity.REFLOW_MS + 500)
        assertEquals("one layout for the burst", 1, FakeLibby.applied.size)
        assertTrue("with the last tap's choice", FakeLibby.applied.last().getBoolean("bold"))
        assertTrue("no clean while the sheet is up: ${cleans()}", cleans().isEmpty())

        // half a second apart, each well inside the last one's REFLOW_MS: every one is laid out TYPE_SETTLE_MS after its tap
        val after = LibbyReadActivity.TYPE_SETTLE_MS + 50
        FakeLibby.scripts.clear()
        tap(a, "Regular"); idle(after)
        assertEquals(2, FakeLibby.applied.size); assertFalse(FakeLibby.applied.last().getBoolean("bold"))
        idle(500 - after); tap(a, "Bold"); idle(after)
        assertEquals("not held for Libby's layout of the last one", 3, FakeLibby.applied.size); assertTrue(FakeLibby.applied.last().getBoolean("bold"))
        idle(500 - after); tap(a, "Regular"); idle(after)
        assertEquals(4, FakeLibby.applied.size); assertFalse(FakeLibby.applied.last().getBoolean("bold"))
        idle(6_000)
        assertEquals("nothing more once the taps stop", 4, FakeLibby.applied.size)
        assertEquals("one settle for the burst: the place read once, after its last layout", listOf("apply()", "apply()", "apply()", "where()"), FakeLibby.scripts)
        assertTrue(cleans().isEmpty())

        a.onBackPressed(); idle(100)
        assertEquals("the sheet's close: one clean", listOf("clean: the Text sheet closed"), cleans())
        idle(5_000)
        assertEquals(1, cleans().size)
    }

    /** Closed straight after a tap: the change goes on at once, and the one clean waits for Libby's layout. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun closingTheTextSheetMidBurstLaysOutThenCleansOnce() {
        val a = openSkinned().get()
        menu(a, "Text")
        tap(a, "Bold"); a.onBackPressed(); idle(50)
        assertEquals(1, FakeLibby.applied.size)
        assertTrue("not before Libby has laid the page out", cleans().isEmpty())
        idle(LibbyReadActivity.REFLOW_MS + 500)
        assertEquals(listOf("clean: the page laid out again"), cleans())
        idle(5_000)
        assertEquals(1, cleans().size)

        // opened and closed with no change: no clean
        menu(a, "Text"); a.onBackPressed(); idle(3_000)
        assertEquals(1, cleans().size)
    }

    /**
     * The "page did not load" card: Back and a tap beside it leave it up (the loan stays open); Try again looks again
     * later, and the card comes back when the part fails again, with no turn needed; only its button closes the book.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun thePageDidNotLoadCardClosesTheBookOnlyFromItsButton() {
        val a = openSkinned().get()
        FakeLibby.trouble = true
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        val card = ShadowDialog.getLatestDialog()
        assertTrue(card.isShowing)
        assertTrue(all(card.window!!.decorView).any { it is android.widget.TextView && it.text.toString() == "The page did not load" })
        assertFalse(shadowOf(card).isCancelable); assertFalse(shadowOf(card).isCancelableOnTouchOutside)
        card.onBackPressed(); idle()
        assertTrue("Back leaves it up", card.isShowing)
        card.onTouchEvent(android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_OUTSIDE, 5f, 5f, 0)); idle()
        assertTrue("so does a tap beside it", card.isShowing)
        assertFalse("and the book stays open", a.isFinishing)

        all(card.window!!.decorView).first { it is android.widget.TextView && it.text.toString() == "Try again" }.performClick(); idle(100)
        assertTrue(FakeLibby.scripts.contains("retry()"))
        assertFalse(FakeLibby.trouble)
        idle(1_500)
        FakeLibby.trouble = true                                        // a slow server fails the part again, later
        idle(4_000)
        val again = ShadowDialog.getLatestDialog()
        assertNotSame("asked again without waiting for a turn", card, again)
        assertTrue(again.isShowing)
        assertFalse(a.isFinishing)
        all(again.window!!.decorView).first { it is android.widget.TextView && it.text.toString() == "Close the book" }.performClick(); idle()
        assertTrue("the button closes the book", a.isFinishing)
    }

    /** Dark App switched in Settings (from More) reaches the window when it is back: page, bands, menus, and the Text tiles work. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun darkAppFromSettingsReachesTheWindow() {
        val ctl = openSkinned()
        val a = ctl.get()
        val pages = all(a.window.decorView).filterIsInstance<PageView>()
        val web = all(a.window.decorView).filterIsInstance<WebView>().single()
        assertFalse(pages.any { it.dark })
        ctl.pause().stop()
        Prefs(ctx).darkMode = true; Design.setDark(true)               // what Settings' Dark App switch does
        ctl.restart().start().resume(); idle()
        assertTrue("the page and the marks over it", pages.all { it.dark })
        // the dark palette goes INTO the page (the skin flips its colours): no layer over the web view (2026-09-30: a
        // colour-filter layer made the web engine leave spreads undrawn, the black page)
        assertEquals("no layer over Libby's page", View.LAYER_TYPE_NONE, web.layerType)
        assertTrue("the palette handed to the page", FakeLibby.scripts.contains("palette(true)"))
        val root = a.window.decorView.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        assertEquals(android.graphics.Color.BLACK, (root.background as android.graphics.drawable.ColorDrawable).color)
        val menuBar = (0 until (root as ViewGroup).childCount).map { root.getChildAt(it) }.first { v -> all(v).any { it is android.widget.TextView && it.text.toString() == "Contents" } }
        assertEquals("the menu in the dark palette", android.graphics.Color.BLACK, (menuBar.background as android.graphics.drawable.ColorDrawable).color)
        assertEquals(listOf("clean: light or dark, from Settings"), cleans())

        // the Text sheet's Light tile turns it back (it did nothing while the window was still light)
        menu(a, "Text"); tap(a, "Light"); idle()
        assertFalse(Prefs(ctx).darkMode)
        assertFalse(pages.any { it.dark })
        assertEquals(View.LAYER_TYPE_NONE, web.layerType)
        assertEquals("palette(false)", FakeLibby.scripts.last { it.startsWith("palette(") })
    }

    /**
     * Dark App and the status line both changed in Settings: the new palette and the page's new edges share one clean
     * once Libby has laid the page out again, not one at once over a page still moving and a second after it. With the
     * Text sheet left open the same: it opens again in the new palette, and that clean is not held for its close.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun darkAndANewStatusLineFromSettingsShareOneClean() {
        val ctl = openSkinned()
        val a = ctl.get()
        val web = all(a.window.decorView).filterIsInstance<WebView>().single()
        fun top() = (web.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin
        val withBand = top()
        assertTrue("the default line has a top band", withBand > 0)
        ctl.pause().stop()
        Prefs(ctx).darkMode = true; Design.setDark(true)               // what Settings' Dark App switch does
        Prefs(ctx).statusLayout = StatusLayout.default().remove(StatusItem.CLOCK).remove(StatusItem.TITLE)
        ctl.restart().start().resume(); idle(100)
        assertEquals("the page takes the top band's room", 0, top())
        assertTrue("no clean over a page Libby is still laying out: ${cleans()}", cleans().isEmpty())
        idle(LibbyReadActivity.REFLOW_MS + 500)
        // dark pages: once the layout has settled the daemon's settle has painted it, and the dark refresh would drive
        // nothing (review 2026-09-24); the one clean is the settle's
        assertEquals(listOf("left to the settle (dark pages): light or dark, from Settings"), logs("left to the settle"))
        assertTrue(cleans().isEmpty())
        idle(5_000)
        assertEquals("and nothing more", 1, logs("left to the settle").size + cleans().size)

        menu(a, "Text"); idle(); ShadowLog.clear()
        ctl.pause().stop()
        Prefs(ctx).darkMode = false; Design.setDark(false)
        Prefs(ctx).statusLayout = StatusLayout.default()
        ctl.restart().start().resume(); idle(100)
        assertTrue("the Text sheet is up again", "Bold" in texts(a))
        assertEquals(withBand, top())
        assertTrue(cleans().isEmpty())
        idle(LibbyReadActivity.REFLOW_MS + 500)
        assertEquals("the sheet is still up, and the page is cleaned", listOf("clean: light or dark, from Settings"), cleans())
        a.onBackPressed(); idle(3_000)
        assertEquals("closing a sheet that changed nothing: no clean", 1, cleans().size)
    }

    /** The Text sheet's Dark tile while Libby is still laying out a Text change: the new palette is cleaned once, after it. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun theDarkTileMidLayoutCleansOnceTheLayoutSettles() {
        val a = openSkinned().get()
        menu(a, "Text")
        tap(a, "Bold"); idle(LibbyReadActivity.TYPE_SETTLE_MS + 50)
        assertEquals(1, FakeLibby.applied.size)
        tap(a, "Dark"); idle(100)
        assertTrue(Prefs(ctx).darkMode)
        assertTrue("no clean over a page still being laid out: ${cleans()}", cleans().isEmpty())
        idle(LibbyReadActivity.REFLOW_MS + 500)
        // dark pages: the settled layout has been painted by the daemon's settle by then (cleanNow late)
        assertEquals("the sheet is up, and the new palette is the settle's", listOf("left to the settle (dark pages): light or dark"), logs("left to the settle"))
        assertTrue(cleans().isEmpty())
        a.onBackPressed(); idle(3_000)
        assertEquals("and the Text change's one clean as the sheet closes", listOf("clean: the Text sheet closed"), cleans())
    }

    // ------------------------------------------------------------------ one clean per change, never over another window

    /**
     * Libby's questions: an answer that moves the page ("Go to page N", "Try again") is one clean, the window's own once
     * Libby has laid the new place out, which clears the card too; the card cleaned as well before, 450 ms after it went,
     * over the page being left. An answer that moves nothing ("Stay on page N") keeps the card's one clean.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun anAnswerToLibbysQuestionIsOneClean() {
        Prefs(ctx).cleanEvery = 0
        val a = openWatched().get()
        FakeLibby.offer = JSONObject().put("percent", 0.5).put("chapter", "35").put("stamp", 0)
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        val offer = ShadowDialog.getLatestDialog()
        assertTrue(offer.isShowing)
        ShadowLog.clear()
        press(offer, "Go to page 151"); idle(3_000)
        assertFalse(offer.isShowing)
        assertEquals("Libby took the other device's place", 151, FakeLibby.page)
        assertEquals("the window's clean, once the new place is laid out", listOf("clean: the other device's place"), cleans())
        assertEquals("and no second one from the card: $cardCleans", 1, flashes())

        FakeLibby.offer = JSONObject().put("percent", 0.9).put("chapter", "40").put("stamp", 0)
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        val again = ShadowDialog.getLatestDialog()
        assertNotSame(offer, again)
        ShadowLog.clear(); panel.requests.clear(); cardCleans.clear()
        press(again, "Stay on page"); idle(3_000)
        assertTrue(FakeLibby.scripts.contains("dropOffer()"))
        assertEquals("staying moves nothing: the card's one clean", listOf(UpdateQuality.CLEAN), cardCleans)
        assertEquals(1, flashes())

        // Back is staying, as in every card
        FakeLibby.offer = JSONObject().put("percent", 0.9).put("chapter", "40").put("stamp", 0)
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        val third = ShadowDialog.getLatestDialog()
        FakeLibby.scripts.clear(); panel.requests.clear(); cardCleans.clear()
        third.onBackPressed(); idle(3_000)
        assertFalse(third.isShowing)
        assertEquals(listOf("dropOffer()"), FakeLibby.scripts.filter { it.endsWith("Offer()") })
        assertEquals(listOf(UpdateQuality.CLEAN), cardCleans)
        assertEquals(1, flashes())

        // under a sheet the window's clean waits for the sheet's close, so the card cleans as it goes, as any card does
        menu(a, "More"); idle()
        FakeLibby.offer = JSONObject().put("percent", 0.5).put("chapter", "35").put("stamp", 0)
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        val overSheet = ShadowDialog.getLatestDialog()
        panel.requests.clear(); cardCleans.clear()
        press(overSheet, "Go to page"); idle(3_000)
        assertEquals("the card's clean", listOf(UpdateQuality.CLEAN), cardCleans)
        assertEquals(1, flashes())
        a.onBackPressed(); idle(500)
        assertEquals("and the jump's, owed to the sheet, as it closes", 2, flashes())

        FakeLibby.trouble = true
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        val card = ShadowDialog.getLatestDialog()
        assertTrue(card.isShowing)
        ShadowLog.clear(); panel.requests.clear(); cardCleans.clear()
        press(card, "Try again"); idle(3_000)
        assertEquals(listOf("clean: tried again"), cleans())
        assertEquals("one flash for the answer: ${panel.requests} $cardCleans", 1, flashes())
        assertFalse(a.isFinishing)
    }

    /**
     * Dark pages: Libby draws its ordinary turns by itself, and the daemon's settle has painted them by the time the
     * window hears they have settled, so nothing is asked for one of those. The periodic clean no longer stands aside for
     * that settle, though (2026-09-26), and since 2026-10-09 it is the white flash (the dark clean did not clear the plain
     * turns' leftovers). A Yes to one of Libby's questions is the card's clean, the dark clean, not a flash. A return from
     * another screen waits the usual 450 ms, as in the light (no longer at once).
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun onDarkPagesATurnIsTheSettleAndThePeriodicCleanIsTheWhiteFlash() {
        Prefs(ctx).cleanEvery = 2; Prefs(ctx).darkMode = true; Design.setDark(true)
        val a = openWatched().get()
        idle(1_000); panel.requests.clear(); ShadowLog.clear()
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        assertEquals("an ordinary turn: nothing asked, left to the settle", emptyList<UpdateQuality>(), panel.requests)
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        assertEquals("the periodic clean is the white flash, not skipped", listOf(UpdateQuality.FLASH), panel.requests)
        assertEquals(listOf("clean: every 2 turns"), cleans())

        FakeLibby.offer = JSONObject().put("percent", 0.5).put("chapter", "35").put("stamp", 0)
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        val offer = ShadowDialog.getLatestDialog()
        assertTrue(offer.isShowing)
        panel.requests.clear(); cardCleans.clear(); ShadowLog.clear()
        press(offer, "Go to page 151"); idle(3_000)
        assertEquals(151, FakeLibby.page)
        assertEquals("the card's clean, the dark clean now, and nothing else", listOf(UpdateQuality.CLEAN), panel.requests)
        assertTrue("and none from the card itself: $cardCleans", cardCleans.isEmpty())

        panel.requests.clear()
        a.screenReturned(); idle(100)
        assertTrue("nothing before the usual wait: ${panel.requests}", panel.requests.isEmpty())
        idle(PanelClean.AFTER_DIALOG_MS + 200)
        assertEquals("a return: the dark clean, after the usual 450 ms wait", listOf(UpdateQuality.CLEAN), panel.requests)
        idle(2_000)
        assertEquals("once", 1, panel.requests.size)
    }

    /**
     * A clean that falls due as one of Libby's questions comes up (every Nth turn, the retry's) is left to the card: it
     * would flash the card coming up. Offline, every Try again used to end with the card back and a flash with it.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aCleanDueAsAQuestionComesUpIsLeftToIt() {
        Prefs(ctx).cleanEvery = 1
        val a = openWatched().get()
        FakeLibby.trouble = true; FakeLibby.stuck = true                // offline: each try fails again at once
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        val card = ShadowDialog.getLatestDialog()
        assertTrue(card.isShowing)
        assertEquals("no flash with the card coming up", 0, flashes())
        assertEquals(listOf("clean left to the question: every 1 turns"), logs("clean"))

        press(card, "Try again"); idle(LibbyReadActivity.REFLOW_MS + 200)
        val again = ShadowDialog.getLatestDialog()
        assertNotSame(card, again)
        assertTrue("the part failed again: the card is back", again.isShowing)
        assertEquals(listOf("clean left to the question: every 1 turns", "clean left to the question: tried again"), logs("clean"))
        idle(12_000)
        assertEquals("and no flash with it, then or later", 0, flashes())

        // back online, the next try loads the part: its one clean
        FakeLibby.stuck = false
        press(again, "Try again"); idle(3_000)
        assertEquals(listOf("clean: tried again"), cleans())
        assertEquals(1, flashes())
    }

    /**
     * A status line changed in Settings (from More) while the window waits, stopped, behind it: the minute's tick redraws
     * the bands only, and the page's edges move as the window is back, laid out by Libby then and cleaned once. The tick
     * used to move them behind Settings and clean over it, and the window came back with no settle and no clean.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aStatusLineChangedBehindTheWindowMovesThePageWhenItIsBack() {
        Prefs(ctx).statusLayout = StatusLayout.default()
        val ctl = openWatched()
        val a = ctl.get()
        val web = all(a.window.decorView).filterIsInstance<WebView>().single()
        fun top() = (web.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin
        val before = top()
        ctl.pause().stop()
        val settings = Robolectric.buildActivity(android.app.Activity::class.java).setup()   // another screen of the app in front
        Prefs(ctx).statusLayout = StatusLayout.default().setSize(StatusItem.CLOCK, 46)          // a size step there
        idle(61_000)                                                                           // the minute's tick
        assertEquals("the page's edges stay while the window is behind", before, top())
        assertTrue("nothing laid out or cleaned over Settings: ${logs("clean")}", logs("clean").isEmpty())
        assertEquals(0, flashes())

        settings.pause().stop()
        ctl.restart().start().resume(); idle(100)
        assertTrue("the page takes the new band as the window is back", top() > before)
        idle(LibbyReadActivity.REFLOW_MS + 500)
        assertEquals("one clean once Libby has laid it out", listOf("clean: the page laid out again"), cleans())
        assertEquals(1, flashes())
    }

    /** A clean that falls due after another screen of the app has come over the window is not posted over that screen. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aCleanFallingDueBehindAnotherScreenIsNotPosted() {
        Prefs(ctx).cleanEvery = 1
        val ctl = openWatched()
        key(ctl.get(), KeyEvent.KEYCODE_PAGE_DOWN)                     // its clean comes with the turn's settle
        ctl.pause().stop()
        Robolectric.buildActivity(android.app.Activity::class.java).setup()
        idle(2_000)
        assertEquals("the turn settled", listOf("turned 1: page 11 of 300, a clean"), logs("turned"))
        assertEquals("but nothing went to the panel over the screen in front", 0, panel.requests.size)
    }

    /**
     * A clean that falls due under any sheet waits for its close, as on the reading screen, not only under the Text sheet:
     * side-button turns under More, or under the full-height status line settings, then one clean as it is closed. An
     * action in the sheet that cleans by itself (Clean the screen) pays what was owed: one clean, not two.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aCleanDueUnderAnySheetWaitsForItsClose() {
        Prefs(ctx).cleanEvery = 2
        val a = openWatched().get()
        menu(a, "More"); idle()
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000); key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        assertEquals(12, FakeLibby.page)
        assertEquals("not flashed over the sheet", 0, flashes())
        assertEquals("but owed to its close", listOf("clean owed to the sheet: every 2 turns"), logs("clean"))
        a.onBackPressed(); idle(500)
        assertEquals(listOf("clean: the sheet closed"), cleans())
        assertEquals(1, flashes())

        menu(a, "More"); tap(a, "Status Line Options"); idle()
        assertTrue("the status line settings are up", "Bottom line" in texts(a))
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000); key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        assertEquals(1, flashes())
        a.onBackPressed(); idle(3_000)
        assertEquals(listOf("clean: the sheet closed", "clean: the sheet closed"), cleans())
        assertEquals(2, flashes())

        menu(a, "More"); idle()
        key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000); key(a, KeyEvent.KEYCODE_PAGE_DOWN); idle(1_000)
        tap(a, "Clean the screen"); idle(3_000)
        assertEquals("Clean the screen, once", "clean: Clean the screen", cleans().last())
        assertEquals(3, flashes())
        menu(a, "More"); a.onBackPressed(); idle(3_000)
        assertEquals("nothing left owed for the next sheet", 3, flashes())
    }

    /** Reset this book on a book already on the defaults changes nothing: Libby does not lay the page out, no clean follows. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun resetOnABookOnTheDefaultsLeavesThePageAlone() {
        val a = openWatched().get()
        menu(a, "Text"); tap(a, "Themes"); tap(a, "Reset this book")
        idle(LibbyReadActivity.TYPE_SETTLE_MS + LibbyReadActivity.REFLOW_MS + 500)
        assertTrue("no layout: ${FakeLibby.scripts}", FakeLibby.applied.isEmpty())
        a.onBackPressed(); idle(3_000)
        assertTrue(cleans().isEmpty())
        assertEquals(0, flashes())

        // a book with its own type: Reset puts the defaults back, laid out once, and the sheet's close cleans once
        menu(a, "Text"); tap(a, "Bold"); idle(LibbyReadActivity.TYPE_SETTLE_MS + 50)
        assertEquals(1, FakeLibby.applied.size)
        tap(a, "Themes"); tap(a, "Reset this book"); idle(LibbyReadActivity.TYPE_SETTLE_MS + 50)
        assertEquals(2, FakeLibby.applied.size)
        assertFalse(FakeLibby.applied.last().getBoolean("bold"))
        assertEquals("", LibbyStore(ctx).typography("9001"))
        a.onBackPressed(); idle(LibbyReadActivity.REFLOW_MS + 500)
        assertEquals(1, flashes())
    }

    // ------------------------------------------------------------------ search, as far as Libby answered

    private fun search(a: LibbyReadActivity, q: String): android.widget.TextView {
        menu(a, "Search")
        val d = ShadowAlertDialog.getLatestAlertDialog()
        all(d.window!!.decorView).filterIsInstance<android.widget.EditText>().single().setText(q)
        d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        // the bar at the foot: its words, then Previous, Next and X
        val root = a.window.decorView.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        val bar = (0 until root.childCount).map { root.getChildAt(it) }.first { v -> all(v).any { it is android.widget.TextView && it.text.toString() == "Next" } }
        return (bar as ViewGroup).getChildAt(0) as android.widget.TextView
    }

    /**
     * "Not found" only when Libby searched the whole book: by its server, or by its own pass through the chapters when
     * that fetched every one, connected or not. No answer, a pass that skipped chapters and a search cut short say so.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aSearchLibbyNeverAnsweredIsNotNotFound() {
        val a = openSkinned().get()
        val hit = """{"i": 0, "excerpt": "the tiger swam", "hitStart": 4, "hitEnd": 9, "chapter": "One", "spine": 3}"""

        online(false); FakeLibby.found = """{"q":"tiger","done":true,"server":false,"spider":false,"results":[]}"""
        var label = search(a, "tiger"); idle(1_000)
        assertEquals("Not connected, so Libby could not search it all.", label.text.toString())

        online(true)
        label = search(a, "tiger"); idle(1_000)
        assertEquals("Libby's search did not finish. Try again.", label.text.toString())

        // Wi-Fi up, Libby's server failing: its own pass went through the chapters it had and skipped the rest
        FakeLibby.found = """{"q":"tiger","done":true,"server":false,"spider":true,"skipped":5,"results":[]}"""
        label = search(a, "tiger"); idle(1_000)
        assertEquals("Libby's search did not finish. Try again.", label.text.toString())
        FakeLibby.found = """{"q":"tiger","done":true,"server":false,"spider":true,"skipped":5,"results":[$hit, $hit, $hit]}"""
        label = search(a, "tiger"); idle(1_000)
        assertEquals("\"tiger\"  1 of 3 so\u00A0far", label.text.toString())

        // offline, with every chapter fetched earlier: Libby's pass skipped none, so its answer is the whole book's
        online(false)
        FakeLibby.found = """{"q":"tiger","done":true,"server":false,"spider":true,"skipped":0,"results":[]}"""
        label = search(a, "tiger"); idle(1_000)
        assertEquals("\"tiger\"  not found in this book", label.text.toString())
        FakeLibby.found = """{"q":"tiger","done":true,"server":false,"spider":true,"skipped":0,"results":[$hit, $hit, $hit]}"""
        label = search(a, "tiger"); idle(1_000)
        assertEquals("\"tiger\"  1 of 3", label.text.toString())
        online(true)

        FakeLibby.found = """{"q":"tiger","done":true,"server":true,"spider":false,"results":[]}"""
        label = search(a, "tiger"); idle(1_000)
        assertEquals("\"tiger\"  not found in this book", label.text.toString())

        // still searching after a minute: the hits so far, said to be so
        FakeLibby.found = """{"q":"tiger","done":false,"server":false,"spider":false,"results":[$hit, $hit]}"""
        label = search(a, "tiger"); idle(LibbyReadActivity.SEARCH_POLL_MS * 20)
        assertEquals("Searching…  2 so\u00A0far", label.text.toString())
        idle(LibbyReadActivity.SEARCH_POLL_MS * LibbyReadActivity.SEARCH_TRIES + 2_000)
        assertEquals("\"tiger\"  1 of 2 so\u00A0far", label.text.toString())
        label.performClick(); idle()
        assertTrue(texts(a).toString(), "\"tiger\"  2 found so\u00A0far" in texts(a))
        assertTrue("Libby's search did not finish, so there may be more." in texts(a))
        a.onBackPressed(); idle()

        // an answer that is not one (Libby's page changed under the skin): not "not found" either
        FakeLibby.found = "null"
        label = search(a, "tiger"); idle(1_000)
        assertEquals("Libby's reader could not search. Try again.", label.text.toString())
    }

    @Test fun howMuchOfTheBookASearchCovered() {
        fun reach(server: Boolean = false, spider: Boolean = false, skipped: Int = 0, hits: Int = 0) = LibbyReadActivity.searchReach(server, spider, skipped, hits)
        assertEquals("the server searched it all", Reach.WHOLE, reach(server = true))
        assertEquals("even when Libby's own pass skipped chapters meanwhile", Reach.WHOLE, reach(server = true, skipped = 3))
        assertEquals("Libby's own pass fetched every chapter (online, or offline from chapters it had fetched before)", Reach.WHOLE, reach(spider = true))
        assertEquals(Reach.WHOLE, reach(spider = true, hits = 4))
        assertEquals("the pass could not fetch some chapters (Wi-Fi up, Libby's server failing; or offline): nothing found is no answer", Reach.NONE, reach(spider = true, skipped = 3))
        assertEquals("and its hits are some of them", Reach.PART, reach(spider = true, skipped = 3, hits = 4))
        assertEquals("given up waiting, with hits", Reach.PART, reach(hits = 4))
        assertEquals("a count of skipped chapters before the pass ended is not an end", Reach.PART, reach(skipped = 1, hits = 4))
        assertEquals("ended with no answer at all", Reach.NONE, reach())
        assertEquals("\"q\"  not found in this book", LibbyReadActivity.noHitsText("q", Reach.WHOLE, false))
        assertEquals("Not connected, so Libby could not search it all.", LibbyReadActivity.noHitsText("q", Reach.NONE, false))
        assertEquals("Libby's search did not finish. Try again.", LibbyReadActivity.noHitsText("q", Reach.NONE, true))
        assertEquals("3 of 12", LibbyReadActivity.hitCount(2, 12, Reach.WHOLE))
        assertEquals("3 of 99+ so\u00A0far", LibbyReadActivity.hitCount(2, 99, Reach.PART))
        assertTrue(LibbyReadActivity.partNote(false).contains("not connected"))
        for (t in listOf(LibbyReadActivity.noHitsText("q", Reach.NONE, false), LibbyReadActivity.noHitsText("q", Reach.NONE, true), LibbyReadActivity.partNote(false), LibbyReadActivity.partNote(true)))
            assertFalse("no em dash: $t", t.contains('\u2014'))
    }

    /** The whole "Return to home" bar is one target: a tap in its gap leaves the book, never falls through to the page. */
    @Test fun theWholeReturnToHomeBarLeavesTheBook() {
        val a = open()
        val bar = all(a.window.decorView).first { it.contentDescription == "Return to home" }
        assertTrue(bar.isClickable)
        bar.performClick()
        assertTrue(a.isFinishing)
    }
}

/**
 * Libby's page for the tests: each script the window runs is answered by [FakeLibby] a moment later, on the main
 * thread, as a WebView answers evaluateJavascript. Nothing reaches Libby.
 */
@Implements(WebView::class)
class FakeLibbyWebView : ShadowWebView() {
    @Implementation
    override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
        val answer = FakeLibby.answer(script)
        Handler(Looper.getMainLooper()).post { callback?.onReceiveValue(answer) }
    }
}

/** Just enough of Libby's reader, through the skin's calls, for the window's own behaviour to be seen. */
object FakeLibby {
    /** The skin's calls as the window made them, less "window.__booked." ("turn(1, false)", "where()", ...). */
    val scripts = mutableListOf<String>()
    /** The typography handed to Libby by each apply, in order. */
    val applied = mutableListOf<JSONObject>()
    var page = 10; var pages = 300; var trouble = false
    /** Try again fails again at once (offline): the part stays in trouble. */
    var stuck = false
    /** Libby's more recent place from another device (percent, chapter, stamp), until it is taken or dropped. */
    var offer: JSONObject? = null
    /** where() says the skin is still turning this many more times. */
    var turningFor = 0
    /** The skin has a turn waiting, so it does not take a held key's repeat. */
    var refuseHeld = false
    var found = """{"done":true,"server":true,"results":[]}"""
    /** The reader's copy for offline reading: whether it can keep one, and how far it is at each asking. */
    var offlineOk = true
    var offlineStates = ArrayDeque<String>()

    fun reset() {
        scripts.clear(); applied.clear(); page = 10; pages = 300; trouble = false; stuck = false; offer = null; turningFor = 0; refuseHeld = false
        found = """{"done":true,"server":true,"results":[]}"""
        offlineOk = true; offlineStates = ArrayDeque()
        LibbyReadActivity.panelFor = null
        com.bookedos.reader.plugin.libby.WebTimers.reset()
    }

    /**
     * The window as a loan opens in it: Libby's pass from a fake Libby service, then its page (this fake) takes the skin,
     * says it is ready, and the page is ours once Libby's reflow has had its time. Needs [FakeLibbyWebView] as the shadow.
     */
    fun open(ctx: android.content.Context, panel: PanelRecorder? = null): ActivityController<LibbyReadActivity> {
        fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        LibbyReadActivity.panelFor = panel?.let { p -> { _ -> p } }
        val http = LibbyTest.FakeHttp()
        http.on("GET", "/open/book/card/111/title/9001", 200, """{"urls":{"web":"https://libbyapp.com/open/loan/111/9001"},"message":"?m=1"}""")
        LibbyPlugin.http = { http }
        val b64 = java.util.Base64.getUrlEncoder().withoutPadding()
        LibbyStore(ctx).identity = b64.encodeToString("{\"alg\":\"none\"}".toByteArray()) + "." +
            b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd-1")).put("exp", System.currentTimeMillis() / 1000 + 7 * 86_400L).toString().toByteArray()) + ".sig"
        val intent = Intent(ctx, LibbyReadActivity::class.java).putExtra("card", "111").putExtra("title", "9001").putExtra("kind", "ebook").putExtra("name", "A Book")
        val ctl = Robolectric.buildActivity(LibbyReadActivity::class.java, intent).setup()
        fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        val web = all(ctl.get().window.decorView).filterIsInstance<WebView>().single()
        // the loan is opened on the window's worker thread: its answer reaches the page through the main thread
        val t0 = System.currentTimeMillis()
        while (shadowOf(web).lastLoadedUrl == null && System.currentTimeMillis() - t0 < 5_000) { Thread.sleep(5); idle(0) }
        assertEquals("https://libbyapp.com/open/loan/111/9001?m=1", shadowOf(web).lastLoadedUrl)
        shadowOf(web).webViewClient.onPageFinished(web, "https://libbyapp.com/open/loan/111/9001")
        // the reflow, then Libby's question about another device's place, which is asked of it a little later
        idle(LibbyReadActivity.REFLOW_MS + LibbyReadActivity.PULL_SETTLE_MS + 500)
        assertTrue("the page is ours", ShadowLog.getLogsForTag("LibbyRead").any { it.msg == "open: the page is ours" })
        scripts.clear(); applied.clear(); ShadowLog.clear()
        return ctl
    }

    fun answer(script: String): String {
        if (script.startsWith("/*")) return "null"                       // the skin going on
        val call = Regex("""window\.__booked\.(\w+\([^)]*\))""").findAll(script).lastOrNull()?.groupValues?.get(1) ?: return "null"
        scripts += if (call.startsWith("apply(")) "apply()" else call
        return when {
            call.startsWith("ready(") -> "true"
            call.startsWith("palette(") -> "true"
            call.startsWith("apply(") -> { applied += JSONObject(script.substringAfter("apply(").substringBeforeLast(")")); "true" }
            call.startsWith("where(") -> JSONObject().put("percent", page.toDouble() / pages).put("chapterLeft", 0.01).put("chapter", "One").put("page", page).put("pages", pages)
                .put("bookmarked", false).put("spine", 3).put("trouble", trouble).put("turning", turningFor-- > 0).put("offer", offer ?: JSONObject.NULL).toString()
            call.startsWith("turn(") -> {
                val held = call.contains("true")
                if (held && refuseHeld) "false" else { page = (page + if (call.startsWith("turn(-")) -1 else 1).coerceIn(1, pages); "true" }
            }
            call.startsWith("retry(") -> { trouble = stuck; "true" }
            call.startsWith("takeOffer(") -> { offer?.let { page = LibbyReadActivity.pageOf(it.optDouble("percent").toFloat(), pages) }; offer = null; "true" }
            call.startsWith("dropOffer(") -> { offer = null; "true" }
            call.startsWith("found(") -> found
            call.startsWith("markAt(") -> "null"
            call.startsWith("link(") -> "\"\""
            call.startsWith("toc(") -> "[]"
            call.startsWith("offline(") -> if (offlineOk) """{"ok":true,"via":"command download"}""" else """{"ok":false,"why":"Libby's reader has no download of its own in this book"}"""
            call.startsWith("offlineState(") -> offlineStates.removeFirstOrNull() ?: """{"stored":false,"progress":-1,"error":""}"""
            else -> "true"
        }
    }

}
