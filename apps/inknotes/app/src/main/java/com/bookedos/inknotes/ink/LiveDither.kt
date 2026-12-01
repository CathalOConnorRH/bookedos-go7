// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ink

/**
 * The highlighter's live trail as black dots.
 *
 * While the pen moves, the page reaches the glass in the panel's fast two-tone waveform, and that
 * waveform cannot draw grey on white at all: the file on this panel has no drive from white to any
 * grey level, so a grey trail stayed blank until the pen lifted (2026-09-26: "it's blank
 * until I lift"). Black dots on white it can draw. Spread in an 8x8 ordered (Bayer) pattern at the
 * highlighter's own darkness, they read as a grey band while the pen moves, which is how Bigme's
 * notes app previews its highlighter too. The real translucent stroke replaces the dots at the lift.
 *
 * Pure arithmetic, no Android types, so it is tested on the JVM.
 */
object LiveDither {
    /** Tile side in pixels. */
    const val N = 8

    /** The 8x8 Bayer threshold matrix, row-major, a permutation of 0..63. */
    val BAYER8: IntArray = run {
        var m = intArrayOf(0)
        var n = 1
        while (n < N) {   // M(2n) = [[4M, 4M+2], [4M+3, 4M+1]]
            val next = IntArray(4 * n * n)
            for (y in 0 until n) for (x in 0 until n) {
                val v = 4 * m[y * n + x]
                next[y * 2 * n + x] = v
                next[y * 2 * n + x + n] = v + 2
                next[(y + n) * 2 * n + x] = v + 3
                next[(y + n) * 2 * n + x + n] = v + 1
            }
            m = next; n *= 2
        }
        m
    }

    /** Which cells of the tile are black for a darkness from 0 (none) to 1 (all), row-major. */
    fun mask(darkness: Float): BooleanArray {
        val k = Math.round(darkness.coerceIn(0f, 1f) * N * N)
        return BooleanArray(N * N) { BAYER8[it] < k }
    }
}
