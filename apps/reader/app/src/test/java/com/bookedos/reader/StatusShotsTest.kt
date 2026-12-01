// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusFacts
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.StatusTone
import com.bookedos.reader.data.StatusZone
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PageView
import com.bookedos.reader.ui.StatusConfigurator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pictures of the status line (app/build/shots), at the Go 7's size and density (1264 x 1680 px, 340 dpi): the settings
 * sheet's pages with a line someone has made their own (theSheet), light, dark and at 1.3 times the text size; and a
 * page with the default line and with that custom line, light and dark, the bars cropped for a close look, and the
 * migrated chapter-beside-the-title line on a bookmarked page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusShotsTest {
    @After fun light() = Design.setDark(false)

    private val W = 1264; private val H = 1680
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }

    // ------------------------------------------------------------------ the page

    /** A page of body text the size of the book area, as the engine would render it: black on white. */
    private fun bookPage(w: Int, h: Int): Bitmap {
        val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); bm.eraseColor(Color.WHITE)
        val c = Canvas(bm)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 44f; typeface = Typeface.SERIF }
        val words = ("The rain had stopped by the time the ferry reached the island, and the harbour lay flat and grey under a sky " +
            "that could not decide what to do next. She carried her bag up the hill past the chapel and the shuttered shop, counting " +
            "the houses as her aunt had told her to, until the ninth one stood in front of her with its door already open. Inside, the " +
            "kitchen smelled of bread and wet wool. Nobody came to meet her, so she sat at the table and waited, listening to the clock " +
            "and the gulls and the long patient sound of the sea working at the rocks below the garden wall.").split(' ')
        val left = 160f; val right = w - 160f; var y = 60f
        var i = 0
        while (y < h - 30f) {
            val sb = StringBuilder()
            while (true) { val next = words[i % words.size]; val t = if (sb.isEmpty()) next else "$sb $next"; if (p.measureText(t) > right - left) break; sb.setLength(0); sb.append(t); i++ }
            c.drawText(sb.toString(), left, y, p); y += 70f
        }
        return bm
    }

    private fun shootPage(name: String, layout: StatusLayout, facts: StatusFacts, dark: Boolean, bookmarked: Boolean = false): PageView {
        val page = PageView(ApplicationProvider.getApplicationContext())
        val b = PageView.bands(layout)
        page.bitmap = bookPage(W, H - b.top - b.bottom); page.contentTop = b.top.toFloat()
        page.dark = dark; page.bookmarked = bookmarked; page.progress = 0.35f
        page.setStatus(layout, layout.texts(facts))
        val f = Shots.save(page, name, W, H, if (dark) Color.BLACK else Color.WHITE)
        assertTrue(f.length() > 0)
        // the two bars on their own, for a close look
        val bm = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
        fun crop(suffix: String, y: Int, h: Int) = java.io.File(Shots.dir, "$name-$suffix.png").outputStream().use { Bitmap.createBitmap(bm, 0, y, W, h).compress(Bitmap.CompressFormat.PNG, 100, it) }
        crop("top", 0, b.top + 40); crop("bottom", H - b.bottom - 40, b.bottom + 40)
        return page
    }

    private val facts = StatusFacts(clock = "12:54 PM", battery = "84% charging", title = "The Ninth House on the Hill", chapter = "1", page = 11, pages = 346,
        percent = 3, chapterLeft = "12 min left", bookLeft = "3 h 40 min left")

    /** Everything on, both bars busy: inked and grey items, four sizes, a chapter too long for its place. */
    private fun custom(): StatusLayout = StatusLayout.empty()
        .move(StatusItem.CLOCK, StatusZone.TOP_LEFT).move(StatusItem.BATTERY, StatusZone.TOP_LEFT)
        .move(StatusItem.TITLE, StatusZone.TOP_CENTER).move(StatusItem.CHAPTER, StatusZone.TOP_RIGHT)
        .move(StatusItem.PAGE, StatusZone.BOTTOM_LEFT).move(StatusItem.PERCENT, StatusZone.BOTTOM_LEFT)
        .move(StatusItem.CHAPTER_TIME, StatusZone.BOTTOM_CENTER).move(StatusItem.BOOK_TIME, StatusZone.BOTTOM_RIGHT)
        .setTone(StatusItem.CLOCK, StatusTone.INK).setSize(StatusItem.CLOCK, 36).setSize(StatusItem.BATTERY, 25)
        .setTone(StatusItem.TITLE, StatusTone.INK).setSize(StatusItem.TITLE, 32)
        .setTone(StatusItem.PAGE, StatusTone.INK).setSize(StatusItem.PAGE, 32).setSize(StatusItem.CHAPTER_TIME, 25)

    @Test fun pages() {
        shootPage("status-page-default-light", StatusLayout.default(), facts, dark = false)
        // the lines pinned to their edges: every size on one page, the top ones hung from one height, the bottom ones on one baseline
        val sizes = StatusLayout.empty().move(StatusItem.CLOCK, StatusZone.TOP_LEFT).move(StatusItem.TITLE, StatusZone.TOP_CENTER).move(StatusItem.BATTERY, StatusZone.TOP_RIGHT)
            .move(StatusItem.PAGE, StatusZone.BOTTOM_LEFT).move(StatusItem.PERCENT, StatusZone.BOTTOM_CENTER).move(StatusItem.BOOK_TIME, StatusZone.BOTTOM_RIGHT)
            .setSize(StatusItem.CLOCK, 22).setSize(StatusItem.TITLE, 46).setSize(StatusItem.BATTERY, 32).setSize(StatusItem.PAGE, 22).setSize(StatusItem.PERCENT, 46).setSize(StatusItem.BOOK_TIME, 32)
        shootPage("status-page-sizes-light", sizes, facts.copy(title = "Life of Pi"), dark = false)
        // a line switched off: the book takes its room
        shootPage("status-page-top-off-light", StatusLayout.default().setOn(true, false), facts, dark = false)
        shootPage("status-page-bottom-off-light", StatusLayout.default().setOn(false, false), facts, dark = false)
        val long = facts.copy(chapter = "The Harbour at Low Water, and What the Ferryman Said")
        for (dark in listOf(false, true)) {
            val p = shootPage("status-page-custom-${if (dark) "dark" else "light"}", custom(), long, dark = dark, bookmarked = true)
            assertEquals("the title whole", "THE NINTH HOUSE ON THE HILL", p.statusRuns().single { it.item == StatusItem.TITLE }.text)
        }
        // the old line's own busiest case, migrated: the chapter beside the title, on a bookmarked page
        val chapter = StatusLayout.migrate(showClock = true, showTitle = true, showChapter = true, bottomSlots = listOf("page", "percent", "book"))
        shootPage("status-page-chapter-light", chapter, long.copy(title = "Life of Pi"), dark = false, bookmarked = true)
    }

    // ------------------------------------------------------------------ the settings sheet

    /** The line the sheet pictures show: both bars busy, mixed tones and sizes, two items not shown. */
    private fun mine(): StatusLayout = StatusLayout.empty()
        .move(StatusItem.CLOCK, StatusZone.TOP_LEFT).move(StatusItem.BATTERY, StatusZone.TOP_LEFT)
        .move(StatusItem.TITLE, StatusZone.TOP_CENTER)
        .move(StatusItem.PAGE, StatusZone.BOTTOM_LEFT).move(StatusItem.PERCENT, StatusZone.BOTTOM_CENTER).move(StatusItem.BOOK_TIME, StatusZone.BOTTOM_RIGHT)
        .setTone(StatusItem.CLOCK, StatusTone.INK).setSize(StatusItem.CLOCK, 32).setTone(StatusItem.TITLE, StatusTone.INK)

    private fun open(dark: Boolean, layout: StatusLayout): StatusConfigurator {
        Design.setDark(dark); Design.inkOnly = false   // as a reader shows it (Settings draws its greys in ink)
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val prefs = Prefs(a); prefs.statusLayout = layout; prefs.showProgressLine = true
        return StatusConfigurator(a, prefs, onClose = {}) {}
    }

    private fun save(c: StatusConfigurator, name: String, dark: Boolean) =
        assertTrue(Shots.save(c.sheet, name, W, H, if (dark) Color.BLACK else Color.WHITE).length() > 0)

    private fun place(c: StatusConfigurator, zone: StatusZone): View = all(c.sheet).first { it.tag == zone }
    private fun labelled(c: StatusConfigurator, text: String): View = all(c.sheet).first { (it is android.widget.TextView && it.text.toString() == text) || it.contentDescription == text }

    /**
     * The sheet (rebuilt 2026-11-18): the main page with each line's places, a place's page (its item filled, the others
     * outlined, one shown elsewhere saying where, the shade and size under them), adding a second item, a place of three
     * paged two at a time, and both lines off; light and dark, and at 1.3 times the text size.
     */
    @Test fun theSheet() = shootSheet("")

    @Test fun theSheetAtLargeText() {
        RuntimeEnvironment.setFontScale(1.3f)
        try { shootSheet("-large") } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    private fun shootSheet(suffix: String) {
        for (dark in listOf(false, true)) {
            val theme = (if (dark) "dark" else "light") + suffix
            val c = open(dark, mine())
            save(c, "status-config-$theme", dark)
            place(c, StatusZone.TOP_LEFT).performClick()
            save(c, "status-config-place-$theme", dark)
            labelled(c, "Add another item").performClick()
            save(c, "status-config-add-$theme", dark)
        }
        val light = "light$suffix"
        val empty = open(false, mine())
        place(empty, StatusZone.TOP_RIGHT).performClick()
        save(empty, "status-config-place-empty-$light", false)
        val three = open(false, mine().move(StatusItem.CHAPTER, StatusZone.BOTTOM_LEFT).move(StatusItem.CHAPTER_TIME, StatusZone.BOTTOM_LEFT))
        place(three, StatusZone.BOTTOM_LEFT).performClick()
        save(three, "status-config-place-three-$light", false)
        save(open(false, mine().setOn(true, false).setOn(false, false)), "status-config-both-off-$light", false)
    }
}
