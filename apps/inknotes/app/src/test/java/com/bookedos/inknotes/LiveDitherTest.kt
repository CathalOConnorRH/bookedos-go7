// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.ink.LiveDither
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveDitherTest {
    private val n = LiveDither.N
    /** The highlighter's live darkness, as NoteCanvasView derives it from the 0xA5 grey it replaced. */
    private val highlighter = 1f - 0xA5 / 255f

    @Test fun bayerIsAPermutationWithTheTextbookFirstRow() {
        assertEquals((0 until n * n).toList(), LiveDither.BAYER8.sorted())
        assertArrayEquals(intArrayOf(0, 32, 8, 40, 2, 34, 10, 42), LiveDither.BAYER8.copyOfRange(0, n))
        assertArrayEquals(intArrayOf(63, 31, 55, 23, 61, 29, 53, 21), LiveDither.BAYER8.copyOfRange(n * (n - 1), n * n))
    }

    @Test fun densityMatchesTheDarkness() {
        assertEquals(0, LiveDither.mask(0f).count { it })
        assertEquals(n * n, LiveDither.mask(1f).count { it })
        assertEquals(32, LiveDither.mask(0.5f).count { it })
        assertEquals(23, LiveDither.mask(highlighter).count { it })   // 35% dark, the grey it replaces
        assertEquals(0, LiveDither.mask(-1f).count { it })            // clamped
        assertEquals(n * n, LiveDither.mask(2f).count { it })
    }

    @Test fun darkerAlwaysAddsDotsNeverMovesThem() {
        var prev = LiveDither.mask(0f)
        for (k in 1..n * n) {
            val cur = LiveDither.mask(k / (n * n).toFloat())
            for (i in 0 until n * n) if (prev[i]) assertTrue("cell $i lost at $k", cur[i])
            prev = cur
        }
    }

    @Test fun highlighterDotsAreSpreadEvenly() {
        val m = LiveDither.mask(highlighter)
        for (r in 0 until n) {
            val row = (0 until n).count { m[r * n + it] }
            val col = (0 until n).count { m[it * n + r] }
            assertTrue("row $r has $row", row in 1..4)      // no blank stripe, never more than half
            assertTrue("column $r has $col", col in 1..4)
        }
        // no two dots side by side in a row: a trail of isolated dots, not dashes
        for (r in 0 until n) for (c in 0 until n) if (m[r * n + c]) assertFalse(m[r * n + (c + 1) % n])
    }
}
