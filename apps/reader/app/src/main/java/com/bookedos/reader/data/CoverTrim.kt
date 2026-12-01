// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.data

/**
 * Where the cover picture is in a rendered first page.
 *
 * A book's cover is its first page, rendered. For a reflowable book (EPUB and the rest) that page is laid out like any
 * reading page, with its margins, so the picture sat inside a white border, the bottom fifth of it blank: on the
 * shelf a book looked like a white card with a picture on it (2026-09-23, "not the shape of a standard book").
 * This finds the picture so the cover can be cut to it.
 *
 * Only a picture is cut out, and only one about the shape of a book. A first page that is mostly white inside its
 * printed area (a title page of plain text) is left whole, since cutting to its words would show them enlarged and
 * cropped; so is one that already fills the page, or one whose printed part is a small ornament. A square or wide
 * picture is left in its page too: the shelf shows covers filling a 2:3 frame, and cut to the picture its sides would
 * be cropped, where the page's margins took that crop before.
 */
object CoverTrim {

    /** Below this, a channel counts as ink: page white renders at 255, and scans and JPEG edges drift a little under it. */
    private const val PAPER = 236
    /** The share of the printed box that must be ink for it to be a picture rather than text on white. */
    private const val PICTURE_FILL = 0.6
    /** A picture at least this share of the page each way; anything smaller is an ornament, not the cover. */
    private const val MIN_SHARE = 0.25
    /** Width over height a cut picture may have: book covers run about 0.62 to 0.78. */
    private const val MIN_ASPECT = 0.55
    private const val MAX_ASPECT = 0.82

    private fun paper(c: Int): Boolean =
        (c ushr 24) < 16 ||      // transparent: the page behind it
            ((c ushr 16) and 0xFF) >= PAPER && ((c ushr 8) and 0xFF) >= PAPER && (c and 0xFF) >= PAPER

    /**
     * The picture's box in [px] (row-major ARGB, [w] x [h]) as left, top, right, bottom, right and bottom exclusive, or
     * null when there is nothing to cut: no picture, a page it already fills, text on white, or an ornament.
     */
    fun picture(px: IntArray, w: Int, h: Int): IntArray? {
        if (w <= 0 || h <= 0 || px.size < w * h) return null
        var l = w; var t = h; var r = -1; var b = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) if (!paper(px[row + x])) {
                if (x < l) l = x; if (x > r) r = x
                if (y < t) t = y; if (y > b) b = y
            }
        }
        if (r < 0) return null
        val bw = r - l + 1; val bh = b - t + 1
        if (bw >= w - 2 && bh >= h - 2) return null
        if (bw < w * MIN_SHARE || bh < h * MIN_SHARE) return null
        var ink = 0L
        for (y in t..b) { val row = y * w; for (x in l..r) if (!paper(px[row + x])) ink++ }
        if (ink < bw.toLong() * bh * PICTURE_FILL) return null
        val aspect = bw.toDouble() / bh
        if (aspect < MIN_ASPECT || aspect > MAX_ASPECT) return null
        return intArrayOf(l, t, r + 1, b + 1)
    }
}
