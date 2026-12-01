// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Typeface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.ReadingTime
import com.bookedos.reader.ui.BookShape
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.LibraryActivity
import com.bookedos.reader.ui.PanelClean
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
import java.time.Duration

/**
 * The shelf (2026-09-23): the globe once, at the foot; sort on the Library heading beside the count, with a
 * small menu under it; the line under each author; covers the shape of a book.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShelfTest {

    private val cleans = mutableListOf<android.graphics.Rect>()
    private lateinit var prefs: Prefs
    private var bookId = 0L

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val db = Db(ctx)
        listOf("books", "highlights", "bookmarks", "collections", "collection_books").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        bookId = db.addBook("content://x/pi", "/p/pi.epub", "Life of Pi", "Yann Martel", "epub", 1)
        db.book(bookId)!!.apply { progress = 0.24f; page = 24; pageCount = 100; opened = 5 }.let { db.saveProgress(it) }
        prefs = Prefs(ctx)
        prefs.librarySort = "recent"; prefs.libraryView = "list"
        prefs.setPace(bookId, 31_193f, 125)     // 8 h 40 min for the whole book, well learned
        PanelClean.reset(); PanelClean.sink = { _, r, _ -> cleans.add(android.graphics.Rect(r)) }
    }

    @After fun tearDown() { PanelClean.sink = null }

    private fun open(): LibraryActivity = Robolectric.buildActivity(LibraryActivity::class.java).setup().windowFocusChanged(true).get().also { layout(it) }
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun layout(a: LibraryActivity) {
        val v = a.window.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1264, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1264, 1680)
    }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out
    }
    private fun texts(a: LibraryActivity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun iconButtons(a: LibraryActivity, icon: Design.Icon) = all(a.window.decorView).filterIsInstance<Design.IconButton>().filter { it.icon == icon }

    /** No globe and no folder anywhere (Add books has them, 2026-09-24), and sort only on the heading. */
    @Test fun noGlobeOrFolderAndSortOnTheHeading() {
        val a = open()
        assertTrue("no globe", iconButtons(a, Design.Icon.GLOBE).isEmpty() && all(a.window.decorView).none { it.contentDescription == "Catalogs" })
        assertTrue("no folder", iconButtons(a, Design.Icon.FOLDER).isEmpty() && all(a.window.decorView).none { it.contentDescription == "Add a folder" })
        assertTrue("and no sort in the header: it is on the heading", iconButtons(a, Design.Icon.SORT).size == 1)
    }

    @Test fun searchIsAllInk() {
        val a = open()
        val search = all(a.window.decorView).filterIsInstance<android.widget.EditText>().single()
        assertEquals("the hint in ink, no grey", Design.INK, search.currentHintTextColor)
        assertEquals(Design.INK, search.currentTextColor)
    }

    @Test fun sortSitsRightAfterTheCount() {
        val a = open()
        val sort = iconButtons(a, Design.Icon.SORT).single()
        val row = sort.parent as ViewGroup
        val label = (0 until row.childCount).map { row.getChildAt(it) }.filterIsInstance<TextView>().single()
        assertEquals("LIBRARY  ·  1 BOOK", label.text.toString())
        assertEquals("the button follows the count", row.indexOfChild(label) + 1, row.indexOfChild(sort))
        assertTrue("and sits beside it, not across the row", sort.left - label.right < 40)
    }

    @Test fun theSortMenuIsASmallPanelUnderTheButton() {
        val a = open()
        val sort = iconButtons(a, Design.Icon.SORT).single()
        sort.performClick(); idle()
        val pop = ShadowApplication.getInstance().latestPopupWindow
        assertTrue(pop.isShowing)
        assertTrue("a panel, not a screen-wide card: ${pop.width}", pop.width in 1..(1264 / 2))
        val rows = all(pop.contentView).filterIsInstance<TextView>()
        assertEquals(LibraryActivity.SORT_LABELS, rows.map { it.text.toString() })
        assertEquals("the order in force is bold", Typeface.BOLD, rows[0].typeface.style and Typeface.BOLD)
        // choosing another closes it, reorders, and cleans the screen once it has gone
        (rows[1].parent as View).performClick(); idle()
        assertFalse(pop.isShowing)
        assertEquals("title", prefs.librarySort)
        idle(PanelClean.AFTER_DIALOG_MS + 50)
        assertEquals(1, cleans.size)
    }

    @Test fun aCleanWaitingFromADialogGivesWayToThePanel() {
        val a = open()
        val d = Design.dialog(a).setTitle("Rename").show(); idle(10); d.dismiss()   // its clean is waiting (its dismiss runs after the tap)
        iconButtons(a, Design.Icon.SORT).single().performClick(); idle(PanelClean.AFTER_DIALOG_MS + 50)
        assertEquals("nothing while the panel is up", 0, cleans.size)
        ShadowApplication.getInstance().latestPopupWindow.dismiss(); idle(PanelClean.AFTER_DIALOG_MS + 50)
        assertEquals("one clean for both", 1, cleans.size)
    }

    @Test fun aPanelTakenAwayWithItsScreenDoesNotHoldCleansBack() {
        val ctl = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        layout(ctl.get())
        iconButtons(ctl.get(), Design.Icon.SORT).single().performClick(); idle()
        ctl.pause().stop().destroy(); idle()          // gone with its screen, no dismiss callback of its own
        val b = open()
        val d = Design.dialog(b).setTitle("Rename").show(); idle(10); d.dismiss(); idle(PanelClean.AFTER_DIALOG_MS + 50)
        assertTrue("a later dialog still gets its clean: ${cleans.size}", cleans.isNotEmpty())
    }

    @Test fun aPanelLeftOpenBehindAnotherScreenDoesNotHoldItsCleans() {
        val shelf = open()
        iconButtons(shelf, Design.Icon.SORT).single().performClick(); idle()
        // the reading screen (any other activity) on top, the shelf stopped with its panel still open
        val other = Robolectric.buildActivity(android.app.Activity::class.java).setup().windowFocusChanged(true).get()
        val d = Design.dialog(other).setTitle("Dictionary").show(); idle(10); d.dismiss(); idle(PanelClean.AFTER_DIALOG_MS + 50)
        assertEquals("the other screen's dialog still gets its clean", 1, cleans.size)
    }

    @Test fun aPanelClosedAsAnotherScreenOpensLeavesNoCleanForIt() {
        val ctl = Robolectric.buildActivity(LibraryActivity::class.java).setup().windowFocusChanged(true)
        layout(ctl.get())
        iconButtons(ctl.get(), Design.Icon.SORT).single().performClick(); idle()
        ctl.windowFocusChanged(false)                // another screen over the shelf
        ShadowApplication.getInstance().latestPopupWindow.dismiss(); idle(PanelClean.AFTER_DIALOG_MS + 50)
        assertEquals(0, cleans.size)
    }

    // The search field's keyboard is raised in the shelf itself, with no dialog to mark it going; the daemon's own clean
    // after a keyboard never follows this app's quality updates, so its outline stayed on the glass.
    @Test fun theSearchKeyboardGoingCleansTheScreenOnce() {
        val ctl = Robolectric.buildActivity(LibraryActivity::class.java).setup().windowFocusChanged(true)
        val a = ctl.get(); layout(a)
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        fun keyboard(up: Boolean) = root.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setVisible(android.view.WindowInsets.Type.ime(), up)
            .setInsets(android.view.WindowInsets.Type.ime(), if (up) android.graphics.Insets.of(0, 0, 0, 700) else android.graphics.Insets.NONE).build())
        keyboard(true); idle(2_000)
        assertEquals("nothing while it is up", 0, cleans.size)
        keyboard(false); idle(PanelClean.AFTER_DIALOG_MS - 100)
        assertEquals("nothing before it has had time to go", 0, cleans.size)
        idle(200)
        assertEquals(1, cleans.size)
        assertEquals(android.graphics.Rect(a.windowManager.currentWindowMetrics.bounds), cleans[0])
        keyboard(false); idle(2_000)
        assertEquals("another pass with it down is not another clean", 1, cleans.size)
        // gone as a book is opened from the results: the reading screen is in front, nothing is sent over it
        keyboard(true); ctl.windowFocusChanged(false); keyboard(false); idle(2_000)
        assertEquals(1, cleans.size)
    }

    @Test fun aLongCollectionNameLeavesRoomForSort() {
        val a = open()
        val sort = iconButtons(a, Design.Icon.SORT).single()
        val label = (sort.parent as ViewGroup).let { r -> (0 until r.childCount).map { r.getChildAt(it) }.filterIsInstance<TextView>().single() }
        label.text = "Books recommended by the Tuesday night book club in 2025 and 2026, and a few more after that".uppercase()
        layout(a)
        assertTrue("the button stays on the screen: ${sort.right} of 1264", sort.right <= 1264)
    }

    @Test fun theLineUnderTheAuthor() {
        val a = open()
        assertTrue(texts(a).toString(), "Local  ·  EPUB  ·  24% completed  ·  6 h 35 min left" in texts(a))
        assertFalse("no finished, no opened-when", texts(a).any { it.contains("•") })
    }

    @Test fun theFinishedMarkDoesNotOverrideWhereTheReaderIs() {
        // Life of Pi as it is on the device: marked finished, read again from page 219 of 903
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        Db(ctx).book(bookId)!!.apply { finished = true; page = 219; pageCount = 903; progress = 0.2428f }.let { Db(ctx).saveProgress(it) }
        val a = open()
        assertTrue(texts(a).toString(), texts(a).any { it.startsWith("Local  ·  EPUB  ·  24% completed  ·  ") })
        // and the bar under the cover says the same: about a quarter, not full
        val bar = all(a.window.decorView).filterIsInstance<android.widget.LinearLayout>().first { it.childCount == 2 && it.layoutParams.height == Design.dp(a, 3f) }
        assertEquals(0.24f, (bar.getChildAt(0).layoutParams as android.widget.LinearLayout.LayoutParams).weight, 0.001f)
    }

    @Test fun theShelfCountsAsTheReadingScreenDoes() {
        // screen 53 of 101: the status line says 53% (53 * 100 / 100), not 0.53f * 100 truncated to 52
        assertEquals(53, ReadingTime.percent(53, 101, 0.53f))
        // 12 screens, on index 6: the reading screen has 6 of 12 left, a half, not 1 - 6/11
        assertEquals(0.5f, ReadingTime.fractionLeft(6, 12, 6f / 11f), 0.0001f)
        assertEquals("before it is laid out, the saved fraction", 24, ReadingTime.percent(0, 0, 0.24f))
        assertEquals("Life of Pi on the device", 24, ReadingTime.percent(219, 903, 0.2428f))
        assertEquals(100, ReadingTime.percent(902, 903, 0.999f))
    }

    @Test fun theLineWaitsForAPace() {
        assertEquals("EPUB  ·  24% completed", ReadingTime.shelfLine("epub", 24, ReadingTime.secondsLeft(8_000f, 4, 0.76f)))
        assertEquals("PDF  ·  0% completed  ·  1 h 0 min left", ReadingTime.shelfLine("pdf", 0, ReadingTime.secondsLeft(3_600f, 5, 1f)))
        assertEquals("EPUB  ·  100% completed", ReadingTime.shelfLine("epub", 100, 120f))
        assertEquals("<1 min left", ReadingTime.left(59f))
        assertEquals("12 min left", ReadingTime.left(12 * 60f + 30f))
        assertNull(ReadingTime.secondsLeft(0f, 9, 0.5f))
    }

    @Test fun coversAreTheShapeOfABook() {
        prefs.libraryView = "grid"
        val a = open()
        val shapes = all(a.window.decorView).filterIsInstance<BookShape>()
        assertTrue(shapes.isNotEmpty())
        for (s in shapes) {
            assertTrue("measured: ${s.width}x${s.height}", s.width > 0)
            assertEquals("two wide by three tall", s.width * 3 / 2, s.height)
        }
        prefs.libraryView = "list"
        val b = open()
        for (s in all(b.window.decorView).filterIsInstance<BookShape>()) assertEquals(s.width * 3 / 2, s.height)
    }
}
