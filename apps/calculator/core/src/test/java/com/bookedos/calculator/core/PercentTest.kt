// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Plan section 8, R3: every required result, in the order the plan lists them. */
class PercentTest {
    private fun ev(s: String): Num = Evaluator.evaluate(s)
    private fun check(expr: String, expected: String) {
        val n = ev(expr)
        assertEquals(expr, 0, n.v.compareTo(BigDecimal(expected)))
        assertTrue("$expr is exact", n.exact)
    }

    @Test fun addPercent() = check("200+10%", "220")
    @Test fun subtractPercent() = check("200-10%", "180")
    @Test fun multiplyPercent() = check("200×10%", "20")
    @Test fun dividePercent() = check("200÷10%", "2000")
    @Test fun chainedPercent() = check("200+10%+10%", "242")
    @Test fun groupedPercentStillApplies() = check("200+(10%)", "220")
    @Test fun percentInsideAProduct() = check("200+10%×2", "200.2")
    @Test fun percentOfAGroup() = check("(200+10)%", "2.1")
    @Test fun barePercent() = check("10%", "0.1")
    @Test fun doublePercent() = check("50%%", "0.005")

    @Test fun asciiOperatorsGiveTheSameTable() {
        check("200*10%", "20"); check("200/10%", "2000"); check("200−10%", "180")
    }

    @Test fun percentBindsTighterThanPower() {
        assertEquals(0, ev("100^50%").v.compareTo(BigDecimal.TEN))   // 100^(0.5)
    }

    @Test fun nestedGroupsAreIgnoredToo() = check("200+((10%))", "220")

    @Test fun ruleVersionIsStoredWithRecords() {
        assertEquals(1, Percent.RULE_VERSION)
        val r = TapeRecord(1, 0, TapeRecord.Kind.CALC, "200+10%", "220", true)
        assertEquals(Percent.RULE_VERSION, r.ruleVersion)
    }

    @Test fun repeatedEqualsDoesNothing() {
        val s = CalcSession()
        s.insert("200"); s.insert("+"); s.insert("10"); s.insert("%")
        val e = s.toEvaluate()!!
        s.accept(e, Evaluator.evaluate(e, s.context(Budget.NONE)))
        assertEquals("220", s.result!!.v.toPlainString())
        assertNull("a second equals has nothing to evaluate", s.toEvaluate())
        assertEquals("220", s.result!!.v.toPlainString())
    }
}
