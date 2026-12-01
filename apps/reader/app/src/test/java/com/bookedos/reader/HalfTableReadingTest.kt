// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.StatusZone
import com.bookedos.reader.engine.Book
import com.bookedos.reader.engine.HalfTableEpub
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PageView
import com.bookedos.reader.ui.PanelClean
import com.bookedos.reader.ui.ReaderActivity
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
import java.io.File

/**
 * The owner, 2026-10-01: "The top of the page says Chapter 92, yet in the chapter in the top right status, is says
 * Chapter 50". His copy's contents stop at chapter 50 of 100. The reading screen on the made-up book of HalfTableEpub,
 * whose contents list five of its twelve chapters, with the status line as he has it: the chapter at the top right, the
 * time left in the chapter at the foot. On the page a chapter's name stands on and on the pages after it, the status
 * line names that chapter and counts to the next one, and Contents lists every chapter and opens it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HalfTableReadingTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Before fun setUp() {
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
        Prefs(ctx).statusLayout = StatusLayout.empty().move(StatusItem.CHAPTER, StatusZone.TOP_RIGHT).move(StatusItem.CHAPTER_TIME, StatusZone.BOTTOM_LEFT).move(StatusItem.PAGE, StatusZone.BOTTOM_RIGHT)
        Prefs(ctx).cleanEvery = 0
        ReaderActivity.openBook = { f, t -> Book.open(f, t) }
        ReaderActivity.panelFor = null
    }

    @After fun tearDown() { Reading.reset(); PanelClean.sink = null; PanelClean.reset() }

    private fun addBook(): Long {
        val f = HalfTableEpub.write(File(ctx.filesDir, "half-table-${System.nanoTime()}.epub"))
        return Db(ctx).addBook("content://x/${f.name}", f.absolutePath, HalfTableEpub.TITLE, "Nobody", f.extension, f.length())
    }

    private fun open(id: Long): ReaderActivity {
        val a = Robolectric.buildActivity(ReaderActivity::class.java, Intent(ctx, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, id))
            .setup().windowFocusChanged(true).get()
        settle(a)
        assertTrue("the book laid out: ${a.place}", a.place.second > HalfTableEpub.CHAPTERS)
        return a
    }

    private fun settle(a: ReaderActivity) { repeat(16) { a.engineIdle(20_000); shadowOf(Looper.getMainLooper()).idle() } }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun pageView(a: ReaderActivity) = all(a.window.decorView).filterIsInstance<PageView>().single()
    private fun sheet(a: ReaderActivity) = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
    private fun click(root: View, text: String) {
        var v: View = all(root).first { it is TextView && it.text.toString() == text }
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
    }
    private fun status(a: ReaderActivity, item: StatusItem) = pageView(a).statusTexts[item] ?: ""
    private fun shownText(a: ReaderActivity): String = a.textOfPage(a.place.first).replace(Regex("\\s+"), " ")

    /** The page chapter [n]'s name stands on, found by the words there, not by the contents. */
    private fun pageOf(a: ReaderActivity, n: Int): Int {
        val needle = HalfTableEpub.needle(n)
        val all = StringBuilder(); val starts = IntArray(a.place.second)
        for (p in starts.indices) { if (p > 0) all.append(' '); starts[p] = all.length; all.append(a.textOfPage(p).replace(Regex("\\s+"), " ").trim()) }
        val at = all.indexOf(needle)
        assertTrue("'$needle' is in the book", at >= 0)
        return starts.indices.last { starts[it] <= at }
    }

    @Test fun theStatusLineNamesTheChapterThePageIsIn() {
        val id = addBook()
        val a = open(id)
        val count = a.place.second
        Prefs(ctx).setPace(id, 60.5f * count, 10)   // a page a minute, so the time left counts pages
        val starts = (1..HalfTableEpub.CHAPTERS).map { pageOf(a, it) }
        assertEquals("in reading order", starts.sorted(), starts)
        for (page in starts.first() until count) {
            a.goTo(page); settle(a)
            assertEquals(page, a.place.first)
            val n = starts.indexOfLast { it <= page } + 1
            assertEquals("page $page of $count, '${shownText(a).take(40)}'", "Chapter $n", status(a, StatusItem.CHAPTER))
            val end = starts.firstOrNull { it > page } ?: count
            assertEquals("page $page: the chapter ends at $end", "${end - page} min left in chapter", status(a, StatusItem.CHAPTER_TIME))
        }
        // the report itself: the page reads "Chapter 11", and so does the status line (the table's last entry is chapter 6)
        a.goTo(starts[10]); settle(a)
        assertTrue(shownText(a), shownText(a).contains("Chapter 11"))
        assertEquals("Chapter 11", status(a, StatusItem.CHAPTER))
    }

    @Test fun contentsListsEveryChapterAndOpensIt() {
        val a = open(addBook())
        val eleven = pageOf(a, 11)
        a.goTo(eleven); settle(a)
        click(a.window.decorView, "Contents"); settle(a)
        val rows = all(sheet(a)).filterIsInstance<TextView>().filter { it.text.toString().startsWith("Chapter ") }
        assertEquals((1..HalfTableEpub.CHAPTERS).map { "Chapter $it" }, rows.map { it.text.toString() })
        assertEquals("the chapter the reader is in, in bold", listOf("Chapter 11"), rows.filter { it.typeface.isBold }.map { it.text.toString() })
        for (n in listOf(4, 7, 10, 12)) {
            if (n != 4) { click(a.window.decorView, "Contents"); settle(a) }
            click(sheet(a), "Chapter $n"); settle(a)
            assertEquals("chapter $n opens where its name stands", pageOf(a, n), a.place.first)
            assertTrue(shownText(a), shownText(a).contains("Chapter $n", ignoreCase = true))
            assertEquals("Chapter $n", status(a, StatusItem.CHAPTER))
        }
    }
}
