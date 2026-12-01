// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.content.ComponentCallbacks2
import android.graphics.Rect
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.StatusZone
import com.bookedos.reader.epd.EpdBridgeBackend
import com.bookedos.reader.epd.UpdateQuality
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyReadActivity
import com.bookedos.reader.plugin.libby.LibbySignInActivity
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.plugin.libby.WebTimers
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PageView
import com.bookedos.reader.ui.PanelClean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.time.Duration

/**
 * What the performance and battery sweep of 2026-09-26 tightened (reports/sweep-2026-09-26/perf-reader.md): nothing of
 * the reader's runs while it cannot be seen, it holds less while hidden, and a page turn does less twice. None of it
 * changes what the glass shows; the tests elsewhere pin that.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BatteryTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun idle(ms: Long = 0) = if (ms > 0) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) else shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) (0 until v.childCount).forEach { all(v.getChildAt(it), out) }; return out }

    @Before fun setUp() {
        PanelClean.reset()
        Prefs(ctx).statusLayout = StatusLayout.default()
        Prefs(ctx).cleanEvery = 0
    }

    @After fun tearDown() {
        Reading.reset(); PanelClean.reset(); Design.setDark(false)
        FakeLibby.reset()
        LibbyPlugin.http = { com.bookedos.reader.plugin.libby.UrlHttp(LibbyPlugin.USER_AGENT) }
        LibbyStore(ctx).identity = ""
    }

    // ------------------------------------------------------------------ the reading screen

    /** Finding 2: the minute's clock woke the app once a minute behind the home screen, until Android ended the process. */
    @Test fun theReadersClockStopsWhileItCannotBeSeen() {
        val id = Reading.addBook(ctx)
        val ctl = Reading.controller(ctx, id, FakeBook())
        val a = ctl.setup().get(); Reading.settle(a)
        assertTrue("reading: the clock waits for the next minute", a.clockQueued)
        ctl.pause().stop()
        assertFalse("behind the home screen: nothing queued", a.clockQueued)
        idle(3 * 60_000L)
        assertFalse("and nothing wakes it", a.clockQueued)
        ctl.restart().start().resume(); Reading.settle(a)
        assertTrue("back: the clock runs again", a.clockQueued)
    }

    /**
     * Finding 4: hidden, the prefetched pages go (8.5 MB each on the Go 7) and the page on the glass stays; back, both
     * neighbours are drawn ahead again (follow-up, 2026-09-26: the trim also comes with the screen going off, and a turn
     * back just after waking came from the cache before the sweep), so the next turn either way comes from a ready page.
     */
    @Test fun hiddenTheReaderLetsItsPrefetchedPagesGoAndKeepsThePageOnTheGlass() {
        val (a, fake, drawn) = hiddenAndBackOnPageOne()
        a.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)); Reading.settle(a)
        assertEquals(2, a.place.first)
        assertEquals("the turn came from the ready page, not a second render", drawn[2], fake.rendered(2))
    }

    /** The same return, then a turn back: the page before is ready too, as it was before the sweep. */
    @Test fun backFromHiddenATurnBackComesFromTheCache() {
        val (a, fake, drawn) = hiddenAndBackOnPageOne()
        a.onKeyDown(KeyEvent.KEYCODE_PAGE_UP, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_UP)); Reading.settle(a)
        assertEquals(0, a.place.first)
        assertEquals("the turn back came from the ready page, not a second render", drawn[0], fake.rendered(0))
    }

    /**
     * Both neighbours are on their way at once after a return; a turn onto either while it is still being drawn waits for
     * that drawing rather than starting a second one (the engine held on the first, so both are still in flight).
     */
    @Test fun aTurnOntoANeighbourStillBeingDrawnAfterAReturnWaitsForIt() {
        for ((key, target) in listOf(KeyEvent.KEYCODE_PAGE_DOWN to 2, KeyEvent.KEYCODE_PAGE_UP to 0)) {
            val id = Reading.addBook(ctx)
            val fake = FakeBook()
            val ctl = Reading.controller(ctx, id, fake)
            val a = ctl.setup().windowFocusChanged(true).get(); Reading.settle(a)
            a.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)); Reading.settle(a)
            val before = (0..2).map { fake.rendered(it) }
            ctl.pause().stop()
            a.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            val hold = java.util.concurrent.CountDownLatch(1); fake.gate = hold
            ctl.restart().start().resume(); idle()
            a.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)); idle()
            hold.countDown(); fake.gate = null
            Reading.settle(a)
            assertEquals(target, a.place.first)
            assertEquals("turning to $target: each neighbour drawn once for the return, none twice",
                listOf(before[0] + 1, before[1], before[2] + 1), (0..2).map { fake.rendered(it) })
            Reading.reset()
        }
    }

    /**
     * Opens a book, turns to page 1, hides the screen (with the trim Android sends it), and brings it back. Checks on the
     * way that only the page on the glass was kept, and that both neighbours were drawn once more on return. Hands back
     * the screen, the engine and how many times pages 0, 1 and 2 had been drawn by then.
     */
    private fun hiddenAndBackOnPageOne(): Triple<com.bookedos.reader.ui.ReaderActivity, FakeBook, List<Int>> {
        val id = Reading.addBook(ctx)
        val fake = FakeBook()
        val ctl = Reading.controller(ctx, id, fake)
        val a = ctl.setup().windowFocusChanged(true).get(); Reading.settle(a)
        a.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)); Reading.settle(a)
        val here = a.place.first
        assertEquals(1, here)
        assertTrue("the page before, this one and the next: ${a.cachedPages}", a.cachedPages.containsAll(listOf(0, 1, 2)))
        val before = (0..2).map { fake.rendered(it) }
        val page = all(a.window.decorView).filterIsInstance<PageView>().single()
        val onGlass = page.bitmap!!

        ctl.pause().stop()
        a.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals("only the page on the glass is kept", setOf(here), a.cachedPages)
        assertSame(onGlass, page.bitmap)
        assertFalse("the page on the glass is never recycled", onGlass.isRecycled)

        ctl.restart().start().resume(); Reading.settle(a)
        assertEquals("both neighbours drawn ahead again: ${a.cachedPages}", setOf(0, 1, 2), a.cachedPages.toSet())
        val after = (0..2).map { fake.rendered(it) }
        assertEquals("each neighbour drawn once more, the page on the glass not at all", listOf(before[0] + 1, before[1], before[2] + 1), after)
        return Triple(a, fake, after)
    }

    /** A trim with the book in front (memory short for another app) keeps its pages: only a hidden screen lets go. */
    @Test fun aTrimWhileReadingKeepsThePages() {
        val id = Reading.addBook(ctx)
        val a = Reading.open(ctx, id, FakeBook())
        val before = a.cachedPages
        @Suppress("DEPRECATION") a.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(before, a.cachedPages)
    }

    /** Finding 5: a forward turn took the new page's anchor twice, for the furthest page and again for the save. */
    @Test fun aForwardTurnTakesItsPagesAnchorOnce() {
        val id = Reading.addBook(ctx)
        Db(ctx).saveTextChars(id, 18_000)            // counted already: the count's own text reads stay out of this
        val fake = FakeBook()
        val a = Reading.open(ctx, id, fake)
        idle(1_000); Reading.settle(a)
        fake.texts.clear()
        a.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)); Reading.settle(a)
        idle(1_000); Reading.settle(a)
        assertEquals(1, a.place.first)
        assertEquals("the furthest page and the save share one anchor", 1, fake.texted(1))
        val saved = Db(ctx).book(id)!!
        assertEquals("the save still has the page", 1, saved.page)
        assertEquals("and the page's own anchor", fake.pageAnchor(1), saved.anchor)
        assertTrue(saved.anchor.isNotEmpty())
        assertEquals("the furthest page the same one", saved.anchor, Prefs(ctx).furthest(id).third)
    }

    /** Finding 9: the update ring's file is let go with the screen (one was left open per book opened). */
    @Test fun eachReadingScreenLetsItsPanelChannelGo() {
        val id = Reading.addBook(ctx)
        val backend = PanelRecorder()
        val ctl = Reading.controller(ctx, id, FakeBook(), backend)
        val a = ctl.setup().get(); Reading.settle(a)
        assertEquals(0, backend.closed)
        ctl.pause().stop().destroy()
        assertEquals(1, backend.closed)
    }

    // ------------------------------------------------------------------ the update ring

    private fun ringHead(): Int = RandomAccessFile(File(ctx.createDeviceProtectedStorageContext().filesDir, "epd_ring"), "r").use { f ->
        f.channel.map(FileChannel.MapMode.READ_ONLY, 0, 16).order(ByteOrder.LITTLE_ENDIAN).getInt(8)
    }

    @Test fun aClosedRingChannelPostsNothingAndTheRingStaysForTheNext() {
        Robolectric.buildActivity(Activity::class.java).setup()        // a screen of the app in front
        val first = EpdBridgeBackend(ctx)
        assertTrue(first.requestUpdate(Rect(40, 60, 300, 200), UpdateQuality.TEXT))
        val h0 = ringHead()
        first.close()
        assertFalse(first.requestUpdate(Rect(40, 60, 300, 200), UpdateQuality.TEXT))
        assertFalse(first.requestUpdate(Rect(0, 0, 1264, 1680), UpdateQuality.CLEAN))
        assertEquals("nothing posted after the close", h0, ringHead())
        first.close()                                                   // twice is harmless
        val next = EpdBridgeBackend(ctx)
        assertTrue(next.requestUpdate(Rect(40, 60, 300, 200), UpdateQuality.TEXT))
        assertEquals("the next screen carries on the same ring", h0 + 1, ringHead())
        next.close()
    }

    // ------------------------------------------------------------------ the database and the settings

    /** Finding 6: one Db for the process (each screen opened its own and none closed it: the "leaked" warnings). */
    @Test fun oneDbForTheProcess() {
        val screen = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertSame(Db.of(ctx), Db.of(screen))
        assertSame(Db.of(ctx), Db.of(ctx))
    }

    /** Finding 5: the reading screen's ribbon reads bookmarks from memory, and again after any bookmark write by any Db. */
    @Test fun bookmarksAreReadAgainAfterEveryWrite() {
        val db = Db.of(ctx)
        val id = db.addBook("content://x/a", "/x/a.epub", "A", "", "epub", 1)
        val other = db.addBook("content://x/b", "/x/b.epub", "B", "", "epub", 1)
        assertTrue(db.bookmarksOf(id).isEmpty())
        val elsewhere = Db(ctx)                                         // another Db of the process
        val bm = elsewhere.addBookmark(id, 3, -1, "some words here", 28)
        assertEquals(listOf(bm), db.bookmarksOf(id).map { it.id })
        assertSame("nothing written since: no query", db.bookmarksOf(id), db.bookmarksOf(id))
        assertTrue("another book's are its own", db.bookmarksOf(other).isEmpty())
        assertEquals(listOf(bm), db.bookmarksOf(id).map { it.id })
        db.placeBookmark(bm, 4, 30)
        assertEquals(4 to 30, db.bookmarksOf(id).single().let { it.page to it.pages })
        val second = db.addBookmark(id, 9, -1, "more words", 30)
        assertEquals(listOf(bm, second), db.bookmarksOf(id).map { it.id })
        elsewhere.deleteBookmark(bm)
        assertEquals(listOf(second), db.bookmarksOf(id).map { it.id })
        db.deleteBook(id)
        assertTrue(db.bookmarksOf(id).isEmpty())
        assertEquals("the same answers as the query", db.bookmarks(other).map { it.id }, db.bookmarksOf(other).map { it.id })
    }

    /** Finding 5: the status line's settings are parsed once while they stay the same, and each read is its own copy. */
    @Test fun theStatusLineIsParsedOnceAndEachReadIsItsOwn() {
        val p = Prefs(ctx)
        p.statusLayout = StatusLayout.default().remove(StatusItem.CLOCK)
        val before = Prefs.statusLayoutParses.get()
        val one = p.statusLayout
        val two = Prefs(ctx).statusLayout
        repeat(5) { p.statusLayout }
        assertTrue("parsed at most once: ${Prefs.statusLayoutParses.get() - before}", Prefs.statusLayoutParses.get() - before <= 1)
        assertEquals(one, two)
        assertNotSame(one, two)
        assertFalse(one.shows(StatusItem.CLOCK))
        one.move(StatusItem.CLOCK, StatusZone.TOP_LEFT)                // changed in place, as the status line settings do
        assertFalse("a change to one read is not the next read's", p.statusLayout.shows(StatusItem.CLOCK))
        p.statusLayout = one
        assertTrue("a new value is read at once", p.statusLayout.shows(StatusItem.CLOCK))
        assertEquals(StatusLayout.default().remove(StatusItem.CLOCK).move(StatusItem.CLOCK, StatusZone.TOP_LEFT), Prefs(ctx).statusLayout)
    }

    // ------------------------------------------------------------------ Libby's reader

    private var pauses = 0
    private var resumes = 0
    private fun recordTimers() { WebTimers.pause = { pauses++ }; WebTimers.resume = { resumes++ } }
    private fun web(a: LibbyReadActivity) = all(a.window.decorView).filterIsInstance<WebView>().single()

    /**
     * Finding 1: left behind the home screen, Libby's page and the web engine kept ticking every 13 to 20 s (about 120 ms
     * of CPU a minute) for over an hour. Now they pause once the window has been out of sight a while, and run again as
     * it comes back; the clock stops with it (finding 2).
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun libbysPageAndTimersPauseBehindTheHomeScreenAndRunAgainOnReturn() {
        recordTimers()
        val ctl = FakeLibby.open(ctx)
        val a = ctl.get(); val web = web(a)
        assertTrue(a.clockQueued)
        ctl.pause().stop()
        assertFalse("the clock stops with the window", a.clockQueued)
        assertFalse("not at once: the marks sent on leaving have time to go", shadowOf(web).wasOnPauseCalled())
        assertEquals(0, pauses)
        idle(LibbyReadActivity.WEB_PAUSE_AFTER_MS + 100)
        assertTrue("then Libby's page pauses", shadowOf(web).wasOnPauseCalled())
        assertEquals("and the web engine's timers", 1, pauses)
        assertTrue(WebTimers.paused)
        idle(10 * 60_000L)
        assertEquals("once", 1, pauses)

        ctl.restart().start().resume(); idle()
        assertTrue(shadowOf(web).wasOnResumeCalled())
        assertEquals(1, resumes)
        assertFalse(WebTimers.paused)
        assertTrue(a.clockQueued)
    }

    /** Back within the grace period (a glance at another screen): nothing was paused, so nothing is resumed. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aQuickReturnPausesNothing() {
        recordTimers()
        val ctl = FakeLibby.open(ctx)
        val web = web(ctl.get())
        ctl.pause().stop()
        idle(LibbyReadActivity.WEB_PAUSE_AFTER_MS / 2)
        ctl.restart().start().resume()
        idle(LibbyReadActivity.WEB_PAUSE_AFTER_MS * 2)
        assertFalse(shadowOf(web).wasOnPauseCalled())
        assertEquals(0 to 0, pauses to resumes)
    }

    /**
     * The timers are the whole process's: while the library sign-in (a web page of its own) is in front, the reading
     * window behind it pauses only its own page, and the sign-in never pauses them itself. A sign-in started while they
     * are paused runs them again.
     */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun theSignInsPageKeepsTheTimersRunning() {
        recordTimers()
        val ctl = FakeLibby.open(ctx)
        ctl.pause()
        val signIn = Robolectric.buildActivity(LibbySignInActivity::class.java).setup()
        ctl.stop()
        idle(LibbyReadActivity.WEB_PAUSE_AFTER_MS + 100)
        assertTrue("the reading window's own page pauses", shadowOf(web(ctl.get())).wasOnPauseCalled())
        assertEquals("the timers do not: the sign-in's page needs them", 0, pauses)
        signIn.pause().stop()
        idle(LibbyReadActivity.WEB_PAUSE_AFTER_MS + 100)
        assertEquals(0, pauses)

        // the window alone behind the home screen: paused; then a sign-in comes up (from the shelf): running again
        ctl.restart().start().resume(); ctl.pause().stop()
        idle(LibbyReadActivity.WEB_PAUSE_AFTER_MS + 100)
        assertEquals(1, pauses)
        Robolectric.buildActivity(LibbySignInActivity::class.java).setup()
        assertEquals(1, resumes)
        assertFalse(WebTimers.paused)
    }

    /** A window closed while its page had paused the timers runs them again first: a destroyed page cannot. */
    @Config(sdk = [35], shadows = [FakeLibbyWebView::class])
    @Test fun aWindowClosedWhilePausedLeavesTheTimersRunning() {
        recordTimers()
        val closing = PanelRecorder()
        val ctl = FakeLibby.open(ctx, closing)
        ctl.pause().stop()
        idle(LibbyReadActivity.WEB_PAUSE_AFTER_MS + 100)
        assertEquals(1, pauses)
        ctl.destroy()
        assertEquals(1, resumes)
        assertFalse(WebTimers.paused)
        assertEquals("its update ring channel let go too", 1, closing.closed)
    }
}
