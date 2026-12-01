// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.os.Looper
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.StatusZone
import com.bookedos.reader.plugin.libby.LibbyReadActivity
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PageView
import com.bookedos.reader.ui.ReaderActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Both readers put the book between the bands the status line really takes (PageView.bands), not fixed ones. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatusBandsTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }

    private val layouts = listOf(
        StatusLayout.default(),
        StatusLayout.empty(),
        StatusLayout.empty().move(StatusItem.PAGE, StatusZone.BOTTOM_CENTER),
        StatusLayout.default().setSize(StatusItem.TITLE, 46).move(StatusItem.BATTERY, StatusZone.BOTTOM_RIGHT).setSize(StatusItem.BATTERY, 40),
    )

    /** The file is not a book, so the engine refuses it: its thread says so on stderr, which leaves the bands alone. */
    @Test fun theReadingScreensBookAreaIsThePageBetweenTheBands() {
        val f = File(ctx.filesDir, "book.epub").apply { writeText("not really a book") }
        val id = Db(ctx).addBook("content://x/book", f.absolutePath, "A Book", "Someone", "epub", f.length())
        for (l in layouts) {
            Prefs(ctx).statusLayout = l
            val a = Robolectric.buildActivity(ReaderActivity::class.java, Intent(ctx, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, id)).setup().get()
            val page = all(a.window.decorView).filterIsInstance<PageView>().single()
            val b = PageView.bands(l)
            assertTrue("laid out", page.height > 400)
            assertEquals("$l", Rect(0, b.top, page.width, page.height - b.bottom), a.bookArea)
            assertEquals(b.top.toFloat(), page.contentTop)
            a.finish()
        }
    }

    /** The one sum relayout, the render and the page's own coordinates use: the page between the bands. */
    @Test fun theBookAreaIsThePageBetweenTheBands() {
        assertEquals(Rect(0, 84, 1264, 1620), ReaderActivity.bookArea(1264, 1680, PageView.bands(StatusLayout.default())))
        val bigger = StatusLayout.default().setSize(StatusItem.TITLE, 46).move(StatusItem.PAGE, StatusZone.TOP_RIGHT).move(StatusItem.PERCENT, StatusZone.TOP_RIGHT)
        assertEquals("a larger title and an empty bottom bar", Rect(0, 110, 1264, 1680), ReaderActivity.bookArea(1264, 1680, PageView.bands(bigger)))
        assertEquals("nothing on the line: the whole page", Rect(0, 0, 1264, 1680), ReaderActivity.bookArea(1264, 1680, PageView.bands(StatusLayout.empty())))
        assertEquals("never upside down", Rect(0, 138, 1264, 138), ReaderActivity.bookArea(1264, 100, PageView.Bands(138, 99)))
    }

    /**
     * A size that moves the bands, made in the status line settings, reaches relayout when the sheet closes: the bands
     * the book is laid out for, its area and the page's content top all move. (The engine cannot open a book on the
     * JVM, so this stops where the book itself would be laid out, in that area.)
     */
    @Test fun theReadingScreenLaysTheBookOutForTheNewBands() {
        val f = File(ctx.filesDir, "book.epub").apply { writeText("not really a book") }
        val id = Db(ctx).addBook("content://x/book", f.absolutePath, "A Book", "Someone", "epub", f.length())
        Prefs(ctx).statusLayout = StatusLayout.default()
        val a = Robolectric.buildActivity(ReaderActivity::class.java, Intent(ctx, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, id)).setup().get()
        val page = all(a.window.decorView).filterIsInstance<PageView>().single()
        assertEquals(Rect(0, 84, page.width, page.height - 60), a.bookArea)
        a.openStatusSheet(); shadowOf(Looper.getMainLooper()).idle()
        val sheet = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
        fun tap(text: String) = all(sheet).first { (it is TextView && it.text.toString() == text) || it.contentDescription == text }.performClick()
        tap("Book title"); tap("Larger"); tap("Larger")
        assertEquals("nothing moves while the sheet is open", 84, a.bookArea.top)
        // Back from the place's page to the sheet's main page, then Back closes the sheet
        a.onBackPressed(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(84, a.bookArea.top)
        a.onBackPressed(); shadowOf(Looper.getMainLooper()).idle()
        val b = PageView.bands(Prefs(ctx).statusLayout)
        assertEquals(PageView.Bands(96, 60), b)
        assertEquals(ReaderActivity.bookArea(page.width, page.height, b), a.bookArea)
        assertEquals(96f, page.contentTop)
        // and back: an empty top bar gives the book the top of the page
        a.openStatusSheet(); shadowOf(Looper.getMainLooper()).idle()
        val s2 = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
        for (place in listOf("Top left", "Top center")) {
            all(s2).first { it.contentDescription == place }.performClick()
            all(s2).first { it.contentDescription == "Nothing" }.performClick()
        }
        a.onBackPressed(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Rect(0, 0, page.width, page.height - 60), a.bookArea)
        assertEquals(0f, page.contentTop)
    }

    @Test fun theLibbyWindowsPageSitsBetweenTheBands() {
        for (progress in listOf(true, false)) for (l in layouts) {
            Prefs(ctx).statusLayout = l; Prefs(ctx).showProgressLine = progress
            val intent = Intent(ctx, LibbyReadActivity::class.java).putExtra("card", "111").putExtra("title", "9001").putExtra("kind", "ebook").putExtra("name", "A Book")
            val a = Robolectric.buildActivity(LibbyReadActivity::class.java, intent).create().get()
            val web = all(a.window.decorView).filterIsInstance<WebView>().single()
            val lp = web.layoutParams as FrameLayout.LayoutParams
            val b = PageView.bands(l)
            assertEquals("$l", b.top, lp.topMargin)
            assertEquals("$l, progress line $progress", maxOf(b.bottom, if (progress) LibbyReadActivity.PROGRESS_CLEAR else 0), lp.bottomMargin)
            a.finish()
        }
    }
}
