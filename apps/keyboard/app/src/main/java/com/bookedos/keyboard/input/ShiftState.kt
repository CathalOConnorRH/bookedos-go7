// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

enum class ShiftMode { OFF, ONE_SHOT, LOCKED }

/**
 * Shift: a tap makes the next letter a capital (one shot), a second tap within [DOUBLE_TAP_MS] locks it (caps lock),
 * a tap when it is on turns it off. Capitalization at a sentence's start is the same one shot, set by the field
 * ([auto]) rather than the hand, and taken back by the field when the cursor moves somewhere that needs none.
 */
class ShiftState {
    var mode = ShiftMode.OFF
        private set
    /** The one shot came from the field's capitalization, not from a tap. */
    var automatic = false
        private set
    private var lastTapAt = NEVER

    val upper: Boolean get() = mode != ShiftMode.OFF

    /** A tap on Shift at [nowMs]. Returns true when the mode changed. */
    fun tap(nowMs: Long): Boolean {
        val before = mode
        mode = if (nowMs - lastTapAt < DOUBLE_TAP_MS) ShiftMode.LOCKED else when (mode) {
            ShiftMode.OFF -> ShiftMode.ONE_SHOT
            ShiftMode.ONE_SHOT, ShiftMode.LOCKED -> ShiftMode.OFF
        }
        // a double tap is spent: a third tap starts over
        lastTapAt = if (mode == ShiftMode.LOCKED && before != ShiftMode.LOCKED) NEVER else nowMs
        automatic = false
        return mode != before
    }

    /** A character went in: a one shot is used up, and a tap after it is a new one, not the second of a double tap. */
    fun afterChar(): Boolean {
        lastTapAt = NEVER
        if (mode != ShiftMode.ONE_SHOT) return false
        mode = ShiftMode.OFF; automatic = false
        return true
    }

    /** The field says whether the next character should be a capital. Never touches a lock or a shot the hand set. */
    fun auto(capsNeeded: Boolean): Boolean {
        if (mode == ShiftMode.LOCKED) return false
        if (capsNeeded && mode == ShiftMode.OFF) { mode = ShiftMode.ONE_SHOT; automatic = true; return true }
        if (!capsNeeded && mode == ShiftMode.ONE_SHOT && automatic) { mode = ShiftMode.OFF; automatic = false; return true }
        return false
    }

    fun reset() { mode = ShiftMode.OFF; automatic = false; lastTapAt = NEVER }

    companion object {
        const val DOUBLE_TAP_MS = 350L
        private const val NEVER = Long.MIN_VALUE / 2
    }
}
