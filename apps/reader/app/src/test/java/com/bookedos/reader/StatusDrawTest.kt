// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Paint
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusItem.BATTERY
import com.bookedos.reader.data.StatusItem.BOOK_TIME
import com.bookedos.reader.data.StatusItem.CHAPTER
import com.bookedos.reader.data.StatusItem.CHAPTER_TIME
import com.bookedos.reader.data.StatusItem.CLOCK
import com.bookedos.reader.data.StatusItem.PAGE
import com.bookedos.reader.data.StatusItem.PERCENT
import com.bookedos.reader.data.StatusItem.TITLE
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.StatusTone
import com.bookedos.reader.data.StatusZone
import com.bookedos.reader.ui.PageView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** PageView's status line: the bands each layout needs, where each zone lands, and fitting long words without overlap. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusDrawTest {

    private val W = 1264; private val H = 1680

    private fun page(layout: StatusLayout, texts: Map<StatusItem, String>, bookmarked: Boolean = false): PageView =
        PageView(ApplicationProvider.getApplicationContext()).apply {
            setStatus(layout, texts); this.bookmarked = bookmarked
            measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
            layout(0, 0, W, H)
        }

    private val short = mapOf(CLOCK to "12:54 PM", TITLE to "LIFE OF PI", PAGE to "Page 11 of 346", PERCENT to "35% completed",
        CHAPTER to "Chapter 1", BATTERY to "84%", CHAPTER_TIME to "12 min left in chapter", BOOK_TIME to "3 h 40 min left in book")

    // ------------------------------------------------------------------ bands

    @Test fun bandsAreTodaysAtTheDefaultAndGrowWithTheLargestSize() {
        assertEquals(PageView.Bands(84, 60), PageView.bands(StatusLayout.default()))
        assertEquals(PageView.Bands(0, 0), PageView.bands(StatusLayout.empty()))
        assertEquals("an empty bar takes none", PageView.Bands(84, 0), PageView.bands(StatusLayout.empty().move(CLOCK, StatusZone.TOP_RIGHT)))
        // each band is its largest item from the edge it is pinned to (the 28 px line's 84 and 60 as they always were)
        val big = StatusLayout.default().setSize(TITLE, 46).setSize(PAGE, 36)
        assertEquals(PageView.Bands(110, 66), PageView.bands(big))
        val small = StatusLayout.default().setSize(CLOCK, 22).setSize(TITLE, 22).setSize(PAGE, 22).setSize(PERCENT, 22)
        assertEquals(PageView.Bands(76, 56), PageView.bands(small))
        assertEquals("an item that is off does not grow a bar", PageView.bands(StatusLayout.default()), PageView.bands(StatusLayout.default().setSize(BATTERY, 46)))
        assertEquals("a band grows with its largest item", StatusLayout.SIZES.toList(), StatusLayout.SIZES.sortedBy { PageView.bands(StatusLayout.default().setSize(TITLE, it).setSize(CLOCK, it)).top })
    }

    /**
     * Each line is pinned to its edge of the page (2026-10-01: "they all either need to be pinned to the top for
     * top, and pinned to the bottom for bottom"): the 28 px line where it always was; at the top the capitals of every
     * size start at one height and larger text grows downwards; at the foot every size stands on the one baseline and
     * grows upwards. A size step on one item moves no other item.
     */
    @Test fun eachLineIsPinnedToItsEdge() {
        val runs = page(StatusLayout.default(), short).statusRuns()
        assertEquals(setOf(64f), runs.filter { it.zone.top }.map { it.baseline }.toSet())
        assertEquals(setOf(H - 40f), runs.filter { !it.zone.top }.map { it.baseline }.toSet())
        // the top of a capital, measured as the page draws it
        fun capTop(r: PageView.Run): Float { val b = android.graphics.Rect(); Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = r.size.toFloat() }.getTextBounds("H", 0, 1, b); return r.baseline + b.top }
        val pinned = capTop(runs.first { it.item == CLOCK })
        for (size in StatusLayout.SIZES) {
            val l = StatusLayout.default().setSize(TITLE, size).setSize(PERCENT, size).move(BATTERY, StatusZone.TOP_RIGHT)
            val r = page(l, short).statusRuns()
            fun run(item: StatusItem) = r.single { it.item == item }
            assertEquals("the title at $size px: its capitals start where the 28 px line's do", pinned, capTop(run(TITLE)), 1.5f)
            assertEquals("and the clock beside it has not moved", 64f, run(CLOCK).baseline); assertEquals(64f, run(BATTERY).baseline)
            assertEquals("the percent at $size px stands on the bottom line's baseline", H - 40f, run(PERCENT).baseline)
            assertEquals("as the page beside it does", H - 40f, run(PAGE).baseline)
            assertTrue("larger text reaches further down the top band, inside it", run(TITLE).baseline < PageView.bands(l).top)
            assertTrue("and further up the bottom band, inside it", capTop(run(PERCENT)) >= H - PageView.bands(l).bottom - 2f)
        }
        val mixed = StatusLayout.default().setSize(TITLE, 46).setSize(CLOCK, 22).move(BATTERY, StatusZone.TOP_RIGHT)
        val r2 = page(mixed, short).statusRuns().filter { it.zone.top }
        assertEquals("three sizes on the top line, each hung from the same height", mapOf(22 to 60f, 46 to 77f, 28 to 64f), r2.associate { it.size to it.baseline })
        // two sizes joined in one place: the separator takes the larger one's line
        val joined = StatusLayout.empty().move(CLOCK, StatusZone.TOP_LEFT).move(BATTERY, StatusZone.TOP_LEFT).setSize(CLOCK, 36).setSize(BATTERY, 25)
        val r3 = page(joined, short).statusRuns()
        assertEquals(listOf(PageView.topBaseline(36), PageView.topBaseline(36), PageView.topBaseline(25)), r3.map { it.baseline })
    }

    // ------------------------------------------------------------------ places

    @Test fun zonesSitLeftCenterAndRight() {
        val l = StatusLayout.default().move(CHAPTER, StatusZone.TOP_RIGHT).move(BATTERY, StatusZone.BOTTOM_RIGHT)
        val runs = page(l, short).statusRuns()
        fun run(item: StatusItem) = runs.single { it.item == item }
        assertEquals(PageView.INSET, run(CLOCK).x, 0.5f)
        assertEquals("the title on the page's middle", W / 2f, run(TITLE).x + run(TITLE).width / 2f, 1f)
        assertEquals(W - PageView.INSET, run(CHAPTER).x + run(CHAPTER).width, 0.5f)
        assertEquals(PageView.INSET, run(PAGE).x, 0.5f)
        assertEquals(W / 2f, run(PERCENT).x + run(PERCENT).width / 2f, 1f)
        assertEquals(W - PageView.INSET, run(BATTERY).x + run(BATTERY).width, 0.5f)
        for (r in runs.filter { it.item != null }) assertEquals("nothing cut: ${r.item}", short[r.item], r.text)
    }

    @Test fun itemsInOneZoneAreJoinedInOrder() {
        val l = StatusLayout.empty().move(PAGE, StatusZone.BOTTOM_LEFT).move(PERCENT, StatusZone.BOTTOM_LEFT).move(BOOK_TIME, StatusZone.BOTTOM_LEFT)
            .setTone(PERCENT, StatusTone.INK).setSize(PERCENT, 36)
        val runs = page(l, short).statusRuns()
        assertEquals(listOf("Page 11 of 346", StatusLayout.SEPARATOR, "35% completed", StatusLayout.SEPARATOR, "3 h 40 min left in book"), runs.map { it.text })
        assertEquals("the separators are grey", listOf(StatusTone.GREY, StatusTone.GREY), runs.filter { it.item == null }.map { it.tone })
        assertEquals(StatusTone.INK, runs.single { it.item == PERCENT }.tone); assertEquals(36, runs.single { it.item == PERCENT }.size)
        noOverlap(runs)
        assertEquals("an item that says nothing leaves no separator behind", listOf("Page 11 of 346", StatusLayout.SEPARATOR, "3 h 40 min left in book"),
            page(l, short + (PERCENT to "")).statusRuns().map { it.text })
    }

    /** A long side (the time left in a long phrase, a chapter's name) is cut rather than move the center, whatever it says. */
    @Test fun theCenterKeepsTheMiddleAndALongSideIsCut() {
        val l = StatusLayout.empty().move(CHAPTER_TIME, StatusZone.TOP_LEFT).move(TITLE, StatusZone.TOP_CENTER)
        val title = "A TITLE OF SOME LENGTH"
        for (left in listOf("12 min left in chapter", "Less than a minute left in this very long chapter", long)) {
            val runs = page(l, mapOf(CHAPTER_TIME to left, TITLE to title)).statusRuns()
            val t = runs.single { it.item == TITLE }; val side = runs.single { it.item == CHAPTER_TIME }
            assertEquals(title, t.text)
            assertEquals("on the middle beside \"$left\"", W / 2f, t.x + t.width / 2f, 0.5f)
            assertTrue("clear of the left", t.x >= side.x + side.width + 1.5f * 28 - 0.5f)
            noOverlap(runs)
        }
    }

    /**
     * A short side is not cut for a few letters: the center moves over for it, as little as it can, and stays whole. The
     * bookmark still never moves it: the ribbon cuts the long chapter at the top right instead.
     */
    @Test fun aShortSideMovesTheCenterRatherThanBeCut() {
        val l = StatusLayout.empty().move(CLOCK, StatusZone.TOP_LEFT).move(BATTERY, StatusZone.TOP_LEFT).move(TITLE, StatusZone.TOP_CENTER).move(CHAPTER, StatusZone.TOP_RIGHT)
            .move(PAGE, StatusZone.BOTTOM_LEFT).move(PERCENT, StatusZone.BOTTOM_LEFT).move(CHAPTER_TIME, StatusZone.BOTTOM_CENTER).move(BOOK_TIME, StatusZone.BOTTOM_RIGHT)
            .setSize(CLOCK, 36).setSize(BATTERY, 25).setSize(TITLE, 32).setSize(PAGE, 32).setSize(CHAPTER_TIME, 25)
        val texts = mapOf(CLOCK to "12:54 PM", BATTERY to "84% charging", TITLE to "THE NINTH HOUSE ON THE HILL", CHAPTER to "The Harbour at Low Water, and What the Ferryman Said",
            PAGE to "Page 111 of 346", PERCENT to "32% completed", CHAPTER_TIME to "12 min left in chapter", BOOK_TIME to "3 h 40 min left in book")
        val plain = page(l, texts).statusRuns(); val marked = page(l, texts, bookmarked = true).statusRuns()
        for (runs in listOf(plain, marked)) {
            noOverlap(runs, ribbon = runs === marked)
            for (item in listOf(CLOCK, BATTERY, TITLE, PAGE, PERCENT, CHAPTER_TIME, BOOK_TIME)) assertEquals("$item whole", texts[item], runs.single { it.item == item }.text)
            assertTrue("the long chapter is cut", runs.single { it.item == CHAPTER }.text.endsWith("…"))
            val t = runs.single { it.item == TITLE }; val battery = runs.single { it.item == BATTERY }
            assertEquals("moved over only as far as the battery needs", battery.x + battery.width + 1.5f * 36, t.x, 0.5f)
            val c = runs.single { it.item == CHAPTER_TIME }; val pct = runs.single { it.item == PERCENT }
            assertTrue("the bottom center moved over a little for the percent", c.x + c.width / 2f > W / 2f && c.x + c.width / 2f < W / 2f + 60f)
            assertEquals(pct.x + pct.width + 1.5f * 32, c.x, 0.5f)
        }
        assertEquals("a bookmark does not move the title", plain.single { it.item == TITLE }.x, marked.single { it.item == TITLE }.x, 0.01f)
    }

    /** A center too wide for the middle (with each side keeping what it claims) moves over, whole, before it is cut. */
    @Test fun aWideCenterMovesBeforeItIsCut() {
        val l = StatusLayout.empty().move(CLOCK, StatusZone.TOP_LEFT).move(TITLE, StatusZone.TOP_CENTER)
        // a title just too wide to sit on the middle beside the clock, and narrow enough to fit whole beside it
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f }
        val lo = PageView.INSET + p.measureText("12:54 PM") + 1.5f * 28
        val words = "THE NINTH HOUSE ON THE HILL A NOVEL OF THE WESTERN ISLES AND OF THE SEA AROUND THEM".split(' ')
        val title = words.indices.map { words.take(it + 1).joinToString(" ") }.first { p.measureText(it) / 2f > W / 2f - lo + 10f }
        assertTrue(p.measureText(title) < W - PageView.INSET - lo)
        val runs = page(l, mapOf(CLOCK to "12:54 PM", TITLE to title)).statusRuns()
        val clock = runs.single { it.item == CLOCK }; val t = runs.single { it.item == TITLE }
        assertEquals("the clock whole", "12:54 PM", clock.text)
        assertEquals("the title whole", title, t.text)
        assertTrue("moved off the middle", t.x + t.width / 2f > W / 2f + 1f)
        assertEquals("only as far as the clock needs", clock.x + clock.width + 1.5f * 28, t.x, 0.5f)
        // wider still, with a long right side too: cut, the sides keeping a fifth of the line each
        val both = StatusLayout.empty().move(CLOCK, StatusZone.TOP_LEFT).move(TITLE, StatusZone.TOP_CENTER).move(CHAPTER, StatusZone.TOP_RIGHT)
        val r2 = page(both, mapOf(CLOCK to "12:54 PM", TITLE to "$title AND $title", CHAPTER to long)).statusRuns()
        noOverlap(r2)
        assertTrue(r2.single { it.item == TITLE }.text.endsWith("…"))
        val ch = r2.single { it.item == CHAPTER }
        assertTrue("the chapter keeps a fifth of the line (${ch.width})", ch.width >= (W - 2 * PageView.INSET) / 5f - 20f)
    }

    /**
     * The old line's own case, migrated (clock, title, chapter): a short title stays on the page's middle beside a long
     * chapter, on a bookmarked page as on the next one, and for a chapter of any length. The ribbon cuts the chapter.
     */
    @Test fun theTitleStaysOnTheMiddleBesideALongChapterAndABookmark() {
        val l = StatusLayout.migrate(showClock = true, showTitle = true, showChapter = true, bottomSlots = listOf("page", "percent"))
        for (chapter in listOf("Toronto and Pondicherry", "The Harbour at Low Water, and What the Ferryman Said", "${long.uppercase()} $long")) for (marked in listOf(false, true)) {
            val runs = page(l, mapOf(CLOCK to "12:54 PM", TITLE to "LIFE OF PI", CHAPTER to chapter), bookmarked = marked).statusRuns()
            val t = runs.single { it.item == TITLE }; val ch = runs.single { it.item == CHAPTER }
            assertEquals("LIFE OF PI", t.text)
            assertEquals("\"$chapter\", bookmarked $marked", W / 2f, t.x + t.width / 2f, 0.5f)
            assertEquals("the chapter ends at the ribbon's reserve or the margin", W - PageView.INSET - if (marked) PageView.RIBBON_W + PageView.RIBBON_GAP else 0f, ch.x + ch.width, 0.5f)
            noOverlap(runs, ribbon = marked)
        }
    }

    // ------------------------------------------------------------------ fitting

    private fun noOverlap(runs: List<PageView.Run>, ribbon: Boolean = false) {
        for (top in listOf(true, false)) {
            val bar = runs.filter { it.zone.top == top }.sortedBy { it.x }
            for (i in 1 until bar.size) assertTrue("${bar[i - 1].text} overlaps ${bar[i].text}", bar[i - 1].x + bar[i - 1].width <= bar[i].x + 0.5f)
            for (r in bar) {
                assertTrue("${r.text} inside the left margin", r.x >= PageView.INSET - 0.5f)
                val edge = W - PageView.INSET - if (top && ribbon) PageView.RIBBON_W + PageView.RIBBON_GAP else 0f
                assertTrue("${r.text} ends at ${r.x + r.width}, inside $edge", r.x + r.width <= edge + 0.5f)
            }
        }
    }

    private val long = "An extraordinarily long piece of status text that could never fit anywhere on this line"

    @Test fun longTextsInEveryZoneAreCutAndNeverOverlap() {
        val l = StatusLayout.empty()
        StatusZone.entries.zip(listOf(CLOCK, TITLE, CHAPTER, PAGE, PERCENT, BOOK_TIME)).forEach { (z, i) -> l.move(i, z) }
        l.move(BATTERY, StatusZone.TOP_RIGHT).move(CHAPTER_TIME, StatusZone.BOTTOM_CENTER).setSize(TITLE, 46).setSize(PERCENT, 22).setTone(CHAPTER, StatusTone.INK)
        val texts = StatusItem.entries.associateWith { "${it.label}: $long" }
        for (bookmarked in listOf(false, true)) {
            val runs = page(l, texts, bookmarked).statusRuns()
            noOverlap(runs, ribbon = bookmarked)
            for (z in StatusZone.entries) assertTrue("$z shows something", runs.any { it.zone == z && it.item != null })
            for (r in runs.filter { it.item != null }) assertTrue("cut with an ellipsis: ${r.text}", r.text.endsWith("…"))
            val line = W - 2 * PageView.INSET
            for (z in StatusZone.entries) {
                val zr = runs.filter { it.zone == z }
                val w = zr.maxOf { it.x + it.width } - zr.minOf { it.x }
                if (z == StatusZone.TOP_CENTER || z == StatusZone.BOTTOM_CENTER) assertEquals("$z on the middle", W / 2f, (zr.maxOf { it.x + it.width } + zr.minOf { it.x }) / 2f, 1f)
                else {
                    // a side keeps a fifth of the line, less what the ribbon takes at the top right; a cut piece may end a little short
                    val floor = line / 5f - (if (bookmarked && z == StatusZone.TOP_RIGHT) PageView.RIBBON_W + PageView.RIBBON_GAP else 0f) - 30f
                    assertTrue("$z keeps its floor ($w)", w >= floor)
                }
            }
        }
    }

    /** Two long sides with no center share the line; a short one keeps its words. */
    @Test fun twoSidesShareTheLine() {
        val l = StatusLayout.empty().move(TITLE, StatusZone.BOTTOM_LEFT).move(CLOCK, StatusZone.BOTTOM_RIGHT)
        val runs = page(l, mapOf(TITLE to long.uppercase(), CLOCK to "12:54 PM")).statusRuns()
        noOverlap(runs)
        assertEquals("12:54 PM", runs.single { it.item == CLOCK }.text)
        val t = runs.single { it.item == TITLE }
        assertTrue(t.text.endsWith("…")); assertTrue("the title takes what the clock leaves (${t.width})", t.width > 0.6f * (W - 2 * PageView.INSET))
    }

    @Test fun theRibbonKeepsTheTopRightClear() {
        val l = StatusLayout.default().move(CHAPTER, StatusZone.TOP_RIGHT)
        val plain = page(l, short).statusRuns().single { it.item == CHAPTER }
        val marked = page(l, short, bookmarked = true).statusRuns().single { it.item == CHAPTER }
        assertEquals(W - PageView.INSET, plain.x + plain.width, 0.5f)
        assertEquals(W - PageView.INSET - PageView.RIBBON_W - PageView.RIBBON_GAP, marked.x + marked.width, 0.5f)
        val bottom = page(StatusLayout.default().move(BATTERY, StatusZone.BOTTOM_RIGHT), short, bookmarked = true).statusRuns().single { it.item == BATTERY }
        assertEquals("the ribbon only hangs at the top", W - PageView.INSET, bottom.x + bottom.width, 0.5f)
    }

    /** Two sides with nothing between them: both whole when they fit, the shorter whole when it needs no more than half. */
    @Test fun twoSidesShareTheLineFairly() {
        assertEquals("both fit: as they are", listOf(100f, 300f), PageView.share(100f, 300f, 1000f, 20f).toList())
        assertEquals("the short one keeps its width, the long one takes the rest", listOf(200f, 780f), PageView.share(200f, 900f, 1000f, 20f).toList())
        assertEquals(listOf(780f, 200f), PageView.share(900f, 200f, 1000f, 20f).toList())
        assertEquals("two long ones take half each", listOf(490f, 490f), PageView.share(600f, 900f, 1000f, 20f).toList())
        assertEquals("one side alone has the line, no gap", listOf(1000f, 0f), PageView.share(1200f, 0f, 1000f, 20f).toList())
    }
}
