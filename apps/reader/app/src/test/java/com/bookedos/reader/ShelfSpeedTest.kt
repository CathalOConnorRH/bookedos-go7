// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Importer
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.plugin.libby.Http
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.ui.CoverCache
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.LibraryActivity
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * The owner, 2026-09-23: "When you are in the Libby tab, then click back into the books tab it seems to hang." The shelf
 * decoded every cover whole on the main thread each time it was drawn, a book shows twice (Continue and its row), and a
 * tap on Books drew the shelf twice. Now one draw per switch, each cover decoded once at about the size it is shown, and
 * a letter typed in the search that leaves the same books showing draws nothing. At the Go 7's size and density, with
 * real bitmaps.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShelfSpeedTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var db: Db
    private lateinit var store: LibbyStore
    private lateinit var cover: File
    private var bookId = 0L
    private val noNetwork = object : Http {
        override fun send(r: Http.Request): Http.Response = throw AssertionError("the network was touched: ${r.method} ${r.url}")
        override fun download(url: String, dest: File, progress: (Long, Long) -> Unit) = throw AssertionError("the network was touched: $url")
    }

    @Before fun setUp() {
        db = Db(ctx)
        listOf("books", "highlights", "bookmarks", "collections", "collection_books", "plugin_books").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        // Life of Pi, being read: on the home twice, under Continue and in the list
        bookId = db.addBook("content://x/pi", "/p/pi.epub", "Life of Pi", "Yann Martel", "epub", 1)
        db.book(bookId)!!.apply { page = 24; pageCount = 100; opened = 5 }.let { db.saveProgress(it) }
        db.addBook("content://x/emma", "/p/emma.epub", "Emma", "Jane Austen", "epub", 1)
        Prefs(ctx).apply { librarySort = "recent"; libraryView = "list"; shelfSource = ""; darkMode = false }
        store = LibbyStore(ctx); store.unlink(); store.enabled = true
        LibbyPlugin.http = { noNetwork }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
        // a cover as the importer writes one: 300 px wide, the shape of a book
        cover = Importer(ctx, db).coverFile(bookId)
        writeCover(cover)
        CoverCache.clear()
    }

    @After fun tearDown() { PanelClean.sink = null; store.unlink(); store.enabled = false; Prefs(ctx).darkMode = false; Design.setDark(false) }

    private fun writeCover(f: File, shade: Int = Color.DKGRAY) {
        val bm = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888); bm.eraseColor(shade)
        f.parentFile?.mkdirs(); f.outputStream().use { bm.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    /** The header's view button, and [label] chosen in its menu. */
    private fun chooseView(a: android.app.Activity, label: String) {
        all(a.window.decorView).first { it.contentDescription?.toString()?.startsWith("View: ") == true }.performClick(); idle()
        val pop = org.robolectric.shadows.ShadowApplication.getInstance().latestPopupWindow
        all(pop.contentView).first { it.isClickable && it.contentDescription?.toString()?.let { d -> d == label || d == "$label, chosen" } == true }.performClick(); idle()
    }
    private fun coverBitmaps(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<ImageView>().mapNotNull { (it.drawable as? BitmapDrawable)?.bitmap }
    private var ctl: org.robolectric.android.controller.ActivityController<LibraryActivity>? = null
    private fun open(): LibraryActivity = Robolectric.buildActivity(LibraryActivity::class.java).setup().also { ctl = it }.get()
    /** Away and back (the reading screen, Settings): the shelf is read and drawn again in onResume. */
    private fun comeBack() { ctl!!.pause().resume(); idle() }

    /** A view chosen draws the shelf once (the tabs this was about are gone: one shelf, three views). */
    @Test fun aViewChosenDrawsTheShelfOnce() {
        val a = open()
        val before = a.renders
        chooseView(a, "Grid")
        assertEquals("one draw for one choice", before + 1, a.renders)
        assertTrue("Life of Pi" in texts(a))
        val grid = a.renders
        chooseView(a, "List")
        assertEquals(grid + 1, a.renders)
    }

    @Test fun aCoverIsDecodedOnceAndAtTheSizeItIsShown() {
        val a = open()
        val shown = coverBitmaps(a)
        assertEquals("the list row shows Life of Pi's cover (no Continue card since 2026-10-20)", 1, shown.size)
        assertEquals("read from its file once", 1, CoverCache.decodes)
        // the list's 44 dp frame is 93 px on the Go 7: half of the 300 px file serves it
        assertEquals(150, shown[0].width)
        assertTrue("never smaller than the frame: ${shown[0].width}", shown[0].width >= Design.dp(a, 44f))
        // away and back, a sort, a view change: no file is read again
        comeBack()
        assertEquals(1, CoverCache.decodes)
        // the grid's cells are wider than the file: the whole picture, read once more, then kept
        chooseView(a, "Grid")
        assertEquals(2, CoverCache.decodes)
        assertEquals("the cell gets the whole", listOf(300), coverBitmaps(a).map { it.width })
        chooseView(a, "List")
        assertEquals("the bigger one serves the list again", 2, CoverCache.decodes)
    }

    @Test fun theSampleNeverLeavesACoverSmallerThanItsFrame() {
        // the importer's 300 x 450 covers: halved for the list (93 px) and Continue (136 px), whole for the From Libby row
        assertEquals(2, CoverCache.sampleFor(300, 450, 93))
        assertEquals(2, CoverCache.sampleFor(300, 450, 136))
        assertEquals(1, CoverCache.sampleFor(300, 450, 178))
        // a big picture comes down by powers of two, never below the frame
        assertEquals(4, CoverCache.sampleFor(1200, 1800, 200))
        // a wide one is cropped or fitted by its height, so its height decides
        assertEquals(1, CoverCache.sampleFor(600, 300, 150))
        assertEquals(1, CoverCache.sampleFor(300, 450, 0))
    }

    @Test fun aCoverWrittenAgainIsReadAgain() {
        val a = open()
        val first = coverBitmaps(a).first()
        writeCover(cover, Color.BLACK); cover.setLastModified(cover.lastModified() + 5_000)   // the one-time trim, Libby's art
        comeBack()
        val second = coverBitmaps(a).first()
        assertEquals(2, CoverCache.decodes)
        assertNotSame(first, second)
        assertEquals(Color.BLACK, second.getPixel(10, 10))
    }

    @Test fun lettersThatLeaveTheSameBooksDrawNothing() {
        val a = open()
        val field = all(a.window.decorView).filterIsInstance<android.widget.EditText>().single()
        val r0 = a.renders
        field.setText("l"); idle()
        assertEquals("the first letter narrows the shelf (no Continue while searching)", r0 + 1, a.renders)
        assertTrue("Life of Pi" in texts(a)); assertFalse("Emma" in texts(a))
        for (q in listOf("li", "lif", "life", "life ", "life o", "life of", "life of p", "life of pi")) { field.setText(q); idle() }
        assertEquals("the same book all the way: nothing drawn again", r0 + 1, a.renders)
        field.setText("life of pix"); idle()
        assertEquals(r0 + 2, a.renders)
        assertTrue("Nothing matches" in texts(a))
        field.setText(""); idle()
        assertEquals(r0 + 3, a.renders)
        assertTrue("Emma" in texts(a)); assertFalse("no Continue card (2026-10-20)", "CONTINUE" in texts(a))
    }

    @Test fun dayAndNightSwitchedInSettingsRebuildTheWholeShelf() {
        val ctl = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        assertFalse(Design.dark)
        Prefs(ctx).darkMode = true                 // Settings > Dark App, over the shelf
        val before = ctl.get()
        ctl.pause().resume(); idle()
        val now = ctl.get()
        assertTrue("built again, not just its body redrawn", now !== before && before.isDestroyed)
        assertTrue("the palette followed", Design.dark)
        val root = now.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        assertEquals("the whole screen, not just its body: the paper behind the titles is black",
            Color.BLACK, (root.background as android.graphics.drawable.ColorDrawable).color)
        val title = all(now.window.decorView).filterIsInstance<TextView>().first { it.text == "Emma" }
        assertEquals(Color.WHITE, title.currentTextColor)
    }
}
