// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** The tape's keeping rules and exports, and the entry line's keys. */
class TapeTest {
    private fun rec(id: Long, pinned: Boolean = false, expr: String = "1+1", label: String = "") =
        TapeRecord(id, id * 60_000, TapeRecord.Kind.CALC, expr, "2", true, label = label, pinned = pinned)

    @Test fun keepsAThousandPruningTheOldestUnpinned() {
        val records = (1L..1003L).map { rec(it, pinned = it == 1L || it == 3L) }
        assertEquals(listOf(2L, 4L, 5L), TapePolicy.pruneIds(records))
        assertEquals(emptyList<Long>(), TapePolicy.pruneIds(records.take(1000)))
    }

    @Test fun pinLimit() {
        assertTrue(TapePolicy.canPin(99)); assertFalse(TapePolicy.canPin(100))
    }

    @Test fun csvQuotesAndGuardsFormulas() {
        val csv = TapeExport.csv(listOf(rec(1, label = "=HYPERLINK(\"x\")"), rec(2, expr = "-2^2", label = "a, b")), ZoneOffset.UTC)
        val lines = csv.split("\r\n")
        assertEquals("time,kind,expression,result,exact,angle,rule,label,pinned,detail", lines[0])
        assertEquals("1970-01-01 00:01,calc,1+1,2,yes,DEG,1,\"'=HYPERLINK(\"\"x\"\")\",no,", lines[1])
        assertEquals("1970-01-01 00:02,calc,'-2^2,2,yes,DEG,1,\"a, b\",no,", lines[2])
    }

    @Test fun textExport() {
        val t = TapeExport.text(listOf(rec(1, pinned = true, label = "lunch")), Separators.US, ZoneOffset.UTC)
        assertEquals("1970-01-01 00:01  1+1 = 2  (lunch)  pinned\n", t)
    }

    @Test fun recordsKeepTheValuesTheyUsed() {
        assertEquals("Ans=12.5;M=3", TapePolicy.vars(Num.of("12.5"), Num.of("3"), "Ans×M"))
        assertEquals("", TapePolicy.vars(Num.of("12.5"), Num.of("3"), "7mod2"))
    }
}

class CalcSessionTest {
    private fun equals(s: CalcSession) {
        val e = s.toEvaluate() ?: return
        try { s.accept(e, Evaluator.evaluate(e, s.context(Budget.NONE))) } catch (x: CalcError) { s.reject(e, x.message!!) }
    }

    @Test fun anOperatorCarriesOnFromTheAnswer() {
        val s = CalcSession()
        "18.5×3".forEach { s.insert(it.toString()) }
        equals(s)
        assertEquals("55.5", s.result!!.v.toPlainString())
        s.insert("+"); s.insert("8.25")
        assertEquals("55.5+8.25", s.expression)
        equals(s)
        assertEquals("63.75", s.result!!.v.toPlainString())
        s.insert("7")
        assertEquals("a digit starts afresh", "7", s.expression)
    }

    @Test fun backspaceTakesWholeNames() {
        val s = CalcSession()
        s.insert("2"); s.insert("×"); s.insert("sin(")
        s.backspace(); assertEquals("2×", s.expression)
        s.insert("Ans"); s.backspace(); assertEquals("2×", s.expression)
        s.backspace(); s.backspace(); assertEquals("", s.expression)
        s.backspace(); assertEquals("", s.expression)
    }

    @Test fun errorsKeepTheInputAndEqualsDoesNotRepeat() {
        val s = CalcSession()
        s.insert("1"); s.insert("÷"); s.insert("0")
        equals(s)
        assertEquals(Errors.DIVIDE_BY_ZERO, s.error)
        assertEquals("1÷0", s.expression)
        assertNull(s.toEvaluate())
    }

    @Test fun anEditWhileWorkingOutDropsTheStaleAnswer() {
        val s = CalcSession()
        s.insert("2")
        val e = s.toEvaluate()!!
        s.insert("3")                 // typed while "2" was being worked out
        s.accept(e, Num.of("2"))
        assertNull(s.result)
        assertEquals("23", s.toEvaluate())
    }

    @Test fun memoryKeys() {
        val s = CalcSession()
        assertFalse(s.memoryAdd(1))
        s.insert("5"); equals(s)
        s.memoryAdd(1); s.memoryAdd(1); s.memoryAdd(-1)
        assertEquals("5", s.memory.v.toPlainString())
        s.memoryClear()
        assertEquals("0", s.memory.v.toPlainString())
    }

    @Test fun theExpressionSurvivesProcessDeath() {
        val s = CalcSession()
        s.insert("5"); equals(s); s.memoryAdd(1)
        s.insert("×"); s.insert("π")
        s.angle = Angle.RAD
        val saved = s.save()
        val t = CalcSession().apply { restore(saved) }
        assertEquals("5×π", t.expression)
        assertEquals("5", t.ans!!.v.toPlainString())
        assertEquals("5", t.memory.v.toPlainString())
        assertEquals(Angle.RAD, t.angle)
    }

    @Test fun longAnswersCarryOnAsAns() {
        val s = CalcSession()
        s.insert("1÷3"); equals(s)
        s.insert("×")
        assertEquals("Ans×", s.expression)
    }
}
