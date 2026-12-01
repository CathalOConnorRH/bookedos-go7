// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusItem.BATTERY
import com.bookedos.reader.data.StatusItem.CLOCK
import com.bookedos.reader.data.StatusItem.PAGE
import com.bookedos.reader.data.StatusItem.PERCENT
import com.bookedos.reader.data.StatusItem.TITLE
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.StatusTone
import com.bookedos.reader.data.StatusZone
import com.bookedos.reader.data.StatusZone.BOTTOM_CENTER
import com.bookedos.reader.data.StatusZone.BOTTOM_LEFT
import com.bookedos.reader.data.StatusZone.BOTTOM_RIGHT
import com.bookedos.reader.data.StatusZone.TOP_CENTER
import com.bookedos.reader.data.StatusZone.TOP_LEFT
import com.bookedos.reader.data.StatusZone.TOP_RIGHT
import com.bookedos.reader.plugin.libby.LibbyReadActivity
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PageView
import com.bookedos.reader.ui.ReaderActivity
import com.bookedos.reader.ui.SettingsActivity
import com.bookedos.reader.ui.StatusConfigurator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.time.Duration

/**
 * The status line settings (rebuilt 2026-11-18): the main page shows each line's three places; a tap on a place only
 * opens its page, where a tap on an item puts it there (alone, or after the others with Add another item) and goes back.
 * No plain tap takes anything off the line. Then shade, size, the switches, Reset, Back, the fit on the Go 7's glass,
 * and that the page behind is laid out only when the sheet goes, once, in both readers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusConfiguratorTest {
    @After fun light() { Design.setDark(false); RuntimeEnvironment.setFontScale(1f) }

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private class Open(val prefs: Prefs, val c: StatusConfigurator, val host: FrameLayout) { val done = mutableListOf<Boolean>() }

    /** The sheet on a screen of the panel's size, as a reader shows it. */
    private fun open(layout: StatusLayout, progress: Boolean = true): Open {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val prefs = Prefs(a); prefs.statusLayout = layout; prefs.showProgressLine = progress
        return openOn(a, prefs)
    }

    private fun openOn(a: Activity, prefs: Prefs): Open {
        val host = FrameLayout(a)
        lateinit var o: Open
        val c = StatusConfigurator(a, prefs, onClose = { host.removeView(o.c.sheet) }) { o.done += it }
        o = Open(prefs, c, host)
        host.addView(c.sheet); a.setContentView(host); idle()
        return o
    }

    /** a place's box on the main page */
    private fun Open.place(zone: StatusZone): View = all(c.sheet).first { it.tag == zone }
    /** an item's button on a place's page (null: Nothing) */
    private fun Open.choice(item: StatusItem?): View = all(c.sheet).first { it.tag == (item ?: StatusConfigurator.NOTHING) }
    private fun Open.has(text: String): Boolean = all(c.sheet).any { it.isShown && ((it is TextView && it.text.toString() == text) || it.contentDescription == text) }
    private fun Open.labelled(text: String): View = all(c.sheet).first { (it is TextView && it.text.toString() == text) || it.contentDescription == text }
    private fun Open.rect(v: View): Rect = Rect(0, 0, v.width, v.height).also { c.sheet.offsetDescendantRectToMyCoords(v, it) }
    private fun Open.boxText(zone: StatusZone): String = (place(zone) as TextView).text.toString()

    private fun Open.touch(action: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        MotionEvent.obtain(t, t, action, x, y, 0).also { c.sheet.dispatchTouchEvent(it); it.recycle() }
    }
    /** A tap (a real press and lift) on [v]'s middle. */
    private fun Open.tap(v: View) { idle(); val r = rect(v); touch(MotionEvent.ACTION_DOWN, r.exactCenterX(), r.exactCenterY()); touch(MotionEvent.ACTION_UP, r.exactCenterX(), r.exactCenterY()); idle() }
    /** The preview's own run for [item]: what the page will really draw. */
    private fun Open.run(item: StatusItem): PageView.Run? = c.preview.page.statusRuns().firstOrNull { it.item == item }

    private val busy = StatusLayout.empty().move(CLOCK, TOP_LEFT).move(BATTERY, TOP_LEFT).move(TITLE, TOP_CENTER).move(StatusItem.CHAPTER, TOP_RIGHT)
        .move(PAGE, BOTTOM_LEFT).move(PERCENT, BOTTOM_LEFT).move(StatusItem.CHAPTER_TIME, BOTTOM_CENTER).move(StatusItem.BOOK_TIME, BOTTOM_RIGHT)

    // ------------------------------------------------------------------ the main page

    @Test fun theMainPageNamesWhatIsInEachPlace() {
        val o = open(busy.copy().remove(StatusItem.CHAPTER))
        assertEquals("Clock, Battery", o.boxText(TOP_LEFT))
        assertEquals("Book title", o.boxText(TOP_CENTER))
        assertEquals("Nothing", o.boxText(TOP_RIGHT))
        assertEquals("Page, % completed", o.boxText(BOTTOM_LEFT))
        for (name in listOf("Top line", "Bottom line", "Left", "Center", "Right", "Progress line at the bottom", "Reset to default")) assertTrue(name, o.has(name))
        assertNull("nothing chosen, no place open", o.c.open)
    }

    /** The owner: "You click one and it removes itself". A plain tap on any place, on either line, changes nothing. */
    @Test fun aPlainTapNeverRemovesAnything() {
        val o = open(busy)
        val json = o.prefs.statusLayout.toJson()
        for (zone in StatusZone.entries) {
            o.tap(o.place(zone))
            assertEquals("a tap on $zone opens its page", zone, o.c.open)
            assertEquals("and changes nothing", json, o.prefs.statusLayout.toJson())
            assertTrue("Back", o.c.back()); idle()
            assertNull(o.c.open)
        }
        // the same place tapped again and again, and the item already there tapped on its page: still nothing changes
        repeat(3) { o.tap(o.place(TOP_CENTER)); o.tap(o.choice(TITLE)) }
        assertEquals(json, o.prefs.statusLayout.toJson())
        for (item in StatusItem.entries) assertTrue("$item still shown", o.c.status.shows(item))
        // on a page, the head and the shade/size rows do not take anything away either
        o.tap(o.place(TOP_LEFT)); o.tap(o.labelled("Top left"))
        assertEquals(json, o.prefs.statusLayout.toJson())
    }

    /** A tap on a place, then on an item: that item is stored in that place, saved at once, and the page goes back. */
    @Test fun pickingAnItemStoresIt() {
        val o = open(StatusLayout.default())
        o.tap(o.place(TOP_RIGHT))
        assertTrue("Nothing is filled: the place is empty", o.choice(null).isSelected)
        assertFalse(o.choice(BATTERY).isSelected)
        o.tap(o.choice(BATTERY))
        assertNull("back on the main page", o.c.open)
        val saved = StatusLayout.parse(o.prefs.statusLayout.toJson())!!
        assertEquals(listOf(BATTERY), saved.items(TOP_RIGHT))
        assertEquals("the rest as it was", StatusLayout.default().move(BATTERY, TOP_RIGHT), saved)
        assertEquals("the stored format", """{"v":1,"zones":{"topLeft":["clock"],"topCenter":["title"],"topRight":["battery"],"bottomLeft":["page"],"bottomCenter":["percent"],"bottomRight":[]},"styles":{}}""",
            o.prefs.statusLayout.toJson())
        assertEquals("Battery", o.boxText(TOP_RIGHT))
        assertTrue("the preview draws it", o.run(BATTERY) != null)
    }

    /** Picking an item that is shown elsewhere moves it here, and its button says where it is now. */
    @Test fun pickingAnItemShownElsewhereMovesIt() {
        val o = open(StatusLayout.default())
        o.tap(o.place(TOP_LEFT))
        assertTrue("the place's own item is filled", o.choice(CLOCK).isSelected)
        assertTrue("an item shown elsewhere says where", all(o.choice(PAGE)).any { it is TextView && it.text.toString() == "In bottom left" })
        o.tap(o.choice(PAGE))
        assertEquals("alone in the place", listOf(PAGE), o.c.status.items(TOP_LEFT))
        assertTrue("gone from where it was", o.c.status.items(BOTTOM_LEFT).isEmpty())
        assertFalse("the clock it replaced is off the page", o.c.status.shows(CLOCK))
        assertEquals(listOf(PAGE), o.prefs.statusLayout.items(TOP_LEFT))
        assertEquals("Nothing", o.boxText(BOTTOM_LEFT))
    }

    @Test fun nothingEmptiesAPlace() {
        val o = open(busy)
        o.tap(o.place(TOP_LEFT)); o.tap(o.choice(null))
        assertTrue(o.c.status.items(TOP_LEFT).isEmpty()); assertFalse(o.c.status.shows(CLOCK)); assertFalse(o.c.status.shows(BATTERY))
        assertEquals("Nothing", o.boxText(TOP_LEFT))
        assertTrue(o.prefs.statusLayout.items(TOP_LEFT).isEmpty())
    }

    /** Add another item puts a second (and third) in a place, after those there; the line joins them in that order. */
    @Test fun addAnotherItemShowsTwoInAPlace() {
        val o = open(StatusLayout.default())
        o.tap(o.place(BOTTOM_LEFT)); o.tap(o.labelled("Add another item"))
        assertTrue(o.c.adding)
        assertFalse("the place's own item is not offered again", all(o.c.sheet).any { it.tag == PAGE })
        o.tap(o.choice(BATTERY))
        assertNull(o.c.open)
        assertEquals(listOf(PAGE, BATTERY), o.prefs.statusLayout.items(BOTTOM_LEFT))
        assertEquals("Page, Battery", o.boxText(BOTTOM_LEFT))
        // the percent, from the bottom center, third
        o.tap(o.place(BOTTOM_LEFT)); o.tap(o.labelled("Add another item")); o.tap(o.choice(PERCENT))
        assertEquals(listOf(PAGE, BATTERY, PERCENT), o.c.status.items(BOTTOM_LEFT)); assertTrue(o.c.status.items(BOTTOM_CENTER).isEmpty())
        val runs = listOf(PAGE, BATTERY, PERCENT).map { o.run(it)!! }
        assertTrue("one line, in order", runs.zipWithNext().all { (a, b) -> a.x < b.x && a.baseline == b.baseline })
        // its page: all three filled, their shade and size two at a time
        o.tap(o.place(BOTTOM_LEFT))
        assertTrue(listOf(PAGE, BATTERY, PERCENT).all { o.choice(it).isSelected })
        assertTrue(o.has("1 of 2")); assertTrue(o.has("Page")); assertFalse(o.labelled("Previous").isEnabled)
        o.tap(o.labelled("Next")); assertTrue(o.has("2 of 2"))
        o.labelled("Larger").performClick()
        assertEquals("the percent, on the second page, a size up", 32, o.c.status.size(PERCENT))
        // Back from adding goes to the place's page, and from there to the main page
        o.tap(o.labelled("Add another item")); assertTrue(o.c.adding)
        assertTrue(o.c.back()); assertEquals(BOTTOM_LEFT, o.c.open); assertFalse(o.c.adding)
        o.tap(o.labelled("Back")); assertNull(o.c.open)
    }

    /** A layout stored by the old sheet (several in a place, styles, a line off) loads as it was and is kept as it was. */
    @Test fun anOldStoredLayoutLoadsAndIsKept() {
        val old = """{"v":1,"zones":{"topLeft":["clock","battery"],"topCenter":["title"],"topRight":[],"bottomLeft":["page","percent"],"bottomCenter":["chapterTime"],"bottomRight":["bookTime"]},"styles":{"clock":{"tone":"ink","size":36}},"off":["top"]}"""
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val prefs = Prefs(a)
        prefs.statusLayout = StatusLayout.parse(old)!!
        val o = openOn(a, prefs)
        assertFalse("the top line off: its places are not shown", all(o.c.sheet).any { it.tag == TOP_LEFT })
        assertEquals("Page, % completed", o.boxText(BOTTOM_LEFT))
        o.tap(o.labelled("Top line").parent as View)
        assertEquals("on again, as it was", "Clock, Battery", o.boxText(TOP_LEFT))
        o.tap(o.place(TOP_LEFT))
        assertEquals("its shade and size as stored", 36f, (o.labelled("Size sample") as TextView).textSize)
        o.c.back(); o.tap(o.labelled("Top line").parent as View); idle()
        assertEquals(StatusLayout.parse(old), o.prefs.statusLayout)
        o.host.removeView(o.c.sheet)
        assertEquals("looked at, nothing changed", listOf(false), o.done)
    }

    // ------------------------------------------------------------------ shade and size

    @Test fun toneAndSizeChangeTheLayoutAndThePreview() {
        val o = open(StatusLayout.default())
        o.tap(o.place(BOTTOM_LEFT))
        assertEquals(StatusTone.GREY, o.run(PAGE)!!.tone)
        o.labelled("Black").performClick()
        assertEquals(StatusTone.INK, o.c.status.tone(PAGE)); assertEquals(StatusTone.INK, o.run(PAGE)!!.tone)
        assertEquals(StatusTone.INK, o.prefs.statusLayout.tone(PAGE))
        assertEquals("still on the place's page", BOTTOM_LEFT, o.c.open)
        o.labelled("Grey").performClick()
        assertEquals(StatusTone.GREY, o.run(PAGE)!!.tone)

        o.labelled("Larger").performClick()
        assertEquals(32, o.c.status.size(PAGE)); assertEquals(32, o.run(PAGE)!!.size)
        assertEquals("the sample is drawn at the size", 32f, (o.labelled("Size sample") as TextView).textSize)
        repeat(10) { if (o.labelled("Larger").isEnabled) o.labelled("Larger").performClick() }
        assertEquals(StatusLayout.SIZES.last(), o.c.status.size(PAGE))
        assertFalse("the largest step: Larger does nothing", o.labelled("Larger").isEnabled)
        repeat(10) { if (o.labelled("Smaller").isEnabled) o.labelled("Smaller").performClick() }
        assertEquals(StatusLayout.SIZES.first(), o.c.status.size(PAGE)); assertEquals(StatusLayout.SIZES.first(), o.run(PAGE)!!.size)
        assertFalse(o.labelled("Smaller").isEnabled)
        assertTrue("the page stays shown", o.c.status.shows(PAGE))
    }

    @Test fun theToneIsNamedForThePaper() {
        Design.setDark(true)
        val o = open(StatusLayout.default())
        o.tap(o.place(TOP_LEFT))
        o.labelled("White").performClick()
        assertEquals(StatusTone.INK, o.c.status.tone(CLOCK))
    }

    // ------------------------------------------------------------------ switches and Reset

    @Test fun resetGivesANewInstallsLine() {
        val o = open(StatusLayout.empty().move(BATTERY, TOP_CENTER).setSize(BATTERY, 40).setTone(PAGE, StatusTone.INK), progress = false)
        o.labelled("Reset to default").performClick()
        assertEquals(StatusLayout.default(), o.c.status); assertEquals(StatusLayout.default(), o.prefs.statusLayout)
        assertTrue("the progress line on again", o.prefs.showProgressLine)
        assertEquals(StatusTone.GREY, o.c.status.tone(PAGE))
    }

    @Test fun theProgressLineSwitch() {
        val o = open(StatusLayout.default())
        o.labelled("Progress line at the bottom").let { (it.parent as View).performClick() }
        assertFalse(o.prefs.showProgressLine)
        assertTrue("the preview's line goes", o.c.preview.page.progress < 0f)
    }

    /**
     * The clock and the battery's one choice (O-7): on the main page while either is on the line, saved at once, told to
     * the host as a change when the sheet goes, and put back to Every minute by Reset.
     */
    @Test fun theClockAndBatteryUpdateWithPageTurns() {
        val none = open(StatusLayout.default().remove(CLOCK))
        assertFalse("neither on the line: not asked", none.has("With page turns"))
        val o = open(StatusLayout.default().move(BATTERY, TOP_CENTER))
        o.prefs.clockWithTurns = false
        o.labelled("With page turns").performClick()
        assertTrue(o.prefs.clockWithTurns)
        assertEquals("chosen: filled", Design.PAPER, (o.labelled("With page turns") as TextView).currentTextColor)
        o.host.removeView(o.c.sheet)
        assertEquals("the host hears of it", listOf(true), o.done)

        val again = open(StatusLayout.default())
        again.labelled("Reset to default").performClick()
        assertFalse("Reset: every minute again", again.prefs.clockWithTurns)
    }

    private fun Open.lineSwitch(name: String): View = labelled(name).parent as View
    /** the switch's knob is at the right when it is on (Design.switchRow) */
    private fun Open.isOn(name: String): Boolean {
        val row = lineSwitch(name) as ViewGroup; val track = row.getChildAt(row.childCount - 1) as FrameLayout
        return (track.getChildAt(0).layoutParams as FrameLayout.LayoutParams).leftMargin > Design.dp(c.sheet.context, 3f)
    }

    /**
     * A switch for each line (2026-10-01). Off: saved at once, the preview draws nothing of that line, its places
     * are not shown, and its items are kept. On again: the line as it was.
     */
    @Test fun eachLineHasASwitch() {
        val o = open(StatusLayout.default())
        assertTrue(o.isOn("Top line")); assertTrue(o.isOn("Bottom line"))
        o.tap(o.lineSwitch("Top line"))
        assertFalse(o.isOn("Top line")); assertTrue(o.isOn("Bottom line"))
        assertFalse(o.c.status.on(true)); assertFalse("saved at once", o.prefs.statusLayout.on(true))
        assertNull("the preview draws nothing of the top line", o.run(CLOCK)); assertNull(o.run(TITLE))
        assertTrue("the bottom line is drawn", o.run(PAGE) != null)
        assertEquals(0, PageView.bands(o.c.status).top)
        assertEquals("its items keep their places", listOf(CLOCK), o.c.status.items(TOP_LEFT))
        assertFalse("its places are not shown", all(o.c.sheet).any { it.tag == TOP_LEFT })
        o.tap(o.lineSwitch("Bottom line"))
        assertTrue(o.c.preview.page.statusRuns().isEmpty())
        assertEquals(PageView.Bands(0, 0), PageView.bands(o.prefs.statusLayout))
        o.tap(o.lineSwitch("Top line")); o.tap(o.lineSwitch("Bottom line"))
        assertEquals(StatusLayout.default(), o.prefs.statusLayout)
        o.host.removeView(o.c.sheet)
        assertEquals("off and on again: no change to lay out", listOf(false), o.done)
        val reset = open(StatusLayout.default().setOn(true, false).setOn(false, false))
        reset.labelled("Reset to default").performClick()
        assertTrue(reset.isOn("Top line")); assertTrue(reset.isOn("Bottom line")); assertEquals(StatusLayout.default(), reset.prefs.statusLayout)
    }

    /** The reading screen gives the book the room of a line switched off, once, when the sheet goes. */
    @Test fun theReadingScreenLaysTheBookOutWhenALineGoesOff() {
        val f = File(ctx.filesDir, "book.epub").apply { writeText("not really a book") }
        val id = Db(ctx).addBook("content://x/book", f.absolutePath, "A Book", "Someone", "epub", f.length())
        Prefs(ctx).statusLayout = StatusLayout.default()
        val a = Robolectric.buildActivity(ReaderActivity::class.java, Intent(ctx, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, id)).setup().get()
        val page = all(a.window.decorView).filterIsInstance<PageView>().single()
        fun decisions() = ShadowLog.getLogsForTag("Reader").map { it.msg }.filter { it.startsWith("status line changed") }
        fun sheet() = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
        a.openStatusSheet(); idle()
        (all(sheet()).first { it is TextView && it.text.toString() == "Top line" }.parent as View).performClick()
        assertTrue("nothing while the sheet is open", decisions().isEmpty())
        a.onBackPressed(); idle()
        assertEquals(listOf("status line changed: laying the book out for bands ${PageView.Bands(0, 60)}"), decisions())
        assertEquals("the page starts at the top", 0f, page.contentTop)
        assertTrue("and draws no top line", page.statusRuns().none { it.zone.top })
    }

    // ------------------------------------------------------------------ on the Go 7's glass

    /** The sheet where it sits on the glass: under a status bar [inset] tall (Settings), or from the very top (a reader). */
    private fun Open.onGlass(inset: Int = 0) = repeat(2) {
        c.sheet.measure(View.MeasureSpec.makeMeasureSpec(1264, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1680 - inset, View.MeasureSpec.EXACTLY))
        c.sheet.layout(0, inset, 1264, 1680)
    }

    /**
     * Everything that takes a tap on the page on show: at least 48 dp each way, whole on the glass, none over another;
     * every word whole (no "..." and not cut by its box). Nothing scrolls.
     */
    private fun Open.checkFits(what: String, inset: Int) {
        onGlass(inset)
        val min = Design.dp(c.sheet.context, Design.TAP_DP)
        val glass = Rect(0, 0, 1264, 1680 - inset)
        assertTrue("$what: nothing scrolls", all(c.sheet).none { it is ScrollView })
        val targets = all(c.sheet).filter { it.isShown && it.hasOnClickListeners() && it !is Design.Sheet }
        assertTrue(what, targets.size > 5)
        for (t in targets) {
            val r = rect(t)
            val name = (t as? TextView)?.text ?: t.contentDescription ?: t.javaClass.simpleName
            assertTrue("$what: $name is ${r.width()} x ${r.height()} px, under $min", r.width() >= min && r.height() >= min)
            assertTrue("$what: $name at $r is off the glass", glass.contains(r))
        }
        for ((i, a) in targets.withIndex()) for (b in targets.drop(i + 1)) {
            if (isAncestor(a, b) || isAncestor(b, a)) continue
            assertFalse("$what: ${(a as? TextView)?.text ?: a.contentDescription} over ${(b as? TextView)?.text ?: b.contentDescription}", Rect.intersects(rect(a), rect(b)))
        }
        for (tv in all(c.sheet).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() && it.layout != null }) {
            val l = tv.layout
            for (line in 0 until l.lineCount) assertEquals("$what: \"${tv.text}\" cut short", 0, l.getEllipsisCount(line))
            assertTrue("$what: \"${tv.text}\" taller than its box (${l.height} in ${tv.height})", l.height <= tv.height - tv.paddingTop - tv.paddingBottom + 1)
            assertTrue("$what: \"${tv.text}\" off the glass", glass.contains(rect(tv)))
        }
    }
    private fun isAncestor(a: View, b: View): Boolean { var p = b.parent; while (p is View) { if (p === a) return true; p = p.parent }; return false }

    /** The main page, every place's page and adding, on the Go 7 at 340 dpi, at the normal text size and at 1.3 times. */
    @Config(qualifiers = "w595dp-h790dp-340dpi")
    @Test fun onTheGo7EverythingFitsAndIsATarget() {
        for (scale in listOf(1f, 1.3f)) {
            RuntimeEnvironment.setFontScale(scale)
            for (layout in listOf(busy, StatusLayout.default().move(BATTERY, TOP_LEFT).move(PERCENT, TOP_LEFT))) {
                val o = open(layout)
                for (inset in listOf(0, Design.dp(o.c.sheet.context, 24f))) {
                    o.checkFits("main page, scale $scale, inset $inset", inset)
                    for (zone in StatusZone.entries) {
                        o.place(zone).performClick()
                        o.checkFits("$zone, scale $scale, inset $inset", inset)
                        if (o.has("Add another item")) { o.labelled("Add another item").performClick(); o.checkFits("adding to $zone, scale $scale", inset); o.c.back() }
                        o.c.back()
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ the host, once, when the sheet goes

    @Test fun theHostHearsOnceWhenTheSheetGoes() {
        val o = open(StatusLayout.default())
        o.tap(o.place(TOP_LEFT)); o.labelled("Larger").performClick(); o.labelled("Black").performClick()
        o.c.back(); o.tap(o.place(TOP_CENTER)); o.tap(o.choice(null))
        assertTrue("nothing while the sheet is open", o.done.isEmpty())
        o.labelled("Status Line Options").let { head -> all(head.parent as View).first { it is Design.IconButton }.performClick() }
        assertEquals(listOf(true), o.done)
        assertNull(o.c.sheet.parent)

        val same = open(StatusLayout.default())
        same.tap(same.place(TOP_LEFT)); same.labelled("Larger").performClick(); same.labelled("Smaller").performClick()
        same.host.removeView(same.c.sheet)
        assertEquals("changed and changed back: nothing to lay out", listOf(false), same.done)
    }

    /** The Libby window's page moves between the new bands once, when the sheet closes; not at each tap. */
    @Test fun theLibbyWindowMovesItsPageOnlyWhenTheSheetCloses() {
        Prefs(ctx).statusLayout = StatusLayout.default(); Prefs(ctx).showProgressLine = true
        val intent = Intent(ctx, LibbyReadActivity::class.java).putExtra("card", "111").putExtra("title", "9001").putExtra("kind", "ebook").putExtra("name", "A Book")
        val a = Robolectric.buildActivity(LibbyReadActivity::class.java, intent).setup().get()
        val web = all(a.window.decorView).filterIsInstance<WebView>().single()
        fun margins() = (web.layoutParams as FrameLayout.LayoutParams).let { it.topMargin to it.bottomMargin }
        val start = margins()
        assertEquals(84, start.first)
        a.openStatusSheet(); idle()
        val sheet = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
        // the full-height sheet starts under E-Ink Settings' 36 dp edge strip, so its close button takes taps (Go 7, 09-24)
        val sheetTop = IntArray(2).also { sheet.getLocationOnScreen(it) }[1]
        assertEquals((Design.dp(ctx, Design.TOP_CLEAR_DP) - sheetTop).coerceAtLeast(0), ((sheet.getChildAt(0).layoutParams) as FrameLayout.LayoutParams).topMargin)
        assertTrue("the header starts below the edge strip", IntArray(2).also { sheet.getChildAt(0).getLocationOnScreen(it) }[1] >= Design.dp(ctx, 36f))
        fun tap(text: String) = all(sheet).first { (it is TextView && it.text.toString() == text) || it.contentDescription == text }.performClick()
        tap("Top center"); repeat(3) { tap("Larger") }
        assertEquals("the title at 40 px", 40, Prefs(ctx).statusLayout.size(TITLE))
        assertEquals("the page has not moved yet", start, margins())
        a.onBackPressed(); idle()
        assertTrue("Back: the sheet's main page, still open", all(a.window.decorView).any { it is Design.Sheet })
        assertEquals(start, margins())
        a.onBackPressed(); idle()
        assertTrue(all(a.window.decorView).none { it is Design.Sheet })
        assertEquals(PageView.bands(Prefs(ctx).statusLayout).top, margins().first)
        assertEquals(102, margins().first)
    }

    /** The reading screen decides once, when the sheet goes, and lays the book out only when the bands moved. */
    @Test fun theReadingScreenLaysOutOnlyWhenTheSheetCloses() {
        val f = File(ctx.filesDir, "book.epub").apply { writeText("not really a book") }
        val id = Db(ctx).addBook("content://x/book", f.absolutePath, "A Book", "Someone", "epub", f.length())
        Prefs(ctx).statusLayout = StatusLayout.default()
        val a = Robolectric.buildActivity(ReaderActivity::class.java, Intent(ctx, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, id)).setup().get()
        fun decisions() = ShadowLog.getLogsForTag("Reader").map { it.msg }.filter { it.startsWith("status line changed") }
        fun sheet() = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
        fun tap(text: String) = all(sheet()).first { (it is TextView && it.text.toString() == text) || it.contentDescription == text }.performClick()

        a.openStatusSheet(); idle()
        tap("Top left"); tap("Black"); tap("Clock"); tap("Bottom left"); tap("Grey")
        assertTrue(decisions().isEmpty())
        a.onBackPressed(); idle(); a.onBackPressed(); idle()
        assertEquals("a tone only: the line drawn again, no layout", listOf("status line changed: drawing it again"), decisions())

        a.openStatusSheet(); idle()
        tap("Top left"); tap("Larger"); tap("Larger")
        assertEquals("nothing more while it is open", 1, decisions().size)
        all(sheet()).first { it is Design.IconButton }.performClick(); idle()
        assertEquals(2, decisions().size)
        assertTrue(decisions().last(), decisions().last().startsWith("status line changed: laying the book out"))

        a.openStatusSheet(); idle(); a.onBackPressed(); idle()
        assertEquals("opened and closed with no change: nothing", 2, decisions().size)
    }

    /**
     * The minute's tick draws the line behind the open sheet from what is saved; an edit then undone leaves that line
     * behind. When the sheet goes, the page is brought back to the saved line although nothing changed overall.
     */
    @Test fun theReadingScreenDrawsTheSavedLineAfterAnEditIsUndone() {
        val f = File(ctx.filesDir, "book.epub").apply { writeText("not really a book") }
        val id = Db(ctx).addBook("content://x/book", f.absolutePath, "A Book", "Someone", "epub", f.length())
        Prefs(ctx).statusLayout = StatusLayout.default()
        val a = Robolectric.buildActivity(ReaderActivity::class.java, Intent(ctx, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, id)).setup().get()
        val page = all(a.window.decorView).filterIsInstance<PageView>().single()
        fun sheet() = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
        fun tap(text: String) = all(sheet()).first { (it is TextView && it.text.toString() == text) || it.contentDescription == text }.performClick()
        a.openStatusSheet(); idle()
        tap("Bottom right"); tap("Clock")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertEquals("the tick drew the edit behind the sheet", BOTTOM_RIGHT, page.statusLayout.zoneOf(CLOCK))
        tap("Top left"); tap("Clock")
        assertEquals("undone", StatusLayout.default(), Prefs(ctx).statusLayout)
        a.onBackPressed(); idle()
        assertEquals("the page shows the saved line", Prefs(ctx).statusLayout, page.statusLayout)
    }

    /**
     * The Libby window: nothing moves behind the open sheet, not even at the minute's tick, and an undone edit leaves
     * the saved line; a change made in Settings (another screen) moves the page with the line at the next minute.
     */
    @Test fun theLibbyWindowFollowsTheSavedLine() {
        Prefs(ctx).statusLayout = StatusLayout.default(); Prefs(ctx).showProgressLine = true
        val intent = Intent(ctx, LibbyReadActivity::class.java).putExtra("card", "111").putExtra("title", "9001").putExtra("kind", "ebook").putExtra("name", "A Book")
        val ctl = Robolectric.buildActivity(LibbyReadActivity::class.java, intent).setup()
        val a = ctl.get()
        val web = all(a.window.decorView).filterIsInstance<WebView>().single()
        val page = all(a.window.decorView).filterIsInstance<PageView>().first()
        fun top() = (web.layoutParams as FrameLayout.LayoutParams).topMargin
        fun sheet() = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
        fun tap(text: String) = all(sheet()).first { (it is TextView && it.text.toString() == text) || it.contentDescription == text }.performClick()

        a.openStatusSheet(); idle()
        tap("Top center"); repeat(3) { tap("Larger") }; tap("Book title")
        tap("Bottom right"); tap("Clock")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertEquals("the tick does not move the page behind the sheet", 84, top())
        tap("Top left"); tap("Clock")
        tap("Top center"); repeat(3) { tap("Smaller") }
        assertEquals("undone", StatusLayout.default(), Prefs(ctx).statusLayout)
        a.onBackPressed(); idle(); a.onBackPressed(); idle()
        assertEquals(84, top())
        assertEquals("the page shows the saved line", Prefs(ctx).statusLayout, page.statusLayout)

        // Settings, over the window: the title larger there, then back
        ctl.pause().stop()
        Prefs(ctx).statusLayout = StatusLayout.default().setSize(TITLE, 46)
        ctl.restart().start().resume(); idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertEquals("the page moved with the line", PageView.bands(Prefs(ctx).statusLayout).top, top())
        assertEquals(110, top())
        assertEquals(Prefs(ctx).statusLayout, page.statusLayout)
    }

    /** Settings has the same sheet, from a Status Line Options row; Back goes to its main page, then closes it. */
    @Test fun settingsOpensTheSameSheet() {
        Prefs(ctx).statusLayout = StatusLayout.default(); Prefs(ctx).showProgressLine = true
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        fun texts() = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("named as the readers' More names it", texts().none { it == "Status line" })
        val row = all(a.window.decorView).first { it is TextView && it.text.toString() == "Status Line Options" }
        var v: View = row; while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick(); idle()
        val sheet = all(a.window.decorView).filterIsInstance<Design.Sheet>().single()
        assertTrue("the sheet says the same", all(sheet).any { it is TextView && it.text.toString() == "Status Line Options" })
        all(sheet).first { it is TextView && it.text.toString() == "Progress line at the bottom" }.let { (it.parent as View).performClick() }
        assertFalse(Prefs(ctx).showProgressLine)
        all(sheet).first { it.contentDescription == "Top left" }.performClick()
        a.onBackPressed(); idle()
        assertTrue("Back from a place: the sheet's main page", all(a.window.decorView).any { it is Design.Sheet })
        assertTrue(all(a.window.decorView).any { it.contentDescription == "Top left" && it.isShown })
        a.onBackPressed(); idle()
        assertFalse("Back closed the sheet, not Settings", a.isFinishing)
        assertTrue(all(a.window.decorView).none { it is Design.Sheet })
        assertTrue("Settings is built again: its own switch shows the change", "Progress line at the bottom" in texts())
        val sw = all(a.window.decorView).first { it is TextView && it.text.toString() == "Progress line at the bottom" }.parent as ViewGroup
        val track = sw.getChildAt(sw.childCount - 1) as FrameLayout
        assertEquals("the switch is off", Design.dp(a, 3f), (track.getChildAt(0).layoutParams as FrameLayout.LayoutParams).leftMargin)
        a.onBackPressed()
        assertTrue(a.isFinishing)
    }
}
