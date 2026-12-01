// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.ui.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The activity end to end on Robolectric: keys, equals off the UI thread, copy, tabs, sheets, dark theme. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CalculatorActivityTest {
    @Before fun noNetwork() {
        // "Update when opened" off for these tests: nothing here may reach the ECB
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("rates", Context.MODE_PRIVATE).edit().putBoolean("auto", false).commit()
    }

    private fun views(v: View): List<View> = if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else listOf(v)
    private fun byDesc(a: CalculatorActivity, d: String): View =
        views(a.window.decorView).firstOrNull { it.contentDescription == d && it.isShown } ?: throw AssertionError("no view '$d'")
    private fun texts(a: CalculatorActivity) = views(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun settle(until: () -> Boolean) {
        repeat(200) { shadowOf(Looper.getMainLooper()).idle(); if (until()) return; Thread.sleep(10) }
        throw AssertionError("timed out")
    }

    private fun answer(a: CalculatorActivity) = (a.page() as CalcPage).answerText()

    @Test fun twoPlusThreeAndCopy() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        for (d in listOf("Clear", "2", "Plus", "3", "Equals")) byDesc(a, d).performClick()
        settle { answer(a) == "5" }
        assertTrue(texts(a).contains("5"))
        assertFalse("no tape", texts(a).any { it.contains("tape", ignoreCase = true) })
        byDesc(a, "Copy answer").performClick()
        val clip = a.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        assertEquals("5", clip.getItemAt(0).text.toString())
        assertTrue(texts(a).contains("Copied"))
        byDesc(a, "Plus").performClick()
        assertFalse("the note goes at the next key", texts(a).contains("Copied"))
    }

    @Test fun percentRuleOnTheKeys() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        for (d in listOf("Clear", "2", "0", "0", "Plus", "1", "0", "Percent", "Equals")) byDesc(a, d).performClick()
        settle { answer(a) == "220" }
    }

    @Test fun errorsAreWordsAndTheInputStays() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        for (d in listOf("Clear", "1", "Divide", "0", "Equals")) byDesc(a, d).performClick()
        settle { texts(a).contains("Can't divide by 0") }
        assertTrue(texts(a).contains("1÷0"))
    }

    @Test fun tabsAndTheCurrencyEmptyState() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        byDesc(a, "Currency").performClick()
        val t = texts(a)
        assertTrue(t.contains("Currency"))
        assertTrue(t.toString(), t.contains("No rates yet. Tap Update rates."))
        assertTrue(t.contains("Update rates"))
        for (gone in listOf("Manual rate", "Save to tape", "Fee %", "Update when opened")) assertFalse(gone, t.contains(gone))
        assertFalse(t.any { it.contains("ECB") || it.contains("not what a bank") })
        byDesc(a, "Units").performClick()
        assertTrue(texts(a).contains("inch"))
        assertTrue(byDesc(a, "Units").isSelected)
        assertFalse(byDesc(a, "Calculator").isSelected)
    }

    @Test fun sheetsIsolateThePageUnderThem() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        byDesc(a, "Settings").performClick()
        assertTrue(a.host.isOpen)
        val page = a.host.getChildAt(0) as ViewGroup
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, page.importantForAccessibility)
        assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, page.descendantFocusability)
        assertTrue(texts(a).contains("Update rates when opened"))
        assertTrue(a.host.onBack())
        assertFalse(a.host.isOpen)
        assertEquals(ViewGroup.FOCUS_BEFORE_DESCENDANTS, page.descendantFocusability)
    }

    @Test fun expressionSurvivesARecreate() {
        val c = Robolectric.buildActivity(CalculatorActivity::class.java).setup()
        for (d in listOf("Clear", "7", "Times")) byDesc(c.get(), d).performClick()
        c.pause().stop().destroy()
        val b = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        assertTrue(texts(b).contains("7×"))
    }

    @Test @Config(sdk = [35], qualifiers = "night") fun darkThemeFollowsTheSystem() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        assertTrue(Palette.dark)
        assertEquals(0xFF000000.toInt(), Palette.PAPER)
        assertNotNull(a)
    }

    @Test fun lightThemeByDefault() {
        Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        assertFalse(Palette.dark)
        assertEquals(0xFF0A0A09.toInt(), Palette.INK)
    }


    @Test fun currencyEitherAmountDrivesTheOther() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("rates", Context.MODE_PRIVATE).edit().clear().putBoolean("auto", false).commit()
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        a.rates.saveForTest(com.bookedos.calculator.core.RateSnapshot(java.time.LocalDate.now(), mapOf("USD" to java.math.BigDecimal("1.0850"), "GBP" to java.math.BigDecimal("0.8400")), System.currentTimeMillis()))
        byDesc(a, "Currency").performClick()
        val fields = views(a.window.decorView).filterIsInstance<android.widget.EditText>().filter { it.isShown }
        fields[0].setText("108.50")
        assertEquals("100.00", fields[1].text.toString())
        fields[1].setText("50")
        assertEquals("54.25", fields[0].text.toString())
        byDesc(a, "Swap currencies").performClick()
        assertEquals("50", fields[0].text.toString()); assertEquals("54.25", fields[1].text.toString())
        assertTrue(texts(a).any { it.endsWith("· European Central Bank") })
        assertTrue(texts(a).contains("1 Euro equals"))
    }

    @Test fun unitsSearchAndBothWays() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        byDesc(a, "Units").performClick()
        byDesc(a, "Top unit inch, change").performClick()
        val search = views(a.window.decorView).filterIsInstance<android.widget.EditText>().first { it.contentDescription == "Search units" && it.isShown }
        search.setText("fahr")
        shadowOf(Looper.getMainLooper()).idle()
        val row = views(a.window.decorView).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "degree Fahrenheit" }
        generateSequence(row as View) { it.parent as? View }.first { it.isClickable }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(a).toString(), texts(a).contains("Temperature"))
        // the pad types into From; To follows
        byDesc(a, "Clear").performClick()
        for (d in listOf("2", "1", "2")) byDesc(a, d).performClick()
        assertTrue(texts(a).toString(), texts(a).contains("212") && texts(a).contains("100"))
        // Swap: the same quantity the other way round, typed into From
        byDesc(a, "Swap units").performClick()
        assertTrue(texts(a).toString(), texts(a).contains("Top unit degree Celsius, change") || texts(a).contains("100"))
        byDesc(a, "Clear").performClick(); byDesc(a, "0").performClick()
        assertTrue(texts(a).toString(), texts(a).contains("32"))
        byDesc(a, "Change sign").performClick(); byDesc(a, "Clear").performClick()
        for (d in listOf("4", "0")) byDesc(a, d).performClick(); byDesc(a, "Change sign").performClick()
        assertTrue(texts(a).toString(), texts(a).contains("-40"))
    }

    @Test fun currencyPickerSearches() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("rates", Context.MODE_PRIVATE).edit().clear().putBoolean("auto", false).commit()
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        byDesc(a, "Currency").performClick()
        byDesc(a, "To currency EUR, change").performClick()
        val search = views(a.window.decorView).filterIsInstance<android.widget.EditText>().first { it.contentDescription == "Search currencies" && it.isShown }
        search.setText("yen")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(a).toString(), texts(a).contains("Japanese Yen"))
        search.setText("gbp")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(a).toString(), texts(a).any { it.startsWith("British Pound") })
    }

    @Test fun unitPlurals() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        val u = UnitsPage(a)
        val two = java.math.BigDecimal(2)
        mapOf("millimeter" to "millimeters", "foot" to "feet", "square inch" to "square inches", "degree Fahrenheit" to "degrees Fahrenheit",
            "mile per hour" to "miles per hour", "inch of mercury" to "inches of mercury", "US ton (short)" to "US tons (short)",
            "kelvin" to "kelvin", "miles per US gallon" to "miles per US gallon", "year (365 days)" to "years (365 days)",
            "food Calorie (kcal)" to "food Calories (kcal)").forEach { (one, many) -> assertEquals(many, u.plural(one, two)) }
        assertEquals("inch", u.plural("inch", java.math.BigDecimal.ONE))
    }

    @Test fun unitTypeSearches() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        byDesc(a, "Units").performClick()
        val kind = views(a.window.decorView).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "Length" }
        generateSequence(kind as View) { it.parent as? View }.first { it.isClickable }.performClick()
        assertTrue(texts(a).contains("Unit Type"))
        val search = views(a.window.decorView).filterIsInstance<android.widget.EditText>().first { it.contentDescription == "Search unit types" && it.isShown }
        search.setText("cup")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(a).toString(), texts(a).contains("Cooking"))
        assertFalse(texts(a).contains("Speed"))
    }

    @Test fun holdingDeleteClearsAll() {
        val a = Robolectric.buildActivity(CalculatorActivity::class.java).setup().get()
        for (d in listOf("Clear", "1", "2", "Plus", "3")) byDesc(a, d).performClick()
        byDesc(a, "Backspace").performLongClick()
        assertTrue(texts(a).toString(), texts(a).contains("0"))
        assertFalse(texts(a).contains("12+3"))
        byDesc(a, "Units").performClick()
        for (d in listOf("4", "5")) byDesc(a, d).performClick()
        byDesc(a, "Backspace").performLongClick()
        assertFalse(texts(a).toString(), texts(a).contains("45"))
    }
}
