// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/** Plan agreement 2 and section 3's precision tests. */
class PrecisionTest {
    private fun ev(s: String, angle: Angle = Angle.DEG) = Evaluator.evaluate(s, EvalContext(angle))
    private fun same(expected: String, n: Num) = assertEquals(expected, 0, n.v.compareTo(BigDecimal(expected)))

    @Test fun pointOnePlusPointTwoIsExactlyPointThree() {
        val n = ev("0.1+0.2")
        assertEquals("0.3", n.v.toPlainString()); assertTrue(n.exact)
        assertEquals("0.3", Display.text(n))
    }

    @Test fun oneThirdTimesThreeIsMarkedApproximate() {
        val third = ev("1÷3")
        assertFalse(third.exact)
        assertEquals("0.3333333333333333333333333333333333", third.v.toPlainString())
        val n = ev("1÷3×3")
        assertFalse(n.exact)
        assertEquals("0.9999999999999999999999999999999999", n.v.toPlainString())
        assertEquals("≈ 1", Display.text(n))
    }

    @Test fun tenToTheMinusTwentyPlusOneKeepsEveryDigit() {
        val n = ev("10^-20+1")
        assertTrue(n.exact)
        assertEquals("1.00000000000000000001", n.v.toPlainString())
        // 21 digits do not fit the result line: shown rounded, and the stored value stays whole
        assertEquals("≈ 1", Display.text(n))
    }

    @Test fun divisionThatTerminatesIsExact() {
        val n = ev("1÷8"); assertTrue(n.exact); assertEquals("0.125", n.v.toPlainString())
        val m = ev("1÷1024"); assertTrue(m.exact); assertEquals("0.0009765625", m.v.toPlainString())
    }

    @Test fun divisionRoundsHalfEvenTo34() {
        assertEquals("0.6666666666666666666666666666666667", ev("2÷3").v.toPlainString())
        assertFalse(ev("2÷3").exact)
    }

    @Test fun factorialFiveHundred() {
        val exact = (1..500).fold(BigInteger.ONE) { a, i -> a * BigInteger.valueOf(i.toLong()) }
        val n = ev("500!")
        // 500! has 1,011 significant digits, past the 1,000-digit exact limit: rounded to 34, marked approximate
        assertFalse(n.exact)
        assertEquals(0, n.v.compareTo(BigDecimal(exact).round(MathContext(34, RoundingMode.HALF_EVEN))))
        assertEquals("≈ 1.22013682599111E+1134", Display.text(n))
    }

    @Test fun factorialWithinTheLimitIsExact() {
        val exact = (1..495).fold(BigInteger.ONE) { a, i -> a * BigInteger.valueOf(i.toLong()) }
        val n = ev("495!")
        assertTrue(n.exact)
        assertEquals(0, n.v.compareTo(BigDecimal(exact)))
        same("1", ev("0!")); same("3628800", ev("10!"))
    }

    @Test fun wholePowersAreExact() {
        val n = ev("2^100")
        assertTrue(n.exact); assertEquals("1267650600228229401496703205376", n.v.toPlainString())
        val m = ev("1.1^10"); assertTrue(m.exact); assertEquals("2.5937424601", m.v.toPlainString())
        val k = ev("2^-3"); assertTrue(k.exact); assertEquals("0.125", k.v.toPlainString())
    }

    @Test fun rootsAreExactWhenTheRootIs() {
        assertTrue(ev("√16").exact); same("4", ev("√16"))
        assertTrue(ev("3ʸ√27").exact); same("3", ev("3ʸ√27"))
        assertTrue(ev("√2.25").exact); same("1.5", ev("√2.25"))
        val r = ev("√2"); assertFalse(r.exact)
        assertEquals("1.414213562373095048801688724209698", r.v.toPlainString())
        same("-2", ev("3ʸ√-8"))
    }

    @Test fun trigAtExactAnglesInDegrees() {
        val cases = mapOf(
            "sin(0)" to "0", "sin(30)" to "0.5", "sin(90)" to "1", "sin(150)" to "0.5", "sin(180)" to "0",
            "sin(210)" to "-0.5", "sin(270)" to "-1", "sin(330)" to "-0.5", "sin(360)" to "0", "sin(-30)" to "-0.5",
            "sin(390)" to "0.5", "cos(0)" to "1", "cos(60)" to "0.5", "cos(90)" to "0", "cos(120)" to "-0.5",
            "cos(180)" to "-1", "cos(270)" to "0", "tan(0)" to "0", "tan(45)" to "1", "tan(135)" to "-1",
            "tan(180)" to "0", "tan(225)" to "1", "tan(-45)" to "-1",
        )
        for ((e, v) in cases) {
            val n = ev(e)
            assertEquals(e, 0, n.v.compareTo(BigDecimal(v)))
            assertTrue("$e exact", n.exact)
        }
    }

    @Test fun tanOfNinetyIsUndefined() {
        for (e in listOf("tan(90)", "tan(270)", "tan(-90)")) {
            val m = try { ev(e); "" } catch (x: CalcError) { x.message }
            assertEquals(e, Errors.UNDEFINED, m)
        }
    }

    @Test fun trigInRadiansThroughPi() {
        same("0", ev("sin(π)", Angle.RAD))
        same("-1", ev("cos(π)", Angle.RAD))
        same("1", ev("sin(π÷2)", Angle.RAD))
        same("0", ev("tan(π)", Angle.RAD))
        assertFalse("pi is approximate, so is the answer", ev("sin(π)", Angle.RAD).exact)
    }

    @Test fun otherAnglesAreTwelveDigitsApproximate() {
        val n = ev("sin(45)")
        assertFalse(n.exact)
        assertEquals("0.707106781187", n.v.toPlainString())
        assertEquals("≈ 0.707106781187", Display.text(n))
        assertEquals("0.841470984808", ev("sin(1)", Angle.RAD).v.toPlainString())
    }

    @Test fun inverseTrigAtExactValues() {
        same("30", ev("asin(0.5)")); assertTrue(ev("asin(0.5)").exact)
        same("90", ev("acos(0)")); same("45", ev("atan(1)")); same("180", ev("acos(-1)"))
        assertEquals("1.57079632679", ev("asin(1)", Angle.RAD).v.round(MathContext(12)).toPlainString())
        val m = try { ev("asin(2)"); "" } catch (x: CalcError) { x.message }
        assertEquals(Errors.TRIG_DOMAIN, m)
    }

    @Test fun logarithms() {
        same("3", ev("log(1000)")); assertTrue(ev("log(1000)").exact)
        same("-2", ev("log(0.01)"))
        same("10", ev("log2(1024)")); same("-2", ev("log2(0.25)")); assertTrue(ev("log2(0.25)").exact)
        same("0", ev("ln(1)"))
        assertEquals("1", ev("ln(e)").v.round(MathContext(12)).stripTrailingZeros().toPlainString())
        assertEquals("2302.58509299", ev("ln(1E1000)").v.toPlainString())
        val m = try { ev("ln(0)"); "" } catch (x: CalcError) { x.message }
        assertEquals(Errors.LOG_DOMAIN, m)
    }

    @Test fun nonWholePowersAreTwelveDigits() {
        val n = ev("2^0.5")
        assertFalse(n.exact)
        assertEquals("1.41421356237", n.v.toPlainString())
        val m = try { ev("(-8)^0.5"); "" } catch (x: CalcError) { x.message }
        assertEquals(Errors.NOT_REAL, m)
    }

    @Test fun constantsAre34Digits() {
        assertEquals("3.141592653589793238462643383279503", ev("π").v.toPlainString())
        assertEquals("2.718281828459045235360287471352662", ev("e").v.toPlainString())
        assertFalse(ev("π").exact)
    }

    @Test fun displayGroupsAndSwitchesToScientific() {
        assertEquals("1,234,567.25", Display.text(ev("1234567.25")))
        assertEquals("1.234.567,25", Display.text(ev("1234567.25"), Separators(',', '.')))
        assertEquals("1E+30", Display.text(ev("10^30")))
        assertEquals("-0.000001", Display.text(ev("-1E-6")))
        assertEquals("1.5E-12", Display.text(ev("1.5E-12")))
    }
}
