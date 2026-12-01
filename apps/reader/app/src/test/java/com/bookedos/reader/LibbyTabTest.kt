// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.plugin.libby.SearchFilters
import com.bookedos.reader.ui.LibraryActivity
import com.bookedos.reader.plugin.libby.LibbyActivity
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
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The Libby tab against a fake Libby: the shelf, a search on the search key, a hold placed only after asking, borrowing
 * with Libby's own period and the catalog's live numbers, what a failed change reads as, a "whoa", downloads, details,
 * the filters and paging.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibbyTabTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val http = LibbyTest.FakeHttp()
    private lateinit var store: LibbyStore

    private val shelf = """{"result":"synchronized",
      "cards":[{"cardId":"111","advantageKey":"lapl","library":{"name":"Los Angeles Public Library"},"lendingPeriods":{"book":{"preference":[14,"days"]}}}],
      "loans":[{"id":"9001","cardId":"111","title":"Pride and Prejudice","firstCreatorName":"Jane Austen","expireDate":"2099-10-07T16:00:00Z","type":{"id":"ebook"},"formats":[{"id":"ebook-epub-adobe"}]}],
      "holds":[{"id":"9002","cardId":"111","title":"Circe","firstCreatorName":"Madeline Miller","type":{"id":"ebook"},"isAvailable":false,"holdListPosition":3,"estimatedWaitDays":21}]}"""

    private val addBook = LibbyPlugin.addBook
    /** The files the fake import was handed, as they were then (the tab deletes its copy afterwards). */
    private val imported = java.util.Collections.synchronizedList(mutableListOf<ByteArray>())

    @Before fun setUp() {
        listOf("books", "plugin_books").forEach { Db(ctx).writableDatabase.execSQL("DELETE FROM $it") }
        store = LibbyStore(ctx); store.unlink(); store.enabled = true; store.slowUntil = 0L; store.filters = SearchFilters()
        // the engine that checks a book opens is native: the import is faked, and records what it was given
        LibbyPlugin.addBook = { c, db, f, name, source ->
            imported += f.readBytes()
            com.bookedos.reader.data.Importer.Result.Added(db.addBook(source, java.io.File(c.filesDir, name).path, name.substringBeforeLast('.'), "", name.substringAfterLast('.'), f.length()), name)
        }
        val b64 = Base64.getUrlEncoder().withoutPadding()
        store.identity = "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd-1")).put("exp", System.currentTimeMillis() / 1000 + 7 * 86_400).toString().toByteArray()) + ".s"
        LibbyPlugin.http = { http }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
    }

    @After fun tearDown() {
        PanelClean.sink = null; store.unlink(); store.enabled = false; store.slowUntil = 0L; store.filters = SearchFilters()
        LibbyPlugin.addBook = addBook; LibbyPlugin.now = System::currentTimeMillis
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for $what"); Thread.sleep(15); idle() }
    }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    /** Design.pickDialog's rows in [d], top to bottom: the Subjects list. */
    private fun picks(d: android.app.Dialog): List<TextView> =
        all(all(d.window!!.decorView).filterIsInstance<com.bookedos.reader.ui.InkScroll>().single()).filterIsInstance<TextView>()
    private fun texts(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }

    /** The shelf in front, with its window's focus, as on the device: cleans go only to the screen in front (PanelClean). */
    /** The screen each test's activity was built with, so it can be left as Back leaves it ([leave]). */
    private val ctls = HashMap<android.app.Activity, org.robolectric.android.controller.ActivityController<*>>()
    /** The Libby screen (Add books, Libby), in front. */
    private fun open(): LibbyActivity = Robolectric.buildActivity(LibbyActivity::class.java).setup().windowFocusChanged(true).also { ctls[it.get()] = it }.get()
    /** The shelf, in front: Libby's loans and holds among the books. */
    private fun openShelf(): LibraryActivity = Robolectric.buildActivity(LibraryActivity::class.java).setup().windowFocusChanged(true).also { ctls[it.get()] = it }.get()
    /** [a] left, as Back leaves it: finished and destroyed. */
    private fun leave(a: android.app.Activity) { a.finish(); ctls[a]?.pause()?.stop()?.destroy(); idle() }
    private fun tap(a: android.app.Activity, label: String) { all(a.window.decorView).filterIsInstance<TextView>().first { it.text == label }.performClick(); idle() }
    private fun search(a: android.app.Activity, q: String) = all(a.window.decorView).filterIsInstance<EditText>().single().apply { setText(q); onEditorAction(EditorInfo.IME_ACTION_SEARCH) }
    /** The dialog that opens after [before], once the worker has what it needs to ask. */
    private fun nextDialog(before: android.app.Dialog?): android.app.AlertDialog {
        waitFor("the question") { ShadowDialog.getLatestDialog().let { it != null && it !== before && it.isShowing } }
        return ShadowDialog.getLatestDialog() as android.app.AlertDialog
    }
    /** A dialog's words: its message, or the words of its laid-out content (a loan's, 2026-10-16), a line each. */
    private fun android.app.AlertDialog.say() = shadowOf(this).message?.toString()?.ifEmpty { null } ?: dialogTexts(this).joinToString("\n")
    private fun android.app.AlertDialog.yes() = getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
    /** What changes the account: every request but the reads (a GET, and the catalog's availability, a POST that only asks). */
    private fun posts() = http.paths().filter { !it.startsWith("GET") && !it.endsWith("/media/availability") }
    /** The catalog's live numbers for one title, as the answer to the availability call made before its Borrow question. */
    private fun live(id: String, fields: String) = http.on("POST", "/libraries/lapl/media/availability", 200, """{"items":[{"id":"$id",$fields}]}""")
    /** The row that shows [title]: tapping it opens its dialog. */
    private fun row(a: android.app.Activity, title: String) = all(a.window.decorView).filterIsInstance<TextView>().first { it.text == title }.parent.parent as View
    private fun borrowBody() = JSONObject(http.sent.first { it.method == "POST" && it.url.contains("/loan/") }.json!!)
    /** "More results": a wide pill whose words sit inside it, so the pill itself takes the tap. */
    /** The filter panel, opened from the filter button left of Refresh. */
    private fun panel(a: android.app.Activity): android.widget.PopupWindow {
        all(a.window.decorView).first { it.contentDescription?.toString()?.startsWith("Filter") == true }.performClick(); idle()
        return org.robolectric.shadows.ShadowApplication.getInstance().latestPopupWindow
    }
    /** In the open panel: [label]'s row (a library, a filter, an order) or button (Reset, Done), tapped. */
    private fun panelTap(p: android.widget.PopupWindow, label: String) {
        val v = all(p.contentView).firstOrNull { v -> v.isClickable && v.contentDescription?.toString()?.let { it == label || it.startsWith("$label, ") } == true }
            ?: generateSequence(all(p.contentView).filterIsInstance<TextView>().first { it.text == label } as View) { it.parent as? View }.first { it.isClickable }
        v.performClick(); idle()
    }
    /** The panel opened, [labels] tapped in it, then Done: what it then shows is kept (and searched, with results up). */
    private fun filter(a: android.app.Activity, vararg labels: String) {
        val p = panel(a)
        for (l in labels) panelTap(p, l)
        panelTap(p, "Done")
    }
    /** The words in the open panel. */
    private fun panelTexts(p: android.widget.PopupWindow) = all(p.contentView).filterIsInstance<TextView>().map { it.text.toString() }

    /** The arrow at the start of the results' heading. */
    private fun backToBrowse(a: android.app.Activity) { all(a.window.decorView).first { it.contentDescription == "Back to Browse" }.performClick(); idle() }

    private fun more(a: android.app.Activity) { (all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "More results" }.parent as View).performClick(); idle() }

    /** The smallest EPUB there is: the stored mimetype first, the container, a package and one chapter. */
    private fun minimalEpub(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            val mime = "application/epub+zip".toByteArray()
            z.putNextEntry(ZipEntry("mimetype").apply { method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = size; crc = CRC32().apply { update(mime) }.value })
            z.write(mime); z.closeEntry()
            fun put(name: String, text: String) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            put("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            put("OEBPS/content.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">x</dc:identifier><dc:title>Emma</dc:title><dc:language>en</dc:language></metadata><manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""")
            put("OEBPS/c1.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Emma</title></head><body><p>Emma Woodhouse, handsome, clever, and rich.</p></body></html>""")
        }
        return out.toByteArray()
    }

    /** The shelf with its one loan DRM-free, so it has a Download. */
    private val openLoanShelf get() = shelf.replace("\"formats\":[{\"id\":\"ebook-epub-adobe\"}]", "\"formats\":[{\"id\":\"ebook-epub-adobe\"},{\"id\":\"ebook-epub-open\",\"fileSize\":480000}]")
    /** [json] (the shelf) with its loan gone (returned). */
    private fun noLoans(json: String = shelf) = json.replace(Regex("\"loans\":\\[.*\\],\\n"), "\"loans\":[],\n")
    /** [json] (the shelf) with its hold gone (cancelled). */
    private fun noHolds(json: String = shelf) = json.replace(Regex("\"holds\":\\[.*\\]\\}$"), "\"holds\":[]}")
    /** [json] as a partial sync: Libby says card 111's loans (or holds, [part]) have not all come. */
    private fun partial(json: String, part: String) = json.replace("{\"result\":\"synchronized\",",
        "{\"result\":\"synchronized\",\"summary\":{\"111\":{\"cards\":\"done\",\"loans\":\"${if (part == "loans") "pending" else "done"}\",\"holds\":\"${if (part == "holds") "pending" else "done"}\"}},")
    private fun android.app.AlertDialog.neutral() = getButton(android.content.DialogInterface.BUTTON_NEUTRAL).performClick()
    private fun android.app.AlertDialog.no() = getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
    /** A loan's or hold's details, opened by tapping its row, with its catalog record ([id]) fetched first unless it already was. */
    private fun details(a: android.app.Activity, title: String, id: String, fetch: Boolean = true): android.app.AlertDialog {
        if (fetch) http.on("GET", "/libraries/lapl/media/$id", 200, """{"id":"$id","title":"$title","description":"A novel."}""")
        val before = ShadowDialog.getLatestDialog()
        row(a, title).performClick(); idle()
        return nextDialog(before)
    }

    @Test fun aHoldThatWentThroughIsReportedEvenIfTheShelfDoesNotCome() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"isAvailable":false,"isHoldable":true,"ownedCopies":2}]}""")
        all(a.window.decorView).filterIsInstance<EditText>().single().apply { setText("emma"); onEditorAction(EditorInfo.IME_ACTION_SEARCH) }
        waitFor("the results") { "Emma" in texts(a) }
        all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Hold" }.performClick(); idle()
        http.on("POST", "/card/111/hold/77", 200, "{}")
        http.on("GET", "/chip/sync", 503, "")
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        waitFor("the message") { texts(a).any { it.startsWith("Hold placed. The shelf did not refresh") } }
    }

    @Test fun aTabOpenedBeforeLinkingShowsTheShelfOnceLinked() {
        store.unlink(); store.enabled = true
        val ctl = Robolectric.buildActivity(LibbyActivity::class.java).setup()
        val a = ctl.get()
        waitFor("the link prompt") { "Add your libraries" in texts(a) }
        // linked on the account screen meanwhile: it wrote a fresh shelf
        val b64 = Base64.getUrlEncoder().withoutPadding()
        store.identity = "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd-1")).put("exp", System.currentTimeMillis() / 1000 + 7 * 86_400).toString().toByteArray()) + ".s"
        store.shelfJson = shelf
        ctl.pause().resume(); idle()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
    }

    @Test fun aReturnedLoanReadsEndedOnTheHome() {
        val db = Db(ctx)
        val id = db.addBook("libby:111/9001", "/p/x.epub", "Pride and Prejudice", "Jane Austen", "epub", 1)
        db.setPluginBook(id, "libby", "111/9001", System.currentTimeMillis() + 5 * 86_400_000L)
        http.on("GET", "/chip/sync", 200, shelf.replace("\"9001\"", "\"9999\""))    // that loan is gone
        val a = open()
        waitFor("the sync") { http.sent.isNotEmpty() && !texts(a).contains("Asking Libby...") }
        waitFor("the ended loan") { db.pluginBooks("libby").single().second in 1L..2L }
        val home = openShelf()
        assertTrue(texts(home).toString(), texts(home).any { it.startsWith("Libby  ·  Loan ended") })
    }

    /** A protected loan Libby offers in its web reader has Read, and says nothing about where it reads: that is the norm. */
    @Test fun aProtectedLoanReadsHereInLibbysReader() {
        http.on("GET", "/chip/sync", 200, shelf.replace("\"formats\":[{\"id\":\"ebook-epub-adobe\"}]", "\"formats\":[{\"id\":\"ebook-epub-adobe\"},{\"id\":\"ebook-overdrive\"}]"))
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        assertTrue(texts(a).toString(), texts(a).any { it.startsWith("Due in") })
        assertFalse("no \"reads here\" note (2026-09-23): ${texts(a)}", texts(a).any { it.contains("reads here", ignoreCase = true) })
        all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Read" }.performClick(); idle()
        val started = shadowOf(a).nextStartedActivity
        assertEquals(com.bookedos.reader.plugin.libby.LibbyReadActivity::class.java.name, started.component!!.className)
        assertEquals("111", started.getStringExtra("card")); assertEquals("9001", started.getStringExtra("title")); assertEquals("Pride and Prejudice", started.getStringExtra("name"))
    }

    /**
     * The loan's own dialog has the button for Libby's reader's copy of the book on the device (2026-10-02; a button
     * since 2026-10-16): Download runs the reader unseen, Remove download lets the copy go at the next opening, and a loan
     * that leaves the shelf takes its record with it.
     */
    @Test fun aLoansDialogHasDownloadForOfflineAndTheRecordGoesWithTheLoan() {
        http.on("GET", "/chip/sync", 200, shelf.replace("\"formats\":[{\"id\":\"ebook-epub-adobe\"}]", "\"formats\":[{\"id\":\"ebook-epub-adobe\"},{\"id\":\"ebook-overdrive\"}]"))
        // connected: a download is asked for only with a connection (2026-10-31)
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        val store = LibbyStore(ctx)
        val d = details(a, "Pride and Prejudice", "9001")
        val row = all(d.window!!.decorView).filterIsInstance<TextView>().single { it.text == "Download for offline" }
        var v: android.view.View = row; while (!v.hasOnClickListeners()) v = v.parent as android.view.View
        v.performClick(); idle()
        assertFalse("the dialog closes", d.isShowing)
        val k = store.offline("9001")!!
        assertTrue("wanted, not yet stored, for this card", k.wanted && !k.stored && k.cardId == "111")
        val started = shadowOf(a).nextStartedActivity
        assertEquals("Libby's reader runs unseen to download it, the book is not opened (2026-10-16)", com.bookedos.reader.plugin.libby.LibbyDownloadActivity::class.java.name, started.component!!.className)
        assertEquals("9001", started.getStringExtra("title"))
        // kept, then off: the record stays until the reader has let its copy go (only it can), marked not wanted
        store.setOffline("9001", k.copy(stored = true, url = "https://libbyapp.com/open/loan/111/9001?m=1"))
        val again = details(a, "Pride and Prejudice", "9001", fetch = false)
        val onRow = all(again.window!!.decorView).filterIsInstance<TextView>().single { it.text == "Remove download" }
        v = onRow; while (!v.hasOnClickListeners()) v = v.parent as android.view.View
        v.performClick(); idle()
        assertFalse("not wanted any more, the copy still there to let go", store.offline("9001")!!.wanted)
        assertEquals("the book is not opened for that", null, shadowOf(a).nextStartedActivity)
        // the loan leaves the shelf: so does its record
        http.on("GET", "/chip/sync", 200, noLoans())
        all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Refresh" }.performClick()
        waitFor("the shelf without it") { "Pride and Prejudice" !in texts(a) }
        assertEquals("the record went with the loan", null, store.offline("9001"))
    }

    @Test fun theShelfThenASearchThenAHold() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = Robolectric.buildActivity(LibbyActivity::class.java).setup().get()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        val t = texts(a)
        assertTrue(t.toString(), t.any { it.startsWith("Due in") } && "Read in Libby" in t)
        assertFalse("nothing about how it reads (2026-09-24): $t", t.any { it.contains("DRM") || it.contains("read in Libby") })
        assertTrue(t.toString(), "3rd in line  ·  about 3 weeks" in t)
        assertEquals("the search field names the library", "Search Los Angeles Public Library", all(a.window.decorView).filterIsInstance<EditText>().single().hint.toString())

        // a search, on the search key
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","firstCreatorName":"Jane Austen","type":{"id":"ebook"},
            "formats":[{"id":"ebook-epub-adobe"}],"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4,"estimatedWaitDays":10}]}""")
        val field = all(a.window.decorView).filterIsInstance<EditText>().single()
        field.setText("emma"); idle()
        assertEquals("typing alone asks nothing", 1, http.sent.size)
        field.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        waitFor("the results") { "Emma" in texts(a) }
        assertTrue(texts(a).toString(), "4 waiting on 2 copies  ·  about 10 days" in texts(a))

        // Hold asks first; only then is the hold placed, and the shelf fetched again
        val hold = all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Hold" }
        hold.performClick(); idle()
        val ask = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        assertTrue(shadowOf(ask).message.toString().contains("Emma"))
        assertEquals("nothing sent before the answer", 2, http.sent.size)
        http.on("POST", "/card/111/hold/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        waitFor("the hold and the fresh shelf") { http.sent.size == 4 }
        assertEquals(listOf("POST /card/111/hold/77", "GET /chip/sync"), http.paths().takeLast(2))
    }

    // ------------------------------------------------------------------ borrowing

    /** Every book in the results reads alike, however Libby lends it: nothing is said of it (2026-09-24: no DRM). */
    @Test fun everyHitReadsAlike() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":2,"items":[
            {"id":"77","title":"Emma","type":{"id":"ebook"},"formats":[{"id":"ebook-kindle"},{"id":"ebook-overdrive"},{"id":"ebook-epub-adobe","fileSize":900000}],"isAvailable":true,"ownedCopies":2,"availableCopies":1},
            {"id":"78","title":"Persuasion","type":{"id":"ebook"},"formats":[{"id":"ebook-pdf-open","fileSize":2345678}],"isAvailable":true,"ownedCopies":1,"availableCopies":1}]}""")
        search(a, "austen")
        waitFor("the results") { "Emma" in texts(a) }
        assertEquals(texts(a).toString(), 2, texts(a).count { it == "Available now" })
        assertFalse(texts(a).toString(), texts(a).any { it.contains("DRM") })

        // the question says it again, with the size, and Libby's own period: fetched before it opens
        live("78", "\"isAvailable\":true,\"ownedCopies\":1,\"availableCopies\":1")
        http.on("GET", "/card/111/loan/78/periods", 200, """{"options":[[7,"days"],[14,"days"],[21,"days"]],"preference":[21,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        all(a.window.decorView).filterIsInstance<TextView>().filter { it.text == "Borrow" }[1].performClick(); idle()
        val ask = nextDialog(before)
        assertEquals("\"Persuasion\" from Los Angeles Public Library.", ask.say())
        assertEquals("Libby's period, chosen in the question", "21 days", chosen(ask))
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
        ask.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick(); idle()
        assertEquals(emptyList<String>(), posts())
    }

    @Test fun aLuckyDayCopySaysItSkipsTheLine() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}],
            "isAvailable":false,"isHoldable":true,"ownedCopies":3,"holdsCount":9,"luckyDayAvailableCopies":1}]}""")
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        live("77", "\"isAvailable\":false,\"isHoldable\":true,\"ownedCopies\":3,\"holdsCount\":9,\"luckyDayAvailableCopies\":1")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"preference":[7,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        assertTrue(ask.say(), ask.say().endsWith("This is a Lucky Day copy, so it skips the line."))
        assertTrue(ask.say(), ask.say().contains("for 7 days") && !ask.say().contains("reads here", ignoreCase = true))
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
        http.on("POST", "/card/111/loan/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the loan and the fresh shelf") { http.paths().last() == "GET /chip/sync" && posts().isNotEmpty() }
        val body = borrowBody()
        assertEquals(1, body.getInt("lucky_day")); assertEquals(7, body.getInt("period")); assertEquals("days", body.getString("units"))
    }

    /** A hold that came in as a record without its kind: the kind and the period are both asked before the question opens. */
    @Test fun aReadyHoldWithNoKindLooksItUpBeforeAsking() {
        http.on("GET", "/chip/sync", 200, shelf.replace("\"type\":{\"id\":\"ebook\"},\"isAvailable\":false", "\"isAvailable\":true"))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media/9002", 200, """{"id":"9002","type":{"id":"ebook","name":"eBook"}}""")
        http.on("GET", "/card/111/loan/9002/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        assertEquals(listOf("GET /chip/sync", "GET /libraries/lapl/media/9002", "GET /card/111/loan/9002/periods"), http.paths())
        assertTrue("the question is whole when it opens: ${ask.say()}", ask.say().startsWith("\"Circe\" from Los Angeles Public Library for 14 days."))
        http.on("POST", "/card/111/loan/9002", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the loan") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals("ebook", JSONObject(http.sent.first { it.method == "POST" }.json!!).getString("title_format"))
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun a500WithTheLoanOnTheShelfReadsBorrowed() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"formats":[{"id":"ebook-epub-open","fileSize":1234567}],"isAvailable":true,"ownedCopies":2,"availableCopies":1}]}""")
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        live("77", "\"isAvailable\":true,\"ownedCopies\":2,\"availableCopies\":1")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        assertEquals("\"Emma\" from Los Angeles Public Library for 14 days.", ask.say())
        // Libby fails on its side, but the loan was made: the shelf says so, and it is not sent again
        http.on("POST", "/card/111/loan/77", 500, """{"result":"upstream_failure"}""")
        http.on("GET", "/chip/sync", 200, shelf.replace("\"loans\":[", "\"loans\":[{\"id\":\"77\",\"cardId\":\"111\",\"title\":\"Emma\",\"type\":{\"id\":\"ebook\"},\"expireDate\":\"2099-10-07T16:00:00Z\"},"))
        ask.yes()
        waitFor("the fresh shelf") { http.paths().last() == "GET /chip/sync" && posts().isNotEmpty() && !texts(a).contains("Borrowing...") }
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Borrowed, due Oct 7, 2099" }      // the end from the fresh shelf (S6)
        assertEquals(listOf("POST /card/111/loan/77"), posts())
        assertTrue(texts(a).toString(), texts(a).none { it.startsWith("It did not go through") })
    }

    /**
     * A library that will not confirm the card (seen live 2026-09-24: Lakeside answered a borrow with 401 "unauthorized",
     * upstream PatronCardFailedAuthentication) is said as that library's, and the link to Libby is kept: it was said as
     * "not linked", which it was not.
     */
    @Test fun aCardItsLibraryWillNotConfirmIsSaidAsSuch() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}],"isAvailable":true,"ownedCopies":2,"availableCopies":1}]}""")
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        live("77", "\"isAvailable\":true,\"ownedCopies\":2,\"availableCopies\":1")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"preference":[21,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        http.on("POST", "/card/111/loan/77", 401, """{"result":"unauthorized","upstream":{"errorCode":"PatronCardFailedAuthentication"}}""")
        live("77", "\"isAvailable\":true,\"ownedCopies\":2,\"availableCopies\":1")      // the refusal's one look at the copies
        ask.yes()
        waitFor("the answer") { texts(a).any { it.contains("could not confirm your library card") } }
        val said = texts(a).first { it.contains("could not confirm your library card") }
        assertTrue(said, said.startsWith("Los Angeles Public Library could not confirm your library card"))
        assertTrue("the link is kept", store.linked)
        assertTrue(texts(a).toString(), texts(a).none { it.contains("not linked") || it.contains("last copy") })
        assertEquals("sent once, not again", listOf("POST /card/111/loan/77"), posts())
        assertTrue("the card is remembered as needing signing in again", "111" in store.refused)
        assertTrue("and the sentence says where: $said", said.endsWith("Sign in to it again: Settings, Libby, Your libraries."))
    }

    @Test fun a500WithoutTheLoanSaysItDidNotGoThrough() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"isAvailable":true,"ownedCopies":2,"availableCopies":1}]}""")
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        live("77", "\"isAvailable\":true,\"ownedCopies\":2,\"availableCopies\":1")
        http.on("GET", "/card/111/loan/77/periods", 200, "{}")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        assertEquals("the card's period when Libby names none for the title", "\"Emma\" from Los Angeles Public Library for 14 days.", ask.say())
        http.on("POST", "/card/111/loan/77", 503, "")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the message") { texts(a).any { it == "It did not go through (HTTP 503). The shelf below is as Libby has it now." } }
        assertEquals(listOf("POST /card/111/loan/77"), posts())
    }

    @Test fun a500WithAPartialShelfSaysLibbyDidNotConfirmIt() {
        val (a, ask) = askedToBorrow("""[{"id":"ebook-overdrive"}]""")
        // Libby fails on its side, and the shelf after it has not all of the card's loans: that the loan is missing says nothing
        http.on("POST", "/card/111/loan/77", 500, """{"result":"upstream_failure"}""")
        http.on("GET", "/chip/sync", 200, partial(shelf, "loans"))
        ask.yes()
        waitFor("the message") { "Libby did not confirm it. Tap Refresh before trying again: it may have gone through." in texts(a) }
        assertTrue(texts(a).toString(), texts(a).none { it.startsWith("It did not go through") })
        assertEquals("sent once", listOf("POST /card/111/loan/77"), posts())
        assertEquals("then one sync", "GET /chip/sync", http.paths().last())
    }

    // ------------------------------------------------------------------ returning and cancelling (M3)

    @Test fun aReturnAsksFirstAndSendsOnlyOnYes() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        val d = details(a, "Pride and Prejudice", "9001")
        assertEquals("Return", d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).text.toString())
        d.neutral(); idle()
        val ask = nextDialog(d)
        assertEquals("Return early?", shadowOf(ask).title.toString())
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
        ask.no(); idle(); Thread.sleep(50); idle()
        assertEquals("Keep sends nothing", emptyList<String>(), posts())
        // again, and Yes: the return once, then one sync
        val again = details(a, "Pride and Prejudice", "9001", fetch = false)
        again.neutral(); idle()
        val yes = nextDialog(again)
        assertEquals(emptyList<String>(), posts())
        http.on("DELETE", "/card/111/loan/9001", 200, "{}")
        http.on("GET", "/chip/sync", 200, noLoans())
        ShadowToast.reset()
        yes.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Returned" }
        assertEquals(listOf("DELETE /card/111/loan/9001", "GET /chip/sync"), http.paths().takeLast(2))
        assertEquals(listOf("DELETE /card/111/loan/9001"), posts())
        waitFor("the shelf without it") { "Pride and Prejudice" !in texts(a) }
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun aFailedReturnIsReadFromTheFreshShelf() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        // Libby fails, and the loan is still there: it did not go through
        details(a, "Pride and Prejudice", "9001").neutral(); idle()
        http.on("DELETE", "/card/111/loan/9001", 503, "")
        http.on("GET", "/chip/sync", 200, shelf)
        ShadowToast.reset()
        nextDialog(null).yes()
        waitFor("the message") { "It did not go through (HTTP 503). The shelf below is as Libby has it now." in texts(a) }
        assertEquals(null, ShadowToast.getTextOfLatestToast())
        // Libby fails, and the loan is gone from a whole shelf: it did
        details(a, "Pride and Prejudice", "9001", fetch = false).neutral(); idle()
        http.on("DELETE", "/card/111/loan/9001", 503, "")
        http.on("GET", "/chip/sync", 200, noLoans())
        nextDialog(null).yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Returned" }
        assertEquals("each sent once, never again after a 503", listOf("DELETE /card/111/loan/9001", "DELETE /card/111/loan/9001"), posts())
    }

    @Test fun aCancelAsksFirstAndSendsOnlyOnYes() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        val d = details(a, "Circe", "9002")
        assertEquals("Cancel hold", d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).text.toString())
        d.neutral(); idle()
        val ask = nextDialog(d)
        assertEquals("Cancel this hold?", shadowOf(ask).title.toString())
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
        ask.no(); idle(); Thread.sleep(50); idle()
        assertEquals("Keep it sends nothing", emptyList<String>(), posts())
        val again = details(a, "Circe", "9002", fetch = false)
        again.neutral(); idle()
        val yes = nextDialog(again)
        assertEquals(emptyList<String>(), posts())
        http.on("DELETE", "/card/111/hold/9002", 200, "{}")
        http.on("GET", "/chip/sync", 200, noHolds())
        ShadowToast.reset()
        yes.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Hold cancelled" }
        assertEquals(listOf("DELETE /card/111/hold/9002", "GET /chip/sync"), http.paths().takeLast(2))
        assertEquals(listOf("DELETE /card/111/hold/9002"), posts())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun aFailedCancelIsReadFromTheFreshShelf() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        details(a, "Circe", "9002").neutral(); idle()
        http.on("DELETE", "/card/111/hold/9002", 503, "")
        http.on("GET", "/chip/sync", 200, shelf)
        ShadowToast.reset()
        nextDialog(null).yes()
        waitFor("the message") { "It did not go through (HTTP 503). The shelf below is as Libby has it now." in texts(a) }
        assertEquals(null, ShadowToast.getTextOfLatestToast())
        details(a, "Circe", "9002", fetch = false).neutral(); idle()
        http.on("DELETE", "/card/111/hold/9002", 503, "")
        http.on("GET", "/chip/sync", 200, noHolds())
        nextDialog(null).yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Hold cancelled" }
        assertEquals(listOf("DELETE /card/111/hold/9002", "DELETE /card/111/hold/9002"), posts())
    }

    /** A partial sync leaves titles out: one missing from it after a failed return or cancel is not taken as gone. */
    @Test fun aPartialSyncNeverSaysAReturnOrCancelWent() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        details(a, "Pride and Prejudice", "9001").neutral(); idle()
        http.on("DELETE", "/card/111/loan/9001", 503, "")
        http.on("GET", "/chip/sync", 200, partial(noLoans(), "loans"))
        ShadowToast.reset()
        nextDialog(null).yes()
        waitFor("the message") { "Libby did not confirm it. Tap Refresh before trying again: it may have gone through." in texts(a) }
        assertEquals("no Returned Libby never said", null, ShadowToast.getTextOfLatestToast())
        details(a, "Circe", "9002").neutral(); idle()
        http.on("DELETE", "/card/111/hold/9002", 503, "")
        http.on("GET", "/chip/sync", 200, partial(noHolds(noLoans()), "holds"))
        nextDialog(null).yes()
        waitFor("the message") { texts(a).count { it == "Libby did not confirm it. Tap Refresh before trying again: it may have gone through." } == 1 && "Circe" !in texts(a) }
        assertEquals("no Hold cancelled either", null, ShadowToast.getTextOfLatestToast())
        assertEquals(listOf("DELETE /card/111/loan/9001", "DELETE /card/111/hold/9002"), posts())
    }

    // ------------------------------------------------------------------ a whoa

    @Test fun aWhoaStopsEveryTap() {
        val readable = """{"id":"9003","cardId":"111","title":"Sense and Sensibility","expireDate":"2099-10-07T16:00:00Z","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}]},"""
        http.on("GET", "/chip/sync", 200, openLoanShelf.replace("\"isAvailable\":false", "\"isAvailable\":true").replace("\"loans\":[", "\"loans\":[$readable"))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"isAvailable":false,"isHoldable":true,"ownedCopies":2}]}""")
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        store.slowUntil = System.currentTimeMillis() + 10 * 60_000L        // Libby said "whoa" meanwhile (on the account screen, say)
        val sent = http.sent.size
        val before = ShadowDialog.getLatestDialog()
        for (label in listOf("Hold", "Borrow", "Read", "Refresh", "Available now")) {
            ShadowToast.reset()
            // Available now: in the filter panel, whose choice searches the results again once it closes
            if (label == "Available now") filter(a, label) else tap(a, label)
            Thread.sleep(50); idle()
            assertTrue("$label: ${ShadowToast.getTextOfLatestToast()}", ShadowToast.getTextOfLatestToast()?.toString()?.startsWith("Libby asked for a pause. Try after") == true)
        }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":0,"items":[]}""")
        search(a, "persuasion"); Thread.sleep(50); idle()
        assertEquals("nothing sent: ${http.paths()}", sent, http.sent.size)
        assertTrue("and nothing asked", ShadowDialog.getLatestDialog() === before || ShadowDialog.getLatestDialog()?.isShowing != true)
        assertTrue("the results stay", "Emma" in texts(a))
        assertEquals("the reading window is not opened either", null, shadowOf(a).nextStartedActivity)
    }

    /** A "whoa" on the shelf after a change: nothing is advised or asked that the pause would turn away. */
    @Test fun aWhoaOnTheShelfAfterAChangeAdvisesNothingItWouldRefuse() {
        val (a, ask) = askedToBorrow("""[{"id":"ebook-epub-open","fileSize":480000}]""")
        http.on("POST", "/card/111/loan/77", 200, lentEmma)
        http.on("GET", "/chip/sync", 429, """{"result":"whoa"}""")
        ShadowToast.reset()
        ask.yes()
        waitFor("the message") { texts(a).any { it.startsWith("Borrowed, due Oct 7, 2099. The shelf did not refresh; Libby asked for a pause. Try after") } }
        Thread.sleep(50); idle()
        assertTrue("no Download question the pause would refuse", ShadowDialog.getLatestDialog() === ask)
        assertEquals("said as ever", "Borrowed, due Oct 7, 2099", ShadowToast.getTextOfLatestToast())
        assertTrue(texts(a).toString(), texts(a).none { it.contains("tap Refresh") })
        // after a 5xx, the same "whoa" is not "Libby did not answer": it did
        store.slowUntil = 0L
        live("77", """"isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"preference":[14,"days"]}""")
        tap(a, "Borrow")
        val again = nextDialog(ask)
        http.on("POST", "/card/111/loan/77", 500, """{"result":"upstream_failure"}""")
        http.on("GET", "/chip/sync", 429, """{"result":"whoa"}""")
        again.yes()
        waitFor("the message") { texts(a).any { it.startsWith("Libby did not confirm it, so it may have gone through. Libby asked for a pause. Try after") } }
        assertTrue(texts(a).toString(), texts(a).any { it.endsWith(", then tap Refresh before trying again.") })
        assertTrue(texts(a).toString(), texts(a).none { it.startsWith("Libby did not answer") })
        assertEquals("each sent once", listOf("POST /card/111/loan/77", "POST /card/111/loan/77"), posts())
    }

    // ------------------------------------------------------------------ downloads

    @Test fun aMinimalEpubDownloadsEndToEnd() {
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        assertTrue("a loan that only comes as a file has Read, as every loan: ${texts(a)}", "Read" in texts(a) && texts(a).none { it.contains("DRM") })
        val epub = minimalEpub(); http.file = epub
        tap(a, "Read")
        val ask = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        assertTrue(ask.say(), ask.say().contains("Pride and Prejudice"))
        assertEquals("nothing sent before the answer", listOf("GET /chip/sync"), http.paths())
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 200, """{"fulfill":{"href":"https://cdn.example/b.epub?sig=1"}}""")
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        ask.yes()
        // it was downloaded to be read: it opens
        waitFor("the book opens") { shadowOf(a).peekNextStartedActivity()?.component?.className == com.bookedos.reader.ui.ReaderActivity::class.java.name }
        assertEquals(listOf("GET /chip/sync", "GET /card/111/loan/9001/fulfill/ebook-epub-open", "GET /chip/sync"), http.paths())
        assertEquals("https://cdn.example/b.epub?sig=1", http.downloaded.last())
        assertTrue("the file itself went to the library", imported.single().contentEquals(epub))
        val id = Db(ctx).pluginBook("libby", "111/9001")!!
        assertEquals("Pride and Prejudice", Db(ctx).pluginBooks("libby").single().first.title)
        assertTrue(id > 0)
        assertEquals("its Read opens it from here on", listOf("Read"), all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }.filter { it == "Read" })
    }

    /**
     * Back on the Libby screen while a download is under way does not drop it (Libby has already taken the loan in that
     * format): it finishes, and the book is in the library, on the shelf (review, S2).
     */
    @Test fun aDownloadGoesOnWhenItsScreenIsLeft() {
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        val epub = minimalEpub(); http.file = epub
        tap(a, "Read")
        val ask = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        val gate = http.hold("GET", "/card/111/loan/9001/fulfill/ebook-epub-open")
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 200, """{"fulfill":{"href":"https://cdn.example/b.epub?sig=1"}}""")
        ask.yes()
        waitFor("the file asked for") { http.paths().any { it.contains("/fulfill/") } }
        leave(a)
        gate.countDown()
        waitFor("the book in the library") { Db(ctx).pluginBook("libby", "111/9001") != null }
        assertTrue("the whole file", imported.single().contentEquals(epub))
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun anXmlDownloadIsRefused() {
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        http.file = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<fulfillmentToken xmlns=\"http://ns.adobe.com/adept\"><transaction>x</transaction></fulfillmentToken>".toByteArray()
        tap(a, "Read")
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 200, """{"fulfill":{"href":"https://cdn.example/b.epub"}}""")
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).yes()
        waitFor("the message") { texts(a).any { it.startsWith("Libby sent a web page or a license instead of the book") } }
        assertTrue("nothing imported", imported.isEmpty())
        assertTrue(Db(ctx).pluginBooks("libby").isEmpty())
        assertEquals("one sync after the fulfil all the same", listOf("GET /chip/sync", "GET /card/111/loan/9001/fulfill/ebook-epub-open", "GET /chip/sync"), http.paths())
    }

    @Test fun aRefusedFulfilStillSyncsOnceButAWhoaDoesNot() {
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        tap(a, "Read")
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 400, """{"result":"format_locked"}""")
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).yes()
        waitFor("the message") { "Libby said no: format locked." in texts(a) }
        assertEquals(listOf("GET /chip/sync", "GET /card/111/loan/9001/fulfill/ebook-epub-open", "GET /chip/sync"), http.paths())
        tap(a, "Read")
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 429, """{"result":"whoa"}""")
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).yes()
        waitFor("the message") { texts(a).any { it.contains("slow down") } }
        assertEquals("no sync after a whoa", "GET /card/111/loan/9001/fulfill/ebook-epub-open", http.paths().last())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /** The account's calls that stop everything end a download there: no second renewal, no sync Libby would refuse. */
    @Test fun aDownloadWhoseRenewalFailsAsksNothingMore() {
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        val b64 = Base64.getUrlEncoder().withoutPadding()
        fun identity(chip: String, days: Long) =
            "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", chip)).put("exp", System.currentTimeMillis() / 1000 + days * 86_400).toString().toByteArray()) + ".s"
        // a day left: renewed before the file is asked for, and Libby answers for another chip
        store.identity = identity("abcd-1", 1)
        tap(a, "Read")
        http.on("POST", "/chip", 200, """{"identity":"${identity("zzzz-9", 7)}"}""")
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).yes()
        // Libby no longer knows the link: the tab says it has run out, with the ways in (review 2, S13)
        waitFor("the message") { "The link to Libby has run out" in texts(a) }
        assertEquals("no file asked for, no second renewal, no sync", listOf("GET /chip/sync", "POST /chip"), http.paths())
        // a fulfil answered 401: nothing more is sent with the identity Libby just refused
        store.identity = identity("abcd-1", 7)
        ctls[a]!!.pause().resume(); idle()
        tap(a, "Read")
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 401, "")
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).yes()
        waitFor("the message") { com.bookedos.reader.plugin.libby.LibbyApi.NOT_LINKED in texts(a) }
        assertEquals(listOf("GET /chip/sync", "POST /chip", "GET /card/111/loan/9001/fulfill/ebook-epub-open"), http.paths())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    // ------------------------------------------------------------------ the home

    @Test fun aPartialSyncKeepsTheLoanOnTheHome() {
        val db = Db(ctx)
        val id = db.addBook("libby:111/9001", "/p/x.epub", "Pride and Prejudice", "Jane Austen", "epub", 1)
        val ends = System.currentTimeMillis() + 5 * 86_400_000L
        db.setPluginBook(id, "libby", "111/9001", ends)
        // the loan is not in this sync, but Libby says it has not finished that card's loans
        http.on("GET", "/chip/sync", 200, shelf.replace("\"9001\"", "\"9999\"").replace("{\"result\":\"synchronized\",", "{\"result\":\"synchronized\",\"summary\":{\"111\":{\"cards\":\"done\",\"loans\":\"pending\",\"holds\":\"done\"}},"))
        val a = open()
        waitFor("the sync") { texts(a).any { it.startsWith("Updated") } }
        assertEquals("the date is kept", ends, db.pluginBooks("libby").single().second)
        val home = openShelf()
        assertTrue(texts(home).toString(), texts(home).any { it.startsWith("Libby  ·  Due in 5 days") })
        assertTrue(texts(home).toString(), texts(home).none { it.contains("Loan ended") })
    }

    /**
     * Audit 2026-10-09: a loan kept for reading offline lost its record to a partial sync (Libby says it has not finished a
     * card's loans), which leaves still-held loans out, so the switch went off and the copy went at the next close. As the
     * due date is kept, the record is kept; a whole sync without the loan takes it.
     */
    @Test fun aPartialSyncKeepsTheOfflineRecordOfALoanItLeftOut() {
        store.setOffline("9001", LibbyStore.Offline("111", wanted = true, stored = true, url = "https://libbyapp.com/open/loan/111/9001?m=1", expires = 0L, at = 1L))
        http.on("GET", "/chip/sync", 200, partial(shelf.replace("\"9001\"", "\"9999\""), "loans"))
        val a = open()
        waitFor("the sync") { texts(a).any { it.startsWith("Updated") } }
        assertTrue("it may still be there: its record stays", store.offline("9001")?.stored == true)
        http.on("GET", "/chip/sync", 200, shelf.replace("\"9001\"", "\"9999\""))
        tap(a, "Refresh")
        waitFor("the whole sync, without the loan") { store.offline("9001") == null }
    }

    // ------------------------------------------------------------------ the catalog's live numbers (S1)

    /** A search: one title, as [item]'s fields say, after the shelf. */
    private fun searched(item: String, links: String = ""): LibbyActivity {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},$item}]$links}""")
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        return a
    }

    @Test fun aCopyThatHasGoneOffersAHoldInstead() {
        val a = searched(""""isAvailable":true,"isHoldable":true,"ownedCopies":2,"availableCopies":1""")
        live("77", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"availableCopies":0,"holdsCount":6,"estimatedWaitDays":21""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        assertEquals("Place a hold instead?", shadowOf(ask).title.toString())
        assertEquals("The last copy of \"Emma\" was just taken, so it cannot be borrowed now.\n6 waiting on 2 copies, about 3 weeks.\nA hold at Los Angeles Public Library gets you in line.", ask.say())
        assertTrue("no period asked for a borrow that cannot happen: ${http.paths()}", http.paths().none { it.endsWith("/periods") })
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
        assertTrue("the row says so too: ${texts(a)}", "6 waiting on 2 copies  ·  about 3 weeks" in texts(a))
        http.on("POST", "/card/111/hold/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the hold and the fresh shelf") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals(listOf("POST /card/111/hold/77"), posts())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun aCopyThatHasGoneWithNoHoldsSaysSo() {
        val a = searched(""""isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        live("77", """"isAvailable":false,"ownedCopies":2,"holdsCount":3""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        waitFor("the message") { texts(a).any { it.startsWith("The last copy of \"Emma\" was just taken, so it cannot be borrowed now.") } }
        assertTrue(texts(a).toString(), texts(a).any { it.endsWith("Los Angeles Public Library does not take holds on it.") })
        assertTrue("and no question", ShadowDialog.getLatestDialog() === before)
        assertTrue(texts(a).toString(), "3 waiting on 2 copies  ·  cannot be placed on hold" in texts(a))
        assertEquals(emptyList<String>(), posts())
    }

    @Test fun aLuckyDayCopyThatWentIsNotAskedFor() {
        val a = searched(""""isAvailable":false,"isHoldable":true,"ownedCopies":3,"holdsCount":9,"luckyDayAvailableCopies":1""")
        assertTrue(texts(a).toString(), "9 waiting on 3 copies  ·  +1 Lucky Day" in texts(a))
        // meanwhile the Lucky Day copy was taken, and an ordinary one came back
        live("77", """"isAvailable":true,"isHoldable":true,"ownedCopies":3,"availableCopies":1,"luckyDayAvailableCopies":0""")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        assertFalse(ask.say(), ask.say().contains("Lucky Day"))
        assertEquals(emptyList<String>(), posts())
        http.on("POST", "/card/111/loan/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the loan") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals("the ordinary copy", 0, borrowBody().getInt("lucky_day"))
    }

    @Test fun aRefusedBorrowBringsItsRowUpToDate() {
        val a = searched(""""isAvailable":true,"isHoldable":true,"ownedCopies":2,"availableCopies":1""")
        live("77", """"isAvailable":true,"isHoldable":true,"ownedCopies":2,"availableCopies":1""")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        // taken between the question and the answer: Libby refuses, and the row is read again, not the shelf
        http.on("POST", "/card/111/loan/77", 400, """{"result":"upstream_failure","upstream":{"errorCode":"TitleNoLongerAvailable"}}""")
        live("77", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"availableCopies":0,"holdsCount":1""")
        ask.yes()
        waitFor("the message") { "The last copy was just taken. Place a hold to get in line." in texts(a) }
        assertEquals("POST /libraries/lapl/media/availability", http.paths().last())
        assertTrue("no shelf after a refusal: ${http.paths()}", http.paths().count { it == "GET /chip/sync" } == 1)
        assertTrue(texts(a).toString(), "1 waiting on 2 copies" in texts(a))
        assertTrue("it offers the hold now", "Hold" in texts(a))
        assertEquals("the borrow was sent once", listOf("POST /card/111/loan/77"), posts())
    }

    /** A copy taken between the question and the answer, where no hold can be placed: no hold is suggested. */
    @Test fun aRefusedBorrowWithNoHoldToOfferDoesNotSuggestOne() {
        val a = searched(""""isAvailable":true,"ownedCopies":2,"availableCopies":1""")        // no isHoldable: no holds taken
        live("77", """"isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        http.on("POST", "/card/111/loan/77", 400, """{"result":"upstream_failure","upstream":{"errorCode":"TitleNoLongerAvailable"}}""")
        live("77", """"isAvailable":false,"ownedCopies":2,"availableCopies":0,"holdsCount":1""")
        ask.yes()
        waitFor("the message") { "The last copy was just taken. Los Angeles Public Library does not take holds on it." in texts(a) }
        assertTrue(texts(a).toString(), "1 waiting on 2 copies  ·  cannot be placed on hold" in texts(a))
        assertTrue(texts(a).toString(), texts(a).none { it.contains("Place a hold") } && "Hold" !in texts(a))
        assertEquals(listOf("POST /card/111/loan/77"), posts())
    }

    /**
     * A ready hold on one card whose borrow is turned down, while results searched at another card's library show the
     * same title: that row is the other library's, so it is neither read again there nor used to word the refusal.
     */
    @Test fun aRefusedHoldBorrowLeavesOtherLibrariesResultsAlone() {
        val two = """{"result":"synchronized",
          "cards":[{"cardId":"111","advantageKey":"lapl","library":{"name":"Los Angeles Public Library"}},{"cardId":"222","advantageKey":"poudre","library":{"name":"Riverside Public Library District"}}],
          "loans":[],
          "holds":[{"id":"77","cardId":"222","title":"Emma","type":{"id":"ebook"},"isAvailable":true}]}"""
        http.on("GET", "/chip/sync", 200, two)
        store.searchIn = "111"          // Los Angeles' chip: results from that library alone
        val a = open()
        waitFor("the shelf") { "Emma" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"isAvailable":true,"ownedCopies":2,"availableCopies":1}]}""")
        search(a, "emma")
        waitFor("the results") { texts(a).count { it == "Emma" } == 2 }
        http.on("GET", "/card/222/loan/77/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")        // the hold's: the result, on hold, offers none
        val ask = nextDialog(before)
        assertTrue(ask.say(), ask.say().startsWith("\"Emma\" from Riverside Public Library District for 14 days."))
        http.on("POST", "/card/222/loan/77", 400, """{"result":"upstream_failure","upstream":{"errorCode":"TitleNoLongerAvailable"}}""")
        ask.yes()
        waitFor("the message") { "The last copy was just taken." in texts(a) }
        assertTrue("Los Angeles is not asked about Riverside's copy: ${http.paths()}", http.paths().none { it.endsWith("/media/availability") })
        assertEquals(listOf("POST /card/222/loan/77"), posts())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /** A hold that has come in, whose copy Libby then says was taken: it is held already, so no hold is suggested. */
    @Test fun aReadyHoldWhoseCopyWentIsNotToldToPlaceAHold() {
        http.on("GET", "/chip/sync", 200, shelf.replace("\"isAvailable\":false", "\"isAvailable\":true"))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/card/111/loan/9002/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        http.on("POST", "/card/111/loan/9002", 400, """{"result":"upstream_failure","upstream":{"errorCode":"TitleNoLongerAvailable"}}""")
        ask.yes()
        waitFor("the message") { "The last copy was just taken." in texts(a) }
        assertTrue(texts(a).toString(), texts(a).none { it.contains("Place a hold") })
        assertEquals(listOf("POST /card/111/loan/9002"), posts())
    }

    @Test fun resultsStayAcrossVisitsAndAreReadAgainAfterFiveMinutes() {
        http.on("GET", "/chip/sync", 200, shelf)
        val first = open()
        waitFor("the shelf") { "Circe" in texts(first) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":1,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4}]}""")
        search(first, "emma")
        waitFor("the results") { "Emma" in texts(first) }
        val asked = http.sent.size
        // left and opened again (Add books, Libby): the screen is made again, and asks nothing within five minutes
        leave(first)
        val ctl = Robolectric.buildActivity(LibbyActivity::class.java).setup().windowFocusChanged(true)
        val a = ctl.get()
        Thread.sleep(50); idle()
        assertTrue("the results are kept: ${texts(a)}", "4 waiting on 2 copies" in texts(a))
        assertEquals("no sync and no search: ${http.paths()}", asked, http.sent.size)
        // another screen fetched the shelf meanwhile (the account's Refresh): drawn, and the results stay with it
        store.shelfJson = shelf.replace("Circe", "Circe, Again")
        ctl.pause().resume(); idle()
        assertTrue(texts(a).toString(), "Circe, Again" in texts(a))
        assertTrue("a newer shelf does not wipe the results", "Emma" in texts(a))
        assertEquals(asked, http.sent.size)
        // back after six minutes: the results' numbers are read again, in one call, and the shelf is not
        LibbyPlugin.now = { System.currentTimeMillis() + 6 * 60_000L }
        live("77", """"isAvailable":true,"isHoldable":true,"ownedCopies":2,"availableCopies":1""")
        ctl.pause().resume(); idle()
        waitFor("the fresh numbers") { texts(a).any { it == "Available now" } }
        assertEquals(listOf("POST /libraries/lapl/media/availability"), http.paths().drop(asked))
        assertEquals(listOf("77"), JSONObject(http.sent.last().json!!).getJSONArray("ids").let { ids -> (0 until ids.length()).map { ids.getString(it) } })
        ctl.pause().resume(); idle(); Thread.sleep(50); idle()
        assertEquals("then not again for five minutes", asked + 1, http.sent.size)
    }

    // ------------------------------------------------------------------ details (S2)

    private val record = """{"id":"9001","title":"Pride and Prejudice","firstCreatorName":"Jane Austen","type":{"id":"ebook"},
        "detailedSeries":{"seriesName":"Austen Novels","readingOrder":"2"},"publishDateText":"01/28/1813","starRating":4.3,"starRatingCount":1200,
        "subjects":[{"name":"Fiction"},{"name":"Classic Literature"}],"publisher":{"name":"Penguin"},"languages":[{"name":"English"}],
        "formats":[{"id":"ebook-epub-adobe","isbn":"9780141439518"}],"description":"<p>It is a truth <i>universally</i> acknowledged&#8230;</p>"}"""

    @Test fun aLoansDetailsAreLookedUpOnceAndOpenWhole() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        val gate = http.hold("GET", "/libraries/lapl/media/9001")
        http.on("GET", "/libraries/lapl/media/9001", 200, record)
        val before = ShadowDialog.getLatestDialog()
        row(a, "Pride and Prejudice").performClick(); idle()
        waitFor("the heading") { "Asking Libby about \"Pride and Prejudice\"..." in texts(a) }
        Thread.sleep(50); idle()
        assertTrue("no dialog before its details have come", ShadowDialog.getLatestDialog() === before)
        gate.countDown()
        val d = nextDialog(before)
        val say = d.say()
        assertTrue(say, say.contains("Book 2 of Austen Novels, 1813"))
        assertTrue(say, say.contains("4.3 stars from 1,200 ratings"))
        assertTrue(say, say.contains("Fiction, Classic Literature"))
        assertTrue(say, say.contains("Penguin  ·  English\nISBN 9780141439518"))
        assertTrue("the description, as plain text: $say", say.contains("\nIt is a truth universally acknowledged…"))
        assertTrue("the catalog, without the account", http.sent.last().headers["Authorization"] == null)
        d.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick(); idle()
        // kept: the second look asks nothing
        val asked = http.sent.size
        row(a, "Pride and Prejudice").performClick(); idle()
        val again = nextDialog(d)
        assertTrue(again.say().contains("It is a truth universally acknowledged"))
        assertEquals(asked, http.sent.size)
    }

    /** A hold that has come in: its details and its Borrow question are both made ready before the one dialog opens. */
    @Test fun aReadyHoldsDetailsHaveItsQuestionReady() {
        http.on("GET", "/chip/sync", 200, shelf.replace("\"isAvailable\":false", "\"isAvailable\":true"))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media/9002", 200, """{"id":"9002","title":"Circe","type":{"id":"ebook"},"description":"A witch."}""")
        http.on("GET", "/card/111/loan/9002/periods", 200, """{"preference":[21,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        row(a, "Circe").performClick(); idle()
        val d = nextDialog(before)
        assertTrue(d.say(), d.say().endsWith("A witch."))
        assertEquals(listOf("GET /chip/sync", "GET /libraries/lapl/media/9002", "GET /card/111/loan/9002/periods"), http.paths())
        d.yes(); idle()
        val ask = nextDialog(d)
        assertTrue("straight to the question, with nothing asked between the two: ${ask.say()}", ask.say().startsWith("\"Circe\" from Los Angeles Public Library for 21 days."))
        assertEquals(3, http.sent.size)
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
        http.on("POST", "/card/111/loan/9002", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the loan") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals(21, borrowBody().getInt("period"))
    }

    @Test fun aResultsDetailsAreLiveAndItsBorrowIsReady() {
        val a = searched(""""isAvailable":true,"isHoldable":true,"ownedCopies":3,"availableCopies":2,"description":"<b>Handsome</b>, clever and rich.",
            "detailedSeries":{"seriesName":"Highbury","readingOrder":"1"},"publishDateText":"12/23/1815"""")
        assertTrue("the row's series and year: ${texts(a)}", "Book 1 of Highbury, 1815" in texts(a))
        live("77", """"isAvailable":true,"isHoldable":true,"ownedCopies":3,"availableCopies":1""")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"preference":[7,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        row(a, "Emma").performClick(); idle()
        val d = nextDialog(before)
        assertTrue("the live numbers: ${d.say()}", d.say().contains("1 of 3 copies on the shelf"))
        assertTrue(d.say(), d.say().endsWith("Handsome, clever and rich."))
        val asked = http.sent.size
        d.yes(); idle()
        val ask = nextDialog(d)
        assertEquals("\"Emma\" from Los Angeles Public Library for 7 days.", ask.say())
        assertEquals("nothing asked between the two dialogs", asked, http.sent.size)
        assertEquals(emptyList<String>(), posts())
    }

    // ------------------------------------------------------------------ filters and sort (S3), paging (S5)

    @Test fun theFiltersSearchAgainAndMoreKeepsThePagesOwn() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        // no results yet: a filter is only kept
        filter(a, "Available now")
        assertTrue(store.filters.availableOnly); assertEquals(1, http.sent.size)
        filter(a, "Available now")
        assertFalse(store.filters.availableOnly)
        val next = ""","links":{"next":{"page":2}}"""
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":30,"items":[{"id":"77","title":"Emma","isAvailable":true}]$next}""")
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        assertFalse(http.sent.last().url.contains("showOnlyAvailable"))
        // with results: the filter searches again at once
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":12,"items":[{"id":"78","title":"Emma (Illustrated)","isAvailable":true}]$next}""")
        filter(a, "Available now")
        waitFor("the narrowed results") { "Emma (Illustrated)" in texts(a) }
        assertTrue(http.sent.last().url, http.sent.last().url.contains("query=emma") && http.sent.last().url.contains("showOnlyAvailable=true") && http.sent.last().url.contains("sortBy=relevance"))
        assertFalse("the results are the new search's alone", "Emma" in texts(a))
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":12,"items":[{"id":"79","title":"Emma: A Retelling","isAvailable":true}]$next}""")
        filter(a, "Newly added")
        waitFor("the new order") { "Emma: A Retelling" in texts(a) }
        assertTrue(http.sent.last().url, http.sent.last().url.contains("sortBy=newlyadded") && http.sent.last().url.contains("showOnlyAvailable=true"))
        assertEquals("newlyadded", store.filters.sort)
        assertTrue("the heading names the filters, which the panel does not show once closed: ${texts(a)}",
            texts(a).any { it.contains("12") && it.contains("available now", ignoreCase = true) && it.contains("newly added", ignoreCase = true) })
        // the filters change meanwhile (a list from Browse elsewhere): More still asks as the search did
        store.filters = SearchFilters()
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":12,"items":[{"id":"80","title":"Emma Again","isAvailable":true}]}""")
        more(a)
        waitFor("page two") { "Emma Again" in texts(a) }
        val u = http.sent.last().url
        assertTrue(u, u.contains("page=2") && u.contains("showOnlyAvailable=true") && u.contains("sortBy=newlyadded"))
        assertFalse("no format filter of any kind (2026-09-24: every book alike): $u", u.contains("format="))
    }

    @Test fun aFilterWhoseSearchFailsIsNotKept() {
        val a = searched(""""isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4""")
        val sent = http.sent.size
        http.offline("GET", "/libraries/lapl/media")
        filter(a, "Available now")
        waitFor("the failed search") { http.sent.size == sent + 1 && texts(a).none { it.startsWith("Searching") } }
        assertTrue(http.sent.last().url, http.sent.last().url.contains("showOnlyAvailable=true"))
        assertFalse("the filter is not left on over results it did not narrow", store.filters.availableOnly)
        assertTrue("the results stay", "4 waiting on 2 copies" in texts(a))
        // tapped again, it searches with it again, and is kept once that is back
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":0,"items":[]}""")
        filter(a, "Available now")
        waitFor("the narrowed search") { "Nothing found for \"emma\" among books available now." in texts(a) }
        assertTrue(store.filters.availableOnly)
    }

    /** More, tapped while the results' numbers are being read again quietly, waits for them and keeps them. */
    @Test fun moreAfterAQuietRefreshKeepsItsNumbers() {
        http.on("GET", "/chip/sync", 200, shelf)
        val ctl = Robolectric.buildActivity(LibbyActivity::class.java).setup()
        val a = ctl.get()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":30,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"isAvailable":true,"isHoldable":true,"ownedCopies":2,"availableCopies":1}],"links":{"next":{"page":2}}}""")
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) && texts(a).any { it.startsWith("RESULTS FOR") } }
        // six minutes on, back on the tab: the quiet read of the numbers is slow, and More is tapped meanwhile
        LibbyPlugin.now = { System.currentTimeMillis() + 6 * 60_000L }
        val gate = http.hold("POST", "/libraries/lapl/media/availability")
        live("77", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"availableCopies":0,"holdsCount":6,"estimatedWaitDays":21""")
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":30,"items":[{"id":"78","title":"Persuasion","type":{"id":"ebook"},"isAvailable":true,"ownedCopies":1,"availableCopies":1}]}""")
        ctl.pause().resume(); idle()
        more(a)
        gate.countDown()
        waitFor("page two") { "Persuasion" in texts(a) && !texts(a).contains("Loading more...") }
        assertTrue("the numbers just read stay: ${texts(a)}", "6 waiting on 2 copies  ·  about 3 weeks" in texts(a))
        assertEquals(listOf("POST /libraries/lapl/media/availability", "GET /libraries/lapl/media"), http.paths().takeLast(2))
        val asked = http.sent.size
        ctl.pause().resume(); idle(); Thread.sleep(50); idle()
        assertEquals("and they count as just read: nothing asked again", asked, http.sent.size)
    }

    @Test fun moreDropsRepeatsAndStopsOnAnEmptyPage() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        fun item(id: Int) = """{"id":"$id","title":"Book $id","isAvailable":true}"""
        val next = ""","links":{"next":{"page":9}}"""
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":500,"items":[${item(1)},${item(2)},${item(2)}]$next}""")
        search(a, "book")
        waitFor("the results") { "Book 1" in texts(a) }
        assertEquals("a title the page repeats shows once", 1, texts(a).count { it == "Book 2" })
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":500,"items":[${item(2)},${item(3)}]$next}""")
        more(a)
        waitFor("page two") { "Book 3" in texts(a) }
        assertEquals("a title the last page had shows once", 1, texts(a).count { it == "Book 2" })
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":500,"items":[]$next}""")
        more(a)
        waitFor("page three") { http.sent.last().url.contains("page=3") && !texts(a).contains("Loading more...") }
        assertFalse("an empty page ends the results", "More results" in texts(a))
        assertEquals(3, texts(a).count { it.startsWith("Book ") })
    }

    // ------------------------------------------------------------------ row words and holds (S4)

    @Test fun holdsGoByIsHoldableAndATitleNotOutSaysWhenItComes() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":3,"items":[
            {"id":"77","title":"Emma","type":{"id":"ebook"},"isAvailable":false,"ownedCopies":2,"holdsCount":6},
            {"id":"78","title":"Sanditon","type":{"id":"ebook"},"isAvailable":false,"isHoldable":true,"ownedCopies":0,"holdsCount":2,"isPreReleaseTitle":true,"estimatedReleaseDate":"2099-11-04T04:00:00Z"},
            {"id":"79","title":"Lady Susan","type":{"id":"ebook"},"isAvailable":false,"isHoldable":true,"ownedCopies":0}]}""")
        search(a, "austen")
        waitFor("the results") { "Emma" in texts(a) }
        val t = texts(a)
        assertTrue("no isHoldable: no hold, and it says so: $t", "6 waiting on 2 copies  ·  cannot be placed on hold" in t)
        assertTrue(t.toString(), "Coming Nov 4, 2099  ·  2 waiting" in t)
        assertTrue(t.toString(), "Not owned by this library" in t)
        assertEquals("a hold where Libby takes one, owned copies or not", 2, t.count { it == "Hold" })
        assertFalse("Borrow" in t)
    }

    /** Libby's own word on owning comes first: a title it owns with no copies yet is a wait list, not "Not owned". */
    @Test fun aTitleTheLibraryOwnsWithNoCopiesYetIsNotCalledNotOwned() {
        val a = searched(""""isAvailable":false,"isHoldable":true,"isOwned":true,"ownedCopies":0,"isPreReleaseTitle":false""")
        assertTrue(texts(a).toString(), "Wait list" in texts(a))
        assertTrue(texts(a).toString(), texts(a).none { it.startsWith("Not owned") })
        assertTrue("it takes holds", "Hold" in texts(a))
    }

    // ------------------------------------------------------------------ what Libby sends back (S6)

    /** Emma, DRM-free, as the borrow sends it back and the fresh shelf has it. */
    private val lentEmma = """{"id":"77","cardId":"111","title":"Emma","type":{"id":"ebook"},"expireDate":"2099-10-07T16:00:00Z","formats":[{"id":"ebook-epub-open","fileSize":480000}]}"""

    /** Borrowed from the results, up to the Yes: the question is open, nothing sent yet. */
    private fun askedToBorrow(formats: String): Pair<LibbyActivity, android.app.AlertDialog> {
        val a = searched(""""formats":$formats,"isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        live("77", """"isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        http.on("GET", "/card/111/loan/77/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        return a to nextDialog(before)
    }

    /**
     * A borrow of a book that only comes as a file says when it is due and asks nothing more, as every borrow (the owner,
     * 2026-09-24: every book alike); its Read then asks about the file, before anything is downloaded.
     */
    @Test fun aBorrowOfABookThatComesAsAFileSaysWhenItIsDueAndAsksWhenItIsRead() {
        val (a, ask) = askedToBorrow("""[{"id":"ebook-epub-open","fileSize":480000}]""")
        http.on("POST", "/card/111/loan/77", 200, lentEmma)
        http.on("GET", "/chip/sync", 200, shelf.replace("\"loans\":[", "\"loans\":[$lentEmma,"))
        ShadowToast.reset()
        ask.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Borrowed, due Oct 7, 2099" }
        assertEquals(listOf("POST /card/111/loan/77"), posts())
        assertTrue(http.paths().none { it.contains("/fulfill/") })
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Read")
        val dl = nextDialog(before)
        assertEquals("Read on this reader?", shadowOf(dl).title.toString())
        assertEquals("\"Emma\" comes to this reader as a file, to read here. Libby then keeps this loan in that format, so it cannot also go to a Kindle.", dl.say())
        dl.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick(); idle(); Thread.sleep(50); idle()
        assertTrue("Not now sends nothing: ${http.paths()}", http.paths().none { it.contains("/fulfill/") })
        assertTrue("the loan still has its Read: ${texts(a)}", "Read" in texts(a))
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun theDownloadAfterABorrowIsTheLoanOnTheFreshShelf() {
        val (a, ask) = askedToBorrow("""[{"id":"ebook-epub-open","fileSize":480000}]""")
        http.on("POST", "/card/111/loan/77", 200, "{}")          // nothing sent back: the fresh shelf has the loan and its end
        http.on("GET", "/chip/sync", 200, shelf.replace("\"loans\":[", "\"loans\":[$lentEmma,"))
        ShadowToast.reset()
        ask.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Borrowed, due Oct 7, 2099" }
        val epub = minimalEpub(); http.file = epub
        http.on("GET", "/card/111/loan/77/fulfill/ebook-epub-open", 200, """{"fulfill":{"href":"https://cdn.example/e.epub"}}""")
        http.on("GET", "/chip/sync", 200, shelf.replace("\"loans\":[", "\"loans\":[$lentEmma,"))
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Read")
        nextDialog(before).yes()
        waitFor("the book opens") { shadowOf(a).peekNextStartedActivity()?.component?.className == com.bookedos.reader.ui.ReaderActivity::class.java.name }
        assertEquals(listOf("POST /card/111/loan/77", "GET /chip/sync", "GET /card/111/loan/77/fulfill/ebook-epub-open", "GET /chip/sync"),
            http.paths().dropWhile { !it.startsWith("POST /card/") })
        assertTrue(imported.single().contentEquals(epub))
        assertEquals("kept with the loan's own end", com.bookedos.reader.plugin.libby.LibbyJson.expiry("2099-10-07T16:00:00Z"), Db(ctx).pluginBooks("libby").single().second)
    }

    @Test fun aProtectedBorrowSaysWhenItIsDueAndAsksNothingMore() {
        val (a, ask) = askedToBorrow("""[{"id":"ebook-overdrive"},{"id":"ebook-kindle"}]""")
        // what Libby sends back comes first; the shelf's own date is only a fallback
        http.on("POST", "/card/111/loan/77", 200, """{"id":"77","cardId":"111","expireDate":"2099-10-07T16:00:00Z"}""")
        http.on("GET", "/chip/sync", 200, shelf.replace("\"loans\":[", "\"loans\":[{\"id\":\"77\",\"cardId\":\"111\",\"title\":\"Emma\",\"expireDate\":\"2099-10-09T16:00:00Z\",\"formats\":[{\"id\":\"ebook-overdrive\"}]},"))
        ask.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Borrowed, due Oct 7, 2099" }
        Thread.sleep(50); idle()
        assertTrue("no question after a copy-protected borrow", ShadowDialog.getLatestDialog() === ask)
        assertTrue(texts(a).toString(), "Read" in texts(a))
    }

    /**
     * Each kind of hold's line on the shelf: a copy waiting, first in line, delivery paused, nothing known. Pictures,
     * light and dark: app/build/shots/libby-holds-*.
     */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun eachHoldSaysWhereItStands() {
        fun hold(id: String, title: String, fields: String) = """{"id":"$id","cardId":"111","title":"$title","type":{"id":"ebook"},$fields}"""
        val holds = listOf(hold("9003", "Emma", "\"isAvailable\":true,\"holdListPosition\":1"),
            hold("9004", "Persuasion", "\"isAvailable\":false,\"holdListPosition\":1,\"estimatedWaitDays\":92"),
            hold("9005", "Sanditon", "\"isAvailable\":false,\"holdListPosition\":2,\"suspensionFlag\":true"),
            hold("9006", "Lady Susan", "\"isAvailable\":false"))
        try {
            for (dark in listOf(false, true)) {
                Prefs(ctx).darkMode = dark
                http.on("GET", "/chip/sync", 200, shelf.replace("\"holds\":[", "\"holds\":[" + holds.joinToString(",") + ","))
                val a = open()
                waitFor("the shelf") { "Lady Susan" in texts(a) }
                val t = texts(a)
                for (line in listOf("Your copy is ready", "Next in line  ·  about 4 months",
                        "Delivery paused", "On hold", "3rd in line  ·  about 3 weeks"))
                    assertTrue("$line in $t", line in t)
                val paper = if (dark) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                assertTrue(Shots.save(a.window.decorView, "libby-holds-" + if (dark) "dark" else "light", w = 1190, h = 1580, paper = paper).length() > 0)
            }
        } finally { Prefs(ctx).darkMode = false }
    }

    /**
     * A search result already on hold says "On hold" once, first, and the hold's line goes on after it in lowercase, as
     * any line does; the same hold on the shelf starts its line with a capital. One library's results and their details,
     * then all libraries'. Pictures, light and dark: app/build/shots/libby-results-on-hold-*.
     */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun aResultOnHoldSaysSoOnceAndGoesOnInLowercase() {
        fun hold(id: String, title: String, fields: String) = """{"id":"$id","cardId":"111","title":"$title","type":{"id":"ebook"},$fields}"""
        val holds = listOf(hold("9004", "Persuasion", "\"isAvailable\":false,\"estimatedWaitDays\":21"),
            hold("9005", "Sanditon", "\"isAvailable\":false,\"holdListPosition\":1,\"estimatedWaitDays\":21"),
            hold("9006", "Lady Susan", "\"isAvailable\":false"), hold("9003", "Emma", "\"isAvailable\":true"),
            hold("9007", "Northanger Abbey", "\"isAvailable\":false,\"holdListPosition\":2,\"suspensionFlag\":true"))
        val held = """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4"""
        val found = page(item("9004", "Persuasion", held), item("9005", "Sanditon", held), item("9006", "Lady Susan", held),
            item("9003", "Emma", held), item("9007", "Northanger Abbey", held), item("9002", "Circe", held))
        val onHold = listOf("On hold  ·  about 3 weeks", "On hold  ·  next in line  ·  about 3 weeks",
            "On hold", "On hold  ·  your copy is ready", "On hold  ·  delivery paused",
            "On hold  ·  3rd in line  ·  about 3 weeks")
        try {
            for (dark in listOf(false, true)) {
                Prefs(ctx).darkMode = dark
                http.on("GET", "/chip/sync", 200, shelf.replace("\"holds\":[", "\"holds\":[" + holds.joinToString(",") + ","))
                val a = open()
                waitFor("the shelf") { "Lady Susan" in texts(a) }
                assertTrue("the shelf's line starts with a capital: ${texts(a)}", "About 3 weeks" in texts(a))
                http.on("GET", "/libraries/lapl/media", 200, found)
                search(a, "austen")
                waitFor("the results") { texts(a).count { it == "Persuasion" } == 2 && texts(a).none { it.startsWith("Searching") } }
                val t = texts(a)
                for (line in onHold) assertTrue("$line in $t", line in t)
                assertTrue("\"On hold\" said once: $t", t.none { "On hold  ·  On hold" in it })
                assertTrue("the shelf below keeps its own: $t", "Next in line  ·  about 3 weeks" in t)
                val paper = if (dark) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                assertTrue(Shots.save(a.window.decorView, "libby-results-on-hold-" + if (dark) "dark" else "light", w = 1190, h = 1580, paper = paper).length() > 0)
                if (dark) continue
                // the details from a result say it the same way
                val d = details(a, "Persuasion", "9004")
                assertTrue(d.say(), d.say().contains("\nOn hold  ·  about 3 weeks\n"))
                d.dismiss(); idle()
            }
        } finally { Prefs(ctx).darkMode = false }
        // all libraries: the hold at Los Angeles, the title found at both
        http.on("GET", "/chip/sync", 200, twoCards)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, page(item("9002", "Circe", held)))
        http.on("GET", "/libraries/poudre/media", 200, page(item("9002", "Circe", held)))
        search(a, "circe")
        waitFor("the results") { texts(a).count { it == "Circe" } == 2 }
        assertTrue(texts(a).toString(), "On hold  ·  3rd in line  ·  about 3 weeks" in texts(a))
        assertTrue(texts(a).toString(), "3rd in line  ·  about 3 weeks" in texts(a))
    }

    @Test fun aHoldSaysWhereItStandsInLine() {
        val a = searched(""""isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4""")
        tap(a, "Hold")
        val ask = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        http.on("POST", "/card/111/hold/77", 200, """{"id":"77","cardId":"111","holdListPosition":5}""")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Hold placed, 5th in line" }
        // nothing sent back: the fresh shelf says where
        waitFor("the tab") { "Hold" in texts(a) && !texts(a).contains("Placing the hold...") }
        tap(a, "Hold")
        val again = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        assertTrue(again !== ask)
        http.on("POST", "/card/111/hold/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf.replace("\"holds\":[", "\"holds\":[{\"id\":\"77\",\"cardId\":\"111\",\"title\":\"Emma\",\"holdListPosition\":6},"))
        again.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Hold placed, 6th in line" }
        assertEquals(listOf("POST /card/111/hold/77", "POST /card/111/hold/77"), posts())
    }

    // ------------------------------------------------------------------ the card's rules (S7)

    /** The shelf's card with these rules; its one hold ready to borrow, so that has a Borrow too. */
    private fun ruled(rules: String) = shelf.replace("\"advantageKey\":\"lapl\",", "\"advantageKey\":\"lapl\",$rules,").replace("\"isAvailable\":false", "\"isAvailable\":true")

    @Test fun aFullCardSaysSoAndSendsNothing() {
        http.on("GET", "/chip/sync", 200, ruled(""""limits":{"loan":10,"hold":15},"counts":{"loan":10,"hold":15}"""))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":2,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"isAvailable":true,"ownedCopies":2,"availableCopies":1},
            {"id":"78","title":"Persuasion","type":{"id":"ebook"},"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":3}]}""")
        search(a, "austen")
        waitFor("the results") { "Persuasion" in texts(a) }
        val sent = http.sent.size
        val before = ShadowDialog.getLatestDialog()
        ShadowToast.reset()
        tap(a, "Borrow")
        assertEquals("10 of 10 loans on this card. Return one to borrow another.", ShadowToast.getTextOfLatestToast())
        ShadowToast.reset()
        all(a.window.decorView).filterIsInstance<TextView>().filter { it.text == "Borrow" }[1].performClick(); idle()       // the hold that has come in
        assertEquals("10 of 10 loans on this card. Return one to borrow another.", ShadowToast.getTextOfLatestToast())
        tap(a, "Hold")
        assertEquals("15 of 15 holds on this card. Cancel one to place another.", ShadowToast.getTextOfLatestToast())
        Thread.sleep(50); idle()
        assertEquals("nothing asked, not even the live numbers: ${http.paths()}", sent, http.sent.size)
        assertTrue("and no question", ShadowDialog.getLatestDialog() === before)
        // the result's details: the live numbers, but no Borrow question made ready, and its Borrow says the same
        live("77", """"isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        row(a, "Emma").performClick(); idle()
        val d = nextDialog(before)
        assertEquals(listOf("POST /libraries/lapl/media/availability"), http.paths().drop(sent))
        ShadowToast.reset()
        d.yes(); idle()
        assertEquals("10 of 10 loans on this card. Return one to borrow another.", ShadowToast.getTextOfLatestToast())
        Thread.sleep(50); idle()
        assertEquals("no period asked, nothing sent: ${http.paths()}", sent + 1, http.sent.size)
        assertTrue(ShadowDialog.getLatestDialog() === d)
        assertEquals(emptyList<String>(), posts())
    }

    @Test fun theShelfCountsWhenTheCardDoesNot() {
        // a limit of 1 and no counts: the card's one loan on the shelf fills it; a hold limit of 0 is none known
        http.on("GET", "/chip/sync", 200, ruled(""""limits":{"loan":1,"hold":0}"""))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        ShadowToast.reset()
        tap(a, "Borrow")
        assertEquals("1 of 1 loan on this card. Return one to borrow another.", ShadowToast.getTextOfLatestToast())
        assertEquals(listOf("GET /chip/sync"), http.paths())
    }

    /** A magazine issue on the card, as Libby's own count leaves it out of the limit. */
    private val magazine = """{"id":"9005","cardId":"111","title":"The New Yorker","expireDate":"2099-10-07T16:00:00Z","type":{"id":"magazine"},"formats":[{"id":"magazine-overdrive"}]},"""

    /** A borrow Libby would allow is asked about: the card's own count is Libby's, and magazines do not count toward the limit. */
    @Test fun aMagazineDoesNotFillTheCard() {
        // two loans on a card of two, one of them a magazine: Libby counts one
        http.on("GET", "/chip/sync", 200, ruled(""""limits":{"loan":2,"hold":15},"counts":{"loan":1,"hold":1}""").replace("\"loans\":[", "\"loans\":[$magazine"))
        val a = open()
        waitFor("the shelf") { "The New Yorker" in texts(a) }
        http.on("GET", "/card/111/loan/9002/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        ShadowToast.reset()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        assertTrue(ask.say(), ask.say().startsWith("\"Circe\" from Los Angeles Public Library for 14 days."))
        assertEquals("no limit said", null, ShadowToast.getTextOfLatestToast())
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
    }

    @Test fun aCardWithNoCountLeavesMagazinesOutOfTheShelfsCount() {
        http.on("GET", "/chip/sync", 200, ruled(""""limits":{"loan":2}""").replace("\"loans\":[", "\"loans\":[$magazine"))
        val a = open()
        waitFor("the shelf") { "The New Yorker" in texts(a) }
        http.on("GET", "/card/111/loan/9002/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        ShadowToast.reset()
        tap(a, "Borrow")
        val ask = nextDialog(before)
        assertEquals("no limit said", null, ShadowToast.getTextOfLatestToast())
        assertEquals(emptyList<String>(), posts())
        ask.no(); idle()
        // a second ebook fills it: counted from the shelf, the magazine still left out
        val second = """{"id":"9006","cardId":"111","title":"Emma","expireDate":"2099-10-07T16:00:00Z","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}]},"""
        http.on("GET", "/chip/sync", 200, ruled(""""limits":{"loan":2}""").replace("\"loans\":[", "\"loans\":[$magazine$second"))
        tap(a, "Refresh")
        waitFor("the fresh shelf") { "Emma" in texts(a) }
        ShadowToast.reset()
        tap(a, "Borrow")
        assertEquals("2 of 2 loans on this card. Return one to borrow another.", ShadowToast.getTextOfLatestToast())
        assertEquals(emptyList<String>(), posts())
    }

    @Test fun aCardThatCannotPlaceHoldsOffersNone() {
        http.on("GET", "/chip/sync", 200, shelf.replace("\"advantageKey\":\"lapl\",", "\"advantageKey\":\"lapl\",\"canPlaceHolds\":false,"))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":2,"items":[{"id":"77","title":"Emma","type":{"id":"ebook"},"isAvailable":true,"isHoldable":true,"ownedCopies":2,"availableCopies":1},
            {"id":"78","title":"Persuasion","type":{"id":"ebook"},"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":3}]}""")
        search(a, "austen")
        waitFor("the results") { "Persuasion" in texts(a) }
        assertTrue(texts(a).toString(), "3 waiting on 2 copies  ·  this card cannot place holds" in texts(a))
        assertFalse("no Hold: ${texts(a)}", "Hold" in texts(a))
        // the copy goes before the Borrow: no hold offered instead, and why
        live("77", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":1""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        waitFor("the message") { texts(a).any { it.startsWith("The last copy of \"Emma\" was just taken") } }
        assertTrue(texts(a).toString(), texts(a).any { it.endsWith("This card cannot place holds.") })
        assertTrue(ShadowDialog.getLatestDialog() === before)
        assertEquals(emptyList<String>(), posts())
    }

    // ------------------------------------------------------------------ handing off to Libby (S8)

    @Test fun aLoanLibbyKeepsSaysReadOrListenInLibby() {
        val audio = """{"id":"9004","cardId":"111","title":"Dune","expireDate":"2099-10-07T16:00:00Z","type":{"id":"audiobook"},"formats":[{"id":"audiobook-overdrive"}]},"""
        http.on("GET", "/chip/sync", 200, shelf.replace("\"loans\":[", "\"loans\":[$audio"))
        val a = open()
        waitFor("the shelf") { "Dune" in texts(a) }
        assertTrue(texts(a).toString(), "Listen in Libby" in texts(a) && "Read in Libby" in texts(a))
        tap(a, "Read in Libby")
        val go = shadowOf(a).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, go.action); assertEquals(LibbyPlugin.LIBBY_SHELF, go.dataString)
        assertEquals("nothing sent", listOf("GET /chip/sync"), http.paths())
    }

    @Test fun resultsAndHoldsCanBeSeenInLibby() {
        val a = searched(""""isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4""")
        live("77", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4""")
        val before = ShadowDialog.getLatestDialog()
        row(a, "Emma").performClick(); idle()
        val d = nextDialog(before)
        val see = d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL)
        assertEquals("See in Libby", see.text.toString())
        val asked = http.sent.size
        see.performClick(); idle()
        val go = shadowOf(a).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, go.action); assertEquals("https://libbyapp.com/library/lapl", go.dataString)
        assertFalse("no token in the address", go.dataString!!.contains(store.identity))
        // a hold still waiting: its details, then Libby
        http.on("GET", "/libraries/lapl/media/9002", 200, """{"id":"9002","title":"Circe","description":"A witch."}""")
        row(a, "Circe").performClick(); idle()
        val h = nextDialog(d)
        assertEquals("See in Libby", h.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        assertEquals("Cancel hold", h.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).text.toString())
        h.yes(); idle()
        assertEquals("https://libbyapp.com/library/lapl", shadowOf(a).nextStartedActivity.dataString)
        assertEquals("only the record was asked for: ${http.paths()}", listOf("GET /libraries/lapl/media/9002"), http.paths().drop(asked))
        assertEquals(emptyList<String>(), posts())
        assertEquals("a key is written into the address, not trusted", "https://libbyapp.com/library/a%2Fb%3Fx%3D1", LibbyPlugin.libraryUrl("a/b?x=1"))
    }

    // ------------------------------------------------------------------ the lending period (the Later list, 3)

    /** The period cells in a question, by their words. */
    private fun cells(d: android.app.Dialog) = all(d.window!!.decorView).filterIsInstance<TextView>().filter { it.contentDescription != null }.map { it.text.toString() }
    /** The period filled in a question. */
    private fun chosen(d: android.app.Dialog) = all(d.window!!.decorView).filterIsInstance<TextView>().single { it.contentDescription != null && it.isSelected }.text.toString()
    private fun pick(d: android.app.Dialog, label: String) { all(d.window!!.decorView).filterIsInstance<TextView>().first { it.contentDescription != null && it.text == label }.performClick(); idle() }
    private fun dialogTexts(d: android.app.Dialog) = all(d.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }

    /** A result with a copy on the shelf, up to its Borrow question, with Libby's lending periods for it as [code] and [periods] say. */
    private fun askedToBorrowWith(periods: String, code: Int = 200): Pair<LibbyActivity, android.app.AlertDialog> {
        val a = searched(""""isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        live("77", """"isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        http.on("GET", "/card/111/loan/77/periods", code, periods)
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Borrow")
        return a to nextDialog(before)
    }

    private val threePeriods = """{"options":[[7,"days"],[14,"days"],[21,"days"]],"preference":[14,"days"]}"""

    @Test fun theChosenPeriodIsSent() {
        val (_, ask) = askedToBorrowWith(threePeriods)
        assertEquals("the words leave the period to the row under them", "\"Emma\" from Los Angeles Public Library.", ask.say())
        assertTrue(dialogTexts(ask).toString(), "Lending period" in dialogTexts(ask))
        assertEquals(listOf("7 days", "14 days", "21 days"), cells(ask))
        assertEquals("Libby's preference, filled", "14 days", chosen(ask))
        pick(ask, "21 days")
        assertEquals("21 days", chosen(ask))
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
        http.on("POST", "/card/111/loan/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the loan") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        val b = borrowBody()
        assertEquals(21, b.getInt("period")); assertEquals("days", b.getString("units"))
        assertEquals(listOf("POST /card/111/loan/77"), posts())
    }

    /** A tap on a period asks nothing, opens nothing and cleans nothing: the question stays, and only the row repaints. */
    @Test fun tappingAPeriodSendsNothing() {
        var cleans = 0
        PanelClean.sink = { _, _, _ -> cleans++ }
        val (_, ask) = askedToBorrowWith(threePeriods)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val sent = http.sent.size; val before = cleans
        for (p in listOf("7 days", "21 days", "14 days", "7 days")) pick(ask, p)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals("no request: ${http.paths()}", sent, http.sent.size)
        assertEquals("no clean", before, cleans)
        assertTrue("the same question, still up", ShadowDialog.getLatestDialog() === ask && ask.isShowing)
        assertEquals("7 days", chosen(ask))
        ask.no(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals("the question's close is what cleans the panel, once", before + 1, cleans)
        assertEquals("Not now sends nothing", emptyList<String>(), posts())
    }

    @Test fun oneOptionShowsNoControl() {
        val (_, ask) = askedToBorrowWith("""{"options":[[14,"days"]],"preference":[14,"days"]}""")
        assertEquals("\"Emma\" from Los Angeles Public Library for 14 days.", ask.say())
        assertTrue(dialogTexts(ask).toString(), "Lending period" !in dialogTexts(ask) && cells(ask).isEmpty())
    }

    @Test fun aFailedPeriodsCallFallsBackToTheCardWithNoControl() {
        val (_, ask) = askedToBorrowWith("""{"result":"not_found"}""", code = 404)
        assertEquals("the card's preference, as the one period", "\"Emma\" from Los Angeles Public Library for 14 days.", ask.say())
        assertTrue(cells(ask).isEmpty())
        http.on("POST", "/card/111/loan/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the loan") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals(14, borrowBody().getInt("period"))
    }

    @Test fun fiveOptionsShowTheirNumbersAlone() {
        val (_, ask) = askedToBorrowWith("""{"options":[[7,"days"],[14,"days"],[21,"days"],[28,"days"],[35,"days"]],"preference":[21,"days"]}""")
        assertTrue(dialogTexts(ask).toString(), "Lending period, in days" in dialogTexts(ask))
        assertEquals(listOf("7", "14", "21", "28", "35"), cells(ask))
        assertEquals("21", chosen(ask))
        pick(ask, "35")
        http.on("POST", "/card/111/loan/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the loan") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals(35, borrowBody().getInt("period")); assertEquals("days", borrowBody().getString("units"))
    }

    /** A ready hold's details made its question ready: the period is chosen there too, straight from the details. */
    @Test fun aReadyHoldsQuestionOffersItsPeriods() {
        http.on("GET", "/chip/sync", 200, shelf.replace("\"isAvailable\":false", "\"isAvailable\":true"))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media/9002", 200, """{"id":"9002","title":"Circe","type":{"id":"ebook"},"description":"A witch."}""")
        http.on("GET", "/card/111/loan/9002/periods", 200, threePeriods)
        val d = details(a, "Circe", "9002", fetch = false)
        val asked = http.sent.size
        d.yes(); idle()
        val ask = nextDialog(d)
        assertEquals("14 days", chosen(ask))
        pick(ask, "7 days")
        assertEquals(asked, http.sent.size)
        http.on("POST", "/card/111/loan/9002", 200, "{}")
        http.on("GET", "/chip/sync", 200, shelf)
        ask.yes()
        waitFor("the loan") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals(7, borrowBody().getInt("period"))
    }

    // ------------------------------------------------------------------ renewing (the Later list, 1)

    private fun iso(ms: Long) = java.time.Instant.ofEpochMilli(ms).toString()
    private val day = 86_400_000L
    /** When the loan is due in [inWindow]: three days from now. */
    private val due = System.currentTimeMillis() + 3 * day
    /** [json] (the shelf) with its loan due at [dueAt], and renewable from three days before that (an hour ago, for [due]). */
    private fun inWindow(json: String = shelf, dueAt: Long = due) =
        json.replace("\"expireDate\":\"2099-10-07T16:00:00Z\"", "\"expireDate\":\"${iso(dueAt)}\",\"renewableOn\":\"${iso(dueAt - 3 * day - 3_600_000L)}\"")
    private fun dueOn(ms: Long) = com.bookedos.reader.plugin.libby.LibbyText.dueOn(ms)

    /** The loan in its renewal window, up to the Renew question: its details made it ready, with Libby's [periods]. */
    private fun askedToRenew(periods: String = """{"preference":[14,"days"]}"""): Pair<LibbyActivity, android.app.AlertDialog> {
        http.on("GET", "/chip/sync", 200, inWindow())
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        http.on("GET", "/card/111/loan/9001/periods", 200, periods)
        val d = details(a, "Pride and Prejudice", "9001")
        d.yes(); idle()
        return a to nextDialog(d)
    }

    @Test fun aLoanBeforeItsWindowSaysWhenItCanBeRenewed() {
        http.on("GET", "/chip/sync", 200, shelf.replace("\"expireDate\":\"2099-10-07T16:00:00Z\"", "\"expireDate\":\"2099-10-07T16:00:00Z\",\"renewableOn\":\"2099-10-04\""))
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        assertTrue(texts(a).toString(), texts(a).none { it.contains("renew") })
        val d = details(a, "Pride and Prejudice", "9001")
        assertTrue(d.say(), d.say().contains("\nCan be renewed from Oct 4, 2099\n"))
        assertEquals("no Renew before the window", "Read in Libby", d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        assertEquals("and nothing asked for it", listOf("GET /chip/sync", "GET /libraries/lapl/media/9001"), http.paths())
        d.no(); idle()
        // a loan whose sync says nothing of renewing: nothing said, nothing offered
        http.on("GET", "/chip/sync", 200, shelf)
        tap(a, "Refresh")
        waitFor("the fresh shelf") { !texts(a).contains("Asking Libby...") }
        val plain = details(a, "Pride and Prejudice", "9001", fetch = false)
        assertFalse(plain.say(), plain.say().contains("renew"))
        assertEquals("Read in Libby", plain.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
    }

    @Test fun aRenewAsksFirstAndSendsOnlyOnYes() {
        http.on("GET", "/chip/sync", 200, inWindow())
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        assertTrue(texts(a).toString(), texts(a).any { it.startsWith("Due in") && it.endsWith("  ·  can be renewed") } && "Read in Libby" in texts(a))
        assertTrue("reading stays on the row", "Read in Libby" in texts(a))
        http.on("GET", "/card/111/loan/9001/periods", 200, threePeriods)
        val d = details(a, "Pride and Prejudice", "9001")
        assertEquals("the question made ready with the details", listOf("GET /chip/sync", "GET /libraries/lapl/media/9001", "GET /card/111/loan/9001/periods"), http.paths())
        assertEquals("Renew", d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        assertEquals("Return", d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).text.toString())
        d.yes(); idle()
        val ask = nextDialog(d)
        assertEquals("Renew it?", shadowOf(ask).title.toString())
        assertEquals("\"Pride and Prejudice\" at Los Angeles Public Library, due ${dueOn(due)}.", ask.say())
        assertEquals("straight from the details, nothing asked between", 3, http.sent.size)
        assertEquals("14 days", chosen(ask))
        ask.no(); idle(); Thread.sleep(50); idle()
        assertEquals("Not now sends nothing", emptyList<String>(), posts())
        // again, another period, and Yes: the renewal once, then one sync
        http.on("GET", "/card/111/loan/9001/periods", 200, threePeriods)
        val again = details(a, "Pride and Prejudice", "9001", fetch = false)
        again.yes(); idle()
        val yes = nextDialog(again)
        assertEquals("the question opens on Libby's preference again", "14 days", chosen(yes))
        pick(yes, "21 days")
        assertEquals(emptyList<String>(), posts())
        http.on("PUT", "/card/111/loan/9001", 200, """{"id":"9001","cardId":"111","expireDate":"${iso(due + 21 * day)}"}""")
        http.on("GET", "/chip/sync", 200, inWindow(dueAt = due + 21 * day))
        ShadowToast.reset()
        yes.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Renewed, due ${dueOn(due + 21 * day)}" }
        assertEquals(listOf("PUT /card/111/loan/9001"), posts())
        assertEquals("then one sync", "GET /chip/sync", http.paths().last())
        val b = JSONObject(http.sent.single { it.method == "PUT" }.json!!)
        assertEquals(21, b.getInt("period")); assertEquals("days", b.getString("units")); assertEquals("ebook", b.getString("title_format"))
        assertEquals(0, b.getInt("lucky_day")); assertTrue(b.has("reporting_context"))
        waitFor("the fresh shelf") { texts(a).none { it.contains("can be renewed") } }
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun aRenewWithOnePeriodSaysIt() {
        val (_, ask) = askedToRenew()
        assertEquals("\"Pride and Prejudice\" at Los Angeles Public Library, due ${dueOn(due)}.\nLending period: 14 days.", ask.say())
        assertTrue(cells(ask).isEmpty())
        assertEquals(emptyList<String>(), posts())
    }

    @Test fun aRenewWhosePeriodsDidNotComeAsksForThemOnItsOwn() {
        http.on("GET", "/chip/sync", 200, inWindow())
        val a = open()
        waitFor("the shelf") { "Pride and Prejudice" in texts(a) }
        http.offline("GET", "/card/111/loan/9001/periods")
        val d = details(a, "Pride and Prejudice", "9001")
        assertEquals("Renew", d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        http.on("GET", "/card/111/loan/9001/periods", 200, """{"options":[[7,"days"],[14,"days"]],"preference":[7,"days"]}""")
        d.yes(); idle()
        val ask = nextDialog(d)
        assertEquals("GET /card/111/loan/9001/periods", http.paths().last())
        assertEquals("7 days", chosen(ask))
        assertEquals(emptyList<String>(), posts())
    }

    @Test fun aRenewWith500AndALaterDueReadsRenewed() {
        val (a, ask) = askedToRenew()
        // Libby fails on its side, but the loan's end moved: renewed, and not sent again
        http.on("PUT", "/card/111/loan/9001", 500, """{"result":"upstream_failure"}""")
        http.on("GET", "/chip/sync", 200, inWindow(dueAt = due + 14 * day))
        ShadowToast.reset()
        ask.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Renewed, due ${dueOn(due + 14 * day)}" }
        assertEquals(listOf("PUT /card/111/loan/9001"), posts())
        assertTrue(texts(a).toString(), texts(a).none { it.startsWith("It did not go through") })
        // a dropped connection: the same
        http.on("GET", "/card/111/loan/9001/periods", 200, """{"preference":[14,"days"]}""")
        http.on("GET", "/chip/sync", 200, inWindow())
        tap(a, "Refresh"); waitFor("the shelf") { texts(a).any { it.endsWith("can be renewed") } }
        val d = details(a, "Pride and Prejudice", "9001", fetch = false)
        d.yes(); idle()
        val again = nextDialog(d)
        http.offline("PUT", "/card/111/loan/9001")
        http.on("GET", "/chip/sync", 200, inWindow(dueAt = due + 7 * day))
        again.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Renewed, due ${dueOn(due + 7 * day)}" }
        assertEquals("each sent once", listOf("PUT /card/111/loan/9001", "PUT /card/111/loan/9001"), posts())
    }

    @Test fun aRenewWith500AndTheSameDueSaysItDidNotGoThrough() {
        val (a, ask) = askedToRenew()
        http.on("PUT", "/card/111/loan/9001", 503, "")
        http.on("GET", "/chip/sync", 200, inWindow())
        ShadowToast.reset()
        ask.yes()
        waitFor("the message") { "It did not go through (HTTP 503). The shelf below is as Libby has it now." in texts(a) }
        assertEquals(null, ShadowToast.getTextOfLatestToast())
        assertEquals(listOf("PUT /card/111/loan/9001"), posts())
        assertTrue("still offered", texts(a).any { it.contains("can be renewed") })
    }

    @Test fun aRenewWith500AndAPartialShelfSaysLibbyDidNotConfirmIt() {
        val (a, ask) = askedToRenew()
        http.on("PUT", "/card/111/loan/9001", 500, """{"result":"upstream_failure"}""")
        http.on("GET", "/chip/sync", 200, partial(noLoans(inWindow()), "loans"))
        ShadowToast.reset()
        ask.yes()
        waitFor("the message") { "Libby did not confirm it. Tap Refresh before trying again: it may have gone through." in texts(a) }
        assertEquals("no Renewed Libby never said", null, ShadowToast.getTextOfLatestToast())
        assertEquals(listOf("PUT /card/111/loan/9001"), posts())
    }

    @Test fun aRenewRefusedForWaitingHoldsSaysSoAndOffersAHold() {
        val (a, ask) = askedToRenew()
        http.on("PUT", "/card/111/loan/9001", 400, """{"result":"upstream_failure"}""")
        live("9001", """"isAvailable":false,"isHoldable":true,"ownedCopies":4,"holdsCount":12""")
        ask.yes()
        waitFor("the message") { "\"Pride and Prejudice\" was not renewed: 12 people are waiting for it. Tap its title below to place a hold, so it comes back to you in turn." in texts(a) }
        assertEquals(listOf("PUT /card/111/loan/9001"), posts())
        assertEquals("the library's line asked once, and no shelf", "POST /libraries/lapl/media/availability", http.paths().last())
        assertTrue(texts(a).toString(), texts(a).none { it.contains("can be renewed") })
        // its details say why and offer a hold instead, with nothing asked of Libby
        val asked = http.sent.size
        val before = ShadowDialog.getLatestDialog()
        row(a, "Pride and Prejudice").performClick(); idle()
        val d = nextDialog(before)
        assertTrue(d.say(), d.say().contains("\nOthers are waiting for it, so Libby will not renew it.\n"))
        assertEquals("Place hold", d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        assertEquals(asked, http.sent.size)
        d.yes(); idle()
        val hold = nextDialog(d)
        assertEquals("Place a hold?", shadowOf(hold).title.toString())
        assertEquals("\"Pride and Prejudice\" at Los Angeles Public Library. Libby lets you know when it is ready.", hold.say())
        assertEquals("the question opens with nothing asked", asked, http.sent.size)
        hold.no(); idle(); Thread.sleep(50); idle()
        assertEquals("Not now sends nothing", listOf("PUT /card/111/loan/9001"), posts())
        // again, and Yes: the hold, then one sync
        row(a, "Pride and Prejudice").performClick(); idle()
        val d2 = nextDialog(hold)
        d2.yes(); idle()
        val yes = nextDialog(d2)
        http.on("POST", "/card/111/hold/9001", 200, "{}")
        http.on("GET", "/chip/sync", 200, inWindow())
        ShadowToast.reset()
        yes.yes()
        waitFor("the toast") { ShadowToast.getTextOfLatestToast() == "Hold placed" }
        assertEquals(listOf("PUT /card/111/loan/9001", "POST /card/111/hold/9001"), posts())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun aRenewRefusedForAnotherReasonSaysLibbysWord() {
        val (a, ask) = askedToRenew()
        http.on("PUT", "/card/111/loan/9001", 400, """{"result":"patron_blocked"}""")
        ask.yes()
        waitFor("the message") { "\"Pride and Prejudice\" was not renewed. Libby said no: patron blocked." in texts(a) }
        assertEquals("nothing else asked", "PUT /card/111/loan/9001", http.paths().last())
        assertTrue("still offered", texts(a).any { it.contains("can be renewed") })
        // a word that names the renewal: Libby's word first, then the line when people are waiting
        http.on("GET", "/card/111/loan/9001/periods", 200, """{"preference":[14,"days"]}""")
        val d = details(a, "Pride and Prejudice", "9001", fetch = false)
        d.yes(); idle()
        val again = nextDialog(d)
        http.on("PUT", "/card/111/loan/9001", 400, """{"result":"upstream_failure","upstream":{"errorCode":"TitleNotRenewable"}}""")
        live("9001", """"isAvailable":false,"isHoldable":true,"ownedCopies":4,"holdsCount":1""")
        again.yes()
        waitFor("the message") { "\"Pride and Prejudice\" was not renewed. Libby said no: title not renewable. 1 person is waiting for it. Tap its title below to place a hold, so it comes back to you in turn." in texts(a) }
        assertEquals(listOf("PUT /card/111/loan/9001", "PUT /card/111/loan/9001"), posts())
    }

    /**
     * A renewal turned down because others wait is that loan's alone, and for a few hours: another loan of the title
     * (its end is another) can be renewed, and so can the same loan once the refusal is six hours old (the line may
     * have cleared). Before the fix it was kept by title id for the whole run, which on the Boox is days.
     */
    @Test fun aRefusedRenewalIsThatLoansAndForAFewHours() {
        val (a, ask) = askedToRenew()
        http.on("PUT", "/card/111/loan/9001", 400, """{"result":"upstream_failure"}""")
        live("9001", """"isAvailable":false,"isHoldable":true,"ownedCopies":4,"holdsCount":12""")
        ask.yes()
        waitFor("the message") { texts(a).any { it.startsWith("\"Pride and Prejudice\" was not renewed: 12 people are waiting for it.") } }
        assertTrue(texts(a).toString(), texts(a).none { it.contains("can be renewed") })
        // another loan of the same title (borrowed again: its end is another), in its own window: it can be renewed
        http.on("GET", "/chip/sync", 200, inWindow(dueAt = due - 5 * 3_600_000L))
        tap(a, "Refresh")
        waitFor("the other loan") { texts(a).any { it.contains("can be renewed") } }
        http.on("GET", "/card/111/loan/9001/periods", 200, """{"preference":[14,"days"]}""")
        val other = details(a, "Pride and Prejudice", "9001", fetch = false)
        assertEquals("Renew", other.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        assertFalse(other.say(), other.say().contains("Others are waiting"))
        other.no(); idle()
        // the loan that was turned down: still turned down, a moment later
        http.on("GET", "/chip/sync", 200, inWindow())
        tap(a, "Refresh")
        waitFor("the refused loan") { !texts(a).contains("Asking Libby...") && texts(a).none { it.contains("can be renewed") } }
        // six hours and more after the refusal, its Renew is back
        LibbyPlugin.now = { System.currentTimeMillis() + 7 * 3_600_000L }
        filter(a, "Available now")      // a redraw, asking nothing
        assertTrue(texts(a).toString(), texts(a).any { it.contains("can be renewed") })
        assertEquals(listOf("PUT /card/111/loan/9001"), posts())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /** A 404 is the loan not being there: said as Libby's, never read as others waiting, and the line is not asked. */
    @Test fun aRenewOfALoanLibbyNoLongerHasSaysSo() {
        val (a, ask) = askedToRenew()
        http.on("PUT", "/card/111/loan/9001", 404, "")
        ask.yes()
        waitFor("the message") { "\"Pride and Prejudice\" was not renewed. Libby does not have that any more. Refresh to see your shelf as it is." in texts(a) }
        assertEquals("nothing else asked", "PUT /card/111/loan/9001", http.paths().last())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun aWhoaOnRenewStopsEverything() {
        val (a, ask) = askedToRenew()
        http.on("PUT", "/card/111/loan/9001", 403, """{"result":"whoa"}""")
        ask.yes()
        waitFor("the message") { "Libby asked this reader to slow down. Try again in a few minutes." in texts(a) }
        assertEquals("no shelf and no line asked after it", "PUT /card/111/loan/9001", http.paths().last())
        assertTrue(store.slowUntil > System.currentTimeMillis())
        val sent = http.sent.size
        ShadowToast.reset()
        tap(a, "Refresh")
        assertTrue(ShadowToast.getTextOfLatestToast().toString(), ShadowToast.getTextOfLatestToast()?.toString()?.startsWith("Libby asked for a pause. Try after") == true)
        // the details open with what there is, and their Renew goes no further than saying so
        val before = ShadowDialog.getLatestDialog()
        row(a, "Pride and Prejudice").performClick(); idle()
        val d = nextDialog(before)
        ShadowToast.reset()
        d.yes(); idle(); Thread.sleep(50); idle()
        assertTrue(ShadowToast.getTextOfLatestToast()?.toString()?.startsWith("Libby asked for a pause. Try after") == true)
        assertEquals("nothing sent in the pause: ${http.paths()}", sent, http.sent.size)
        assertEquals(listOf("PUT /card/111/loan/9001"), posts())
    }

    // ------------------------------------------------------------------ catalog errors (S9)

    @Test fun aCatalogFailureSaysItWasTheCatalog() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 503, "")
        search(a, "emma")
        waitFor("the message") { "The library's catalog is not answering properly right now (HTTP 503). Try again later." in texts(a) }
        http.on("GET", "/libraries/lapl/media", 404, """{"errorCode":"NotFound"}""")
        search(a, "emma")
        waitFor("the message") { "The catalog does not know this card's library. Refresh, then search again." in texts(a) }
        assertTrue("still linked", store.linked)
    }

    // ------------------------------------------------------------------ browsing without a search word (the Later list, 3)

    /** A Browse button: a wide pill whose words sit inside it, so the pill itself takes the tap. */
    private fun browse(a: android.app.Activity, label: String) { all(a.window.decorView).first { it.contentDescription == "Browse: $label" }.performClick(); idle() }
    private fun item(id: String, title: String, fields: String) = """{"id":"$id","title":"$title","type":{"id":"ebook"},$fields}"""
    /** A catalog page of [items], [total] in all, whose links name a next page when [next] (and only then). */
    private fun page(vararg items: String, total: Int = items.size, next: Boolean = false) =
        """{"totalItems":$total,"items":[${items.joinToString(",")}],"links":{${if (next) """"next":{"page":2}""" else ""}}}"""
    private val lastUrl get() = http.sent.last().url

    @Test fun browseShowsAndFetchesNothing() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        assertTrue(texts(a).toString(), "BROWSE" in texts(a))
        for (l in listOf("Available now", "Newly added", "Most popular", "Subjects"))
            assertTrue(l, all(a.window.decorView).any { it.contentDescription == "Browse: $l" })
        Thread.sleep(50); idle()
        assertEquals("nothing asked until one is tapped", listOf("GET /chip/sync"), http.paths())
    }

    @Test fun eachBrowseTapIsOneRequestAndNamesItsList() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, page(item("77", "Emma", """"isAvailable":true,"ownedCopies":2,"availableCopies":1"""), total = 28689, next = true))
        browse(a, "Newly added")
        waitFor("the list") { "Emma" in texts(a) }
        assertEquals("one request", listOf("GET /chip/sync", "GET /libraries/lapl/media"), http.paths())
        assertFalse("no search word: $lastUrl", lastUrl.contains("query="))
        assertTrue(lastUrl, lastUrl.contains("sortBy=newlyadded") && lastUrl.contains("includeFacets=false") && lastUrl.contains("mediaTypes=ebook"))
        assertFalse(lastUrl, lastUrl.contains("showOnlyAvailable"))
        assertTrue("its heading names the list: ${texts(a)}", "NEWLY ADDED  ·  28,689" in texts(a))
        assertEquals("a list's order is its own: the filters kept for the next search are untouched", SearchFilters(), store.filters)
        assertTrue("and the filter button says what the page shows", all(a.window.decorView).any { it.contentDescription == "Filter, on" })
        assertTrue("rows as a search's", "Available now" in texts(a))
        assertFalse("Browse gives way to the list", "BROWSE" in texts(a))
        assertTrue("More, as for a search", "More results" in texts(a))
        // the arrow on the heading: back to Browse, asking nothing
        backToBrowse(a)
        assertTrue("BROWSE" in texts(a)); assertFalse("Emma" in texts(a))
        assertEquals(2, http.sent.size)
        assertTrue("back on Browse, every filter as it was", all(a.window.decorView).any { it.contentDescription == "Filter" })
        // Available now: the best match first (Newly added did not stay), and named after the list
        http.on("GET", "/libraries/lapl/media", 200, page(item("78", "Persuasion", """"isAvailable":true,"ownedCopies":1,"availableCopies":1"""), total = 12))
        browse(a, "Available now")
        waitFor("the list") { "Persuasion" in texts(a) }
        assertTrue(lastUrl, lastUrl.contains("showOnlyAvailable=true") && lastUrl.contains("sortBy=relevance") && !lastUrl.contains("query="))
        assertTrue(texts(a).toString(), "AVAILABLE NOW  ·  12" in texts(a))
        assertFalse("not kept for what follows", store.filters.availableOnly)
        backToBrowse(a)
        http.on("GET", "/libraries/lapl/media", 200, page(item("79", "Sanditon", """"isAvailable":true,"ownedCopies":1,"availableCopies":1"""), total = 3))
        browse(a, "Most popular")
        waitFor("the list") { "Sanditon" in texts(a) }
        assertTrue(lastUrl, lastUrl.contains("sortBy=mostpopular") && !lastUrl.contains("showOnlyAvailable"))
        assertTrue(texts(a).toString(), "MOST POPULAR  ·  3" in texts(a))
        assertEquals("one request per tap", 4, http.sent.size)
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /** Clear and a Browse list let go of the search's words in the shelf's field too, asking nothing more for it. */
    @Test fun clearAndBrowseEmptyTheSearchField() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        val field = all(a.window.decorView).filterIsInstance<EditText>().single()
        http.on("GET", "/libraries/lapl/media", 200, page(item("77", "Emma", """"isAvailable":true,"ownedCopies":1,"availableCopies":1"""), total = 1))
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        assertEquals("emma", field.text.toString())
        val asked = http.sent.size
        backToBrowse(a)
        assertEquals("", field.text.toString())
        assertEquals("the field's clearing asks nothing", asked, http.sent.size)
        field.setText("persuasion")
        http.on("GET", "/libraries/lapl/media", 200, page(item("78", "Persuasion", """"isAvailable":true,"ownedCopies":1,"availableCopies":1"""), total = 1))
        browse(a, "Newly added")
        waitFor("the list") { "Persuasion" in texts(a) }
        assertEquals("a list is not a search for the words left in the field", "", field.text.toString())
        assertFalse(http.sent.last().url.contains("query="))
    }

    /** A list asked again with a filter is the same list (no search word), and its More asks the next page the same way. */
    @Test fun aListIsAskedAgainWithAFilterAndMoreAsksTheNextPageTheSameWay() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, page(item("77", "Emma", """"isAvailable":true"""), total = 50, next = true))
        browse(a, "Most popular")
        waitFor("the list") { "Emma" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, page(item("78", "Persuasion", """"isAvailable":true"""), total = 30, next = true))
        filter(a, "Available now")
        waitFor("the narrowed list") { "Persuasion" in texts(a) }
        assertTrue(lastUrl, lastUrl.contains("showOnlyAvailable=true") && lastUrl.contains("sortBy=mostpopular") && !lastUrl.contains("query="))
        assertTrue(texts(a).toString(), "MOST POPULAR  ·  30  ·  AVAILABLE NOW" in texts(a))
        http.on("GET", "/libraries/lapl/media", 200, page(item("79", "Sanditon", """"isAvailable":true"""), total = 30))
        more(a)
        waitFor("page two") { "Sanditon" in texts(a) }
        assertTrue(lastUrl, lastUrl.contains("page=2") && lastUrl.contains("showOnlyAvailable=true") && lastUrl.contains("sortBy=mostpopular") && !lastUrl.contains("query="))
        assertTrue("Persuasion" in texts(a))
    }

    /** The search key on an empty field (and the arrow back) drops the results, asking nothing: Browse is back. */
    @Test fun clearAndAnEmptySearchKeyBringBrowseBack() {
        val a = searched(""""isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        assertTrue("the search asks without the facets it never reads: $lastUrl", lastUrl.contains("query=emma") && lastUrl.contains("includeFacets=false"))
        assertFalse("BROWSE" in texts(a))
        assertTrue("its heading offers the way back", all(a.window.decorView).any { it.contentDescription == "Back to Browse" })
        val sent = http.sent.size
        search(a, "  "); idle()
        assertFalse("Emma" in texts(a)); assertTrue("BROWSE" in texts(a))
        assertEquals(null, LibbyPlugin.found)
        assertEquals("nothing asked", sent, http.sent.size)
    }

    @Test fun subjectsAreAskedOnceAndTheDialogOpensWhole() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        val gate = http.hold("GET", "/libraries/lapl/media")
        http.on("GET", "/libraries/lapl/media", 200, """{"totalItems":28689,"items":[{"id":"1","title":"Any"}],"facets":{"subjects":{"name":"Subject","items":[
            {"id":"57","name":"Mystery","totalItems":1200},{"id":"26","name":"Fiction","totalItems":14034},{"id":"77","name":"Romance","totalItems":4961}]}}}""")
        val before = ShadowDialog.getLatestDialog()
        browse(a, "Subjects")
        waitFor("the heading") { "Asking for subjects..." in texts(a) }
        Thread.sleep(50); idle()
        assertTrue("no dialog before the subjects have come", ShadowDialog.getLatestDialog() === before)
        gate.countDown()
        val d = nextDialog(before)
        assertEquals("Subjects", shadowOf(d).title.toString())
        assertEquals("the ones with the most titles first", listOf("Fiction", "Romance", "Mystery"), picks(d).map { it.text.toString() })
        assertTrue("one page of one title, with its facets: $lastUrl", lastUrl.contains("perPage=1") && !lastUrl.contains("includeFacets=false") && !lastUrl.contains("query="))
        // a subject: its list, one request, named after it
        http.on("GET", "/libraries/lapl/media", 200, page(item("77", "Emma", """"isAvailable":true"""), total = 4961))
        picks(d)[1].performClick(); idle()
        waitFor("the list") { "Emma" in texts(a) }
        assertTrue(lastUrl, lastUrl.contains("subject=77") && lastUrl.contains("includeFacets=false") && !lastUrl.contains("query="))
        assertTrue(texts(a).toString(), "ROMANCE  ·  4,961" in texts(a))
        // again: the list opens at once, nothing asked
        backToBrowse(a)
        val sent = http.sent.size
        browse(a, "Subjects")
        val again = nextDialog(d)
        assertEquals(3, picks(again).size)
        assertEquals(sent, http.sent.size)
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun aWhoaStopsABrowseTap() {
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        store.slowUntil = System.currentTimeMillis() + 10 * 60_000L
        for (l in listOf("Newly added", "Subjects")) {
            ShadowToast.reset()
            browse(a, l)
            Thread.sleep(50); idle()
            assertTrue("$l: ${ShadowToast.getTextOfLatestToast()}", ShadowToast.getTextOfLatestToast()?.toString()?.startsWith("Libby asked for a pause. Try after") == true)
        }
        assertEquals("nothing sent", listOf("GET /chip/sync"), http.paths())
    }

    /**
     * A Browse tap while the quiet catch-up sync runs (the first tap after opening the tab, five minutes on) waits for
     * the sync and then goes: it used to be dropped without a word, since nothing on screen shows that sync.
     */
    @Test fun aBrowseTapDuringTheQuietRefreshWaitsForIt() {
        // the shelf fetched six minutes ago: the tab shows it and quietly asks for a fresh one
        store.shelfJson = shelf
        ctx.getSharedPreferences(LibbyStore.FILE, android.content.Context.MODE_PRIVATE).edit().putLong("shelfAt", System.currentTimeMillis() - 6 * 60_000L).commit()
        val gate = http.hold("GET", "/chip/sync")
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the quiet sync") { http.paths() == listOf("GET /chip/sync") }
        assertTrue(texts(a).toString(), "BROWSE" in texts(a))
        http.on("GET", "/libraries/lapl/media", 200, page(item("77", "Emma", """"isAvailable":true,"ownedCopies":2,"availableCopies":1"""), total = 3))
        browse(a, "Newly added")
        assertTrue("the heading says what it waits for: ${texts(a)}", "Searching Los Angeles Public Library..." in texts(a))
        Thread.sleep(50); idle()
        assertEquals("nothing more sent while the sync runs", listOf("GET /chip/sync"), http.paths())
        gate.countDown()
        waitFor("the list") { "Emma" in texts(a) }
        assertEquals(listOf("GET /chip/sync", "GET /libraries/lapl/media"), http.paths())
        assertTrue(lastUrl, lastUrl.contains("sortBy=newlyadded"))
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /** A filter pill tapped while the results' numbers are read again quietly waits for them, then searches with it. */
    @Test fun aFilterTappedDuringTheQuietRefreshWaitsForIt() {
        http.on("GET", "/chip/sync", 200, shelf)
        val ctl = Robolectric.buildActivity(LibbyActivity::class.java).setup()
        val a = ctl.get()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, page(item("77", "Emma", """"isAvailable":true,"ownedCopies":2,"availableCopies":1"""), total = 1))
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        LibbyPlugin.now = { System.currentTimeMillis() + 6 * 60_000L }
        val gate = http.hold("POST", "/libraries/lapl/media/availability")
        live("77", """"isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        ctl.pause().resume(); idle()
        http.on("GET", "/libraries/lapl/media", 200, page(item("78", "Persuasion", """"isAvailable":true,"ownedCopies":1,"availableCopies":1"""), total = 1))
        filter(a, "Most popular")
        assertTrue("the heading says what it waits for: ${texts(a)}", "Searching Los Angeles Public Library..." in texts(a))
        gate.countDown()
        waitFor("the narrowed results") { "Persuasion" in texts(a) }
        assertEquals(listOf("POST /libraries/lapl/media/availability", "GET /libraries/lapl/media"), http.paths().takeLast(2))
        assertTrue(lastUrl, lastUrl.contains("sortBy=mostpopular"))
        assertEquals("kept once back", "mostpopular", store.filters.sort)
    }

    /**
     * The search key on an empty field while a search is under way goes back to Browse at once, as Back does, and lets
     * the search go: its results never come back over Browse (they once did; then the key did nothing until the answer,
     * review 2, S1).
     */
    @Test fun theEmptySearchKeyLetsASearchUnderWayGo() {
        val a = searched(""""isAvailable":true,"ownedCopies":2,"availableCopies":1""")
        val gate = http.hold("GET", "/libraries/lapl/media")
        http.on("GET", "/libraries/lapl/media", 200, page(item("78", "Persuasion", """"isAvailable":true,"ownedCopies":1,"availableCopies":1"""), total = 1))
        search(a, "persuasion")
        waitFor("the search") { "Searching Los Angeles Public Library..." in texts(a) }
        search(a, ""); idle()
        assertTrue("Browse at once: ${texts(a)}", "BROWSE" in texts(a) && texts(a).none { it.startsWith("Searching") })
        gate.countDown()
        Thread.sleep(300); idle()
        assertFalse("its results never come back over Browse: ${texts(a)}", "Persuasion" in texts(a))
        assertTrue("BROWSE" in texts(a))
        assertEquals(null, LibbyPlugin.found)
    }

    // ------------------------------------------------------------------ all libraries (the Later list, 4)

    /** Two cards at two libraries, Los Angeles first as the shelf lists them, and a hold on Circe at Los Angeles. */
    private val twoCards = """{"result":"synchronized",
      "cards":[{"cardId":"111","advantageKey":"lapl","library":{"name":"Los Angeles Public Library"},"lendingPeriods":{"book":{"preference":[14,"days"]}}},
               {"cardId":"222","advantageKey":"poudre","library":{"name":"Riverside Public Library District"},"lendingPeriods":{"book":{"preference":[21,"days"]}}}],
      "loans":[],
      "holds":[{"id":"9002","cardId":"111","title":"Circe","type":{"id":"ebook"},"isAvailable":false,"holdListPosition":3,"estimatedWaitDays":21}]}"""
    private val poudre = "Riverside Public Library District"
    private val lapl = "Los Angeles Public Library"

    private fun openTwo(): LibbyActivity {
        http.on("GET", "/chip/sync", 200, twoCards)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        return a
    }
    /** [key]'s live numbers for [id] ([fields]), or none: the library does not own it (a null entry, seen live). */
    private fun liveAt(key: String, id: String, fields: String?) =
        http.on("POST", "/libraries/$key/media/availability", 200, if (fields == null) """{"items":[null]}""" else """{"items":[{"id":"$id",$fields}]}""")

    private val fourthWingAtLapl = item("9254594", "Fourth Wing", """"isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63""")
    private val fourthWingAtRiverside = item("9254594", "Fourth Wing", """"isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":16,"estimatedWaitDays":27""")
    private val emmaWaits = item("77", "Emma", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4,"estimatedWaitDays":10""")
    private val emmaThere = item("77", "Emma", """"isAvailable":true,"isHoldable":true,"ownedCopies":3,"availableCopies":1""")

    /** "yarros" searched in both: Fourth Wing waits at both, Emma waits at Los Angeles and is on Riverside's shelf, Onyx Storm only at Riverside. */
    private fun searchedTwo(): LibbyActivity {
        val a = openTwo()
        http.on("GET", "/libraries/lapl/media", 200, page(fourthWingAtLapl, emmaWaits, total = 99))
        http.on("GET", "/libraries/poudre/media", 200, page(fourthWingAtRiverside, item("11051667", "Onyx Storm", """"isAvailable":true,"ownedCopies":5,"availableCopies":2"""), emmaThere, total = 21))
        search(a, "yarros")
        waitFor("the results") { "Onyx Storm" in texts(a) }
        return a
    }

    @Test fun allLibrariesIsTheDefaultWithTwoCards() {
        val a = openTwo()
        val field = all(a.window.decorView).filterIsInstance<EditText>().single()
        assertEquals("Search all libraries", field.hint.toString())
        assertFalse("no chips on the tab: ${texts(a)}", "All libraries" in texts(a))
        val p = panel(a)
        assertTrue(panelTexts(p).toString(), "All libraries" in panelTexts(p) && lapl in panelTexts(p) && poudre in panelTexts(p))
        assertTrue("every library, by default", all(p.contentView).any { it.contentDescription == "All libraries, chosen" })
        panelTap(p, "Done")
        assertEquals(LibbyStore.ALL, store.searchIn)
        // one card chosen with nothing showing: kept for the next search, nothing asked
        filter(a, poudre)
        assertEquals("222", store.searchIn)
        assertEquals("Search $poudre", all(a.window.decorView).filterIsInstance<EditText>().single().hint.toString())
        filter(a, "All libraries")
        assertEquals(LibbyStore.ALL, store.searchIn)
        assertEquals(listOf("GET /chip/sync"), http.paths())
    }

    /** The filter button sits left of Refresh, outlined at the defaults and filled while anything is narrowed. */
    @Test fun theFilterButtonSitsLeftOfRefreshAndSaysWhenItIsOn() {
        val a = openTwo()
        val button = all(a.window.decorView).first { it.contentDescription == "Filter" }
        val row = button.parent as ViewGroup
        val refresh = all(row).filterIsInstance<TextView>().first { it.text == "Refresh" }
        assertEquals("the filter just before Refresh", row.indexOfChild(button) + 1, row.indexOfChild(refresh))
        filter(a, "Available now")
        assertTrue("narrowed: it says so", all(a.window.decorView).any { it.contentDescription == "Filter, on" })
        filter(a, "Available now")
        assertTrue(all(a.window.decorView).any { it.contentDescription == "Filter" })
        filter(a, poudre)
        assertTrue("one library chosen is narrowed too", all(a.window.decorView).any { it.contentDescription == "Filter, on" })
        assertEquals(listOf("GET /chip/sync"), http.paths())
    }

    /** Choices in the panel change the panel only; closing it searches the results again once, with all of them. */
    @Test fun thePanelSearchesOnceWhenItClosesWithEveryChoice() {
        val a = searchedTwo()
        val asked = http.sent.size
        val p = panel(a)
        panelTap(p, poudre); panelTap(p, "Available now"); panelTap(p, "Most popular")
        assertFalse("no DRM-free choice (2026-09-24)", panelTexts(p).any { it.contains("DRM", ignoreCase = true) })
        assertEquals("nothing asked while it is open", asked, http.sent.size)
        assertTrue("the panel shows the choices", all(p.contentView).any { it.contentDescription == "$poudre, chosen" } &&
            all(p.contentView).any { it.contentDescription == "Available now, on" } && all(p.contentView).any { it.contentDescription == "Most popular, chosen" })
        http.on("GET", "/libraries/poudre/media", 200, page(emmaThere, total = 1))
        panelTap(p, "Done")
        waitFor("the narrowed results") { "Onyx Storm" !in texts(a) && "Emma" in texts(a) }
        assertEquals("one search, at the library chosen", listOf("GET /libraries/poudre/media"), http.paths().drop(asked))
        assertTrue(lastUrl, lastUrl.contains("query=yarros") && lastUrl.contains("showOnlyAvailable=true") && !lastUrl.contains("format=") && lastUrl.contains("sortBy=mostpopular"))
        assertEquals("222", store.searchIn); assertEquals(SearchFilters(true, "mostpopular"), store.filters)
        // Reset, then a tap outside it: every library, nothing narrowed, the best match first, searched once
        http.on("GET", "/libraries/lapl/media", 200, page(fourthWingAtLapl, total = 99))
        http.on("GET", "/libraries/poudre/media", 200, page(fourthWingAtRiverside, total = 21))
        val q = panel(a)
        panelTap(q, "Reset filters")
        assertTrue(all(q.contentView).any { it.contentDescription == "All libraries, chosen" } && all(q.contentView).any { it.contentDescription == "Relevance, chosen" })
        q.dismiss(); idle()
        waitFor("both again") { texts(a).any { it.endsWith("ALL LIBRARIES") } }
        assertEquals(LibbyStore.ALL, store.searchIn); assertEquals(SearchFilters(), store.filters)
        assertEquals(listOf("GET /libraries/lapl/media", "GET /libraries/poudre/media"), http.paths().takeLast(2))
    }

    /** Libraries, in the panel: how many, how many to sign in again, and a tap opens them. */
    @Test fun librariesAreOneTapFromThePanel() {
        store.refuse("222")
        val a = openTwo()
        val p = panel(a)
        assertTrue(panelTexts(p).toString(), "2 libraries, 1 to sign in again" in panelTexts(p))
        panelTap(p, "Libraries")
        val next = shadowOf(a).nextStartedActivity
        assertEquals(com.bookedos.reader.plugin.libby.LibbyAccountActivity::class.java.name, next.component?.className)
        assertEquals("nothing asked of Libby", listOf("GET /chip/sync"), http.paths())
    }

    /** The libraries at the foot of the tab: each card, the one to sign in again said so, and both ways to add one. */
    @Test fun theLibrariesAreAtTheFootOfTheTabWithBothWaysToAdd() {
        store.refuse("222")
        val a = openTwo()
        val t = texts(a)
        assertTrue(t.toString(), "LIBRARIES  ·  2" in t)
        assertTrue("under the loans and holds: $t", t.indexOf("LIBRARIES  ·  2") > t.indexOf("HOLDS  ·  1"))
        assertTrue(t.toString(), lapl in t && poudre in t && "Find your library" in t && "Import from another device" in t)
        assertTrue("the refused card says so", all(a.window.decorView).any { it.contentDescription == "$poudre, needs signing in again" })
        fun tapIt(label: String) { generateSequence(all(a.window.decorView).first { v -> (v is TextView && v.text == label) || v.contentDescription == label }) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick(); idle() }
        tapIt("Find your library")
        assertEquals(com.bookedos.reader.plugin.libby.LibbySignInActivity::class.java.name, shadowOf(a).nextStartedActivity.component?.className)
        tapIt("Import from another device")
        val code = shadowOf(a).nextStartedActivity
        assertEquals(com.bookedos.reader.plugin.libby.LibbyAccountActivity::class.java.name, code.component?.className)
        assertTrue(code.getBooleanExtra(com.bookedos.reader.plugin.libby.LibbyAccountActivity.EXTRA_CODE, false))
        tapIt(lapl)
        val libs = shadowOf(a).nextStartedActivity
        assertEquals(com.bookedos.reader.plugin.libby.LibbyAccountActivity::class.java.name, libs.component?.className)
        assertFalse("Libraries, not the code's steps", libs.getBooleanExtra(com.bookedos.reader.plugin.libby.LibbyAccountActivity.EXTRA_CODE, false))
        assertEquals("nothing asked of Libby", listOf("GET /chip/sync"), http.paths())
    }


    /**
     * A Libby answer redraws the tab in place, which the shelf now asks the panel for itself, as a partial of the shelf
     * (from the search field down, never a flash): one when the question goes out ("Asking Libby..."), one when the answer
     * is drawn.
     */
    @Test fun aLibbyAnswerIsPaintedAsAPartialOfTheShelf() {
        val asked = java.util.Collections.synchronizedList(mutableListOf<Pair<android.graphics.Rect, com.bookedos.reader.epd.UpdateQuality>>())
        PanelClean.sink = { _, r, q -> asked += android.graphics.Rect(r) to q }
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        idle(); asked.clear()
        http.on("GET", "/chip/sync", 200, shelf)
        tap(a, "Refresh")
        waitFor("the answer") { http.paths().size == 2 && texts(a).none { it == "Asking Libby..." } }
        idle()
        assertEquals("the question and the answer: $asked", 2, asked.size)
        val screen = a.windowManager.currentWindowMetrics.bounds
        for ((r, q) in asked) {
            assertEquals(com.bookedos.reader.epd.UpdateQuality.TEXT, q)
            val box = all(a.window.decorView).filterIsInstance<EditText>().single().parent as View
            val top = IntArray(2).also { box.getLocationOnScreen(it) }[1]
            assertEquals("from the search field", top, r.top)
            assertEquals("the whole width", screen.width(), r.width())
            assertFalse("a partial, never a flash: $r", com.bookedos.reader.epd.EpdBridgeBackend.wouldFlash(r.left, r.top, r.width(), r.height(), screen.width(), screen.height()))
        }
    }

    /**
     * The owner, 2026-09-24: "There's no back button when you click any of those 4 options ... Also a refresh will be needed
     * for clicking those as well ... ghosting". A Browse list gets a partial for "Searching..." and one clean when it is
     * shown; the arrow and the Back key both return to Browse with one clean, asking Libby nothing; Back with nothing to
     * leave leaves the shelf as ever.
     */
    @Test fun aBrowseListIsCleanedOnAndOffAndBackReturnsToBrowse() {
        val asked = java.util.Collections.synchronizedList(mutableListOf<Pair<android.graphics.Rect, com.bookedos.reader.epd.UpdateQuality>>())
        PanelClean.sink = { _, r, q -> asked += android.graphics.Rect(r) to q }
        http.on("GET", "/chip/sync", 200, shelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        idle(); asked.clear()
        http.on("GET", "/libraries/lapl/media", 200, page(item("77", "Emma", """"isAvailable":true,"ownedCopies":2,"availableCopies":1"""), total = 1))
        browse(a, "Most popular")
        waitFor("the list") { "Emma" in texts(a) }
        idle()
        val Q = com.bookedos.reader.epd.UpdateQuality.TEXT; val C = com.bookedos.reader.epd.UpdateQuality.CLEAN
        assertEquals("a partial for Searching..., then one clean for the list: $asked", listOf(Q, C), asked.map { it.second })
        asked.clear()
        backToBrowse(a)
        assertTrue("BROWSE" in texts(a)); assertEquals(listOf(C), asked.map { it.second })
        // the Back key, from a list, the same
        http.on("GET", "/libraries/lapl/media", 200, page(item("78", "Persuasion", """"isAvailable":true,"ownedCopies":1,"availableCopies":1"""), total = 1))
        browse(a, "Newly added")
        waitFor("the list") { "Persuasion" in texts(a) }
        idle(); asked.clear()
        @Suppress("DEPRECATION") a.onBackPressed(); idle()
        assertTrue("Back returns to Browse: ${texts(a)}", "BROWSE" in texts(a) && "Persuasion" !in texts(a))
        assertFalse("and does not leave the shelf", a.isFinishing)
        assertEquals(listOf(C), asked.map { it.second })
        assertEquals("nothing asked of Libby by going back", 3, http.sent.size)
        // nothing to go back from: Back leaves as ever
        @Suppress("DEPRECATION") a.onBackPressed(); idle()
        assertTrue(a.isFinishing)
    }


    /** The shelf's partial after a Libby job that took its progress line away reaches down to the foot (review R2). */
    @Test fun aLibbyAnswerAfterAProgressLineIsPaintedDownToTheFoot() {
        val asked = java.util.Collections.synchronizedList(mutableListOf<Pair<android.graphics.Rect, com.bookedos.reader.epd.UpdateQuality>>())
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        idle()
        PanelClean.sink = { _, r, q -> asked += android.graphics.Rect(r) to q }
        // a file that is not a book: the progress line shows, then the refusal takes it away with the redraw
        http.on("GET", "/card/111/loan/9001/fulfill/ebook-epub-open", 200, """{"fulfill":{"href":"https://cdn.example/b.epub?sig=1"}}""")
        http.on("GET", "/chip/sync", 200, openLoanShelf)
        http.file = """<?xml version="1.0"?><html><body>Please sign in</body></html>""".toByteArray()
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Read")
        nextDialog(before).yes(); idle()
        waitFor("the answer") { http.paths().count { it == "GET /chip/sync" } == 2 && texts(a).none { it.startsWith("Downloading") } }
        idle()
        // the line going is painted to the foot of the screen, and the page from the search field down (review R2): by
        // partials, or by the question's own clean, still on its way when a quick answer lands
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PanelClean.AFTER_DIALOG_MS + 100))
        val h = a.window.decorView.height
        val text = asked.filter { it.second == com.bookedos.reader.epd.UpdateQuality.TEXT }.map { it.first }
        val cleaned = asked.any { it.second == com.bookedos.reader.epd.UpdateQuality.CLEAN && it.first.top == 0 && it.first.bottom >= h }
        assertTrue("the foot: $asked", cleaned || text.any { it.bottom == h })
        val box = all(a.window.decorView).filterIsInstance<EditText>().single().parent as View
        val top = IntArray(2).also { box.getLocationOnScreen(it) }[1]
        assertTrue("the page from the search field: $asked", cleaned || text.any { it.top == top })
    }

    @Test fun aLateFrameIsAskedForAgainOnlyInItsWindow() {
        assertFalse(PanelClean.reask(50)); assertFalse(PanelClean.reask(PanelClean.LATE_FRAME_MS))
        assertTrue(PanelClean.reask(PanelClean.LATE_FRAME_MS + 1)); assertTrue(PanelClean.reask(900))
        assertTrue(PanelClean.reask(PanelClean.LATE_FRAME_LIMIT_MS)); assertFalse("some other frame, much later", PanelClean.reask(PanelClean.LATE_FRAME_LIMIT_MS + 1))
    }

    /**
     * Back while a search is on its way (review 2, S1: Back did nothing at all while any tapped job ran): Browse at once,
     * the answer not shown when it comes, the next library not asked; the tab then takes a list as ever, and a second
     * Back leaves the shelf.
     */
    @Test fun backLetsASearchOnItsWayGo() {
        val a = openTwo()
        val gate = http.hold("GET", "/libraries/lapl/media")
        http.on("GET", "/libraries/lapl/media", 200, page(fourthWingAtLapl, total = 99))
        search(a, "yarros")
        waitFor("the first library asked") { http.paths().last() == "GET /libraries/lapl/media" }
        assertTrue(texts(a).toString(), "Searching all libraries..." in texts(a))
        @Suppress("DEPRECATION") a.onBackPressed(); idle()
        assertFalse("Back stays on the shelf", a.isFinishing)
        assertTrue("Browse, the search let go: ${texts(a)}", "BROWSE" in texts(a) && texts(a).none { it.startsWith("Searching") })
        assertEquals("the field lets go of the words", "", all(a.window.decorView).filterIsInstance<EditText>().single().text.toString())
        gate.countDown()
        Thread.sleep(300); idle()
        assertFalse("its answer is not shown: ${texts(a)}", "Fourth Wing" in texts(a))
        assertEquals("Riverside is not asked", listOf("GET /chip/sync", "GET /libraries/lapl/media"), http.paths())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
        http.on("GET", "/libraries/lapl/media", 200, page(emmaThere, total = 1))
        http.on("GET", "/libraries/poudre/media", 200, page(total = 0))
        browse(a, "Most popular")
        waitFor("the list") { "Emma" in texts(a) }
        @Suppress("DEPRECATION") a.onBackPressed(); idle()
        assertFalse(a.isFinishing)
        @Suppress("DEPRECATION") a.onBackPressed(); idle()
        assertTrue("nothing left to go back from: Back leaves", a.isFinishing)
    }

    /**
     * Back from results while Libby is asked something else (a Refresh here; a download is the same): Browse at once,
     * the job going on, said in the heading until it is back (review 2, S1).
     */
    @Test fun backFromResultsWorksWhileLibbyIsAskedSomethingElse() {
        val a = searchedTwo()
        val gate = http.hold("GET", "/chip/sync")
        http.on("GET", "/chip/sync", 200, twoCards)
        tap(a, "Refresh")
        waitFor("the refresh asked") { http.paths().count { it == "GET /chip/sync" } == 2 }
        @Suppress("DEPRECATION") a.onBackPressed(); idle()
        assertFalse(a.isFinishing)
        assertTrue("Browse: ${texts(a)}", "BROWSE" in texts(a) && "Onyx Storm" !in texts(a))
        assertTrue("the refresh still said: ${texts(a)}", "Asking Libby..." in texts(a))
        gate.countDown()
        waitFor("the refresh back") { "Asking Libby..." !in texts(a) }
        assertTrue("still Browse: ${texts(a)}", "BROWSE" in texts(a) && "Onyx Storm" !in texts(a))
    }

    /**
     * Results kept past the link running out: that page shows none, so Back leaves the shelf at once, with no clean of an
     * unchanged page (review 2, S1).
     */
    @Test fun backOnALinkThatRanOutLeavesTheShelf() {
        val a = searchedTwo()
        val asked = java.util.Collections.synchronizedList(mutableListOf<com.bookedos.reader.epd.UpdateQuality>())
        PanelClean.sink = { _, _, q -> asked += q }
        LibbyPlugin.now = { System.currentTimeMillis() + 30L * 86_400_000 }
        search(a, ""); idle()
        assertTrue("the empty search key asks nothing: $asked", asked.isEmpty())
        @Suppress("DEPRECATION") a.onBackPressed(); idle()
        assertTrue(a.isFinishing)
        assertFalse("no clean of an unchanged page: $asked", com.bookedos.reader.epd.UpdateQuality.CLEAN in asked)
    }

    /** Back from deep in the results opens Browse at its top, its buttons in sight (review 2, S1). */
    @Test fun backFromDeepInTheResultsOpensBrowseAtItsTop() {
        val a = searchedTwo()
        val scroll = all(a.window.decorView).filterIsInstance<android.widget.ScrollView>().first()
        scroll.scrollTo(0, 600); idle()
        assertTrue("the results reach below the screen: ${scroll.scrollY}", scroll.scrollY > 0)
        backToBrowse(a)
        assertEquals(0, scroll.scrollY)
    }


    /**
     * Two cards at one library: the foot counts them as cards, as Settings' "1 library, 2 cards" does, and the filter
     * panel's rows are told apart (review 2, S14).
     */
    @Test fun twoCardsAtOneLibraryAreToldApart() {
        http.on("GET", "/chip/sync", 200, twoCards.replace("\"advantageKey\":\"poudre\",\"library\":{\"name\":\"Riverside Public Library District\"}", "\"advantageKey\":\"lapl\",\"library\":{\"name\":\"Los Angeles Public Library\"}"))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        assertTrue(texts(a).toString(), "LIBRARY CARDS  ·  2" in texts(a))
        val p = panel(a)
        val rows = panelTexts(p).filter { it.startsWith(lapl) }
        assertEquals("two rows, told apart: $rows", 2, rows.toSet().size)
    }

    /** Not linked: Import from another device, then Find your library. */
    @Test fun notLinkedOffersImportThenFindYourLibrary() {
        store.unlink()
        val a = open()
        assertTrue(texts(a).toString(), "Add your libraries" in texts(a))
        val t = texts(a)
        assertTrue("Import first, then Find: $t", t.indexOf("Import from another device") in 0 until t.indexOf("Find your library"))
        (all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Import from another device" }.parent as View).performClick(); idle()
        val code = shadowOf(a).nextStartedActivity
        assertEquals(com.bookedos.reader.plugin.libby.LibbyAccountActivity::class.java.name, code.component?.className)
        assertTrue("straight onto the code's steps", code.getBooleanExtra(com.bookedos.reader.plugin.libby.LibbyAccountActivity.EXTRA_CODE, false))
        (all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Find your library" }.parent as View).performClick(); idle()
        assertEquals(com.bookedos.reader.plugin.libby.LibbySignInActivity::class.java.name, shadowOf(a).nextStartedActivity.component?.className)
        assertTrue(http.sent.isEmpty())
    }

    @Test fun aSearchAsksEachLibraryInTurnAndShowsEachTitleOnce() {
        val a = searchedTwo()
        assertEquals("each library once, in the cards' order", listOf("GET /chip/sync", "GET /libraries/lapl/media", "GET /libraries/poudre/media"), http.paths())
        assertTrue(http.sent.drop(1).all { it.url.contains("query=yarros") && it.url.contains("includeFacets=false") })
        val t = texts(a)
        assertEquals("a title both have shows once", 1, t.count { it == "Fourth Wing" })
        assertTrue("the shortest wait, and where: $t", "Available in about 4 weeks at $poudre\n16 waiting on 9 copies" in t)
        assertTrue("a copy now beats a wait elsewhere: $t", "Available now at $poudre" in t)
        assertTrue(t.toString(), t.count { it == "Available now at $poudre" } == 2)
        assertTrue(t.toString(), "RESULTS FOR \"YARROS\"  ·  UP TO 120  ·  ALL LIBRARIES" in t)
        // the libraries take turns by rank: Los Angeles' first (Riverside's first is the same title), then each one's second
        val order = t.filter { it in listOf("Fourth Wing", "Emma", "Onyx Storm") }
        assertEquals(listOf("Fourth Wing", "Emma", "Onyx Storm"), order)
        val f = LibbyPlugin.found!!
        assertEquals("the results remember their libraries", listOf("111", "222"), f.cardIds)
        assertEquals(setOf("111", "222"), f.entry("9254594")!!.at.keys)
        assertEquals(setOf("222"), f.entry("11051667")!!.at.keys)
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun aFailureAtOneLibraryShowsTheOthersAndSaysWhich() {
        val a = openTwo()
        http.offline("GET", "/libraries/lapl/media")
        http.on("GET", "/libraries/poudre/media", 200, page(fourthWingAtRiverside, total = 21, next = true))
        search(a, "yarros")
        waitFor("the results") { "Fourth Wing" in texts(a) }
        assertTrue(texts(a).toString(), "$lapl could not be searched (no connection). These are from $poudre." in texts(a))
        assertTrue(texts(a).toString(), "Available in about 4 weeks at $poudre\n16 waiting on 9 copies" in texts(a))
        // More asks only the library that answered
        http.on("GET", "/libraries/poudre/media", 200, page(item("5442791", "The Things We Leave Unfinished", """"isAvailable":true"""), total = 21))
        more(a)
        waitFor("page two") { "The Things We Leave Unfinished" in texts(a) }
        assertEquals("GET /libraries/poudre/media", http.paths().last())
        assertEquals(1, http.paths().count { it == "GET /libraries/lapl/media" })
        // both failing: said as one library's failure, the results left as they were
        http.on("GET", "/libraries/lapl/media", 503, "")
        http.offline("GET", "/libraries/poudre/media")
        search(a, "emma")
        waitFor("the message") { "The library's catalog is not answering properly right now (HTTP 503). Try again later." in texts(a) }
        assertTrue("the results stay", "Fourth Wing" in texts(a))
    }

    @Test fun aWhoaAtTheFirstLibraryAsksNoMore() {
        val a = openTwo()
        http.on("GET", "/libraries/lapl/media", 429, """{"result":"whoa"}""")
        search(a, "yarros")
        waitFor("the message") { "The library's catalog asked this reader to slow down. Try again in a few minutes." in texts(a) }
        assertEquals("Riverside is not asked after it", listOf("GET /chip/sync", "GET /libraries/lapl/media"), http.paths())
        assertTrue(store.slowUntil > System.currentTimeMillis())
    }

    @Test fun aBorrowGoesToTheLibraryWithACopy() {
        val a = searchedTwo()
        val asked = http.sent.size
        // Emma: a wait at Los Angeles, a copy at Riverside; its row borrows at Riverside, after both are asked
        liveAt("lapl", "77", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4,"estimatedWaitDays":10""")
        liveAt("poudre", "77", """"isAvailable":true,"isHoldable":true,"ownedCopies":3,"availableCopies":1""")
        http.on("GET", "/card/222/loan/77/periods", 200, """{"preference":[21,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        all(row(a, "Emma")).filterIsInstance<TextView>().first { it.text == "Borrow" }.performClick(); idle()
        val ask = nextDialog(before)
        assertEquals("the question names the library", "\"Emma\" from $poudre for 21 days.", ask.say())
        assertEquals("live at both, the periods at Riverside only", listOf("POST /libraries/lapl/media/availability", "POST /libraries/poudre/media/availability", "GET /card/222/loan/77/periods"),
            http.paths().drop(asked))
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
        ask.no(); idle(); Thread.sleep(50); idle()
        assertEquals("Not now sends nothing", emptyList<String>(), posts())
        liveAt("lapl", "77", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4,"estimatedWaitDays":10""")
        liveAt("poudre", "77", """"isAvailable":true,"isHoldable":true,"ownedCopies":3,"availableCopies":1""")
        http.on("GET", "/card/222/loan/77/periods", 200, """{"preference":[21,"days"]}""")
        all(row(a, "Emma")).filterIsInstance<TextView>().first { it.text == "Borrow" }.performClick(); idle()
        val yes = nextDialog(ask)
        http.on("POST", "/card/222/loan/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, twoCards)
        yes.yes()
        waitFor("the loan") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals(listOf("POST /card/222/loan/77"), posts())
        assertEquals(21, borrowBody().getInt("period"))
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun aHoldGoesToTheShortestWait() {
        val a = searchedTwo()
        val asked = http.sent.size
        liveAt("lapl", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63""")
        liveAt("poudre", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":16,"estimatedWaitDays":27""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Hold")
        val ask = nextDialog(before)
        assertEquals("Place a hold?", shadowOf(ask).title.toString())
        assertEquals("\"Fourth Wing\" at $poudre. 16 waiting on 9 copies, about 4 weeks. Libby lets you know when it is ready.", ask.say())
        assertEquals(listOf("POST /libraries/lapl/media/availability", "POST /libraries/poudre/media/availability"), http.paths().drop(asked))
        assertEquals("nothing sent before the answer", emptyList<String>(), posts())
        ask.no(); idle(); Thread.sleep(50); idle()
        assertEquals("Not now sends nothing", emptyList<String>(), posts())
        liveAt("lapl", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63""")
        liveAt("poudre", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":16,"estimatedWaitDays":27""")
        tap(a, "Hold")
        val yes = nextDialog(ask)
        http.on("POST", "/card/222/hold/9254594", 200, "{}")
        http.on("GET", "/chip/sync", 200, twoCards)
        yes.yes()
        waitFor("the hold") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals("placed at Riverside", listOf("POST /card/222/hold/9254594"), posts())
    }

    /** Hold tapped, and meanwhile a copy came back at the other library: the question is Borrow there. */
    @Test fun aHoldWhoseCopyCameBackAsksToBorrow() {
        val a = searchedTwo()
        liveAt("lapl", "9254594", """"isAvailable":true,"isHoldable":true,"ownedCopies":66,"availableCopies":1""")
        liveAt("poudre", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":16,"estimatedWaitDays":27""")
        http.on("GET", "/card/111/loan/9254594/periods", 200, """{"preference":[14,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Hold")
        val ask = nextDialog(before)
        assertEquals("Borrow it?", shadowOf(ask).title.toString())
        assertEquals("\"Fourth Wing\" from $lapl for 14 days.", ask.say())
        assertEquals(emptyList<String>(), posts())
        assertTrue("the row says so too: ${texts(a)}", "Available now at $lapl" in texts(a))
    }

    @Test fun detailsListEveryLibrary() {
        val a = searchedTwo()
        val asked = http.sent.size
        // Fourth Wing: Riverside's copy is back (not on the page its search sent), Los Angeles still waits
        liveAt("lapl", "9254594", """"isAvailable":false,"isHoldable":true,"isOwned":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63""")
        liveAt("poudre", "9254594", """"isAvailable":true,"isHoldable":true,"isOwned":true,"ownedCopies":9,"availableCopies":1""")
        http.on("GET", "/card/222/loan/9254594/periods", 200, """{"preference":[21,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        row(a, "Fourth Wing").performClick(); idle()
        val d = nextDialog(before)
        val say = d.say()
        assertTrue(say, say.startsWith("Available now at $poudre\n"))
        assertTrue(say, say.contains("\n$lapl: 294 waiting on 66 copies, about 9 weeks\n$poudre: available now, 1 of 9 copies on the shelf"))
        assertEquals("Borrow", d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        assertEquals(listOf("POST /libraries/lapl/media/availability", "POST /libraries/poudre/media/availability", "GET /card/222/loan/9254594/periods"), http.paths().drop(asked))
        // its Borrow question was made ready in the same job: nothing asked between the two
        val sent = http.sent.size
        d.yes(); idle()
        val ask = nextDialog(d)
        assertEquals("\"Fourth Wing\" from $poudre for 21 days.", ask.say())
        assertEquals(sent, http.sent.size)
        assertEquals(emptyList<String>(), posts())
        ask.no(); idle()
        // Onyx Storm: Los Angeles does not own it (a null entry); See in Libby goes to Riverside's page
        liveAt("lapl", "11051667", null)
        liveAt("poudre", "11051667", """"isAvailable":true,"ownedCopies":5,"availableCopies":2""")
        http.on("GET", "/card/222/loan/11051667/periods", 200, """{"preference":[21,"days"]}""")
        row(a, "Onyx Storm").performClick(); idle()
        val o = nextDialog(ask)
        assertTrue(o.say(), o.say().contains("\n$poudre: available now, 2 of 5 copies on the shelf\nNot owned by $lapl") || o.say().contains("\nNot owned by $lapl\n$poudre: available now, 2 of 5 copies on the shelf"))
        o.neutral(); idle()
        assertEquals("https://libbyapp.com/library/poudre", shadowOf(a).nextStartedActivity.dataString)
        assertEquals(emptyList<String>(), posts())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    @Test fun moreAsksOnlyLibrariesWithMore() {
        val a = openTwo()
        http.on("GET", "/libraries/lapl/media", 200, page(fourthWingAtLapl, total = 99, next = true))
        http.on("GET", "/libraries/poudre/media", 200, page(fourthWingAtRiverside, total = 1))
        search(a, "yarros")
        waitFor("the results") { "Fourth Wing" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, page(item("4176453", "The Last Letter", """"isAvailable":true"""), fourthWingAtLapl, total = 99))
        more(a)
        waitFor("page two") { "The Last Letter" in texts(a) }
        assertEquals("only Los Angeles has another page", listOf("GET /libraries/lapl/media", "GET /libraries/poudre/media", "GET /libraries/lapl/media"), http.paths().drop(1))
        assertTrue(lastUrl, lastUrl.contains("page=2") && lastUrl.contains("query=yarros"))
        assertEquals("still once", 1, texts(a).count { it == "Fourth Wing" })
        assertFalse("no more anywhere", "More results" in texts(a))
    }

    @Test fun filtersGoToEveryLibrary() {
        val a = searchedTwo()
        val asked = http.sent.size
        http.on("GET", "/libraries/lapl/media", 200, page(emmaWaits, total = 1))
        http.on("GET", "/libraries/poudre/media", 200, page(emmaThere, total = 1))
        filter(a, "Available now")
        waitFor("the narrowed results") { "Onyx Storm" !in texts(a) && "Emma" in texts(a) }
        val urls = http.sent.drop(asked).map { it.url }
        assertEquals(2, urls.size)
        assertTrue(urls.toString(), urls[0].contains("/libraries/lapl/") && urls[1].contains("/libraries/poudre/") && urls.all { it.contains("showOnlyAvailable=true") && it.contains("query=yarros") })
        assertTrue(texts(a).toString(), "RESULTS FOR \"YARROS\"  ·  UP TO 2  ·  AVAILABLE NOW  ·  ALL LIBRARIES" in texts(a))
    }

    @Test fun aScopeChangeSearchesAgainThereAndIsKeptOnceBack() {
        val a = searchedTwo()
        val asked = http.sent.size
        http.on("GET", "/libraries/poudre/media", 200, page(fourthWingAtRiverside, total = 21))
        filter(a, poudre)
        waitFor("Riverside's results") { "Onyx Storm" !in texts(a) && "Fourth Wing" in texts(a) }
        assertEquals("Riverside alone", listOf("GET /libraries/poudre/media"), http.paths().drop(asked))
        assertTrue(lastUrl, lastUrl.contains("query=yarros"))
        assertEquals("222", store.searchIn)
        assertEquals("Search $poudre", all(a.window.decorView).filterIsInstance<EditText>().single().hint.toString())
        val t = texts(a)
        assertTrue("one library's words: $t", "16 waiting on 9 copies  ·  about 4 weeks" in t)
        assertTrue(t.toString(), "RESULTS FOR \"YARROS\"  ·  21  ·  ${poudre.uppercase()}" in t)
        // a library whose search fails is not kept
        http.offline("GET", "/libraries/lapl/media")
        filter(a, lapl)
        waitFor("the failed search") { texts(a).none { it.startsWith("Searching") } && http.paths().last() == "GET /libraries/lapl/media" }
        assertEquals("222", store.searchIn)
        // back to all
        http.on("GET", "/libraries/lapl/media", 200, page(fourthWingAtLapl, total = 99))
        http.on("GET", "/libraries/poudre/media", 200, page(fourthWingAtRiverside, total = 21))
        filter(a, "All libraries")
        waitFor("both") { texts(a).any { it.endsWith("ALL LIBRARIES") } }
        assertEquals(LibbyStore.ALL, store.searchIn)
        assertEquals(listOf("GET /libraries/lapl/media", "GET /libraries/poudre/media"), http.paths().takeLast(2))
    }

    /** Five minutes on, each library is asked about the titles it sent, and only those. */
    @Test fun theRefreshAsksEachLibraryAboutItsOwnTitles() {
        http.on("GET", "/chip/sync", 200, twoCards)
        val ctl = Robolectric.buildActivity(LibbyActivity::class.java).setup()
        val a = ctl.get()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, page(fourthWingAtLapl, emmaWaits, total = 99))
        http.on("GET", "/libraries/poudre/media", 200, page(fourthWingAtRiverside, item("11051667", "Onyx Storm", """"isAvailable":true,"ownedCopies":5,"availableCopies":2"""), total = 21))
        search(a, "yarros")
        waitFor("the results") { "Onyx Storm" in texts(a) }
        val asked = http.sent.size
        LibbyPlugin.now = { System.currentTimeMillis() + 6 * 60_000L }
        http.on("POST", "/libraries/lapl/media/availability", 200, """{"items":[]}""")
        http.on("POST", "/libraries/poudre/media/availability", 200, """{"items":[{"id":"9254594","isAvailable":true,"isHoldable":true,"ownedCopies":9,"availableCopies":1}]}""")
        ctl.pause().resume(); idle()
        waitFor("the fresh numbers") { texts(a).count { it == "Available now at $poudre" } == 2 }
        assertEquals(listOf("POST /libraries/lapl/media/availability", "POST /libraries/poudre/media/availability"), http.paths().drop(asked))
        fun ids(i: Int) = JSONObject(http.sent[asked + i].json!!).getJSONArray("ids").let { j -> (0 until j.length()).map { j.getString(it) } }
        assertEquals(listOf("9254594", "77"), ids(0))
        assertEquals(listOf("9254594", "11051667"), ids(1))
    }

    /** Borrowed where a copy was, and turned down: only that library is read again (G3, with several libraries). */
    @Test fun aRefusedBorrowReadsOnlyTheLibraryItWentTo() {
        val a = searchedTwo()
        liveAt("lapl", "77", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4,"estimatedWaitDays":10""")
        liveAt("poudre", "77", """"isAvailable":true,"isHoldable":true,"ownedCopies":3,"availableCopies":1""")
        http.on("GET", "/card/222/loan/77/periods", 200, """{"preference":[21,"days"]}""")
        val before = ShadowDialog.getLatestDialog()
        all(row(a, "Emma")).filterIsInstance<TextView>().first { it.text == "Borrow" }.performClick(); idle()
        val ask = nextDialog(before)
        val asked = http.sent.size
        http.on("POST", "/card/222/loan/77", 400, """{"result":"upstream_failure","upstream":{"errorCode":"TitleNoLongerAvailable"}}""")
        liveAt("poudre", "77", """"isAvailable":false,"isHoldable":true,"ownedCopies":3,"holdsCount":1,"estimatedWaitDays":5""")
        ask.yes()
        waitFor("the message") { "The last copy was just taken. Place a hold to get in line." in texts(a) }
        assertEquals(listOf("POST /card/222/loan/77", "POST /libraries/poudre/media/availability"), http.paths().drop(asked))
        assertTrue("the row now goes by Riverside's new numbers: ${texts(a)}", "Available in about 5 days at $poudre\n1 waiting on 3 copies" in texts(a))
        assertEquals(listOf("POST /card/222/loan/77"), posts())
    }

    /** Two cards at one library: it is asked once, and its results read as one library's. */
    @Test fun twoCardsAtOneLibraryAskItOnce() {
        http.on("GET", "/chip/sync", 200, twoCards.replace("\"advantageKey\":\"poudre\",\"library\":{\"name\":\"Riverside Public Library District\"}", "\"advantageKey\":\"lapl\",\"library\":{\"name\":\"Los Angeles Public Library\"}"))
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, page(emmaThere, total = 1))
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) }
        assertEquals(listOf("GET /chip/sync", "GET /libraries/lapl/media"), http.paths())
        assertTrue(texts(a).toString(), "Available now" in texts(a))
    }

    /** Covers are decoded once each, not on every redraw of the tab (each redraw used to decode every one again). */
    @Test fun aRedrawDecodesNoCoverAgain() {
        val png = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(300, 450, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val covers = com.bookedos.reader.plugin.libby.Covers(ctx)
        for (id in listOf("9001", "9002")) covers.file(id).writeBytes(png)
        http.on("GET", "/chip/sync", 200, shelf)
        val before = com.bookedos.reader.plugin.libby.Covers.decodes.get()
        val a = open()
        waitFor("the shelf") { "Circe" in texts(a) && http.sent.isNotEmpty() && !texts(a).contains("Asking Libby...") }
        Thread.sleep(50); idle()
        val once = com.bookedos.reader.plugin.libby.Covers.decodes.get() - before
        assertTrue("each cover decoded: $once", once in 1..2)
        repeat(3) { filter(a, "Available now") }            // three redraws
        assertEquals("and not again", once, com.bookedos.reader.plugin.libby.Covers.decodes.get() - before)
        for (id in listOf("9001", "9002")) covers.file(id).delete()
    }

    /** Place hold on a title's details from several libraries: the numbers were just read, so the question opens at once. */
    @Test fun aHoldFromTheDetailsAsksAtOnceAndSendsOnlyOnYes() {
        val a = searchedTwo()
        fun both() {
            liveAt("lapl", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63""")
            liveAt("poudre", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":16,"estimatedWaitDays":27""")
        }
        both()
        val d = details(a, "Fourth Wing", "unused", fetch = false)
        assertEquals("Place hold", d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        assertEquals("See in Libby", d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).text.toString())
        val asked = http.sent.size
        d.yes(); idle()
        val ask = nextDialog(d)
        assertEquals("\"Fourth Wing\" at $poudre. 16 waiting on 9 copies, about 4 weeks. Libby lets you know when it is ready.", ask.say())
        assertEquals("nothing asked between the two dialogs", asked, http.sent.size)
        ask.no(); idle(); Thread.sleep(50); idle()
        assertEquals("Not now sends nothing", emptyList<String>(), posts())
        both()
        val again = details(a, "Fourth Wing", "unused", fetch = false)
        again.yes(); idle()
        val yes = nextDialog(again)
        http.on("POST", "/card/222/hold/9254594", 200, "{}")
        http.on("GET", "/chip/sync", 200, twoCards)
        yes.yes()
        waitFor("the hold") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals(listOf("POST /card/222/hold/9254594"), posts())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /** Borrow tapped, and the copy has gone everywhere: said, with a hold offered at the shortest line, asked first as ever. */
    @Test fun aCopyGoneEverywhereOffersAHoldAtTheShortestLine() {
        val a = searchedTwo()
        liveAt("lapl", "77", """"isAvailable":false,"isHoldable":true,"ownedCopies":2,"holdsCount":4,"estimatedWaitDays":10""")
        liveAt("poudre", "77", """"isAvailable":false,"isHoldable":true,"ownedCopies":3,"holdsCount":8,"estimatedWaitDays":30""")
        val before = ShadowDialog.getLatestDialog()
        all(row(a, "Emma")).filterIsInstance<TextView>().first { it.text == "Borrow" }.performClick(); idle()
        val ask = nextDialog(before)
        assertEquals("Place a hold instead?", shadowOf(ask).title.toString())
        assertEquals("The last copy of \"Emma\" was just taken, so it cannot be borrowed now.\n4 waiting on 2 copies, about 10 days.\nA hold at $lapl gets you in line.", ask.say())
        assertTrue("no periods for a borrow that cannot happen: ${http.paths()}", http.paths().none { it.endsWith("/periods") })
        assertEquals(emptyList<String>(), posts())
        http.on("POST", "/card/111/hold/77", 200, "{}")
        http.on("GET", "/chip/sync", 200, twoCards)
        ask.yes()
        waitFor("the hold") { posts().isNotEmpty() && http.paths().last() == "GET /chip/sync" }
        assertEquals("at the shorter line", listOf("POST /card/111/hold/77"), posts())
    }

    /** A "whoa" from the first library asked about a title stops there: the next is not asked, and no question opens. */
    @Test fun aWhoaWhileAskingEveryLibraryStops() {
        val a = searchedTwo()
        val asked = http.sent.size
        http.on("POST", "/libraries/lapl/media/availability", 429, """{"result":"whoa"}""")
        val before = ShadowDialog.getLatestDialog()
        tap(a, "Hold")
        waitFor("the message") { "The library's catalog asked this reader to slow down. Try again in a few minutes." in texts(a) }
        Thread.sleep(50); idle()
        assertEquals(listOf("POST /libraries/lapl/media/availability"), http.paths().drop(asked))
        assertTrue("no question", ShadowDialog.getLatestDialog() === before)
        assertEquals(emptyList<String>(), posts())
    }

    // ------------------------------------------------------------------ review fixes with two libraries

    /**
     * Subjects from one library are kept, and the other's that failed is asked again on the next tap: failing again, the
     * list still opens with the ones kept. It used to read as every library failing, and the list never opened.
     */
    @Test fun subjectsOpenWithTheOnesKeptWhenALibraryFailsAgain() {
        val a = openTwo()
        fun facets(vararg s: String) = """{"totalItems":28689,"items":[],"facets":{"subjects":{"items":[${s.joinToString(",")}]}}}"""
        val fiction = """{"id":"26","name":"Fiction","totalItems":14034}"""; val romance = """{"id":"77","name":"Romance","totalItems":4961}"""
        http.on("GET", "/libraries/lapl/media", 200, facets(fiction, romance))
        http.on("GET", "/libraries/poudre/media", 503, "")
        var before = ShadowDialog.getLatestDialog()
        browse(a, "Subjects")
        val first = nextDialog(before)
        assertEquals(listOf("Fiction", "Romance"), picks(first).map { it.text.toString() })
        first.no(); idle()
        // again: only Riverside is asked, fails again, and the list opens with Los Angeles' subjects all the same
        val asked = http.sent.size
        http.on("GET", "/libraries/poudre/media", 503, "")
        browse(a, "Subjects")
        val again = nextDialog(first)
        assertEquals(listOf("Fiction", "Romance"), picks(again).map { it.text.toString() })
        assertEquals("Riverside alone, once", listOf("GET /libraries/poudre/media"), http.paths().drop(asked))
        assertTrue("no failure in the heading: ${texts(a)}", texts(a).none { it.contains("not answering") })
        again.no(); idle()
        // Riverside answering: its subjects join the list
        http.on("GET", "/libraries/poudre/media", 200, facets("""{"id":"57","name":"Mystery","totalItems":1200}"""))
        before = ShadowDialog.getLatestDialog()
        browse(a, "Subjects")
        val both = nextDialog(before)
        assertEquals(listOf("Fiction", "Romance", "Mystery"), picks(both).map { it.text.toString() })
        both.no(); idle()
        // every library's subjects known: at once, nothing asked
        val sent = http.sent.size
        browse(a, "Subjects")
        nextDialog(both).no(); idle()
        assertEquals(sent, http.sent.size)
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /** No library's subjects known and every one failing: the heading says why, and no list opens. */
    @Test fun subjectsFailingEverywhereSayWhy() {
        val a = openTwo()
        http.on("GET", "/libraries/lapl/media", 503, "")
        http.offline("GET", "/libraries/poudre/media")
        val before = ShadowDialog.getLatestDialog()
        browse(a, "Subjects")
        waitFor("the message") { "The library's catalog is not answering properly right now (HTTP 503). Try again later." in texts(a) }
        Thread.sleep(50); idle()
        assertTrue("no list", ShadowDialog.getLatestDialog() === before)
    }

    private fun toBooks(a: android.app.Activity) = leave(a)

    /**
     * Leaving the tab in the middle of a search of all libraries stops it there: the next library is not asked. The
     * close's interrupt reaches the request under way as an InterruptedIOException, as Android's connection says it,
     * which used to read as that one library failing, so the next was asked for an answer nobody would see.
     */
    @Test fun leavingTheTabStopsASearchOfAllLibraries() {
        val a = openTwo()
        val gate = http.hold("GET", "/libraries/lapl/media")
        http.on("GET", "/libraries/lapl/media", 200, page(fourthWingAtLapl, total = 99))
        search(a, "yarros")
        waitFor("the first library asked") { http.paths().last() == "GET /libraries/lapl/media" }
        toBooks(a)
        Thread.sleep(200); idle()
        gate.countDown()
        assertEquals("Riverside is not asked once the tab has gone", listOf("GET /chip/sync", "GET /libraries/lapl/media"), http.paths())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /** The same for a title's details, which ask every library's live numbers in turn. */
    @Test fun leavingTheTabStopsAskingEveryLibraryAboutATitle() {
        val a = searchedTwo()
        val asked = http.sent.size
        val gate = http.hold("POST", "/libraries/lapl/media/availability")
        liveAt("lapl", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63""")
        row(a, "Fourth Wing").performClick(); idle()
        waitFor("the first library asked") { http.sent.size == asked + 1 }
        toBooks(a)
        Thread.sleep(200); idle()
        gate.countDown()
        assertEquals(listOf("POST /libraries/lapl/media/availability"), http.paths().drop(asked))
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /** And for the quiet refresh of the results' numbers, which asks each library in turn. */
    @Test fun leavingTheTabStopsTheQuietRefreshOfEachLibrary() {
        http.on("GET", "/chip/sync", 200, twoCards)
        val ctl = Robolectric.buildActivity(LibbyActivity::class.java).setup()
        val a = ctl.get()
        waitFor("the shelf") { "Circe" in texts(a) }
        http.on("GET", "/libraries/lapl/media", 200, page(fourthWingAtLapl, total = 99))
        http.on("GET", "/libraries/poudre/media", 200, page(fourthWingAtRiverside, total = 21))
        search(a, "yarros")
        waitFor("the results") { "Fourth Wing" in texts(a) && texts(a).none { it.startsWith("Searching") } }
        val asked = http.sent.size
        LibbyPlugin.now = { System.currentTimeMillis() + 6 * 60_000L }
        val gate = http.hold("POST", "/libraries/lapl/media/availability")
        http.on("POST", "/libraries/lapl/media/availability", 200, """{"items":[]}""")
        ctl.pause().resume(); idle()
        waitFor("the first library asked") { http.sent.size == asked + 1 }
        toBooks(a)
        Thread.sleep(200); idle()
        gate.countDown()
        assertEquals(listOf("POST /libraries/lapl/media/availability"), http.paths().drop(asked))
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }

    /**
     * An answer that came (HTTP 200) but cannot be read, a cut-off page or a Wi-Fi sign-in page, is said in words, not
     * as "(HTTP 200)", which reads as a success: for a search and for More.
     */
    @Test fun anAnswerThatCannotBeReadIsSaidInWords() {
        val a = openTwo()
        http.on("GET", "/libraries/lapl/media", 200, page(fourthWingAtLapl, total = 99, next = true))
        http.on("GET", "/libraries/poudre/media", 200, page(fourthWingAtRiverside, total = 21, next = true))
        search(a, "yarros")
        waitFor("the results") { "Fourth Wing" in texts(a) && texts(a).none { it.startsWith("Searching") } }
        http.on("GET", "/libraries/lapl/media", 200, page(item("4176453", "The Last Letter", """"isAvailable":true"""), total = 99))
        http.on("GET", "/libraries/poudre/media", 200, """{"totalItems":21,"items":[{"id":""")
        more(a)
        waitFor("page two") { "The Last Letter" in texts(a) && texts(a).none { it == "Loading more..." } }
        assertTrue(texts(a).toString(), "$poudre could not be asked for more: The library's catalog sent an answer this reader could not read. Try again later." in texts(a))
        http.on("GET", "/libraries/lapl/media", 200, "<html><body>Sign in to use this Wi-Fi</body></html>")
        http.on("GET", "/libraries/poudre/media", 200, page(emmaThere, total = 1))
        search(a, "emma")
        waitFor("the results") { "Emma" in texts(a) && texts(a).none { it.startsWith("Searching") } }
        assertTrue(texts(a).toString(), "$lapl could not be searched: The library's catalog sent an answer this reader could not read. Try again later. These are from $poudre." in texts(a))
        assertTrue(texts(a).toString(), texts(a).none { it.contains("HTTP 200") })
    }

    /**
     * A title's details from several libraries, one of which did not answer just now: its line keeps the search's
     * numbers and says so, rather than passing them off as live; and a hold question at that library does not quote them.
     */
    @Test fun detailsSayWhichLibraryDidNotAnswer() {
        val a = searchedTwo()
        http.offline("POST", "/libraries/lapl/media/availability")
        liveAt("poudre", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":16,"estimatedWaitDays":27""")
        val d = details(a, "Fourth Wing", "unused", fetch = false)
        val say = d.say()
        assertTrue(say, say.contains("\n$lapl: 294 waiting on 66 copies, about 9 weeks (from the search; it did not answer just now)\n$poudre: 16 waiting on 9 copies, about 4 weeks"))
        // the hold goes to Riverside, which answered: its line, just read, is in the question
        d.yes(); idle()
        val hold = nextDialog(d)
        assertEquals("\"Fourth Wing\" at $poudre. 16 waiting on 9 copies, about 4 weeks. Libby lets you know when it is ready.", hold.say())
        hold.no(); idle()
        // Riverside silent this time, and still the shorter line by its search: the question names it without numbers
        liveAt("lapl", "9254594", """"isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63""")
        http.offline("POST", "/libraries/poudre/media/availability")
        val d2 = details(a, "Fourth Wing", "unused", fetch = false)
        assertTrue(d2.say(), d2.say().contains("\n$poudre: 16 waiting on 9 copies, about 4 weeks (from the search; it did not answer just now)"))
        d2.yes(); idle()
        val hold2 = nextDialog(d2)
        assertEquals("\"Fourth Wing\" at $poudre. Libby lets you know when it is ready.", hold2.say())
        hold2.no(); idle()
        assertEquals("nothing sent", emptyList<String>(), posts())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
    }
}
