// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.bookedos.reader.epd.UpdateQuality
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.InkScroll
import com.bookedos.reader.ui.PanelClean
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
import java.io.File
import java.time.Duration

/**
 * Scrolling a list without ghosts (2026-09-24 night: "Scrolling in items such as web catalogs has a lot of
 * ghosting"). A real list on a real screen, a header over it, fingers made of MotionEvents with their times: what the
 * list does with a flick, a drag and a tap, and what it asks of the panel for each.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
class InkScrollTest {

    private val asked = mutableListOf<Pair<Rect, UpdateQuality>>()
    /** The screen has a redraw coming: its window's next traversal is scheduled (the tests' windows never really draw). */
    private fun redrawComing(): Boolean {
        val root = list.rootView.parent ?: return false
        return root.javaClass.getDeclaredField("mTraversalScheduled").apply { isAccessible = true }.getBoolean(root)
    }

    /** For each request: where the list was, whether a redraw was coming, and the time, when it was asked. */
    private val at = mutableListOf<Triple<Int, Boolean, Long>>()
    private lateinit var a: Activity
    private lateinit var head: View
    private lateinit var list: InkScroll

    @Before fun setUp() {
        // the panel's 60 Hz: the clean is counted in frames after the jump
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        PanelClean.reset()
        PanelClean.sink = { _, r, q -> asked.add(Rect(r) to q); at.add(Triple(list.scrollY, redrawComing(), android.os.SystemClock.uptimeMillis())) }
        a = Robolectric.buildActivity(Activity::class.java).setup().windowFocusChanged(true).get()
        head = View(a)
        list = InkScroll(a).apply { addView(rows(60)) }
        a.setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, HEAD))
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        idle(50)
    }

    @After fun tearDown() { PanelClean.sink = null; PanelClean.reset(); org.robolectric.shadows.ShadowChoreographer.reset() }

    private fun rows(n: Int) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        repeat(n) { i -> addView(TextView(a).apply { text = "Row $i" }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ROW)) }
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /**
     * A new gesture's first event time. Later than every earlier gesture's, in this test and the ones before it: the
     * test runtime's velocity tracker keeps something of a gesture it was given, and a flick timed before it (each test's
     * clock starts again at 100) measured 143 px a second where it measures 5000 alone.
     */
    private fun gestureStart(): Long { gestures += 100_000; return gestures }

    /** The list's box on the screen: what a clean of it covers. */
    private fun listBox(): Rect { val r = Rect(); list.getGlobalVisibleRect(r); return r }

    /**
     * One finger on the list: down at [ys]'s first, a move to each of the rest [stepMs] apart, a still moment of [holdMs]
     * (a move to where it is) and up. The times are the events' own, as the velocity is measured from them.
     */
    private fun finger(ys: List<Int>, stepMs: Long, holdMs: Long = 0, on: View = list, settle: Long = 120) {
        val t0 = gestureStart(); var t = t0
        fun send(action: Int, y: Int) { val e = MotionEvent.obtain(t0, t, action, 300f, y.toFloat(), 0); on.dispatchTouchEvent(e); e.recycle() }
        send(MotionEvent.ACTION_DOWN, ys[0])
        for (y in ys.drop(1)) { t += stepMs; send(MotionEvent.ACTION_MOVE, y) }
        if (holdMs > 0) { t += holdMs; send(MotionEvent.ACTION_MOVE, ys.last()) }
        t += 5; send(MotionEvent.ACTION_UP, ys.last())
        if (settle > 0) idle(settle)
    }

    /** A flick up the glass (down the list) of [px] in 40 ms, 5000 px a second and more. */
    private fun flickUp(px: Int = 200, from: Int = 1200, on: View = list, settle: Long = 120) = finger((0..4).map { from - px * it / 4 }, 10, on = on, settle = settle)
    private fun flickDown(px: Int = 200, from: Int = 300) = finger((0..4).map { from + px * it / 4 }, 10)

    @Test fun aFlickIsOnePageInOneFrameWithOneCleanOfTheListAlone() {
        assertTrue("the list scrolls well past a page: ${list.range()} against ${list.page()}", list.range() > 3 * list.page())
        assertEquals("a page is the list's height less a tenth", list.height - list.height / 10, list.page())
        flickUp(settle = 0)
        assertEquals("one page down, at once", list.page(), list.scrollY)
        assertTrue("nothing asked with the jump's frame not yet up: $asked", asked.isEmpty())
        val lifted = android.os.SystemClock.uptimeMillis()
        idle(120)
        // asked once the jump's frame and the ones before it are up, so whatever frame the daemon paints is the page
        assertEquals(1, asked.size)
        assertEquals("asked with the list where it stays", list.page(), at[0].first)
        assertTrue("two frames on at least: ${at[0].third - lifted} ms", at[0].third - lifted >= 30)
        assertFalse("the jump's frame already drawn when it was asked", at[0].second)
        // the frame drawn after the request (its invalidate) is seen on the device only: the tests' windows never draw, and
        // an invalidate of a view never drawn does nothing (Go 7: "app quality update ... (frame 1)" within a frame or two)
        idle(3_000)
        assertEquals("no glide after it", list.page(), list.scrollY)
        assertEquals("one request: a clean", listOf(UpdateQuality.CLEAN), asked.map { it.second })
        assertEquals("of the list's box, the header over it left alone", listBox(), asked[0].first)
        assertEquals(HEAD, asked[0].first.top - IntArray(2).also { head.getLocationOnScreen(it) }[1])
        assertTrue("well short of the whole screen", asked[0].first.height() < a.window.decorView.height)
    }

    @Test fun twoFlicksInQuickSuccessionAreOneCleanOfWhereTheListStays() {
        flickUp(settle = 0); flickUp(settle = 0)
        idle(200)
        assertEquals(2 * list.page(), list.scrollY)
        assertEquals("the first's clean gave way to the second's", listOf(UpdateQuality.CLEAN), asked.map { it.second })
        assertEquals(2 * list.page(), at[0].first)
    }

    @Test fun aFlickDownTheGlassGoesBackAPage() {
        list.scrollTo(0, 2 * list.page()); asked.clear()
        flickDown()
        assertEquals(list.page(), list.scrollY)
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second })
    }

    @Test fun aFlickAfterADragOfMoreThanAPageGoesOnToTheNextWholePage() {
        // placed slowly for more than a page (400 px a second, well under a flick), then flicked at the end
        val slow = (0..44).map { 1450 - 40 * it }
        val fast = listOf(-400, -500, -600)
        val t0 = gestureStart(); var t = t0
        fun send(action: Int, y: Int) { val e = MotionEvent.obtain(t0, t, action, 600f, y.toFloat(), 0); list.dispatchTouchEvent(e); e.recycle() }
        send(MotionEvent.ACTION_DOWN, slow[0])
        for (y in slow.drop(1)) { t += 100; send(MotionEvent.ACTION_MOVE, y) }
        for (y in fast) { t += 10; send(MotionEvent.ACTION_MOVE, y) }
        val dragged = list.scrollY
        assertTrue("dragged more than a page: $dragged", dragged > list.page())
        t += 5; send(MotionEvent.ACTION_UP, fast.last()); idle(20)
        assertEquals("the next whole page from where it started", 2 * list.page(), list.scrollY)
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second })
    }

    @Test fun aFlickAfterADragOfExactlyAPageStaysAndIsStillCleaned() {
        // dragged exactly a page (the touch slop added back), then flicked: the next whole page is where it already is
        val slop = android.view.ViewConfiguration.get(a).scaledTouchSlop
        val t0 = gestureStart(); var t = t0
        fun send(action: Int, y: Int) { val e = MotionEvent.obtain(t0, t, action, 600f, y.toFloat(), 0); list.dispatchTouchEvent(e); e.recycle() }
        val start = 1450; val end = start - list.page() - slop
        send(MotionEvent.ACTION_DOWN, start)
        t += 100; send(MotionEvent.ACTION_MOVE, start - slop - 1)
        for (i in 1..4) { t += 10; send(MotionEvent.ACTION_MOVE, start - slop - (list.page() * i / 4)) }
        assertEquals("dragged exactly a page", list.page(), list.scrollY)
        t += 5; send(MotionEvent.ACTION_UP, end); idle(20)
        assertEquals(list.page(), list.scrollY)
        assertEquals("the drag's clean, once", listOf(listBox() to UpdateQuality.CLEAN), asked)
    }

    @Test fun aDragLetGoSlowlyStaysWhereItWasLeftAndIsCleanedOnce() {
        // 30 px every 100 ms: 300 px a second, a list being placed, and a still moment before the finger lifts
        finger((0..10).map { 1200 - 30 * it }, 100, holdMs = 300)
        val y = list.scrollY
        assertTrue("moved by the drag, less the touch slop, not a page: $y", y in 250..300)
        idle(3_000)
        assertEquals("no glide", y, list.scrollY)
        assertEquals("one clean of the list once the finger lifted", listOf(listBox() to UpdateQuality.CLEAN), asked)
    }

    @Test fun aDragLetGoWhileStillMovingSlowlyDoesNotJumpAPage() {
        // 40 px every 100 ms right up to the lift: Android would glide (over 50 dp a second); here it stays
        finger((0..10).map { 1200 - 40 * it }, 100)
        val y = list.scrollY
        assertTrue("where the finger left it: $y", y in 350..400)
        idle(3_000)
        assertEquals(y, list.scrollY)
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second })
    }

    @Test fun aDragDownAndBackToTheStartIsStillCleaned() {
        // its rows were on the glass as it went (the daemon's partial at a pause): where it ends is no measure
        finger((0..8).map { 1200 - 40 * it } + (1..8).map { 880 + 40 * it } + listOf(1200), 100, holdMs = 300)
        assertEquals("back where it started", 0, list.scrollY)
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second })
    }

    @Test fun aFlickBackAgainstTheDragIsAPageFromWhereTheListIs() {
        list.scrollTo(0, 1500); asked.clear()
        // down the list slowly for 600 px, then flicked back up
        val t0 = gestureStart(); var t = t0
        fun send(action: Int, y: Int) { val e = MotionEvent.obtain(t0, t, action, 600f, y.toFloat(), 0); list.dispatchTouchEvent(e); e.recycle() }
        send(MotionEvent.ACTION_DOWN, 1300)
        for (i in 1..15) { t += 100; send(MotionEvent.ACTION_MOVE, 1300 - 40 * i) }
        val there = list.scrollY
        assertTrue("dragged down the list: $there", there > 1500)
        // a still moment, then a flick back: 60 px every 10 ms
        t += 200; send(MotionEvent.ACTION_MOVE, 700)
        for (i in 1..5) { t += 10; send(MotionEvent.ACTION_MOVE, 700 + 60 * i) }
        val back = list.scrollY
        t += 5; send(MotionEvent.ACTION_UP, 1000); idle(120)
        assertEquals("a page up from where it was let go, not from the start: no rows skipped", back - list.page(), list.scrollY)
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second })
    }

    @Test fun aTapOnAFieldHalfOutOfSightScrollsItInAndAsksNothing() {
        // the Libby sign-in's fields, the catalogs' search: a tap focuses it, and ScrollView brings it into view as the
        // finger lifts; a clean then would flash with the keyboard coming up
        val rows = list.getChildAt(0) as LinearLayout
        val field = android.widget.EditText(a).apply { setText("card") }
        val index = list.height / ROW   // the first row whose bottom is under the list's
        rows.addView(field, index, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ROW))
        idle(50)
        assertTrue("half out of sight: its top ${field.top} in the list of ${list.height}", field.top < list.height && field.bottom > list.height)
        finger(listOf(list.height - 10), 0)
        assertTrue("the field is focused", field.isFocused)
        assertTrue("and scrolled into view: ${list.scrollY}", list.scrollY > 0)
        assertTrue("no clean for a tap: $asked", asked.isEmpty())
    }

    @Test fun aTapAsksNothing() {
        finger(listOf(800), 0)
        idle(1_000)
        assertEquals(0, list.scrollY)
        assertTrue("a tap moves nothing and asks nothing: $asked", asked.isEmpty())
    }

    @Test fun atTheEndAFlickFurtherMovesNothingAndAsksNothing() {
        list.scrollTo(0, list.range()); asked.clear()
        flickUp()
        assertEquals(list.range(), list.scrollY)
        assertTrue("nothing moved: $asked", asked.isEmpty())
    }

    @Test fun theLastPageStopsAtTheEnd() {
        list.scrollTo(0, list.range() - list.page() / 2)
        flickUp()
        assertEquals("at the end, not past it", list.range(), list.scrollY)
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second })
    }

    @Test fun nothingAnimatesByItself() {
        assertEquals("no stretch at the ends", View.OVER_SCROLL_NEVER, list.overScrollMode)
        assertFalse("no smooth scroll", list.isSmoothScrollingEnabled)
        assertFalse("no scroll bar to fade", list.isVerticalScrollBarEnabled)
    }

    @Test fun whileADialogIsUpTheListAsksNothing() {
        val d = Design.dialog(a).setTitle("Open").setMessage("still here").show(); idle(10)
        flickUp()
        assertEquals(list.page(), list.scrollY)
        assertTrue("a clean now would flash the dialog: $asked", asked.isEmpty())
        d.dismiss(); idle(2_000)
        assertEquals("the dialog's own clean of the whole screen covers the list", listOf(UpdateQuality.CLEAN), asked.map { it.second })
        assertEquals(Rect(a.windowManager.currentWindowMetrics.bounds), asked[0].first)
    }

    @Test fun aListInAPopupCleansItsOwnBox() {
        // the Libby filter's libraries: a list in a popup over the screen, which cleans nothing of the screen's own while up
        val inner = InkScroll(a).apply { addView(rows(40)) }
        val p = PopupWindow(inner, 600, 800, true)
        p.showAtLocation(a.window.decorView, android.view.Gravity.TOP or android.view.Gravity.START, 100, 300); idle(50)
        PanelClean.popupShown(p)
        flickUp(from = 700, on = inner)
        assertEquals(inner.page(), inner.scrollY)
        assertEquals(listOf(UpdateQuality.CLEAN), asked.map { it.second })
        assertEquals("the popup's list, its size", 600 to 800, asked[0].first.width() to asked[0].first.height())
        val xy = IntArray(2).also { inner.getLocationOnScreen(it) }
        assertEquals("where the popup is on the screen", xy[0] to xy[1], asked[0].first.left to asked[0].first.top)
        p.dismiss()
    }

    /**
     * The dialog's rail (2026-10-16: "a scroll bar to show there's more text", paged "how the page turns work"):
     * shown when the text scrolls, an arrow or a side button turns one page, each turn one TURN of the dialog's box.
     */
    @Test fun aDialogsRailPagesWithItsArrowsAndTheSideButtons() {
        val d = Design.pickDialog(a, "Subjects", (1..60).map { "Subject $it" }) { }
        idle(50)
        val views = generateSequence(listOf<View>(d.window!!.decorView)) { vs -> vs.flatMap { v -> if (v is ViewGroup) (0 until v.childCount).map { v.getChildAt(it) } else emptyList() }.takeIf { it.isNotEmpty() } }.flatten().toList()
        val inner = views.filterIsInstance<InkScroll>().single()
        val rail = views.filterIsInstance<com.bookedos.reader.ui.ScrollRail>().single()
        assertEquals("shown: there is more", View.VISIBLE, rail.visibility)
        assertTrue("it holds the keys: ${d.window!!.decorView.findFocus()}", rail.hasFocus())
        fun tap(y: Float) {
            val t = android.os.SystemClock.uptimeMillis()
            rail.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 10f, y, 0))
            rail.dispatchTouchEvent(MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, 10f, y, 0))
            idle(200)
        }
        tap(rail.height - 5f)
        assertEquals("the down arrow: a page", inner.page(), inner.scrollY)
        d.window!!.decorView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_PAGE_DOWN)); idle(200)
        assertEquals("the side button: the next page", 2 * inner.page(), inner.scrollY)
        tap(5f)
        assertEquals("the up arrow: back one", inner.page(), inner.scrollY)
        assertEquals("one page turn each, no clean", List(3) { UpdateQuality.TURN }, asked.map { it.second })
        tap(5f); asked.clear(); tap(5f)
        assertEquals("at the top the up arrow does nothing", 0 to emptyList<Any>(), inner.scrollY to asked)
        d.dismiss()
    }

    @Test fun aShortDialogHasNoRail() {
        val d = Design.pickDialog(a, "Subjects", listOf("One", "Two")) { }
        idle(50)
        val rail = generateSequence(listOf<View>(d.window!!.decorView)) { vs -> vs.flatMap { v -> if (v is ViewGroup) (0 until v.childCount).map { v.getChildAt(it) } else emptyList() }.takeIf { it.isNotEmpty() } }.flatten().filterIsInstance<com.bookedos.reader.ui.ScrollRail>().single()
        assertEquals(View.GONE, rail.visibility)
        d.dismiss()
    }

    @Test fun aLongListInADialogScrollsTheSameAndCleansItselfWhileUp() {
        // Libby's Subjects, fifty names and more: a dialog of its own, cleaned by nothing else while it is up
        var picked = -1
        val d = Design.pickDialog(a, "Subjects", (1..60).map { "Subject $it" }) { picked = it }
        idle(50)
        val inner = generateSequence(listOf<View>(d.window!!.decorView)) { vs -> vs.flatMap { v -> if (v is ViewGroup) (0 until v.childCount).map { v.getChildAt(it) } else emptyList() }.takeIf { it.isNotEmpty() } }
            .flatten().filterIsInstance<InkScroll>().single()
        assertTrue("it scrolls: ${inner.range()}", inner.range() > inner.page())
        flickUp(from = inner.height - 50, on = inner)
        assertEquals(inner.page(), inner.scrollY)
        assertEquals("its own page turn, the dialog up", listOf(UpdateQuality.TURN), asked.map { it.second })
        val frame = inner.parent as View
        assertEquals("the list with its rail", frame.width to frame.height, asked[0].first.width() to asked[0].first.height())
        val row = ((inner.getChildAt(0) as ViewGroup).getChildAt(20) as TextView)
        assertEquals("Subject 21", row.text.toString())
        row.performClick(); idle(50)
        assertEquals(20, picked)
        assertFalse("a pick closes it", d.isShowing)
    }

    /**
     * Every vertical list in the app scrolls this way: no plain ScrollView is made anywhere but in InkScroll itself, and
     * no dialog lists names it was handed (setItems with a list made from data; the menus' few fixed words stay).
     */
    @Test fun everyListInTheAppIsAnInkScroll() {
        val made = Regex("""(?<![\w.])(android\.widget\.)?ScrollView\(""")
        val plain = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "InkScroll.kt" }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (made.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
        assertTrue("plain ScrollViews: $plain", plain.isEmpty())
        val listed = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (Regex("""setItems\([^)]*\.map""").containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
        assertTrue("dialogs listing data: $listed", listed.isEmpty())
        val inks = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.sumOf { f -> Regex("""InkScroll\(""").findAll(f.readText()).count() }
        assertTrue("the app's lists: $inks", inks >= 15)
    }

    private companion object {
        /** The last gesture's start ([gestureStart]), across the tests. */
        var gestures = 1_000_000L
        const val HEAD = 200
        const val ROW = 100
    }
}
