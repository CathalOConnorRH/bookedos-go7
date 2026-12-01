// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.model

/**
 * Typing a timer's length on the keyboard's number pad, in three fields: hours, minutes, seconds.
 *
 * Each field takes two digits and then moves on to the next (the keyboard's Next does the same), so 0 1 3 0 typed
 * from the hours is 1 h 30 min, and 1 0 typed in the minutes is 10 min. A minutes or seconds field moves on after one
 * digit when no second could follow (7 can only be :07). A field that is tapped, or reached, starts fresh: its first
 * digit replaces what was there. Delete clears the digits typed into a field, then backs up into the one before it.
 */
class DurationEntry(ms: Long) {

    enum class Field { HOURS, MINUTES, SECONDS }

    var hours = 0; private set
    var minutes = 0; private set
    var seconds = 0; private set
    var field = Field.HOURS; private set
    private var buf = ""

    init { set(ms) }

    val ms: Long get() = ((hours * 60L + minutes) * 60L + seconds) * 1000L

    /** A quick length, or the last one used: all three fields at once, typing starting over from the hours. */
    fun set(ms: Long) {
        val total = (ms / 1000L).coerceIn(0L, 99L * 3600 + 59 * 60 + 59)
        hours = (total / 3600).toInt(); minutes = ((total % 3600) / 60).toInt(); seconds = (total % 60).toInt()
        field = Field.HOURS; buf = ""
    }

    fun tap(f: Field) { field = f; buf = "" }

    /** On to the next field (the keyboard's Next). The seconds stay the seconds. */
    fun next() { if (field != Field.SECONDS) field = Field.entries[field.ordinal + 1]; buf = "" }

    fun digit(d: Int) {
        require(d in 0..9)
        if (buf.isEmpty()) {
            put(d)
            if (field == Field.HOURS || d <= 5) buf = d.toString() else next()
        } else {
            put((buf + d).toInt())
            next()
        }
    }

    fun backspace() {
        if (buf.isNotEmpty()) { buf = buf.dropLast(1); put(buf.toIntOrNull() ?: 0) }
        else if (field != Field.HOURS) { field = Field.entries[field.ordinal - 1]; buf = "" }
    }

    private fun put(v: Int) = when (field) {
        Field.HOURS -> hours = v.coerceIn(0, 99)
        Field.MINUTES -> minutes = v.coerceIn(0, 59)
        Field.SECONDS -> seconds = v.coerceIn(0, 59)
    }

    fun text(f: Field): String = String.format("%02d", when (f) { Field.HOURS -> hours; Field.MINUTES -> minutes; Field.SECONDS -> seconds })
}
