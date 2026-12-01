// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PagingTest {
    @Test fun emptyListIsOnePage() {
        val p = Paging(0, 5)
        assertEquals(1, p.pageCount)
        assertEquals(IntRange.EMPTY, p.range(0))
        assertEquals("1 of 1", p.label(0))
    }

    @Test fun exactAndPartialPages() {
        assertEquals(2, Paging(10, 5).pageCount)
        assertEquals(3, Paging(11, 5).pageCount)
        assertEquals(10 until 11, Paging(11, 5).range(2))
    }

    @Test fun pagesClampAtBothEnds() {
        val p = Paging(11, 5)
        assertEquals(0, p.clamp(-3))
        assertEquals(2, p.clamp(99))
        assertEquals(10 until 11, p.range(Int.MAX_VALUE))
        assertEquals("3 of 3", p.label(7))
    }

    @Test fun pageOfAnItem() {
        val p = Paging(23, 4)
        assertEquals(0, p.pageOf(3))
        assertEquals(1, p.pageOf(4))
        assertEquals(5, p.pageOf(22))
        assertEquals(5, p.pageOf(400))
    }

    @Test fun zeroRowsStillShowOne() {
        // a page shorter than one row (largest font, landscape) still shows one row, never a smaller one
        val p = Paging(3, 0)
        assertEquals(1, p.perPage)
        assertEquals(3, p.pageCount)
    }
}
