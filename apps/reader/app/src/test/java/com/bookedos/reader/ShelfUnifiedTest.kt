// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.epd.UpdateQuality
import com.bookedos.reader.plugin.libby.LibbyActivity
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyReadActivity
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.plugin.libby.TitleInfo
import com.bookedos.reader.ui.AddBooksActivity
import com.bookedos.reader.ui.CatalogActivity
import com.bookedos.reader.ui.LibraryActivity
import com.bookedos.reader.ui.PanelClean
import com.bookedos.reader.ui.ShelfItem
import com.bookedos.reader.ui.ShelfList
import com.bookedos.reader.ui.Source
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.util.Base64

/**
 * The shelf as one list (2026-09-24): "There is no more tabs. All it shows is books borrowed, downloaded, or on hold
 * (these can be libby, web catalog, and local books). The books shown show their source ... there will be a filter",
 * the search with Add books beside it, the Add books screen, no bar at the foot, and three views; each change that swaps
 * the shelf is cleaned once (ghosting).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
class ShelfUnifiedTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val http = LibbyTest.FakeHttp()
    private lateinit var db: Db
    private lateinit var store: LibbyStore
    private val asked = java.util.Collections.synchronizedList(mutableListOf<Pair<android.graphics.Rect, UpdateQuality>>())

    /** Libby's shelf: one card; Pride and Prejudice (downloaded here) and Middlemarch (read in Libby's reader) on loan, Circe on hold. */
    private val shelf = """{"result":"synchronized",
      "cards":[{"cardId":"111","advantageKey":"lapl","library":{"name":"Los Angeles Public Library"},"lendingPeriods":{"book":{"preference":[14,"days"]}}}],
      "loans":[{"id":"9001","cardId":"111","title":"Pride and Prejudice","firstCreatorName":"Jane Austen","expireDate":"2099-10-07T16:00:00Z","type":{"id":"ebook"},"formats":[{"id":"ebook-epub-open"}]},
               {"id":"9003","cardId":"111","title":"Middlemarch","firstCreatorName":"George Eliot","expireDate":"2099-10-09T16:00:00Z","type":{"id":"ebook"},"formats":[{"id":"ebook-epub-adobe"},{"id":"ebook-overdrive"}]}],
      "holds":[{"id":"9002","cardId":"111","title":"Circe","firstCreatorName":"Madeline Miller","type":{"id":"ebook"},"isAvailable":false,"holdListPosition":3,"estimatedWaitDays":21}]}"""

    @Before fun setUp() {
        db = Db(ctx)
        listOf("books", "highlights", "bookmarks", "collections", "collection_books", "plugin_books").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        db.addBook("content://x/pi", "/p/pi.epub", "Life of Pi", "Yann Martel", "epub", 1)
        db.addBook("https://www.gutenberg.org/ebooks/1342.epub3.images", "/p/frank.epub", "Frankenstein", "Mary Shelley", "epub", 1)
        val pride = db.addBook("libby:111/9001", "/p/pride.epub", "Pride and Prejudice", "Jane Austen", "epub", 1)
        db.setPluginBook(pride, "libby", "111/9001", System.currentTimeMillis() + 5 * 86_400_000L)
        store = LibbyStore(ctx); store.unlink(); store.enabled = true; store.slowUntil = 0L
        val b64 = Base64.getUrlEncoder().withoutPadding()
        store.identity = "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd-1")).put("exp", System.currentTimeMillis() / 1000 + 7 * 86_400).toString().toByteArray()) + ".s"
        // fetched just now: the shelf asks Libby nothing
        store.shelfJson = shelf
        Prefs(ctx).apply { librarySort = "title"; libraryView = "list"; shelfSource = ""; darkMode = false }
        LibbyPlugin.http = { http }
        PanelClean.reset(); PanelClean.sink = { _, r, q -> asked += android.graphics.Rect(r) to q }
    }

    @After fun tearDown() { PanelClean.sink = null; store.unlink(); store.enabled = false; Prefs(ctx).apply { shelfSource = ""; libraryView = "list"; librarySort = "recent" } }

    private fun idle(ms: Long = 10) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(a: Activity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun texts(v: android.view.View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun open(): LibraryActivity = Robolectric.buildActivity(LibraryActivity::class.java).setup().windowFocusChanged(true).get().also { idle() }
    private fun described(a: Activity, prefix: String) = all(a.window.decorView).first { it.contentDescription?.toString()?.startsWith(prefix) == true }
    /** [a]'s menu under the view described [button], and [label] tapped in it. */
    private fun choose(a: Activity, button: String, label: String) {
        described(a, button).performClick(); idle()
        val pop = ShadowApplication.getInstance().latestPopupWindow
        all(pop.contentView).first { it.isClickable && it.contentDescription?.toString()?.let { d -> d == label || d == "$label, chosen" } == true }.performClick()
        idle(PanelClean.AFTER_DIALOG_MS + 50)
    }
    /** The row (or cell) for [title]: the view that takes its tap. */
    private fun item(a: Activity, title: String): View = all(a.window.decorView).first { it.isClickable && it.contentDescription?.toString()?.startsWith("$title, ") == true }

    @Test fun everySourceIsOnOneShelfAndSaysWhichItIs() {
        val a = open()
        val t = texts(a)
        assertTrue("no tabs: $t", all(a.window.decorView).none { it.contentDescription?.toString()?.endsWith(" tab") == true })
        for (title in listOf("Life of Pi", "Frankenstein", "Pride and Prejudice", "Middlemarch", "Circe")) assertTrue("$title: $t", title in t)
        assertEquals("a loan downloaded here shows once, as the book it is", 1, all(a.window.decorView).count { it.isClickable && it.contentDescription?.toString()?.startsWith("Pride and Prejudice, ") == true })
        assertTrue(t.toString(), t.any { it.startsWith("Local  ·  EPUB") })
        assertTrue(t.toString(), t.any { it.startsWith("Web Catalog  ·  EPUB") })
        assertTrue("a Libby book says when it is due: $t", t.any { it.startsWith("Libby  ·  Due in ") && it.contains("EPUB") })
        assertTrue("a loan read in Libby's reader too: $t", t.count { it.startsWith("Libby  ·  Due ") } == 2)
        assertTrue("holds in their own section: $t", "ON HOLD  ·  1" in t && "Libby  ·  3rd in line  ·  about 3 weeks" in t)
        assertTrue("four books, the hold apart: $t", "LIBRARY  ·  4 BOOKS" in t)
        assertFalse("nothing about DRM: $t", t.any { it.contains("DRM") || it.contains("reads in Libby") || it.contains("read in Libby") })
        assertTrue("Libby was asked nothing: ${http.paths()}", http.sent.isEmpty())
    }

    @Test fun theSearchFieldTakesMostOfTheRowWithAddBooksBesideItAndThereIsNoFoot() {
        val a = open()
        val v = a.window.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1264, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 1264, 1680)
        val field = all(v).filterIsInstance<EditText>().single().parent as View
        val add = described(a, "Add books")
        assertEquals("side by side", field.parent, add.parent)
        assertTrue("the search takes most of the row", field.width > add.width * 2)
        assertEquals("Search your books", all(v).filterIsInstance<EditText>().single().hint.toString())
        for (gone in listOf("Catalogs", "Add a folder")) assertTrue("no $gone at the foot", all(v).none { it.contentDescription == gone })
    }

    @Test fun theSourceFilterNarrowsTheShelfAndIsCleanedOnce() {
        val a = open()
        asked.clear()
        choose(a, "Source", "Web Catalog")
        var t = texts(a)
        assertTrue(t.toString(), "Frankenstein" in t && "Life of Pi" !in t && "Circe" !in t)
        assertTrue(t.toString(), "WEB CATALOG  ·  1 BOOK" in t)
        assertEquals("Source: Web Catalog", described(a, "Source").contentDescription)
        assertEquals("one clean, as the menu goes: $asked", listOf(UpdateQuality.CLEAN), asked.map { it.second })
        asked.clear()
        choose(a, "Source", "Libby")
        t = texts(a)
        assertTrue(t.toString(), "Pride and Prejudice" in t && "Middlemarch" in t && "Circe" in t && "Frankenstein" !in t)
        choose(a, "Source", "All sources")
        assertEquals("Source: all", described(a, "Source").contentDescription)
        assertEquals("", Prefs(ctx).shelfSource)
        // the menu counts each source
        described(a, "Source").performClick(); idle()
        val menu = all(ShadowApplication.getInstance().latestPopupWindow.contentView).filterIsInstance<TextView>().map { it.text.toString() }
        assertEquals("the books, as the heading counts them (a hold is not one yet)", listOf("All sources", "4", "Local", "1", "Libby", "2", "Web Catalog", "1"), menu)
    }

    @Test fun threeViewsEachCleanedOnce() {
        val a = open()
        asked.clear()
        choose(a, "View", "Grid")
        assertEquals("grid", Prefs(ctx).libraryView)
        assertEquals("View: Grid", described(a, "View").contentDescription)
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second }); asked.clear()
        var g = texts(a)
        assertTrue("the grid: the source with the format beside it: $g", "Local  ·  EPUB" in g)
        assertTrue("where each stands, as a chip on its cover: $g", "UNREAD" in g && "3RD IN LINE" in g)
        assertFalse("not in the lines as well: $g", g.any { it.contains("% completed") })
        // a Libby loan read in Libby's reader has its own chip (2026-09-24: "not appearing on libby books"), in its
        // own cell: UNREAD before it has been read here, then how far, with the bar under its cover
        fun cell(title: String) = all(item(a, title)).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(cell("Middlemarch").toString(), "UNREAD" in cell("Middlemarch"))
        com.bookedos.reader.plugin.libby.LibbyStore(ctx).setReadPercent("9003", 37)
        choose(a, "View", "List"); choose(a, "View", "Grid"); asked.clear()
        assertTrue(cell("Middlemarch").toString(), "37% COMPLETED" in cell("Middlemarch"))
        g = texts(a)
        // the chips switched off (Settings): said in the lines
        Prefs(ctx).coverStatus = false
        val b = open(); choose(b, "View", "Grid"); g = texts(b)
        assertFalse(g.toString(), "UNREAD" in g)
        assertTrue(g.toString(), g.any { it.startsWith("Local  ·  EPUB\n0% completed") })
        assertTrue("the loan's in its lines: $g", g.any { it.startsWith("Libby  ·  Due in ") && it.endsWith("\n37% completed") })
        Prefs(ctx).coverStatus = true; asked.clear()
        choose(a, "View", "Compact")
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second }); asked.clear()
        val t = texts(a)
        assertTrue("compact: the author and the source under the title: $t", "Yann Martel  ·  Local  ·  EPUB" in t)
        assertTrue("a Libby loan's end: $t", t.any { it.startsWith("George Eliot  ·  Libby  ·  Due in ") })
        assertTrue("a hold's place at the right: $t", "3rd in line" in t)
        choose(a, "View", "List")
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second })
    }

    @Test fun theSearchFindsEveryKindOfBook() {
        val a = open()
        val field = all(a.window.decorView).filterIsInstance<EditText>().single()
        asked.clear()
        field.setText("circe"); idle()
        var t = texts(a)
        assertTrue(t.toString(), "Circe" in t && "Life of Pi" !in t)
        assertTrue("a partial, never a flash: $asked", asked.all { it.second == UpdateQuality.TEXT } && asked.isNotEmpty())
        field.setText("eliot"); idle()
        t = texts(a)
        assertTrue(t.toString(), "Middlemarch" in t && "Circe" !in t)
        assertTrue("Libby was asked nothing", http.sent.isEmpty())
    }

    @Test fun libbysBooksDoWhatLibbyDoes() {
        LibbyPlugin.records["9003"] = TitleInfo("9003", "Middlemarch", "George Eliot", "", "ebook", emptyList(), description = "A study of provincial life.")
        LibbyPlugin.records["9002"] = TitleInfo("9002", "Circe", "Madeline Miller", "", "ebook", emptyList(), description = "A witch.")
        val a = open()
        // a loan read in Libby's reader: a tap reads it, here
        item(a, "Middlemarch").performClick(); idle()
        val started = shadowOf(a).nextStartedActivity
        assertEquals(LibbyReadActivity::class.java.name, started.component!!.className)
        assertEquals("9003", started.getStringExtra("title"))
        assertTrue("the shelf's recent order takes it in", store.openedAt("9003") > 0)
        // its details on a long press: Return
        item(a, "Middlemarch").performLongClick(); idle()
        val loan = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        assertEquals("Return", loan.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).text.toString())
        loan.dismiss(); idle()
        // a hold: its details, Cancel hold
        item(a, "Circe").performClick(); idle()
        val hold = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        assertEquals("Cancel hold", hold.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).text.toString())
        hold.dismiss(); idle()
        // a book a Libby loan brought: its menu reaches the loan
        item(a, "Pride and Prejudice").performLongClick(); idle()
        val menu = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        val items = (0 until menu.listView.adapter.count).map { menu.listView.adapter.getItem(it).toString() }
        assertTrue(items.toString(), "Libby loan…" in items)
        assertTrue("nothing was sent: ${http.paths()}", http.sent.isEmpty())
    }

    /**
     * The quiet refresh failing (offline, the stored shelf five minutes old) is not said at the foot of the shelf on every
     * return (review, S4).
     */
    @Test fun aQuietRefreshThatFailsSaysNothingOnTheShelf() {
        ctx.getSharedPreferences(LibbyStore.FILE, 0).edit().putLong("shelfAt", 1L).commit()
        http.offline("GET", "/chip/sync")
        val a = open()
        val end = System.currentTimeMillis() + 5_000
        while (http.sent.isEmpty() && System.currentTimeMillis() < end) { Thread.sleep(15); idle() }
        Thread.sleep(100); idle(50)
        assertEquals(listOf("GET /chip/sync"), http.paths())
        assertFalse("nothing at the foot: ${texts(a)}", texts(a).any { it.contains("No connection") })
    }

    /** The Libby screen says when its loans and holds are kept off the shelf, with the switch at hand (review, S5). */
    @Test fun theLibbyScreenSaysWhenItsBooksAreNotOnTheShelf() {
        store.enabled = false
        val l = Robolectric.buildActivity(LibbyActivity::class.java).setup().windowFocusChanged(true).get(); idle()
        assertTrue(texts(l).toString(), "Your Libby loans and holds are not on your shelf." in texts(l))
        all(l.window.decorView).filterIsInstance<TextView>().first { it.text == "Show them" }.performClick(); idle()
        assertTrue(store.enabled)
        assertFalse(texts(l).toString(), "Your Libby loans and holds are not on your shelf." in texts(l))
    }

    @Test fun withLibbyOffItsLoansAndHoldsAreNotShown() {
        store.enabled = false
        val t = texts(open())
        assertTrue("its downloaded book stays: $t", "Pride and Prejudice" in t)
        assertFalse(t.toString(), "Middlemarch" in t || "Circe" in t || "ON HOLD  ·  1" in t)
    }

    @Test fun addBooksOpensItsScreenWithTheThreeWaysIn() {
        val a = open()
        described(a, "Add books").performClick(); idle()
        val intent = shadowOf(a).nextStartedActivityForResult
        assertEquals(AddBooksActivity::class.java.name, intent.intent.component!!.className)
        val ctl = Robolectric.buildActivity(AddBooksActivity::class.java, intent.intent).setup().windowFocusChanged(true)
        val add = ctl.get()
        val t = texts(add)
        assertTrue(t.toString(), "Add books" in t)
        assertTrue("Local, Libby, Web Catalog, in that order: $t", t.indexOf("Local") in 0 until t.indexOf("Libby") && t.indexOf("Libby") < t.indexOf("Web Catalog"))
        assertTrue("a way back", all(add.window.decorView).any { it is com.bookedos.reader.ui.Design.IconButton && it.icon == com.bookedos.reader.ui.Design.Icon.BACK })
        described(add, "Libby.").performClick(); idle()
        assertEquals(LibbyActivity::class.java.name, shadowOf(add).nextStartedActivity.component!!.className)
        described(add, "Web Catalog.").performClick(); idle()
        assertEquals(CatalogActivity::class.java.name, shadowOf(add).nextStartedActivity.component!!.className)
        // Local is split in two (2026-09-24 evening): File, the document picker, and Folder, the folder picker
        assertFalse("Local's heading is not a button of its own", all(add.window.decorView).any { it.contentDescription?.startsWith("Local.") == true })
        assertFalse("no link for a folder any more: Folder is beside File", "Add a whole folder instead" in t)
        val file = all(add.window.decorView).first { it.contentDescription == "File" }; val folder = all(add.window.decorView).first { it.contentDescription == "Folder" }
        // an icon and a word each, no line under them saying what a file or a folder is (2026-09-24 night)
        for (gone in listOf("One book or several", "Every book inside it")) assertFalse("no \"$gone\"", gone in t)
        assertEquals("File's half: its icon and its name", listOf("File"), texts(file))
        assertEquals("Folder's half: its icon and its name", listOf("Folder"), texts(folder))
        val xy = { v: android.view.View -> IntArray(2).also { v.getLocationOnScreen(it) } }
        assertEquals("side by side", xy(file)[1], xy(folder)[1]); assertTrue("File first", xy(file)[0] < xy(folder)[0])
        assertEquals("halves", file.width.toFloat(), folder.width.toFloat(), 2f)
        folder.performClick(); idle()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, shadowOf(add).nextStartedActivityForResult.intent.action)
        // what is picked goes back to the shelf, which adds it
        file.performClick(); idle()
        val picker = shadowOf(add).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
        shadowOf(add).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(Uri.parse("content://x/new.epub")))
        assertTrue("Add books closes itself", add.isFinishing)
        val result = shadowOf(add).resultIntent
        assertEquals(AddBooksActivity.FILES, result.getStringExtra(AddBooksActivity.EXTRA_KIND))
        assertEquals(Uri.parse("content://x/new.epub"), result.data)
    }

    @Test fun sourcesAreToldByWhereABookCameFrom() {
        fun b(uri: String) = Db.Book(1, uri, "/p", "T", "", "epub", 0, 0, 0, 0, 0, -1, 0f, false, "", "")
        assertEquals(Source.LOCAL, ShelfList.sourceOf(b("content://com.android.externalstorage/doc/1"), emptySet()))
        assertEquals(Source.LOCAL, ShelfList.sourceOf(b("file:///sdcard/Books/a.epub"), emptySet()))
        assertEquals(Source.WEB, ShelfList.sourceOf(b("https://standardebooks.org/ebooks/x.epub"), emptySet()))
        assertEquals(Source.WEB, ShelfList.sourceOf(b("http://192.168.1.10:8080/get/epub/3"), emptySet()))
        assertEquals(Source.LIBBY, ShelfList.sourceOf(b("libby:111/9001"), emptySet()))
        assertEquals(Source.LIBBY, ShelfList.sourceOf(b("content://x/1"), setOf(1L)))
        assertEquals("Loan ended", ShelfList.loanLine(1L)); assertNull(ShelfList.loanLine(0L))
        val finished = ShelfItem.Book(b("content://x").apply { finished = true; opened = 5 }, Source.LOCAL)
        assertEquals("Finished", ShelfList.badge(finished)); assertFalse(finished.current)
        // the grid's chips: a Libby loan says how far once read here (its place in Libby's reader), and UNREAD before, as a
        // book does (2026-09-24: the chip was "not appearing on libby books")
        val web = listOf(com.bookedos.reader.plugin.libby.Format(com.bookedos.reader.plugin.libby.Format.WEB_READER, "OverDrive Read"))
        val loan = com.bookedos.reader.plugin.libby.Loan(TitleInfo("9", "T", "", "", "ebook", web), "111", 0L)
        assertEquals("24% COMPLETED", ShelfList.chip(ShelfItem.LibbyLoan(loan, opened = 5, read = 24)))
        assertEquals("FINISHED", ShelfList.chip(ShelfItem.LibbyLoan(loan, opened = 5, read = 100)))
        assertEquals("opened here, at its start", "STARTED", ShelfList.chip(ShelfItem.LibbyLoan(loan, opened = 5, read = 0)))
        assertEquals("not opened here yet", "UNREAD", ShelfList.chip(ShelfItem.LibbyLoan(loan)))
        // a loan this app can never open: what it is, not UNREAD for the whole loan (review, F1)
        val listen = com.bookedos.reader.plugin.libby.Loan(TitleInfo("8", "A", "", "", "audiobook", emptyList()), "111", 0L)
        assertEquals("AUDIOBOOK", ShelfList.chip(ShelfItem.LibbyLoan(listen)))
        val kindle = com.bookedos.reader.plugin.libby.Loan(TitleInfo("7", "K", "", "", "ebook", listOf(com.bookedos.reader.plugin.libby.Format("ebook-kindle", "Kindle", lockedIn = true))), "111", 0L)
        assertEquals("IN LIBBY", ShelfList.chip(ShelfItem.LibbyLoan(kindle)))
        assertEquals("Finished", ShelfList.badge(ShelfItem.LibbyLoan(loan, opened = 5, read = 100)))
        // a loan kept for reading offline: the mark on its cover says so (2026-10-20), its line only while it is still coming
        assertFalse(ShelfList.detail(ShelfItem.LibbyLoan(loan, offline = 100)).contains("Download"))
        assertTrue(ShelfList.detail(ShelfItem.LibbyLoan(loan, offline = 40)).contains("Downloading 40%"))
        assertTrue(ShelfList.gridLines(ShelfItem.LibbyLoan(loan, offline = 0)).contains("Downloading"))
        assertFalse(ShelfList.detail(ShelfItem.LibbyLoan(loan)).contains("Download"))
        assertEquals("UNREAD", ShelfList.chip(ShelfItem.Book(b("content://y"), Source.LOCAL)))
        assertEquals("FINISHED", ShelfList.chip(finished))
    }
}
