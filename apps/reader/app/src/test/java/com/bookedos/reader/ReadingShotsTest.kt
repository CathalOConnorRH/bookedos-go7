// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Color
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.Typography
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PageView
import com.bookedos.reader.ui.PanelClean
import com.bookedos.reader.ui.ReaderActivity
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pictures of the reading screen on the stand-in engine (app/build/shots), at the Go 7's size and density: a highlight
 * the layout breaks across two pages, drawn at the foot of one and the head of the next; and Contents numbering its
 * chapters in the pages the status line counts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingShotsTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun root(a: ReaderActivity) = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)

    @Before fun setUp() { PanelClean.reset(); Prefs(ctx).statusLayout = StatusLayout.default(); Prefs(ctx).cleanEvery = 0 }
    @After fun tearDown() { Reading.reset(); Design.setDark(false) }

    @Test fun aHighlightAcrossTheBreak() {
        val id = Reading.addBook(ctx, page = 0, pages = 28, typography = Typography(fontSize = 12f).toJson())
        Db(ctx).addHighlight(id, 0, 0L, FakeBook.run(95, 102), JSONArray().put(JSONArray().put(270).put(200).put(565).put(235)).toString(), "", FakeBook.run(88, 109), 28)
        val a = Reading.open(ctx, id, FakeBook(drawText = true))
        val page = all(a.window.decorView).filterIsInstance<PageView>().single()
        assertEquals(1, page.highlights.size)
        Shots.save(root(a), "reading-split-highlight-page1")
        a.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)); Reading.settle(a)
        assertEquals(1, page.highlights.size)
        Shots.save(root(a), "reading-split-highlight-page2")
    }

    /**
     * The top items a step smaller and the bottom ones a step larger: the same book area, drawn higher. The underline and
     * the selection move with the words (they used to stay put, off them, until the next turn).
     */
    @Test fun overlaysFollowThePageToOtherBands() {
        val id = Reading.addBook(ctx, page = 5, pages = 28, anchor = FakeBook.run(545, 552))
        Db(ctx).addHighlight(id, 5, 5L, FakeBook.run(560, 562), "[[20,40,165,55]]", "", "", 28)
        val fake = FakeBook(drawText = true)
        // from a line with small top items: the lines are pinned to their edges, and no other sizes share the default line's height
        fun sized(top: Int, bottom: Int) = StatusLayout.default().also { l -> for (z in com.bookedos.reader.data.StatusZone.entries) for (item in l.items(z)) l.setSize(item, if (z.top) top else bottom) }
        val start = sized(22, 28)
        Prefs(ctx).statusLayout = start
        val ctl = Reading.controller(ctx, id, fake)
        val a = ctl.setup().get(); Reading.settle(a)
        val page = all(a.window.decorView).filterIsInstance<PageView>().single()
        val dpi = a.resources.displayMetrics.densityDpi / 72f
        val w = fake.boxOf(624); val t = android.os.SystemClock.uptimeMillis(); val y = w.centerY() * dpi + PageView.bands(start).top
        page.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, w.centerX() * dpi, y, 0))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500)); Reading.settle(a)
        page.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 600, android.view.MotionEvent.ACTION_UP, w.centerX() * dpi, y, 0)); Reading.settle(a)
        // at the window's own size: a shot at another would lay the book out again for it
        Shots.save(root(a), "reading-bands-before", root(a).width, root(a).height)
        val line = sized(25, 22)
        ctl.pause(); Prefs(ctx).statusLayout = line; ctl.resume(); Reading.settle(a)
        assertEquals(PageView.bands(start).let { it.top + it.bottom }, PageView.bands(line).let { it.top + it.bottom })
        assertTrue(PageView.bands(start).top != PageView.bands(line).top)
        assertEquals(fake.boxOf(560).top * dpi + PageView.bands(line).top, page.highlights.single().top, 0.5f)
        assertEquals(w.top * dpi + PageView.bands(line).top, page.selection.single().top, 0.5f)
        Shots.save(root(a), "reading-bands-after", root(a).width, root(a).height)
    }

    @Test fun contentsInPrintPages() {
        val id = Reading.addBook(ctx, page = 3, pages = 28)
        Db(ctx).saveTextChars(id, 18000)
        val fake = FakeBook(drawText = true).apply { contents = listOf("Chapter One" to 0, "Chapter Two" to 1100, "Chapter Three" to 2180) }
        val a = Reading.open(ctx, id, fake)
        var v: View = all(a.window.decorView).first { it is TextView && it.text.toString() == "Contents" }
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick(); Reading.settle(a)
        val f = Shots.save(root(a), "reading-contents-print-pages", paper = Color.WHITE)
        assertTrue(f.length() > 0)
    }
}
