// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.model

/**
 * Typing a time on the keyboard's number pad, the way it is said: 6 4 5 is 6:45, 1 2 3 0 is 12:30, and ":" (the
 * keyboard's Next) moves on to the minutes, so 7 Next 5 is 7:05.
 *
 * The hour is typed first. It moves on to the minutes by itself as soon as no further digit could belong to
 * it (on a 12 hour clock a 6 can only be 6, a 1 might be the start of 10, 11 or 12), or when ":" is pressed.
 * The minutes come in from the right as they are typed, so 4 reads :04 and 4 5 reads :45. A field that is
 * tapped, or reached, starts fresh: its first digit replaces what was there. AM and PM are kept apart from
 * the digits and never change while typing.
 */
class TimeEntry(hour: Int, minute: Int, private val is24: Boolean) {

    enum class Field { HOUR, MINUTE }

    var hour: Int = hour; private set
    var minute: Int = minute; private set
    var field: Field = Field.HOUR; private set
    /** The digits typed into the current field since it was reached. */
    private var buf = ""

    val pm: Boolean get() = hour >= 12

    fun tapHour() { field = Field.HOUR; buf = "" }
    fun tapMinute() { field = Field.MINUTE; buf = "" }

    fun setPm(on: Boolean) {
        if (on && hour < 12) hour += 12
        if (!on && hour >= 12) hour -= 12
    }

    /** ":" : whatever is typed is the hour, on to the minutes. */
    fun colon() { if (field == Field.HOUR) tapMinute() }

    fun digit(d: Int) {
        require(d in 0..9)
        if (field == Field.HOUR) hourDigit(d) else minuteDigit(d)
    }

    fun backspace() {
        if (buf.isNotEmpty()) {
            buf = buf.dropLast(1)
            if (field == Field.MINUTE) minute = buf.toIntOrNull() ?: 0
            else buf.toIntOrNull()?.let { setHourTyped(it) }
        } else if (field == Field.MINUTE) tapHour()
    }

    private fun hourDigit(d: Int) {
        val typed = buf + d
        val n = typed.toInt()
        if (is24) {
            when {
                buf.isEmpty() && d <= 2 -> { buf = typed; setHourTyped(n) }          // 0, 1 or 2: a second digit may follow
                buf.isEmpty() -> { setHourTyped(n); tapMinute() }                     // 3 to 9: the hour is done
                n <= 23 -> { setHourTyped(n); tapMinute() }
                else -> { tapMinute(); minuteDigit(d) }                               // 2 then 5: 2 o'clock, and 5 starts the minutes
            }
        } else {
            when {
                buf.isEmpty() && d == 0 -> buf = "0"                                  // a leading zero, as in 0 7
                buf.isEmpty() && d == 1 -> { buf = "1"; setHourTyped(1) }             // 1, or the start of 10, 11 or 12
                buf.isEmpty() -> { setHourTyped(d); tapMinute() }
                buf == "0" && d == 0 -> {}
                buf == "0" -> { setHourTyped(d); tapMinute() }
                n in 10..12 -> { setHourTyped(n); tapMinute() }
                else -> { tapMinute(); minuteDigit(d) }                               // 1 then 3: 1 o'clock, and 3 starts the minutes
            }
        }
    }

    private fun minuteDigit(d: Int) {
        if (buf.isEmpty()) {
            minute = d
            buf = if (d <= 5) d.toString() else ""                                     // 6 to 9 can only be :06 to :09
        } else {
            minute = (buf + d).toInt().coerceAtMost(59)
            buf = ""
        }
    }

    /** The typed hour on the dial in use, keeping AM or PM on a 12 hour clock. */
    private fun setHourTyped(n: Int) {
        hour = if (is24) n.coerceIn(0, 23) else (n % 12) + if (pm) 12 else 0
    }

    /** What the hour box shows: "6", "12", or on a 24 hour clock "06". */
    fun hourText(): String = if (is24) String.format("%02d", hour) else (if (hour % 12 == 0) 12 else hour % 12).toString()
    fun minuteText(): String = String.format("%02d", minute)
}
