// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.layout

import android.graphics.RectF
import com.bookedos.keyboard.render.Tokens
import kotlin.math.roundToInt

/** A key where it is drawn ([box]) and where a finger counts as on it ([hit]: the box and its share of the gaps). */
class PlacedKey(val key: Key, val box: RectF, val hit: RectF, val row: Int)

class Placement(val keys: List<PlacedKey>, val strip: RectF?, val width: Int, val height: Int, val unitPx: Float) {
    /** The key under a finger, or null over the strip, a gap key or nothing. */
    fun keyAt(x: Float, y: Float): PlacedKey? {
        for (k in keys) if (k.hit.contains(x, y)) return k
        return null
    }
}

/** Where the keys go, from the width the window gives, the density, the orientation and the height setting. */
object Geometry {

    fun rowPitchDp(landscape: Boolean, heightScale: Float) = (if (landscape) Tokens.ROW_LANDSCAPE else Tokens.ROW_PORTRAIT) * heightScale
    fun stripDp(landscape: Boolean) = if (landscape) Tokens.STRIP_LANDSCAPE else Tokens.STRIP_PORTRAIT

    /**
     * Every edge lands on a whole pixel, so a key's outline (a whole number of pixels wide, see KeyboardView) is pure
     * black or pure white along its straight sides rather than two half-grey columns.
     */
    fun place(layout: Layout, widthPx: Int, density: Float, landscape: Boolean, heightScale: Float, strip: Boolean, bottomInsetPx: Int): Placement {
        fun px(dp: Float) = dp * density
        val stripH = if (strip) px(stripDp(landscape)).roundToInt() else 0
        val pitch = px(rowPitchDp(landscape, heightScale))
        val gapV = px(Tokens.KEY_GAP_V); val gapH = px(Tokens.KEY_GAP_H); val side = px(Tokens.SIDE_PAD)
        val unit = (widthPx - 2 * side) / 10f
        val placed = mutableListOf<PlacedKey>()
        var y = stripH.toFloat()
        layout.rows.forEachIndexed { r, row ->
            val h = pitch * row.height
            val top = y.roundToInt(); val bottom = (y + h).roundToInt()
            var x = side
            val inRow = mutableListOf<PlacedKey>()
            for (key in row.keys) {
                val w = key.width * unit
                if (key.kind != KeyKind.GAP) {
                    val box = RectF((x + gapH / 2).roundToInt().toFloat(), (top + gapV / 2).roundToInt().toFloat(),
                        (x + w - gapH / 2).roundToInt().toFloat(), (bottom - gapV / 2).roundToInt().toFloat())
                    val hit = RectF(x, top.toFloat(), x + w, bottom.toFloat())
                    inRow += PlacedKey(key, box, hit, r)
                }
                x += w
            }
            // the outer keys take the edges, the 'a' and 'l' the half-unit spaces beside them
            inRow.firstOrNull()?.hit?.left = 0f
            inRow.lastOrNull()?.hit?.right = widthPx.toFloat()
            placed += inRow
            y += h
        }
        val keysBottom = y.roundToInt()
        val height = keysBottom + px(Tokens.BOTTOM_PAD).roundToInt() + bottomInsetPx
        // the last row's targets reach the keyboard's bottom edge, the first row's the strip
        placed.filter { it.row == layout.rows.size - 1 }.forEach { it.hit.bottom = height.toFloat() }
        return Placement(placed, if (strip) RectF(0f, 0f, widthPx.toFloat(), stripH.toFloat()) else null, widthPx, height, unit)
    }
}
