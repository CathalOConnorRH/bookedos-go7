// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** Cross rates across 0, 2 and 3 decimal currencies, the fee, manual rates and staleness. */
class FxMathTest {
    private val snap = RateSnapshot(
        LocalDate.of(2026, 11, 13),
        mapOf("USD" to BigDecimal("1.0850"), "JPY" to BigDecimal("162.40"), "GBP" to BigDecimal("0.85250"),
            "ISK" to BigDecimal("150.10"), "KWD" to BigDecimal("0.3340"), "BHD" to BigDecimal("0.4090")),
        0L,
    )
    private fun bd(s: String) = BigDecimal(s)

    @Test fun minorUnits() {
        assertEquals(0, MinorUnits.of("JPY")); assertEquals(0, MinorUnits.of("ISK")); assertEquals(0, MinorUnits.of("KRW"))
        assertEquals(2, MinorUnits.of("USD")); assertEquals(2, MinorUnits.of("EUR")); assertEquals(2, MinorUnits.of("HUF"))
        assertEquals(3, MinorUnits.of("KWD")); assertEquals(3, MinorUnits.of("BHD"))
    }

    @Test fun twoToZeroDecimals() {
        val r = FxMath.convert(bd("100"), "USD", "JPY", snap)
        // 100 x 162.40 / 1.0850 = 14967.741935...
        assertEquals(bd("14968"), r.gross)
        assertEquals(0, r.gross.scale())
        assertEquals("14967.74193548387096774193548387097", r.unrounded.toPlainString())
    }

    @Test fun zeroToTwoDecimals() {
        val r = FxMath.convert(bd("10000"), "JPY", "USD", snap)
        // 10000 x 1.0850 / 162.40 = 66.810344827...
        assertEquals(bd("66.81"), r.gross)
    }

    @Test fun twoToThreeDecimals() {
        val r = FxMath.convert(bd("250"), "GBP", "KWD", snap)
        // 250 x 0.3340 / 0.85250 = 97.947214076...
        assertEquals(bd("97.947"), r.gross)
        assertEquals(3, r.decimals)
    }

    @Test fun threeToZeroDecimals() {
        val r = FxMath.convert(bd("1.500"), "BHD", "ISK", snap)
        // 1.5 x 150.10 / 0.4090 = 550.488997...
        assertEquals(bd("550"), r.gross)
    }

    @Test fun euroIsTheBase() {
        assertEquals(bd("108.50"), FxMath.convert(bd("100"), "EUR", "USD", snap).gross)
        assertEquals(bd("92.17"), FxMath.convert(bd("100"), "USD", "EUR", snap).gross)
    }

    @Test fun roundedOnceHalfEven() {
        val s = RateSnapshot(snap.date, mapOf("USD" to bd("1"), "GBP" to bd("1")), 0)
        assertEquals(bd("0.12"), FxMath.convert(bd("0.125"), "USD", "GBP", s).gross)   // half to even: down
        assertEquals(bd("0.14"), FxMath.convert(bd("0.135"), "USD", "GBP", s).gross)   // half to even: up
    }

    @Test fun feeIsTakenFromTheResult() {
        val r = FxMath.convert(bd("100"), "EUR", "USD", snap, feePercent = bd("2.5"))
        assertEquals(bd("108.50"), r.gross)
        // 108.50 x 0.975 = 105.7875 -> 105.79
        assertEquals(bd("105.79"), r.net)
        assertEquals(bd("2.71"), r.fee)
    }

    @Test fun feeIsRoundedOnceFromTheUnroundedValue() {
        val s = RateSnapshot(snap.date, mapOf("USD" to bd("1"), "GBP" to bd("1")), 0)
        val r = FxMath.convert(bd("1.0149"), "USD", "GBP", s, feePercent = bd("50"))
        assertEquals(bd("1.01"), r.gross)
        // 1.0149 x 0.5 = 0.50745 -> 0.51; rounding twice (1.01 x 0.5 = 0.505 -> 0.50) would lose a cent
        assertEquals(bd("0.51"), r.net)
    }

    @Test fun feeOutsideZeroToHundredIsRefused() {
        for (f in listOf("-1", "100.01")) {
            val m = try { FxMath.convert(bd("1"), "EUR", "USD", snap, feePercent = bd(f)); "" } catch (e: CalcError) { e.message }
            assertEquals(FxMath.FEE_RANGE, m)
        }
        assertEquals(bd("0.00"), FxMath.convert(bd("1"), "EUR", "USD", snap, feePercent = bd("100")).net)
    }

    @Test fun manualRateBothWays() {
        val m = ManualRate("USD", "KWD", bd("0.3075"), LocalDate.of(2026, 11, 15))
        val there = FxMath.convertManual(bd("1000"), "USD", "KWD", m)
        assertEquals(bd("307.500"), there.gross); assertTrue(there.manual)
        val back = FxMath.convertManual(bd("307.5"), "KWD", "USD", m)
        assertEquals(bd("1000.00"), back.gross)
    }

    @Test fun missingCurrencyIsAnError() {
        val m = try { FxMath.convert(bd("1"), "USD", "XYZ", snap); "" } catch (e: CalcError) { e.message }
        assertEquals("No rate for XYZ", m)
    }

    @Test fun olderAfterSevenDays() {
        val d = LocalDate.of(2026, 11, 13)
        assertFalse(FxMath.isOlder(d, LocalDate.of(2026, 11, 20)))   // 7 days
        assertTrue(FxMath.isOlder(d, LocalDate.of(2026, 11, 21)))    // 8 days
        assertFalse(FxMath.isOlder(d, d))
    }

    @Test fun updateWhenOpened() {
        val day = 24L * 60 * 60 * 1000
        val now = 100 * day
        assertTrue("no rates saved yet", FxMath.shouldUpdateOnOpen(true, true, null, now))
        assertFalse("fresh", FxMath.shouldUpdateOnOpen(true, true, now - day + 1, now))
        assertTrue("older than 24 h", FxMath.shouldUpdateOnOpen(true, true, now - day - 1, now))
        assertFalse("setting off", FxMath.shouldUpdateOnOpen(false, true, null, now))
        assertFalse("not on Wi-Fi", FxMath.shouldUpdateOnOpen(true, false, null, now))
        assertTrue("clock moved back", FxMath.shouldUpdateOnOpen(true, true, now + day, now))
    }
}
