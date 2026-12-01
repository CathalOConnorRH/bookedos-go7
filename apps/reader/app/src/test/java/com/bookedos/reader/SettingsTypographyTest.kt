// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.Typography
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PanelClean
import com.bookedos.reader.ui.SettingsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * The Reading section names the default typography plainly ("11 pt", "Serif") and its pickers show it: a size picker
 * whose rows are drawn at their sizes, a font picker whose rows are drawn in their fonts (2026-09-26 and
 * 2026-09-27). Every section sits in an outlined box under its label.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsTypographyTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }

    @Before fun setUp() { PanelClean.reset(); Prefs(ctx).typography = Typography() }
    @After fun tearDown() { Prefs(ctx).typography = Typography(); Prefs(ctx).darkMode = false; Design.setDark(false) }

    private fun settings() = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
    private fun row(a: SettingsActivity, title: String): View { var v: View = all(a.window.decorView).first { it is TextView && it.text.toString() == title }; while (!v.hasOnClickListeners()) v = v.parent as View; return v }
    /** the value on a row's right: the last text the row holds that is not its sample line (title, then hint, then value) */
    private fun valueOf(a: SettingsActivity, title: String): TextView { val r = row(a, title) as LinearLayout; return all(r).filterIsInstance<TextView>().last() }
    private fun sampleOrNull(a: SettingsActivity) = all(a.window.decorView).firstOrNull { it.tag == "typography-sample" }
    private val pxPerPt get() = ctx.resources.displayMetrics.densityDpi / 72f

    @Test fun theRowsSayTheSizeAndTheFontPlainly() {
        val a = settings()
        assertTrue("no sample line on the rows since 2026-09-27", sampleOrNull(a) == null)
        assertEquals("11 pt", valueOf(a, "Default text size").text.toString())
        val font = valueOf(a, "Default font")
        assertEquals("Book's own", font.text.toString())
        assertEquals("the value in the app's own face, not the reading font", Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL), font.typeface)
        Prefs(ctx).typography = Typography(fontSize = 24f, font = "Merriweather")
        val b = settings()
        assertEquals("24 pt", valueOf(b, "Default text size").text.toString())
        assertEquals("Merriweather", valueOf(b, "Default font").text.toString())
    }

    /**
     * "Tap to turn pages" is a switch, on by default, with nothing to adjust and no explainer under it (the owner,
     * 2026-09-27). A tap on the row flips it and the screen is built again with the switch showing the change.
     */
    @Test fun tapToTurnPagesIsASwitchOnByDefault() {
        Prefs(ctx).tapTurnsPages = true
        try {
            val a = settings()
            assertTrue("no Tap zones row any more", all(a.window.decorView).none { it is TextView && it.text.toString() == "Tap zones" })
            val r = row(a, "Tap to turn pages") as LinearLayout
            val words = all(r).filterIsInstance<TextView>().map { it.text.toString() }
            assertEquals("the words alone, no explainer under them", listOf("Tap to turn pages"), words)
            assertTrue("a switch, not a chevron", all(r).none { it is android.widget.ImageView })
            assertTrue("the switch itself", all(r).any { it is android.widget.FrameLayout && it.layoutParams.width == Design.dp(ctx, 48f) })
            r.performClick()
            assertTrue("off after the tap", !Prefs(ctx).tapTurnsPages)
            val b = settings()
            (row(b, "Tap to turn pages") as LinearLayout).performClick()
            assertTrue("and on again", Prefs(ctx).tapTurnsPages)
        } finally { Prefs(ctx).tapTurnsPages = true }
    }

    /** Every section of the settings screen sits in its own outlined box under its label. */
    @Test fun eachSectionIsABoxUnderItsLabel() {
        val a = settings()
        fun body() = all(a.window.decorView).filterIsInstance<ScrollView>().first().getChildAt(0) as LinearLayout
        // a section's name is a row to tap (2026-10-20: the sections open collapsed); its box follows, shown once it is open
        fun heads() = (0 until body().childCount).map { body().getChildAt(it) }.filter { it is LinearLayout && it.childCount == 2 && (it.getChildAt(0) as? TextView)?.let { l -> l.text.isNotEmpty() && l.text.toString() == l.text.toString().uppercase() } == true }
        assertTrue("several sections: ${heads().size}", heads().size >= 6)
        heads().forEach { h -> val next = body().getChildAt(body().indexOfChild(h) + 1); assertTrue("closed at first: ${((h as LinearLayout).getChildAt(0) as TextView).text}", next.visibility == View.GONE) }
        heads().map { ((it as LinearLayout).getChildAt(0) as TextView).text.toString() }.forEach { a.openSection(it.lowercase().replaceFirstChar { c -> c.uppercase() }) }
        (0 until body().childCount).map { body().getChildAt(it) }.filter { it is LinearLayout && it.childCount == 2 && it.getChildAt(0) is TextView }.forEach { h ->
            val l = (h as LinearLayout).getChildAt(0) as TextView
            val next = body().getChildAt(body().indexOfChild(h) + 1)
            assertTrue("a box follows the label ${l.text}", next is LinearLayout && next.background is android.graphics.drawable.GradientDrawable && next.childCount > 0)
            assertTrue("open after its tap: ${l.text}", next.visibility == View.VISIBLE)
            val last = (next as LinearLayout).getChildAt(next.childCount - 1)
            assertTrue("no rule at the bottom of the box ${l.text}", last is LinearLayout)
        }
    }

    @Test fun thePickerDrawsEachSizeAtItsSizeAndAChoiceRedrawsTheSample() {
        val a = settings()
        row(a, "Default text size").performClick()
        val d = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        val list = all(d.window!!.decorView).filterIsInstance<ListView>().first()
        list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)); list.layout(0, 0, 1000, 1600)
        val rows = (0 until list.adapter.count).map { list.adapter.getView(it, null, list) as TextView }
        assertEquals(Typography.SIZES.size, rows.size)
        rows.forEachIndexed { i, r ->
            assertEquals("${Typography.SIZES[i].toInt()} pt", r.text.toString())
            val sp = r.text as android.text.Spanned
            val size = sp.getSpans(0, sp.length, android.text.style.AbsoluteSizeSpan::class.java).single()
            assertEquals("row $i drawn at its own size", (Typography.SIZES[i] * pxPerPt).toInt(), size.size)
            val face = sp.getSpans(0, sp.length, android.text.style.TypefaceSpan::class.java).single()
            assertEquals(Typeface.create(Typeface.SERIF, Typeface.NORMAL), face.typeface)
            assertTrue("the dialog's own single-choice row", r is android.widget.CheckedTextView)
        }
        assertEquals("the current size is the one marked", Typography.SIZES.indexOfFirst { it == 11f }, list.checkedItemPosition)
        assertTrue(Shots.save(d.window!!.decorView, "typography-size-picker", 1100, 1500).length() > 0)
        // pick 18 pt: the preference and the row follow
        val pick = Typography.SIZES.indexOfFirst { it == 18f }
        list.performItemClick(rows[pick], pick, list.adapter.getItemId(pick))
        assertEquals(18f, Prefs(ctx).typography.fontSize, 0f)
        assertEquals("18 pt", valueOf(a, "Default text size").text.toString())
    }

    /** The font picker: every row in its own face, the bundled ones in theirs; the sample follows a bundled choice. */
    @Test fun theFontPickerDrawsEachFontInItselfAndTheSampleFollows() {
        val a = settings()
        row(a, "Default font").performClick()
        val d = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        val list = all(d.window!!.decorView).filterIsInstance<ListView>().first()
        list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)); list.layout(0, 0, 1000, 1600)
        val rows = (0 until list.adapter.count).map { list.adapter.getView(it, null, list) as TextView }
        assertEquals(Typography.FONTS.size, rows.size)
        rows.forEachIndexed { i, r ->
            val (css, name) = Typography.FONTS[i]
            assertTrue("row $i starts with the name", r.text.toString().startsWith(name))
            val sp = r.text as android.text.Spanned
            val face = sp.getSpans(0, name.length, android.text.style.TypefaceSpan::class.java).single()
            assertEquals("row $i in its own face", Design.readingFace(ctx, css, false), face.typeface)
            assertTrue("a hint under $name", r.text.toString().contains(Typography.hint(css)))
        }
        assertTrue(Shots.save(d.window!!.decorView, "typography-font-picker", 1100, 1500).length() > 0)
        val pick = Typography.FONTS.indexOfFirst { it.first == "Literata" }
        list.performItemClick(rows[pick], pick, list.adapter.getItemId(pick))
        assertEquals("Literata", Prefs(ctx).typography.font)
        assertEquals("Literata", valueOf(a, "Default font").text.toString())
    }

    @Test fun picturesOfTheReadingSection() {
        for (dark in listOf(false, true)) {
            Prefs(ctx).darkMode = dark
            Prefs(ctx).typography = Typography(fontSize = 14f, font = "serif")
            val a = settings()
            val body = all(a.window.decorView).filterIsInstance<ScrollView>().first().getChildAt(0) as LinearLayout
            assertTrue(Shots.save(body, "typography-rows-${if (dark) "dark" else "light"}", 1264, 0, if (dark) Color.BLACK else Color.WHITE).length() > 0)
            Prefs(ctx).darkMode = false
        }
    }
}
