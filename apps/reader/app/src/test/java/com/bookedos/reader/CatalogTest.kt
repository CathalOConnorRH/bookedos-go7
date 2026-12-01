// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Opds
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.ui.CatalogActivity
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PanelClean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch

/**
 * OPDS catalogs against a small server on this machine: a page that arrives after its screen has gone, More tapped twice,
 * a book already in the library, and paging without repeats.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var db: Db
    private lateinit var server: LocalHttp
    /** Paths whose answer waits until the test lets it go. */
    private val held get() = server.held
    private val book = ByteArray(30_000) { (it * 7 % 253).toByte() }
    private val base get() = server.base

    private fun entry(id: String, title: String) = """
        <entry><id>$id</id><title>$title</title><author><name>Jane Austen</name></author>
        <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/get/$id.epub"/>
        </entry>"""
    private fun feed(title: String, next: String?, vararg entries: String) = """<?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom"><title>$title</title>
        ${if (next != null) "<link rel=\"next\" type=\"application/atom+xml\" href=\"$next\"/>" else ""}
        ${entries.joinToString("")}</feed>"""

    @Before fun setUp() {
        db = Db(ctx)
        listOf("books", "catalogs").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
        ShadowToast.reset()
        server = LocalHttp()
        server.serve("/feed", "application/atom+xml") { feed("Austen", "/page2", entry("urn:1", "Emma"), entry("urn:2", "Persuasion")).toByteArray() }
        // the next page repeats Persuasion, as a feed whose order shifted between two requests does
        server.serve("/page2", "application/atom+xml") { feed("Austen", null, entry("urn:2", "Persuasion"), entry("urn:3", "Sanditon")).toByteArray() }
        server.serve("/get/", "application/epub+zip") { book }
        server.serve("/down", "text/plain", code = 500) { "down".toByteArray() }
        server.serve("/root", "application/atom+xml") { """<?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom"><title>Austen</title>
            <entry><id>nav:popular</id><title>Popular</title><link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/feed"/></entry>
            </feed>""".toByteArray() }
        server.serve("/long", "application/atom+xml") { feed("Austen", null, *Array(40) { entry("urn:long:$it", "Volume $it") }).toByteArray() }
        Prefs(ctx).darkMode = false
    }

    @After fun tearDown() { PanelClean.sink = null; server.close(); Prefs(ctx).darkMode = false; Design.setDark(false) }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) { idle(10); Thread.sleep(5) }
        assertTrue("timed out", done())
    }
    private fun hits(path: String) = server.hits(path)
    private fun tapText(a: android.app.Activity, s: String) {
        var v: View = all(a.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == s }
        while (!v.isClickable) v = v.parent as View
        v.performClick()
    }

    /** The catalogs screen, the test catalog opened and its first page shown. */
    private fun opened(path: String = "/feed"): org.robolectric.android.controller.ActivityController<CatalogActivity> {
        db.addCatalog("Austen", base + path, "", "")
        val ctl = Robolectric.buildActivity(CatalogActivity::class.java).setup()
        tapText(ctl.get(), "Austen")
        return ctl
    }

    @Test fun pagingAppendsOnlyWhatIsNew() {
        val cur = Opds.Feed("A", listOf(Opds.Entry("1", "Emma", "", "", emptyList()), Opds.Entry("2", "Persuasion", "", "", emptyList())), "/p2", null, false)
        val more = Opds.Feed("A", listOf(Opds.Entry("2", "Persuasion", "", "", emptyList()), Opds.Entry("3", "Sanditon", "", "", emptyList())), "/p3", null, false)
        val (merged, fresh) = Opds.append(cur, more)
        assertEquals(listOf("Sanditon"), fresh.map { it.title })
        assertEquals(listOf("Emma", "Persuasion", "Sanditon"), merged.entries.map { it.title })
        assertEquals("/p3", merged.next)
        // a page with nothing new ends the paging: a next link that leads back would offer More for ever
        val (again, none) = Opds.append(merged, more)
        assertTrue(none.isEmpty()); assertNull(again.next)
        // entries with no id are told apart by title and link
        val a = Opds.Entry("", "Untitled", "", "", listOf(Opds.Link("", "/x", "", "")))
        val b = Opds.Entry("", "Untitled", "", "", listOf(Opds.Link("", "/y", "", "")))
        assertEquals(1, Opds.append(Opds.Feed("", listOf(a), null, null, false), Opds.Feed("", listOf(a, b), null, null, false)).second.size)
    }

    @Test fun moreTappedTwiceFetchesThePageOnceAndLeavesTheRowsAbove() {
        val ctl = opened(); val a = ctl.get()
        until { "Persuasion" in texts(a) }
        val emmaRow = all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Emma" }
        held["/page2"] = CountDownLatch(1)
        tapText(a, "More"); tapText(a, "More"); idle()
        held["/page2"]!!.countDown()
        until { "Sanditon" in texts(a) }
        idle(200)
        assertEquals("one request for two taps", 1, hits("/page2"))
        assertEquals("each book once", listOf("Emma", "Persuasion", "Sanditon"), texts(a).filter { it in setOf("Emma", "Persuasion", "Sanditon") })
        assertSame("the rows already there were left as they were", emmaRow, all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Emma" })
        assertFalse("no More after the last page", "More" in texts(a))
    }

    @Test fun aBookAlreadyInTheLibraryIsSaidAtOnceWithoutDownloadingIt() {
        db.addBook("$base/get/urn:1.epub", "/p/emma.epub", "Emma", "Jane Austen", "epub", book.size.toLong())
        val ctl = opened(); val a = ctl.get()
        until { "Emma" in texts(a) }
        val row = all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Emma" }.parent.parent as ViewGroup
        (row.getChildAt(1)).performClick(); idle()                 // its Get button
        assertEquals("Already in your library", shadowOf(ShadowDialog.getLatestDialog() as android.app.AlertDialog).title.toString())
        Thread.sleep(200)
        assertEquals("nothing fetched", 0, hits("/get/"))
    }

    // Back twice while a book downloads: the result used to open a dialog on the closed screen, which crashed the app.
    @Test fun aDownloadThatEndsAfterTheScreenClosedSaysSoInAToast() {
        // the same bytes are already on the shelf under another name: the import settles it without the engine
        val kept = File(ctx.filesDir, "books/5.epub").apply { parentFile?.mkdirs(); writeBytes(book) }
        db.addBook("content://downloads/document/5", kept.path, "Persuasion", "Jane Austen", "epub", book.size.toLong())
        val ctl = opened(); val a = ctl.get()
        until { "Persuasion" in texts(a) }
        held["/get/"] = CountDownLatch(1)
        val row = all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Persuasion" }.parent.parent as ViewGroup
        row.getChildAt(1).performClick(); idle()
        assertTrue(texts(a).any { it.startsWith("Downloading Persuasion") })
        @Suppress("DEPRECATION") a.onBackPressed(); @Suppress("DEPRECATION") a.onBackPressed()
        ctl.pause().stop().destroy()
        held["/get/"]!!.countDown()
        until { ShadowToast.getTextOfLatestToast() == "Persuasion is already in your library" }
        assertNull("no dialog on a closed screen", ShadowDialog.getLatestDialog())
        assertTrue("the download is not left in the cache", ctx.cacheDir.listFiles()!!.none { it.name.startsWith("opds-") })
    }

    // Back while a catalog was still loading: its late failure wrote its error, and a "Back to catalogs" button, under
    // the list of catalogs.
    @Test fun aCatalogThatFailsAfterBackLeavesTheListAlone() {
        held["/down"] = CountDownLatch(1)
        val ctl = opened("/down"); val a = ctl.get()
        idle()
        @Suppress("DEPRECATION") a.onBackPressed(); idle()
        held["/down"]!!.countDown()
        Thread.sleep(300); idle(100); Thread.sleep(200); idle(100)
        assertEquals(1, hits("/down"))
        assertTrue("the list: ${texts(a)}", "YOUR CATALOGS" in texts(a))
        assertFalse("Back to catalogs" in texts(a))
        assertFalse(texts(a).any { it.contains("HTTP 500") })
    }

    private fun shown(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    /** The test catalog opened at /root, Popular tapped, and More: three books over two pages, two feeds in. */
    private fun browsed(): org.robolectric.android.controller.ActivityController<CatalogActivity> {
        val ctl = opened("/root"); val a = ctl.get()
        until { "Popular" in texts(a) }
        tapText(a, "Popular")
        until { "Persuasion" in texts(a) }
        tapText(a, "More")
        until { "Sanditon" in texts(a) }
        idle(100)
        return ctl
    }

    // Catalogs > a feed > More, a book opened, Dark picked in the reading screen: back here, the screen was built again in
    // the new palette and opened on the list of catalogs; the feed, the way in and the pages More brought were gone.
    @Test fun darkAppKeepsTheFeedWhereItWas() {
        val ctl = browsed(); val before = ctl.get()
        Prefs(ctx).darkMode = true
        ctl.pause().resume(); idle(100)
        val now = ctl.get()
        assertTrue("built again in the new palette", now !== before && before.isDestroyed && Design.dark)
        assertTrue("the feed's own heading: ${shown(now)}", "Popular" in shown(now))
        assertEquals("its books, More's page included", listOf("Emma", "Persuasion", "Sanditon"), shown(now).filter { it in setOf("Emma", "Persuasion", "Sanditon") })
        assertEquals("shown as they were, not fetched again", 1, hits("/feed"))
        assertEquals(1, hits("/page2"))
        // and the way in is there: Back goes to the feed above, not out of the catalog
        @Suppress("DEPRECATION") now.onBackPressed()
        until { "Popular" in shown(now) && "Emma" !in shown(now) }
        assertEquals(2, hits("/root"))
    }

    // The system may build the screen again from its saved state alone (the process was let go): the same feed, its first
    // page loaded again.
    @Test fun theWayInComesBackFromSavedStateAlone() {
        val ctl = browsed()
        val saved = android.os.Bundle()
        ctl.saveInstanceState(saved)
        val again = Robolectric.buildActivity(CatalogActivity::class.java).setup(saved)
        val a = again.get()
        until { "Emma" in shown(a) }
        assertTrue("Popular" in shown(a))
        assertFalse("YOUR CATALOGS" in shown(a))
        assertEquals("its first page, fetched again", 2, hits("/feed"))
        @Suppress("DEPRECATION") a.onBackPressed()
        until { "Popular" in shown(a) && "Emma" !in shown(a) }
    }

    @Test fun darkAppKeepsTheListWhereItWasScrolled() {
        val ctl = opened("/long"); val before = ctl.get()
        until { "Volume 39" in texts(before) }
        idle(100)
        val list = all(before.window.decorView).filterIsInstance<android.widget.ScrollView>().single()
        list.scrollTo(0, 900); idle()
        assertEquals(900, list.scrollY)
        Prefs(ctx).darkMode = true
        ctl.pause().resume(); idle(100)
        val now = ctl.get()
        assertTrue(now !== before)
        assertEquals("the same place in the list", 900, all(now.window.decorView).filterIsInstance<android.widget.ScrollView>().single().scrollY)
        assertEquals(1, hits("/long"))
    }

    // A download still coming when the screen is built again goes on; a second Get on the new screen does not fetch it
    // again beside it.
    @Test fun aDownloadGoesOnWhenDarkAppRebuildsTheScreen() {
        val kept = File(ctx.filesDir, "books/5.epub").apply { parentFile?.mkdirs(); writeBytes(book) }
        db.addBook("content://downloads/document/5", kept.path, "Emma", "Jane Austen", "epub", book.size.toLong())
        val ctl = opened(); val before = ctl.get()
        until { "Emma" in texts(before) }
        held["/get/"] = CountDownLatch(1)
        fun get(a: android.app.Activity) = (all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Emma" }.parent.parent as ViewGroup).getChildAt(1).performClick()
        get(before); idle()
        Prefs(ctx).darkMode = true
        ctl.pause().resume(); idle(100)
        val now = ctl.get()
        get(now); idle()
        assertEquals("Still downloading Emma", ShadowToast.getTextOfLatestToast())
        held["/get/"]!!.countDown()
        until { ShadowToast.getTextOfLatestToast() == "Emma is already in your library" }
        assertEquals("fetched once", 1, hits("/get/"))
    }
}
