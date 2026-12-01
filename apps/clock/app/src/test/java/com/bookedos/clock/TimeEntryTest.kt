// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import com.bookedos.clock.model.TimeEntry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Typing a time on the keypad, as it would be said aloud. */
class TimeEntryTest {

    private fun type(keys: String, start: Pair<Int, Int> = 7 to 0, is24: Boolean = false): TimeEntry {
        val e = TimeEntry(start.first, start.second, is24)
        for (k in keys) when (k) { ':' -> e.colon(); '<' -> e.backspace(); ' ' -> {}; else -> e.digit(k - '0') }
        return e
    }
    private fun TimeEntry.hm() = "$hour:${minuteText()}"

    @Test fun twelveHourTypedAsSaid() {
        assertEquals("6:45", type("645").hm())
        assertEquals("the AM or PM already chosen stays", "18:45", type("645", start = 19 to 0).hm())
        assertEquals("12 AM is midnight", "0:30", type("1230").hm())
        assertEquals("12:30", type("1230", start = 13 to 0).hm())
        assertEquals("10:15", type("1015").hm())
        assertEquals("1 then 3: one o'clock, and the 3 starts the minutes", "1:30", type("130").hm())
        assertEquals("a leading zero", "7:05", type("0705").hm())
        assertEquals("colon to leave the hour at 1", "1:05", type("1:05").hm())
        assertEquals("7:05", type("7:5").hm().let { it })
    }

    @Test fun minutesComeInFromTheRight() {
        val e = type("6")
        assertEquals(TimeEntry.Field.MINUTE, e.field)
        e.digit(4); assertEquals("04", e.minuteText())
        e.digit(5); assertEquals("45", e.minuteText())
        e.digit(3); assertEquals("a third digit starts the minutes again", "03", e.minuteText())
        assertEquals("6 to 9 can only be :06 to :09", "07", type("67").minuteText())
    }

    @Test fun twentyFourHour() {
        assertEquals("6:45", type("0645", is24 = true).hm())
        assertEquals("6:45", type("645", is24 = true).hm())
        assertEquals("23:59", type("2359", is24 = true).hm())
        assertEquals("2 then 5: two o'clock, and 5 starts the minutes", "2:50", type("250", is24 = true).hm())
        assertEquals("06", type("6", is24 = true).hourText())
    }

    @Test fun backspaceAndRetyping() {
        assertEquals("delete the half-typed minutes, back to the hour, retype it", "8:15", type("64<<815").hm())
        val e = type("645")
        e.tapHour(); e.digit(9)
        assertEquals("a tapped field starts fresh", "9:45", e.hm())
        e.tapMinute(); e.digit(0); e.digit(0)
        assertEquals("9:00", e.hm())
    }

    @Test fun amPmIsSeparate() {
        val e = type("830")
        e.setPm(true); assertEquals("20:30", e.hm())
        e.setPm(true); assertEquals("20:30", e.hm())
        e.setPm(false); assertEquals("8:30", e.hm())
        assertEquals("8", e.hourText())
    }
}
