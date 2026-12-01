// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import com.bookedos.reader.data.CoverTrim
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Cutting a rendered first page to its cover picture, and leaving alone the pages that are not one. */
class CoverTrimTest {

    private val white = 0xFFFFFFFF.toInt()
    private val ink = 0xFF8A3A20.toInt()

    /** A [w] x [h] white page with [fill] drawn into the box l..r, t..b (exclusive). */
    private fun page(w: Int, h: Int, l: Int, t: Int, r: Int, b: Int, fill: (Int, Int) -> Int = { _, _ -> ink }): IntArray =
        IntArray(w * h) { i -> val x = i % w; val y = i / w; if (x in l until r && y in t until b) fill(x, y) else white }

    @Test fun aPictureInsideThePageMarginsIsCutOut() {
        // the Life of Pi render: 300 x 399, the art at about 38..262 x 33..323
        val px = page(300, 399, 38, 33, 262, 323)
        assertArrayEquals(intArrayOf(38, 33, 262, 323), CoverTrim.picture(px, 300, 399))
    }

    @Test fun aPictureWithSomeWhiteInItIsStillAPicture() {
        // a white title band across the art: still mostly ink inside the box
        val px = page(300, 400, 40, 40, 260, 340) { _, y -> if (y in 60 until 90) white else ink }
        assertArrayEquals(intArrayOf(40, 40, 260, 340), CoverTrim.picture(px, 300, 400))
    }

    @Test fun aSquareOrWidePictureStaysInItsPage() {
        // cut to a square, the 2:3 shelf frame would crop its sides; left in the page, the margins take that crop
        assertNull(CoverTrim.picture(page(300, 399, 38, 34, 262, 258), 300, 399))
        assertNull("a wide photo over a short title", CoverTrim.picture(page(300, 400, 10, 40, 290, 290), 300, 400))
    }

    @Test fun aFullBleedCoverIsLeftAlone() = assertNull(CoverTrim.picture(page(300, 400, 0, 0, 300, 400), 300, 400))

    @Test fun textOnWhiteIsLeftWhole() {
        // a title page: lines of text, mostly white between them
        val px = page(300, 400, 40, 60, 260, 300) { _, y -> if (y % 20 < 4) ink else white }
        assertNull(CoverTrim.picture(px, 300, 400))
    }

    @Test fun aSmallOrnamentIsNotTheCover() = assertNull(CoverTrim.picture(page(300, 400, 130, 180, 170, 220), 300, 400))

    @Test fun aBlankPageHasNothingToCut() = assertNull(CoverTrim.picture(IntArray(300 * 400) { white }, 300, 400))

    @Test fun transparentCountsAsThePage() {
        val px = page(300, 400, 30, 30, 270, 370).also { for (i in it.indices) if (it[i] == white) it[i] = 0 }
        assertArrayEquals(intArrayOf(30, 30, 270, 370), CoverTrim.picture(px, 300, 400))
    }

    @Test fun nearWhiteScanEdgesStillCountAsPage() {
        val nearWhite = 0xFFF2F1EF.toInt()
        val px = page(300, 400, 38, 33, 262, 323).also { for (i in it.indices) if (it[i] == white) it[i] = nearWhite }
        assertArrayEquals(intArrayOf(38, 33, 262, 323), CoverTrim.picture(px, 300, 400))
    }
}
