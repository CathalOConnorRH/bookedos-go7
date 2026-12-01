// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusFacts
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
import com.bookedos.reader.data.StatusZone.BOTTOM_CENTER
import com.bookedos.reader.data.StatusZone.BOTTOM_LEFT
import com.bookedos.reader.data.StatusZone.BOTTOM_RIGHT
import com.bookedos.reader.data.StatusZone.TOP_CENTER
import com.bookedos.reader.data.StatusZone.TOP_LEFT
import com.bookedos.reader.data.StatusZone.TOP_RIGHT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The status line's model (data/StatusLayout.kt): the migration from the old settings, storage, moves, styles, and the words. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatusLayoutTest {

    private fun zones(l: StatusLayout) = StatusZone.entries.associateWith { l.items(it) }.filterValues { it.isNotEmpty() }

    // ------------------------------------------------------------------ migration

    /** The old status line, as the reading screen drew it before this model: which item stood in which place. */
    private fun oldPlaces(clock: Boolean, title: Boolean, chapter: Boolean, slots: List<String>): Map<StatusZone, List<StatusItem>> {
        val old = mapOf("page" to PAGE, "percent" to PERCENT, "chapter" to CHAPTER_TIME, "book" to BOOK_TIME, "clock" to CLOCK, "title" to TITLE)
        val m = linkedMapOf<StatusZone, List<StatusItem>>()
        if (clock) m[TOP_LEFT] = listOf(CLOCK)
        if (title) m[TOP_CENTER] = listOf(TITLE)
        if (chapter) { if (title) m[TOP_RIGHT] = listOf(CHAPTER) else m[TOP_CENTER] = listOf(CHAPTER) }
        for ((i, k) in slots.withIndex()) m[listOf(BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT)[i]] = listOf(old.getValue(k))
        return m
    }

    @Test fun everyOldCombinationKeepsItsLine() {
        val bottoms = listOf(emptyList(), listOf("page"), listOf("page", "percent"), listOf("percent", "page"), listOf("page", "percent", "chapter"),
            listOf("book", "chapter", "percent"), listOf("chapter"), listOf("percent", "book"))
        var n = 0
        for (clock in listOf(true, false)) for (title in listOf(true, false)) for (chapter in listOf(true, false)) for (slots in bottoms) {
            val l = StatusLayout.migrate(clock, title, chapter, slots)
            assertEquals("clock=$clock title=$title chapter=$chapter bottom=$slots", oldPlaces(clock, title, chapter, slots), zones(l))
            for (item in StatusItem.entries) { assertEquals(StatusTone.GREY, l.tone(item)); assertEquals(28, l.size(item)) }
            n++
        }
        assertEquals(64, n)
    }

    /** The old bottom line could repeat the clock or the title the top already showed: the top keeps it, the slot stays empty. */
    @Test fun anItemTheOldLineShowedTwiceKeepsItsTopPlace() {
        val l = StatusLayout.migrate(showClock = true, showTitle = true, showChapter = false, bottomSlots = listOf("page", "clock", "title"))
        assertEquals(mapOf(TOP_LEFT to listOf(CLOCK), TOP_CENTER to listOf(TITLE), BOTTOM_LEFT to listOf(PAGE)), zones(l))
        val m = StatusLayout.migrate(showClock = false, showTitle = false, showChapter = false, bottomSlots = listOf("clock", "title", "page"))
        assertEquals("with the top off they move to the bottom", mapOf(BOTTOM_LEFT to listOf(CLOCK), BOTTOM_CENTER to listOf(TITLE), BOTTOM_RIGHT to listOf(PAGE)), zones(m))
    }

    @Test fun aNewInstallGetsTheOldDefaults() {
        assertEquals(mapOf(TOP_LEFT to listOf(CLOCK), TOP_CENTER to listOf(TITLE), BOTTOM_LEFT to listOf(PAGE), BOTTOM_CENTER to listOf(PERCENT)), zones(StatusLayout.default()))
    }

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val raw get() = ctx.getSharedPreferences("reader", Context.MODE_PRIVATE)

    /** The first read builds the layout from the old keys and stores it; the old keys are left as they were. */
    @Test fun prefsMigrateOnceFromTheOldKeys() {
        raw.edit().clear().putBoolean("showClock", false).putBoolean("showChapter", true)
            .putString("bottomOrder", "percent,book,page,chapter,clock,title").putString("bottomOn", "page,book").commit()
        val before = raw.all.toMap()
        val l = Prefs(ctx).statusLayout
        assertEquals(mapOf(TOP_CENTER to listOf(TITLE), TOP_RIGHT to listOf(CHAPTER), BOTTOM_LEFT to listOf(BOOK_TIME), BOTTOM_CENTER to listOf(PAGE)), zones(l))
        assertEquals("stored", l.toJson(), raw.getString("statusLayout", null))
        assertEquals("nothing else written", before, raw.all.filterKeys { it != "statusLayout" })
        // a later change to an old key no longer matters
        raw.edit().putBoolean("showTitle", false).commit()
        assertEquals(l, Prefs(ctx).statusLayout)
    }

    @Test fun prefsWithNothingStoredGiveTheDefaults() {
        raw.edit().clear().commit()
        assertEquals(StatusLayout.default(), Prefs(ctx).statusLayout)
        val l = StatusLayout.default().move(BATTERY, TOP_RIGHT).setTone(BATTERY, StatusTone.INK)
        Prefs(ctx).statusLayout = l
        assertEquals(l, Prefs(ctx).statusLayout)
    }

    // ------------------------------------------------------------------ storage

    @Test fun jsonRoundTrip() {
        val l = StatusLayout.default().move(BATTERY, TOP_RIGHT).move(CHAPTER, TOP_RIGHT, 0).move(BOOK_TIME, BOTTOM_RIGHT)
            .setTone(TITLE, StatusTone.INK).setSize(TITLE, 36).setSize(BATTERY, 22).setTone(CLOCK, StatusTone.INK)
        val back = StatusLayout.parse(l.toJson())!!
        assertEquals(l, back)
        assertEquals(listOf(CHAPTER, BATTERY), back.items(TOP_RIGHT))
        assertEquals(StatusTone.INK, back.tone(TITLE)); assertEquals(36, back.size(TITLE)); assertEquals(22, back.size(BATTERY))
        assertEquals(StatusTone.GREY, back.tone(PAGE)); assertEquals(28, back.size(PAGE))
        assertTrue("versioned", l.toJson().contains("\"v\":1"))
        assertFalse("untouched styles are not stored", l.toJson().contains("\"page\":{"))
    }

    @Test fun unknownItemsAndZonesAreSkippedAndTheFirstPlaceWins() {
        val json = """{"v":7,"zones":{"topLeft":["clock","weather"],"middle":["page"],"topRight":["clock","title"],"bottomLeft":["page","page"]},
            "styles":{"title":{"tone":"ink","size":33},"weather":{"tone":"ink"},"page":{"tone":"sepia","size":1000}}}"""
        val l = StatusLayout.parse(json)!!
        assertEquals(mapOf(TOP_LEFT to listOf(CLOCK), TOP_RIGHT to listOf(TITLE), BOTTOM_LEFT to listOf(PAGE)), zones(l))
        assertEquals("33 snaps to the nearest step", 32, l.size(TITLE)); assertEquals(StatusTone.INK, l.tone(TITLE))
        assertEquals("an unknown tone is grey, a huge size the largest step", StatusTone.GREY, l.tone(PAGE)); assertEquals(46, l.size(PAGE))
    }

    @Test fun whatIsNotALayoutReadsAsNone() {
        for (s in listOf(null, "", "  ", "not json", "[]", "{}", """{"v":1}""")) assertNull(s, StatusLayout.parse(s))
        assertEquals("zones present but empty: an empty line", StatusLayout.empty(), StatusLayout.parse("""{"v":1,"zones":{}}"""))
    }

    // ------------------------------------------------------------------ moves and styles

    @Test fun movesAndReorders() {
        val l = StatusLayout.empty().move(PAGE, BOTTOM_LEFT).move(PERCENT, BOTTOM_LEFT).move(BOOK_TIME, BOTTOM_LEFT)
        assertEquals(listOf(PAGE, PERCENT, BOOK_TIME), l.items(BOTTOM_LEFT))
        l.move(BOOK_TIME, BOTTOM_LEFT, 0)
        assertEquals("to the front", listOf(BOOK_TIME, PAGE, PERCENT), l.items(BOTTOM_LEFT))
        l.move(BOOK_TIME, BOTTOM_LEFT, 1)
        assertEquals("the index counts without the item itself", listOf(PAGE, BOOK_TIME, PERCENT), l.items(BOTTOM_LEFT))
        l.move(PAGE, BOTTOM_LEFT, 99)
        assertEquals("out of range: the end", listOf(BOOK_TIME, PERCENT, PAGE), l.items(BOTTOM_LEFT))
        l.move(PERCENT, TOP_RIGHT, 5)
        assertEquals(listOf(BOOK_TIME, PAGE), l.items(BOTTOM_LEFT)); assertEquals(listOf(PERCENT), l.items(TOP_RIGHT))
        assertEquals(TOP_RIGHT, l.zoneOf(PERCENT))
        l.remove(PAGE)
        assertFalse(l.shows(PAGE)); assertTrue(PAGE in l.hidden)
        assertEquals(listOf(CLOCK, BATTERY, TITLE, CHAPTER, PAGE, CHAPTER_TIME), l.hidden)
    }

    @Test fun anItemIsInOneZoneWhateverTheMoves() {
        val l = StatusLayout.default()
        val zs = StatusZone.entries
        for (i in 0 until 200) { val item = StatusItem.entries[(i * 7) % 8]; l.move(item, zs[(i * 5) % 6], (i * 3) % 4 - 1) }
        for (item in StatusItem.entries) assertTrue("$item at most once", zs.sumOf { z -> l.items(z).count { it == item } } <= 1)
        val back = StatusLayout.parse(l.toJson())!!
        assertEquals(l, back)
    }

    @Test fun toneAndSizeSteps() {
        val l = StatusLayout.default()
        assertEquals(28, StatusLayout.DEFAULT_SIZE); assertTrue(28 in StatusLayout.SIZES)
        assertTrue(l.step(CLOCK, 1)); assertEquals(32, l.size(CLOCK))
        while (l.step(CLOCK, 1)) Unit
        assertEquals(46, l.size(CLOCK)); assertFalse("no larger than the last step", l.step(CLOCK, 1))
        while (l.step(CLOCK, -1)) Unit
        assertEquals(22, l.size(CLOCK))
        l.setTone(PAGE, StatusTone.INK); assertEquals(StatusTone.INK, l.tone(PAGE))
        l.remove(PAGE).move(PAGE, TOP_LEFT)
        assertEquals("a removed item keeps its style for when it comes back", StatusTone.INK, l.tone(PAGE))
        l.setTone(PAGE, StatusTone.GREY).setSize(CLOCK, 28)
        assertEquals("back to the defaults: nothing stored", StatusLayout.default().move(PAGE, TOP_LEFT), l)
    }

    @Test fun barSizes() {
        val l = StatusLayout.default()
        assertEquals(28, l.maxSize(true)); assertEquals(28, l.maxSize(false))
        l.setSize(PERCENT, 40).setSize(BATTERY, 46)
        assertEquals(40, l.maxSize(false)); assertEquals("an item that is off does not count", 28, l.maxSize(true))
        l.remove(CLOCK).remove(TITLE)
        assertEquals(0, l.maxSize(true)); assertTrue(l.isEmpty(true)); assertFalse(l.isEmpty(false))
    }

    /**
     * Either line can be switched off whole (2026-10-01): its items keep their places and styles, nothing of it is
     * drawn or counted as shown, it takes no band, and it comes back as it was. Stored under "off"; a layout with both
     * lines on is stored as it always was.
     */
    @Test fun aLineSwitchedOffKeepsItsItemsAndTakesNoRoom() {
        val l = StatusLayout.default().setTone(CLOCK, StatusTone.INK)
        assertTrue(l.on(true)); assertTrue(l.on(false))
        assertFalse("both on: nothing new in what is stored", l.toJson().contains("off"))
        l.setOn(true, false)
        assertFalse(l.on(true)); assertTrue(l.on(false))
        assertEquals("its items stay in their places", listOf(CLOCK), l.items(TOP_LEFT)); assertEquals(TOP_LEFT, l.zoneOf(CLOCK))
        assertFalse("not on the page", l.shows(CLOCK)); assertFalse(l.shows(TITLE)); assertTrue(l.shows(PAGE))
        assertFalse("and not among the items with no place", CLOCK in l.hidden)
        assertEquals("no bar", 0, l.maxSize(true)); assertEquals(28, l.maxSize(false))
        assertEquals(0, com.bookedos.reader.ui.PageView.bands(l).top); assertEquals(60, com.bookedos.reader.ui.PageView.bands(l).bottom)
        assertTrue("a change the hosts hear of", l != StatusLayout.default().setTone(CLOCK, StatusTone.INK))
        // stored, read back, copied
        val back = StatusLayout.parse(l.toJson())!!
        assertEquals(l, back); assertFalse(back.on(true)); assertTrue(back.on(false)); assertEquals(listOf(CLOCK), back.items(TOP_LEFT))
        assertFalse(l.copy().on(true))
        val copy = l.copy().setOn(true, true); assertFalse("a copy is its own", l.on(true)); assertTrue(copy.on(true))
        // the chapter that only repeats the title shows when the title's line is off
        val both = StatusLayout.default().move(CHAPTER, BOTTOM_RIGHT)
        assertEquals("", both.texts(StatusFacts(title = "Life of Pi", chapter = "Life of Pi"))[CHAPTER])
        assertEquals("Life of Pi", both.setOn(true, false).texts(StatusFacts(title = "Life of Pi", chapter = "Life of Pi"))[CHAPTER])
        // back on: as it was
        l.setOn(true, true)
        assertEquals(StatusLayout.default().setTone(CLOCK, StatusTone.INK), l); assertTrue(l.shows(CLOCK)); assertEquals(StatusTone.INK, l.tone(CLOCK))
        // both off, and an item listed twice in a stored layout still lands once
        val none = StatusLayout.default().setOn(true, false).setOn(false, false)
        assertEquals(com.bookedos.reader.ui.PageView.Bands(0, 0), com.bookedos.reader.ui.PageView.bands(none))
        assertEquals(none, StatusLayout.parse(none.toJson()))
        val twice = StatusLayout.parse("""{"v":1,"zones":{"topLeft":["clock"],"bottomLeft":["clock","page"]},"off":["top"]}""")!!
        assertEquals(listOf(CLOCK), twice.items(TOP_LEFT)); assertEquals(listOf(PAGE), twice.items(BOTTOM_LEFT)); assertFalse(twice.on(true))
    }

    // ------------------------------------------------------------------ the words

    private val facts = StatusFacts(clock = "12:54 PM", battery = "84%", title = " Life of Pi ", chapter = "1", page = 11, pages = 346, percent = 35,
        chapterLeft = "12 min left", bookLeft = "3 h 40 min left")

    @Test fun whatEachItemSays() {
        val t = StatusLayout.default().texts(facts)
        assertEquals("12:54 PM", t[CLOCK]); assertEquals("84%", t[BATTERY]); assertEquals("LIFE OF PI", t[TITLE])
        assertEquals("a number-only chapter reads as a chapter", "Chapter 1", t[CHAPTER])
        assertEquals("Page 11 of 346", t[PAGE]); assertEquals("35% completed", t[PERCENT])
        assertEquals("12 min left in chapter", t[CHAPTER_TIME]); assertEquals("3 h 40 min left in book", t[BOOK_TIME])
        val learning = StatusLayout.default().texts(facts.copy(chapterLeft = "Learning your pace", bookLeft = "Learning your pace"))
        assertEquals("Learning your pace", learning[CHAPTER_TIME]); assertEquals("Learning your pace", learning[BOOK_TIME])
        val unknown = StatusLayout.default().texts(StatusFacts(title = "A Book"))
        for (item in listOf(CLOCK, BATTERY, CHAPTER, PAGE, PERCENT, CHAPTER_TIME, BOOK_TIME)) assertEquals("$item unknown says nothing", "", unknown[item])
    }

    /** The chapter that is only the book's title says nothing while the title is on the page, wherever either is. */
    @Test fun theChapterThatIsTheTitleHidesBesideIt() {
        val f = facts.copy(chapter = "life of pi")
        val withTitle = StatusLayout.empty().move(TITLE, BOTTOM_RIGHT).move(CHAPTER, TOP_LEFT)
        assertEquals("", withTitle.texts(f)[CHAPTER])
        val without = StatusLayout.empty().move(CHAPTER, TOP_CENTER)
        assertEquals("life of pi", without.texts(f)[CHAPTER])
        assertEquals("Chapter 12", without.texts(f.copy(chapter = "12.")).get(CHAPTER))
    }

    @Test fun batteryWords() {
        assertEquals("84%", StatusLayout.batteryText(84, 100, charging = false))
        assertEquals("84% charging", StatusLayout.batteryText(84, 100, charging = true))
        assertEquals("50%", StatusLayout.batteryText(128, 256, charging = false))
        assertEquals("", StatusLayout.batteryText(-1, 100, charging = false))
    }
}
