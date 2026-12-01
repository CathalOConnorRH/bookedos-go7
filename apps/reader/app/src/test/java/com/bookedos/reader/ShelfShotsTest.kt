// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Importer
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.dict.Dictionary
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.ui.CatalogActivity
import com.bookedos.reader.ui.CoverCache
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.DictionariesActivity
import com.bookedos.reader.ui.LibraryActivity
import com.bookedos.reader.ui.PanelClean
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
import java.time.Duration
import java.util.concurrent.CountDownLatch

/**
 * Pictures of the screens this round touched, at the Go 7's size and density, for looking at (app/build/shots): the
 * shelf with covers from the cache in the list and the grid, the Dictionaries screen with a download coming, and a
 * catalog after More.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShelfShotsTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private var server: LocalHttp? = null

    @Before fun setUp() {
        val db = Db(ctx)
        listOf("books", "highlights", "bookmarks", "collections", "collection_books", "plugin_books", "catalogs").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        val importer = Importer(ctx, db)
        for ((i, t) in listOf("Life of Pi" to "Yann Martel", "Emma" to "Jane Austen", "Persuasion" to "Jane Austen", "The Rings of Saturn" to "W. G. Sebald").withIndex()) {
            val id = db.addBook("content://x/$i", "/p/$i.epub", t.first, t.second, "epub", 1)
            if (i == 0) db.book(id)!!.apply { page = 24; pageCount = 100; opened = 5 }.let { db.saveProgress(it) }
            if (i < 3) cover(importer.coverFile(id), t.first)
        }
        Prefs(ctx).apply { librarySort = "recent"; shelfSource = ""; darkMode = false }
        LibbyStore(ctx).apply { unlink(); enabled = true }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
        CoverCache.clear()
    }

    @After fun tearDown() { PanelClean.sink = null; server?.close(); LibbyStore(ctx).enabled = false; Prefs(ctx).libraryView = "list"; Design.setDark(false) }

    /** A cover as the importer writes one (300 px wide, a book's shape): a dark field with the title in white. */
    private fun cover(f: java.io.File, title: String) {
        val bm = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888); bm.eraseColor(0xFF3A3A38.toInt())
        val c = Canvas(bm)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 34f; typeface = Typeface.SERIF; textAlign = Paint.Align.CENTER }
        c.drawRect(24f, 24f, 276f, 426f, Paint().apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3f })
        title.split(' ').forEachIndexed { i, w -> c.drawText(w, 150f, 150f + i * 44f, p) }
        f.parentFile?.mkdirs(); f.outputStream().use { bm.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun shoot(a: android.app.Activity, name: String) = assertTrue(Shots.save(a.window.decorView, name).length() > 0)

    @Test fun theShelf() {
        Prefs(ctx).libraryView = "list"
        val a = Robolectric.buildActivity(LibraryActivity::class.java).setup().get()
        shoot(a, "fix-shelf-list")
        Prefs(ctx).libraryView = "grid"
        val g = Robolectric.buildActivity(LibraryActivity::class.java).setup().get()
        shoot(g, "fix-shelf-grid")
    }

    @Test fun dictionariesWithADownloadComing() {
        val s = LocalHttp().also { server = it }
        s.serve("/gcide", "application/x-bzip2") { ByteArray(0) }
        s.held["/gcide"] = CountDownLatch(1)
        val o = Dictionary.OFFERS.first { it.key == "gcide" }
        Dictionary.startInstall(ctx, Dictionary.Companion.Offer(o.key, o.name, o.about, s.base + "/gcide", o.bytes))
        Dictionary.progress("gcide")!!.done = 12_400_000
        val a = Robolectric.buildActivity(DictionariesActivity::class.java).setup().get()
        idle(1_000)
        assertTrue(texts(a).toString(), "Downloading 12 of 35 MB" in texts(a))
        shoot(a, "fix-dictionaries-downloading")
        s.held["/gcide"]!!.countDown()
        val end = System.currentTimeMillis() + 10_000
        while (Dictionary.progress("gcide") != null && System.currentTimeMillis() < end) Thread.sleep(10)
        Dictionary.takeFailure("gcide")
    }

    @Test fun aCatalogAfterMore() {
        val s = LocalHttp().also { server = it }
        fun entry(id: Int, title: String, author: String) = "<entry><id>urn:$id</id><title>$title</title><author><name>$author</name></author>" +
            "<link rel=\"http://opds-spec.org/acquisition\" type=\"application/epub+zip\" href=\"/get/$id.epub\"/></entry>"
        fun feed(next: String?, vararg e: String) = "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\"><title>Popular</title>" +
            (if (next != null) "<link rel=\"next\" type=\"application/atom+xml\" href=\"$next\"/>" else "") + e.joinToString("") + "</feed>"
        s.serve("/feed", "application/atom+xml") { feed("/p2", entry(1, "Pride and Prejudice", "Jane Austen"), entry(2, "Frankenstein", "Mary Shelley"), entry(3, "Moby Dick", "Herman Melville")).toByteArray() }
        s.serve("/p2", "application/atom+xml") { feed("/p3", entry(3, "Moby Dick", "Herman Melville"), entry(4, "Middlemarch", "George Eliot"), entry(5, "Dracula", "Bram Stoker")).toByteArray() }
        Db(ctx).addCatalog("Project Gutenberg", s.base + "/feed", "", "")
        val ctl = Robolectric.buildActivity(CatalogActivity::class.java).setup()
        val a = ctl.get()
        fun tap(t: String) { var v: View = all(a.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == t }; while (!v.isClickable) v = v.parent as View; v.performClick() }
        fun until(done: () -> Boolean) { val end = System.currentTimeMillis() + 10_000; while (!done() && System.currentTimeMillis() < end) { idle(10); Thread.sleep(5) } }
        tap("Project Gutenberg"); until { "Moby Dick" in texts(a) }
        tap("More"); until { "Dracula" in texts(a) }
        idle(100)
        shoot(a, "fix-catalog-more")
        // Dark picked in the reading screen, and back: the screen built again in the new palette, the feed as it was
        Prefs(ctx).darkMode = true
        ctl.pause().resume(); idle(100)
        assertTrue(ctl.get() !== a && Design.dark && "Dracula" in texts(ctl.get()))
        shoot(ctl.get(), "fix-catalog-dark-kept")
    }

    // Dark App switched in Settings while books were being added: the shelf built again shows the import still running.
    @Test fun theShelfBuiltAgainWhileAnImportRuns() {
        Prefs(ctx).libraryView = "list"
        val ctl = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val release = CountDownLatch(1)
        val slow = android.net.Uri.parse("content://test.slow/one.epub")
        shadowOf(ctx.contentResolver).registerInputStream(slow, object : java.io.InputStream() {
            override fun read(): Int { release.await(); throw java.io.IOException("unreadable") }
            override fun read(b: ByteArray, off: Int, len: Int): Int = read()
        })
        val a = ctl.get()
        (all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Add books" }.parent as View).performClick()
        val asked = shadowOf(a).nextStartedActivityForResult
        shadowOf(a).receiveResult(asked.intent, android.app.Activity.RESULT_OK, android.content.Intent().setData(slow).putExtra(com.bookedos.reader.ui.AddBooksActivity.EXTRA_KIND, com.bookedos.reader.ui.AddBooksActivity.FILES))
        Prefs(ctx).darkMode = true
        ctl.pause().resume()
        val end = System.currentTimeMillis() + 10_000
        while ("Adding 1 of 1\u2026" !in texts(ctl.get()) && System.currentTimeMillis() < end) { idle(10); Thread.sleep(5) }
        assertTrue("Adding 1 of 1\u2026" in texts(ctl.get()))
        shoot(ctl.get(), "fix-shelf-dark-importing")
        release.countDown()
        while (org.robolectric.shadows.ShadowDialog.getLatestDialog() == null && System.currentTimeMillis() < end) { idle(10); Thread.sleep(5) }
        Prefs(ctx).darkMode = false
    }
}
