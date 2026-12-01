// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Precedence, the grammar's limits, and errors in words. */
class ParserTest {
    private fun ev(s: String, ctx: EvalContext = EvalContext()) = Evaluator.evaluate(s, ctx)
    private fun same(expected: String, expr: String) = assertEquals(expr, 0, ev(expr).v.compareTo(BigDecimal(expected)))
    private fun err(expr: String, ctx: EvalContext = EvalContext()): String? = try { ev(expr, ctx); null } catch (e: CalcError) { e.message }

    @Test fun unaryMinusIsLooserThanPower() = same("-4", "-2^2")
    @Test fun powerIsRightAssociative() = same("512", "2^3^2")
    @Test fun negativeExponent() = same("0.25", "2^-2")
    @Test fun productsBeforeSums() { same("14", "2+3×4"); same("20", "(2+3)×4"); same("1", "8÷4÷2"); same("2", "8-4-2") }
    @Test fun signsInsideProducts() { same("-6", "2×-3"); same("6", "-2×-3"); same("5", "--5"); same("3", "+3") }
    @Test fun impliedMultiplication() { same("8", "2(3+1)"); same("4", "2√4"); same("6", "(2)(3)"); same("1", "2sin(30)") }
    @Test fun indexedRoot() { same("2", "3ʸ√8"); same("2", "-(3ʸ√-8)") }
    @Test fun postfixBindsTightest() { same("-9", "-3²"); same("0.25", "4⁻¹"); same("120", "5!"); same("720", "3!!") }
    @Test fun squareRootOfAPower() = same("2", "√2^2")
    @Test fun modulo() { same("2", "8mod3"); same("2", "-7mod3"); same("-2", "7mod-3"); same("0.5", "5.5mod1") }
    @Test fun absoluteValue() = same("3.5", "abs(-3.5)")
    @Test fun scientificEntry() { same("1500", "1.5E3"); same("0.0015", "1.5E-3"); same("0.0015", "1.5E−3"); same("3000", "3E+3") }
    @Test fun spacesAreIgnored() = same("7", " 3 + 4 ")

    @Test fun answerAndMemory() {
        val ctx = EvalContext(ans = Num.of("12.5"), memory = Num.of("2"))
        assertEquals(0, ev("Ans×M", ctx).v.compareTo(BigDecimal(25)))
        assertEquals(Evaluator.NO_ANSWER, err("Ans+1"))
        assertEquals(0, ev("M+1").v.compareTo(BigDecimal.ONE))     // memory starts at 0
    }

    @Test fun errorsInWords() {
        assertEquals(Errors.DIVIDE_BY_ZERO, err("1÷0"))
        assertEquals(Errors.DIVIDE_BY_ZERO, err("5mod0"))
        assertEquals(Errors.DIVIDE_BY_ZERO, err("0⁻¹"))
        assertEquals(Errors.NOT_REAL, err("√-4"))
        assertEquals(ExpressionParser.MISSING_CLOSE, err("(1+2"))
        assertEquals(ExpressionParser.EXTRA_CLOSE, err("1+2)"))
        assertEquals(ExpressionParser.MISSING_NUMBER, err("2+"))
        assertEquals(ExpressionParser.MISSING_NUMBER, err("()"))
        assertEquals(ExpressionParser.MISSING_NUMBER, err("×2"))
        assertEquals(ExpressionParser.MISSING_OPERATOR, err("(2)3"))
        assertEquals(ExpressionParser.EMPTY, err("   "))
        assertEquals("Unknown: foo", err("foo(2)"))
        assertEquals("sin needs (", err("sin30"))
        assertEquals(ExpressionParser.MISSING_NUMBER, err("1..2"))
        assertEquals(ExpressionParser.BAD_EXPONENT, err("1E"))
        assertEquals(Errors.ROOT_ZERO, err("0ʸ√8"))
        // no em dash in any message
        for (m in listOf(Errors.DIVIDE_BY_ZERO, Errors.TRIG_DOMAIN, Errors.FACTORIAL, ExpressionParser.TOO_LONG, ExpressionParser.TOO_DEEP))
            assertTrue(m, !m.contains('\u2014') && !m.contains('\u2013'))
    }
}

/** The bounds: 512 tokens, 32 levels, factorial 0 to 500, magnitudes, the time budget and Cancel. */
class LimitsTest {
    private fun err(expr: String, ctx: EvalContext = EvalContext()): String? = try { Evaluator.evaluate(expr, ctx); null } catch (e: CalcError) { e.message }

    @Test fun fiveHundredTwelveTokensAndNoMore() {
        val t511 = (List(256) { "1" }).joinToString("+")        // 256 numbers and 255 signs
        assertEquals(null, err(t511 + "²"))                      // 512 tokens
        assertEquals(ExpressionParser.TOO_LONG, err(t511 + "²²")) // 513
    }

    @Test fun thirtyTwoLevelsAndNoMore() {
        assertEquals(null, err("(".repeat(32) + "1" + ")".repeat(32)))
        assertEquals(ExpressionParser.TOO_DEEP, err("(".repeat(33) + "1" + ")".repeat(33)))
        assertEquals(ExpressionParser.TOO_DEEP, err("sin(".repeat(33) + "1" + ")".repeat(33)))
    }

    @Test fun factorialRange() {
        assertEquals(null, err("0!")); assertEquals(null, err("500!"))
        assertEquals(Errors.FACTORIAL, err("501!"))
        assertEquals(Errors.FACTORIAL, err("(-1)!"))
        assertEquals(Errors.FACTORIAL, err("2.5!"))
    }

    @Test fun magnitudes() {
        assertEquals(null, err("10^9999"))
        assertEquals(Errors.TOO_LARGE, err("10^10000"))
        assertEquals(Errors.TOO_SMALL, err("10^-10000"))
        assertEquals(Errors.TOO_LARGE, err("9^9^9"))
        assertEquals(Errors.TOO_LARGE, err("1E99999"))
        assertEquals(Errors.TOO_LARGE, err("2^1E9"))
        assertEquals(null, err("1^1E12"))
    }

    @Test fun longNumbersAreRefused() {
        assertEquals(ExpressionParser.NUMBER_TOO_LONG, err("1".repeat(1001)))
    }

    @Test fun cancelStopsAnEvaluation() {
        val b = Budget(); b.cancel()
        assertEquals(Errors.CANCELLED, err("2+2", EvalContext(budget = b)))
    }

    @Test fun anExpiredBudgetStops() {
        val b = Budget(System.nanoTime() - 1)
        assertEquals(Errors.TIMEOUT, err("400!", EvalContext(budget = b)))
    }

    @Test fun deepUnaryChainsStayWithinTheStack() {
        assertEquals(null, err("-".repeat(500) + "1"))
    }
}
