// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.bookedos.reader.data.Typography
import com.bookedos.reader.ui.TextPanel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Text panel lays the book out again for a change, and only for a change: a tap on the choice already in force
 * (the font, the weight, a spacing or margin, a theme, the page colour) used to relayout and clean the same page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TextPanelTest {

    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun click(root: View, text: String) {
        var v: View = all(root).first { it is TextView && it.text.toString() == text }
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
    }

    @Test fun aChoiceAlreadyInForceIsNotAChange() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val t = Typography(); var changes = 0; var darks = 0
        val panel = TextPanel(a, { t }, { false }, { darks++ }, onChange = { changes++ }, onUseForAll = {}, onReset = {}, onClose = {})
        click(panel.sheet, "Light"); click(panel.sheet, "Book's own"); click(panel.sheet, "Regular")
        assertEquals("the page colour, font and weight in force", 0 to 0, changes to darks)
        click(panel.sheet, "Sans")
        assertEquals(1, changes); assertEquals("sans-serif", t.font)
        click(panel.sheet, "Sans")
        assertEquals("chosen now: a second tap is nothing", 1, changes)
        click(panel.sheet, "Themes"); click(panel.sheet, "Standard")
        assertEquals("Standard is not in force (the font is Sans): a change", 2, changes)
        click(panel.sheet, "Standard")
        assertEquals("and now it is", 2, changes)
        click(panel.sheet, "Layout"); click(panel.sheet, "Publisher's styles")
        assertEquals("the switch always changes something", 3, changes)
        click(panel.sheet, "Font"); click(panel.sheet, "Dark")
        assertEquals("the other page colour is a change", 1, darks)
    }
}
