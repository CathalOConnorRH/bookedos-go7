// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Looper
import android.provider.DocumentsContract
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Importer
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.plugin.libby.Covers
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.ui.AddBooksActivity
import com.bookedos.reader.ui.CatalogActivity
import com.bookedos.reader.ui.CoverCache
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.LibraryActivity
import com.bookedos.reader.ui.PanelClean
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
 * Pictures of the shelf as one list (2026-09-24), at the Go 7's size and density, light and dark, for looking at
 * (app/build/shots/unified-*): the list, the grid and compact views with books from every source and a hold, the source
 * and view menus, Add books, and a search of the web catalogs with each result's tag.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShelfUnifiedShotsTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    /** The provider of the reader's own storage, as a folder picked there names it. */
    private val EXT = "com.android.externalstorage.documents"
    private var server: LocalHttp? = null
    private val http = LibbyTest.FakeHttp()

    private val shelf = """{"result":"synchronized",
      "cards":[{"cardId":"111","advantageKey":"lapl","library":{"name":"Los Angeles Public Library"},"lendingPeriods":{"book":{"preference":[14,"days"]}}}],
      "loans":[{"id":"9001","cardId":"111","title":"In Dubious Battle","firstCreatorName":"John Steinbeck","expireDate":"2099-10-07T16:00:00Z","type":{"id":"ebook"},"formats":[{"id":"ebook-epub-open"}]},
               {"id":"9003","cardId":"111","title":"Middlemarch","firstCreatorName":"George Eliot","expireDate":"${java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 9 * 86_400_000L)}","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}]}],
      "holds":[{"id":"9002","cardId":"111","title":"Circe","firstCreatorName":"Madeline Miller","type":{"id":"ebook"},"isAvailable":false,"holdListPosition":3,"estimatedWaitDays":21},
               {"id":"9004","cardId":"111","title":"The Covenant of Water","firstCreatorName":"Abraham Verghese","type":{"id":"ebook"},"isAvailable":true,"holdListPosition":1}]}"""

    @Before fun setUp() {
        val db = Db(ctx)
        listOf("books", "highlights", "bookmarks", "collections", "collection_books", "plugin_books", "catalogs").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        val importer = Importer(ctx, db)
        val books = listOf(
            Triple("content://x/0", "Life of Pi", "Yann Martel"), Triple("https://www.gutenberg.org/ebooks/84.epub", "Frankenstein", "Mary Shelley"),
            Triple("libby:111/9001", "In Dubious Battle", "John Steinbeck"), Triple("content://x/3", "The Rings of Saturn", "W. G. Sebald"),
            Triple("https://standardebooks.org/ebooks/jane-austen/emma.epub", "Emma", "Jane Austen"),
        )
        for ((i, b) in books.withIndex()) {
            val id = db.addBook(b.first, "/p/$i.epub", b.second, b.third, "epub", 1)
            if (i == 0) db.book(id)!!.apply { page = 24; pageCount = 100; opened = 5 }.let { db.saveProgress(it) }
            if (i == 2) { db.setPluginBook(id, "libby", "111/9001", System.currentTimeMillis() + 21 * 86_400_000L); db.book(id)!!.apply { page = 60; pageCount = 100; opened = 4 }.let { db.saveProgress(it) } }
            if (i != 3) cover(importer.coverFile(id), b.second, i)
        }
        val store = LibbyStore(ctx)
        store.unlink(); store.enabled = true; store.slowUntil = 0L
        val b64 = Base64.getUrlEncoder().withoutPadding()
        store.identity = "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd-1")).put("exp", System.currentTimeMillis() / 1000 + 7 * 86_400).toString().toByteArray()) + ".s"
        store.shelfJson = shelf
        Covers(ctx).apply { cover(file("9003"), "Middlemarch", 5); cover(file("9002"), "Circe", 6); cover(file("9004"), "Covenant of Water", 7) }
        Prefs(ctx).apply { librarySort = "recent"; shelfSource = ""; libraryView = "list"; darkMode = false }
        LibbyPlugin.http = { http }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
        CoverCache.clear()
    }

    @After fun tearDown() {
        PanelClean.sink = null; server?.close(); LibbyStore(ctx).apply { unlink(); enabled = false }
        Prefs(ctx).apply { libraryView = "list"; shelfSource = ""; darkMode = false }; Design.setDark(false)
    }

    /** A cover as the importer writes one (300 px wide, a book's shape): a field in one of a few greys, the title in white. */
    private fun cover(f: java.io.File, title: String, shade: Int) {
        val bm = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888); bm.eraseColor(listOf(0xFF3A3A38, 0xFF5A4A3A, 0xFF2E3A48, 0xFF4A3A4A, 0xFF384A3A, 0xFF4A4038, 0xFF30303A, 0xFF3A4848)[shade % 8].toInt())
        val c = Canvas(bm)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 34f; typeface = Typeface.SERIF; textAlign = Paint.Align.CENTER }
        c.drawRect(24f, 24f, 276f, 426f, Paint().apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3f })
        title.split(' ').forEachIndexed { i, w -> c.drawText(w, 150f, 150f + i * 44f, p) }
        f.parentFile?.mkdirs(); f.outputStream().use { bm.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun idle(ms: Long = 10) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(a: android.app.Activity) = texts(a.window.decorView)
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun shoot(v: View, name: String, h: Int = 1680) = assertTrue(Shots.save(v, name, 1264, h, if (Design.dark) Color.BLACK else Color.WHITE).length() > 0)

    private fun shelfIn(view: String, dark: Boolean): LibraryActivity {
        Prefs(ctx).libraryView = view; Prefs(ctx).darkMode = dark
        return Robolectric.buildActivity(LibraryActivity::class.java).setup().windowFocusChanged(true).get().also { idle(50) }
    }

    /** The search field about four fifths of the row, Add books beside it (2026-09-24), measured with real fonts. */
    @Test fun theSearchFieldIsAboutFourFifthsOfItsRow() {
        val a = shelfIn("list", false)
        Shots.save(a.window.decorView, "unified-measure")
        val field = all(a.window.decorView).filterIsInstance<EditText>().single().parent as View
        val add = all(a.window.decorView).first { it.contentDescription == "Add books" }
        val share = field.width.toFloat() / (field.width + add.width)
        assertTrue("the search about four fifths of the row: $share (${field.width} and ${add.width})", share in 0.74f..0.84f)
    }

    @Test fun theShelfInItsThreeViews() {
        for (dark in listOf(false, true)) for (view in listOf("list", "grid", "compact")) {
            val a = shelfIn(view, dark)
            assertTrue(texts(a).toString(), "Middlemarch" in texts(a) && "Circe" in texts(a))
            shoot(a.window.decorView, "unified-$view-" + if (dark) "dark" else "light")
        }
    }

    @Test fun theMenusAndAFilteredShelf() {
        val a = shelfIn("list", false)
        shoot(a.window.decorView, "unified-list-light")
        fun menu(prefix: String, name: String) {
            all(a.window.decorView).first { it.contentDescription?.toString()?.startsWith(prefix) == true }.performClick(); idle()
            val pop = ShadowApplication.getInstance().latestPopupWindow
            shoot(pop.contentView.also { it.measure(View.MeasureSpec.makeMeasureSpec(pop.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)) }, name, 0)
            pop.dismiss(); idle(PanelClean.AFTER_DIALOG_MS + 50)
        }
        menu("Source", "unified-menu-source")
        menu("View", "unified-menu-view")
        Prefs(ctx).shelfSource = "libby"
        val b = shelfIn("list", false)
        shoot(b.window.decorView, "unified-filtered-libby")
    }

    @Test fun addBooks() {
        Prefs(ctx).checkedFolders = emptyList()
        for (dark in listOf(false, true)) {
            Prefs(ctx).darkMode = dark
            val a = Robolectric.buildActivity(AddBooksActivity::class.java).setup().get(); idle()
            shoot(a.window.decorView, "unified-add-books-" + if (dark) "dark" else "light")
            centred(a)
        }
        // two folders checked as the app opens, listed in Local's card; then a third picked, and its question
        Prefs(ctx).darkMode = false
        Prefs(ctx).checkedFolders = listOf(
            com.bookedos.reader.data.CheckedFolder(DocumentsContract.buildTreeDocumentUri(EXT, "primary:Documents/Books").toString(), "Books"),
            com.bookedos.reader.data.CheckedFolder(DocumentsContract.buildTreeDocumentUri(EXT, "primary:Comics").toString(), "Comics"))
        for (dark in listOf(false, true)) {
            Prefs(ctx).darkMode = dark
            val a = Robolectric.buildActivity(AddBooksActivity::class.java).setup().get(); idle()
            shoot(a.window.decorView, "unified-add-books-folders-" + if (dark) "dark" else "light")
            centred(a)
            all(a.window.decorView).first { it.contentDescription == "Folder" }.performClick()
            val asked = shadowOf(a).nextStartedActivityForResult
            assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE, asked.intent.action)
            shadowOf(a).receiveResult(asked.intent, android.app.Activity.RESULT_OK, android.content.Intent().setData(DocumentsContract.buildTreeDocumentUri(EXT, "primary:Documents/Novels")))
            idle()
            val card = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
            assertTrue(texts(card).toString(), "Add the books in “Novels”?" in texts(card))
            assertTrue(Shots.save(card, "unified-folder-question-" + if (dark) "dark" else "light", w = 1100, h = 0, paper = if (dark) Color.BLACK else Color.WHITE).length() > 0)
        }
        Prefs(ctx).checkedFolders = emptyList()
    }

    /**
     * Add books' cards in the middle of the screen under its header (2026-09-24: "move those options all to the
     * middle of the screen"), as laid out on the Go 7 (1264 by 1680): as much room above them as below, less the paddings.
     */
    private fun centred(a: android.app.Activity) {
        val body = all(a.window.decorView).filterIsInstance<android.widget.ScrollView>().single().getChildAt(0) as ViewGroup
        val first = body.getChildAt(0); val last = body.getChildAt(body.childCount - 1)
        val above = first.top - body.paddingTop; val below = body.height - body.paddingBottom - last.bottom
        assertTrue("room above the cards $above px and below $below px", above > 40 && kotlin.math.abs(above - below) <= 2)
    }

    @Test fun aSearchOfTheWebCatalogs() {
        val s = LocalHttp().also { server = it }
        fun entry(id: Int, title: String, author: String) = "<entry><id>urn:$id</id><title>$title</title><author><name>$author</name></author>" +
            "<link rel=\"http://opds-spec.org/acquisition\" type=\"application/epub+zip\" href=\"/get/$id.epub\"/></entry>"
        fun feed(title: String, search: String?, vararg e: String) = "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\"><title>$title</title>" +
            (if (search != null) "<link rel=\"search\" type=\"application/atom+xml\" href=\"$search\"/>" else "") + e.joinToString("") + "</feed>"
        s.serve("/pg/root", "application/atom+xml") { feed("Project Gutenberg", s.base + "/pg/search?q={searchTerms}").toByteArray() }
        // as Project Gutenberg answers: its groupings and each book's own page, to open, then (here) books to get at once
        val authors = "<entry><id>urn:authors</id><title>Authors</title><link rel=\"subsection\" type=\"application/atom+xml;profile=opds-catalog\" href=\"/pg/authors\"/></entry>"
        s.serve("/pg/search", "application/atom+xml") { feed("Results", null, authors, entry(1, "Pride and Prejudice", "Jane Austen"), entry(2, "Emma", "Jane Austen"), entry(3, "Persuasion", "Jane Austen")).toByteArray() }
        s.serve("/pg/authors", "application/atom+xml") { feed("Authors", null, entry(21, "Lady Susan", "Jane Austen")).toByteArray() }
        s.serve("/se/root", "application/atom+xml") { feed("Standard Ebooks", s.base + "/se/search?q={searchTerms}").toByteArray() }
        s.serve("/se/search", "application/atom+xml") { feed("Results", null, entry(11, "Pride and Prejudice", "Jane Austen"), entry(12, "Sense and Sensibility", "Jane Austen")).toByteArray() }
        Db(ctx).addCatalog("Project Gutenberg", s.base + "/pg/root", "", "")
        Db(ctx).addCatalog("Standard Ebooks", s.base + "/se/root", "", "")
        val a = Robolectric.buildActivity(CatalogActivity::class.java).setup().windowFocusChanged(true).get(); idle()
        shoot(a.window.decorView, "unified-catalogs")
        val field = all(a.window.decorView).filterIsInstance<EditText>().single()
        field.setText("austen"); field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
        val end = System.currentTimeMillis() + 10_000
        while ("Sense and Sensibility" !in texts(a) && System.currentTimeMillis() < end) { idle(10); Thread.sleep(5) }
        val t = texts(a)
        assertTrue(t.toString(), "Sense and Sensibility" in t && t.count { it == "Project Gutenberg" } == 4 && t.count { it == "Standard Ebooks" } == 2)
        shoot(a.window.decorView, "unified-catalog-results")
        // a page among them opens in its catalog; Back returns to the results as they were, asking nothing again
        val searches = s.hits("/pg/search")
        all(a.window.decorView).first { it.contentDescription == "Authors, in Project Gutenberg" }.performClick()
        while ("Lady Susan" !in texts(a) && System.currentTimeMillis() < end + 10_000) { idle(10); Thread.sleep(5) }
        assertTrue(texts(a).toString(), "Lady Susan" in texts(a))
        @Suppress("DEPRECATION") a.onBackPressed(); idle(50)
        assertTrue("the results again: ${texts(a)}", "Sense and Sensibility" in texts(a) && "Lady Susan" !in texts(a))
        assertTrue(searches == s.hits("/pg/search"))
    }
}
