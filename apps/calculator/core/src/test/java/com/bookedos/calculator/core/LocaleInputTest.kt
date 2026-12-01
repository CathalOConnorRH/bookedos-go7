// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.util.Locale

/** The locale's decimal separator, and pasted grouping that is ambiguous rejected with an explanation. */
class LocaleInputTest {
    private val en = Separators('.', ',')
    private val de = Separators(',', '.')
    private val fr = Separators(',', ' ')

    private fun rejected(text: String, sep: Separators): String? =
        try { NumberInput.normalizePaste(text, sep); null } catch (e: NumberInput.Rejected) { e.message }

    @Test fun englishGroupingIsRead() {
        assertEquals("1234.5+2", NumberInput.normalizePaste("1,234.5 + 2", en))
        assertEquals("1234567", NumberInput.normalizePaste("1,234,567", en))
        assertEquals("0.5", NumberInput.normalizePaste(".5", en))
    }

    @Test fun germanGroupingIsRead() {
        assertEquals("1234.56", NumberInput.normalizePaste("1.234,56", de))
        assertEquals("1.5×2", NumberInput.normalizePaste("1,5 * 2", de))
    }

    @Test fun frenchNarrowSpaceGrouping() {
        assertEquals("1234.5", NumberInput.normalizePaste("1 234,5", fr))
    }

    @Test fun ambiguousGroupingIsRejectedWithAReason() {
        assertEquals("Unclear number 1,23: use . for decimals", rejected("1,23", en))
        assertEquals("Unclear number 1.234,56: use . for decimals", rejected("1.234,56", en))
        assertEquals("Unclear number 1.5: use , for decimals", rejected("1.5", de))
        assertEquals("Unclear number 1.5: use , for decimals", rejected("1.5", fr))
        assertEquals("Unclear number 1,2,3: use . for decimals", rejected("1,2,3", en))
        assertEquals("Unclear number 1.2.3: more than one .", rejected("1.2.3", en))
        assertEquals("Unclear number 12,3456: use . for decimals", rejected("12,3456", en))
    }

    @Test fun pastedOperatorsBecomeTheKeysSigns() {
        assertEquals("6÷3−1", NumberInput.normalizePaste("6/3-1", en))
        assertEquals(0, Evaluator.evaluate(NumberInput.normalizePaste("1,000 - 1", en)).v.compareTo(BigDecimal(999)))
    }

    @Test fun typedAmountsUseTheLocale() {
        assertEquals(BigDecimal("1.5"), NumberInput.amount("1,5", de))
        assertEquals(BigDecimal("1234.5"), NumberInput.amount("1,234.5", en))
        assertEquals(BigDecimal("-3"), NumberInput.amount("-3", en))
        assertEquals(null, NumberInput.amount("", en))
        val m = try { NumberInput.amount("12abc", en); "" } catch (e: NumberInput.Rejected) { e.message }
        assertEquals("Not a number", m)
    }

    @Test fun separatorsComeFromTheLocale() {
        assertEquals('.', Separators.of(Locale.US).decimal)
        assertEquals(',', Separators.of(Locale.GERMANY).decimal)
        assertEquals('.', Separators.of(Locale.GERMANY).group)
    }

    @Test fun expressionsShowTheLocaleDecimal() {
        assertEquals("1,5+2,25", Display.expression("1.5+2.25", de))
        assertTrue(Display.text(Num.of("0.5"), de) == "0,5")
    }
}
