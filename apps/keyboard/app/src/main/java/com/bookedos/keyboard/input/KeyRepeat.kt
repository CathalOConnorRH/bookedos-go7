// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

/**
 * Backspace held down: the first delete at the press, the second after [FIRST_MS], then faster in steps to a floor,
 * so a held key clears a word at a readable pace before it runs. Deletion stays one character at a time throughout:
 * a jump to whole words would take text the hand did not mean to lose.
 */
object KeyRepeat {
    const val FIRST_MS = 450L
    private const val START_MS = 110L
    private const val FLOOR_MS = 45L
    private const val STEP_MS = 6L

    /** The wait before repeat number [n] (1 = the first repeat after the press's own delete). */
    fun delayBefore(n: Int): Long = if (n <= 1) FIRST_MS else maxOf(FLOOR_MS, START_MS - STEP_MS * (n - 2))
}
