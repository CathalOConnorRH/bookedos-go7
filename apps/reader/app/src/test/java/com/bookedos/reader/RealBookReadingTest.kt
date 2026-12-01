// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.Typography
import com.bookedos.reader.ui.PanelClean
import com.bookedos.reader.engine.Book
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PageView
import com.bookedos.reader.ui.ReaderActivity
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
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The reading screen on a real book through the reader's own engine (alice.epub): Contents lands on the chapter
 * named, a bookmark set with the pin comes back by the Bookmarks sheet and by More, and a bookmark kept from
 * another layout (another engine, another page count) lands on a page with words on it, never a blank one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RealBookReadingTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Before fun setUp() {
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
        Prefs(ctx).statusLayout = StatusLayout.default()
        Prefs(ctx).cleanEvery = 0
        ReaderActivity.openBook = { f, t -> Book.open(f, t) }
        ReaderActivity.panelFor = null
    }

    @After fun tearDown() { Reading.reset(); PanelClean.sink = null; PanelClean.reset() }

    private fun doc(name: String): File {
        var d: File? = File("").absoluteFile
        while (d != null && !File(d, "testdocs/$name").exists()) d = d.parentFile
        return File(d!!, "testdocs/$name")
    }

    /** A record on a copy of the sample [name], at [page] of [pages] with its [anchor]. */
    private fun addBook(name: String, page: Int = 0, pages: Int = 0, anchor: String = ""): Long {
        val f = File(ctx.filesDir, "real-${System.nanoTime()}-$name")
        doc(name).copyTo(f)
        val db = Db(ctx)
        val id = db.addBook("content://x/${f.name}", f.absolutePath, "A Book", "Someone", f.extension, f.length())
        val b = db.book(id)!!
        b.page = page; b.pageCount = pages; b.anchor = anchor; db.saveProgress(b)
        return id
    }

    private fun open(id: Long): ReaderActivity {
        val a = Robolectric.buildActivity(ReaderActivity::class.java, Intent(ctx, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, id))
            .setup().windowFocusChanged(true).get()
        settle(a)
        assertTrue("the book laid out: ${a.place}", a.place.second > 10)
        return a
    }

    private fun settle(a: ReaderActivity) { repeat(16) { a.engineIdle(20_000); shadowOf(Looper.getMainLooper()).idle() } }

    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun views(a: ReaderActivity) = all(a.window.decorView)
    private fun pageView(a: ReaderActivity) = views(a).filterIsInstance<PageView>().single()
    private fun sheet(a: ReaderActivity) = views(a).filterIsInstance<Design.Sheet>().single()
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun click(root: View, text: String) {
        var v: View = all(root).first { it is TextView && it.text.toString() == text }
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
    }
    private fun menu(a: ReaderActivity, action: String) = click(a.window.decorView, action)
    private fun closeSheet(a: ReaderActivity) { val x = all(sheet(a)).firstOrNull { it is Design.IconButton }; if (x != null) x.performClick() else a.onBackPressed() }
    private fun pin(a: ReaderActivity) = views(a).single { it.javaClass == ImageView::class.java && it.hasOnClickListeners() }

    /** The words on the page the screen shows now. */
    private fun shownText(a: ReaderActivity): String = a.textOfPage(a.place.first).replace(Regex("\\s+"), " ")

    /** True when the page bitmap on screen has ink on it. */
    private fun inked(a: ReaderActivity): Boolean {
        val bm = pageView(a).bitmap ?: return false
        var dark = 0
        for (y in 0 until bm.height step 4) for (x in 0 until bm.width step 4) if ((bm.getPixel(x, y) and 0xff) < 0x80) dark++
        return dark > 50
    }

    @Test fun contentsLandsOnTheChapterNamed() {
        val id = addBook("alice.epub")
        val a = open(id)
        menu(a, "Contents"); settle(a)
        val rows = texts(sheet(a))
        assertTrue("the chapters are listed: $rows", rows.any { it.startsWith("CHAPTER V.") })
        click(sheet(a), rows.first { it.startsWith("CHAPTER V.") }); settle(a)
        val text = shownText(a)
        assertTrue("landed on chapter V, not '${text.take(80)}'", text.contains("CHAPTER V."))
        assertTrue(inked(a))
        menu(a, "Contents"); settle(a)
        click(sheet(a), texts(sheet(a)).first { it.startsWith("CHAPTER XII.") }); settle(a)
        assertTrue("chapter XII: '${shownText(a).take(80)}'", shownText(a).contains("CHAPTER XII."))
        // every entry lands on a page that holds its words
        val toc = a.contentsForTest()
        for (e in toc) {
            if (e.page < 0) continue
            val words = e.title.split(' ').filter { it.length > 3 }.take(2)
            val t = a.textOfPage(e.page).replace(Regex("\\s+"), " ")
            assertTrue("'${e.title}' -> page ${e.page}: '${t.take(60)}'", words.all { t.contains(it) })
        }
    }

    /** The contents open at the chapter the reader is in: that entry in bold, the list scrolled so it sits one row down. */
    @Test fun contentsOpensAtTheChapterTheReaderIsIn() {
        val id = addBook("alice.epub")
        val a = open(id)
        menu(a, "Contents"); settle(a)
        click(sheet(a), texts(sheet(a)).first { it.startsWith("CHAPTER IX.") }); settle(a)
        assertTrue(shownText(a).contains("CHAPTER IX."))
        menu(a, "Contents"); settle(a)
        val s = sheet(a)
        val rows = all(s).filterIsInstance<TextView>().filter { it.text.toString().startsWith("CHAPTER ") }
        val bold = rows.filter { it.typeface.isBold }.map { it.text.toString() }
        assertEquals("the current chapter alone in bold", 1, bold.size)
        assertTrue(bold[0], bold[0].startsWith("CHAPTER IX."))
        val scroll = all(s).filterIsInstance<com.bookedos.reader.ui.InkScroll>().single()
        val row = rows.first { it.text.toString().startsWith("CHAPTER IX.") }
        var v: View = row; while (v.parent !== scroll.getChildAt(0)) v = v.parent as View
        val range = scroll.getChildAt(0).height - (scroll.height - scroll.paddingTop - scroll.paddingBottom)
        assertTrue("scrolled to it: scrollY ${scroll.scrollY}, row top ${v.top}, range $range", scroll.scrollY > 0 && scroll.scrollY == (v.top - v.height).coerceIn(0, range))
        closeSheet(a)
        // at the very start of the book nothing is bold and nothing is scrolled
        a.goTo(0); settle(a)
        menu(a, "Contents"); settle(a)
        assertTrue(all(sheet(a)).filterIsInstance<TextView>().none { it.text.toString().startsWith("CHAPTER ") && it.typeface.isBold })
        assertEquals(0, all(sheet(a)).filterIsInstance<com.bookedos.reader.ui.InkScroll>().single().scrollY)
    }

    @Test fun aBookmarkSetWithThePinComesBackFromMore() {
        val id = addBook("alice.epub")
        val a = open(id)
        val db = Db(ctx)
        menu(a, "Contents"); settle(a)
        click(sheet(a), texts(sheet(a)).first { it.startsWith("CHAPTER VII.") }); settle(a)
        val at = a.place.first
        assertTrue(shownText(a).contains("CHAPTER VII."))
        // the options are open; the pin at the top right sets the bookmark here
        pin(a).performClick(); settle(a)
        val m = db.bookmarks(id).single()
        assertEquals(at, m.page); assertEquals(a.place.second, m.pages)
        assertTrue("the label is the page's words: '${m.label}'", m.label.isNotBlank() && !m.label.startsWith("Page "))
        assertTrue(pageView(a).bookmarked)
        // away, then back by More
        a.goTo(3); settle(a)
        assertFalse(pageView(a).bookmarked)
        menu(a, "More"); settle(a)
        val rows = texts(sheet(a))
        assertTrue("More offers the jump with its page: $rows", "Jump to bookmark" in rows && rows.any { it.startsWith("p. ") })
        click(sheet(a), "Jump to bookmark"); settle(a)
        assertEquals("back on the bookmarked page", at, a.place.first)
        assertTrue(inked(a))
        assertTrue(pageView(a).bookmarked)
        // the pin again takes it off
        pin(a).performClick(); settle(a)
        assertTrue(db.bookmarks(id).isEmpty())
        assertFalse(pageView(a).bookmarked)
    }

    @Test fun aBookmarkFromAnotherLayoutLandsOnAPageWithWords() {
        val id = addBook("alice.epub")
        val db = Db(ctx)
        // kept by the previous engine at its page 100 of 380, by the page's words (curly quotes as the book sets them)
        db.addBookmark(id, 100, 100L, "“Curiouser and curiouser!” cried Alice", 380)
        val a = open(id)
        assertTrue("More offers the jump", run { menu(a, "More"); settle(a); texts(sheet(a)).any { it == "Jump to bookmark" } })
        click(sheet(a), "Jump to bookmark"); settle(a)
        assertTrue("found by its words: '${shownText(a).take(80)}'", shownText(a).contains("Curiouser and curiouser"))
        assertTrue(inked(a))
        // one kept by page only (a cover or picture page: "Page N"), from a layout of 380 pages: lands in proportion, on a page with ink
        db.bookmarks(id).forEach { db.deleteBookmark(it.id) }
        db.addBookmark(id, 190, 190L, "Page 191", 380)
        menu(a, "More"); settle(a)
        click(sheet(a), "Jump to bookmark"); settle(a)
        assertTrue("a page with ink, not a blank one: page ${a.place.first} '${shownText(a).take(40)}'", inked(a))
    }
}
