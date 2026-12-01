// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.ui.ConvertSheet
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The convert sheet's one-line summary. It said "1 page hold handwriting" on every single-page
 * note, which is every note until someone adds a second page (2026-09-23).
 */
class ConvertSummaryTest {

    @Test fun onePageHolds() =
        assertEquals("1 page holds handwriting · 16 strokes", ConvertSheet.inkSummary(1, 16))

    @Test fun manyPagesHold() =
        assertEquals("3 pages hold handwriting · 240 strokes", ConvertSheet.inkSummary(3, 240))

    @Test fun noPagesStillReadsAsPlural() =
        assertEquals("0 pages hold handwriting · 0 strokes", ConvertSheet.inkSummary(0, 0))
}
