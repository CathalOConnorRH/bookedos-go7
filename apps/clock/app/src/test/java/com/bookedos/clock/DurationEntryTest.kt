// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import com.bookedos.clock.model.DurationEntry
import com.bookedos.clock.model.DurationEntry.Field
import org.junit.Assert.assertEquals
import org.junit.Test

class DurationEntryTest {

    private fun DurationEntry.hms() = "${text(Field.HOURS)}:${text(Field.MINUTES)}:${text(Field.SECONDS)}"
    private fun DurationEntry.type(keys: String) = apply {
        for (k in keys) when (k) { '>' -> next(); '<' -> backspace(); else -> digit(k - '0') }
    }

    @Test fun startsFromTheLastLength() {
        assertEquals("00:05:00", DurationEntry(300_000L).hms())
        assertEquals("01:02:03", DurationEntry(3_723_000L).hms())
    }

    @Test fun twoDigitsAFieldThenOn() {
        assertEquals("01:30:00", DurationEntry(0).type("0130").hms())
        assertEquals("01:30:45", DurationEntry(0).type("013045").hms())
    }

    @Test fun minutesTypedInTheMinutes() {
        val e = DurationEntry(300_000L); e.tap(Field.MINUTES)
        e.type("10")
        assertEquals("00:10:00", e.hms()); assertEquals(600_000L, e.ms)
        assertEquals("moved on to the seconds", Field.SECONDS, e.field)
    }

    @Test fun aDigitNoSecondCanFollowMovesOn() {
        val e = DurationEntry(0); e.tap(Field.MINUTES)
        e.type("7")
        assertEquals("00:07:00", e.hms()); assertEquals(Field.SECONDS, e.field)
    }

    @Test fun nextAndDelete() {
        val e = DurationEntry(0).type("1>45")
        assertEquals("01:45:00", e.hms())
        e.type("<")                                    // nothing typed in the seconds yet: back into the minutes, fresh
        assertEquals(Field.MINUTES, e.field)
        e.type("20")
        assertEquals("01:20:00", e.hms())
    }

    @Test fun quickLengthReplacesEverything() {
        val e = DurationEntry(0).type("0130")
        e.set(15 * 60_000L)
        assertEquals("00:15:00", e.hms()); assertEquals(Field.HOURS, e.field)
    }
}
