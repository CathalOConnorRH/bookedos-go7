// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.suggest

/**
 * Which letters are near misses of each other: neighbouring keys of the QWERTY layout (a slip of the finger, cheaper
 * to correct than a letter from across the board), and an accented letter and its plain one.
 */
internal object Proximity {

    // The letter rows, each lower row set half a key to the right of the one above it.
    private val ROWS = arrayOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    // Bit b of near[a]: letters a and b (0 for 'a') touch.
    private val near = IntArray(26)

    init {
        for (r in ROWS.indices) {
            val row = ROWS[r]
            for (i in 0 until row.length - 1) touch(row[i], row[i + 1])
            if (r == 0) continue
            // Letter i of a lower row sits below letters i and i + 1 of the row above.
            val up = ROWS[r - 1]
            for (i in row.indices) {
                touch(row[i], up[i])
                if (i + 1 < up.length) touch(row[i], up[i + 1])
            }
        }
    }

    private fun touch(a: Char, b: Char) {
        near[a - 'a'] = near[a - 'a'] or (1 shl (b - 'a'))
        near[b - 'a'] = near[b - 'a'] or (1 shl (a - 'a'))
    }

    /** True when lowercase letters [a] and [b] are different keys side by side, or one above the other. */
    fun near(a: Char, b: Char): Boolean = a in 'a'..'z' && b in 'a'..'z' && ((near[a - 'a'] shr (b - 'a')) and 1) != 0

    // The word list's accented letters (lowercase), each over its plain letter.
    private const val ACCENTED = "àáâãäåçèéêëìíîïñòóôõöøùúûüýÿ"
    private const val PLAIN = "aaaaaaceeeeiiiinoooooouuuuyy"

    /** The plain letter of a lowercase accented one (é: e), else [c] itself. */
    fun plain(c: Char): Char {
        if (c < 'à') return c
        val i = ACCENTED.indexOf(c)
        return if (i < 0) c else PLAIN[i]
    }
}
