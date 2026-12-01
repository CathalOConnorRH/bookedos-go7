// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.graphics.Path
import android.graphics.RectF

/**
 * The icon set (2026-11-14: "the icons need to be more refined looking for everything in there"): the focused set
 * (design option 1) with SAVE and MOVE_DOWN redrawn. 24-unit paths,
 * stroked at STROKE_UNITS design units with round caps and joins; the canvas scale sets the physical width.
 * Render a review sheet with tools/icons/compare_sets.py.
 */
internal object DesignIconPaths {
    const val STROKE_UNITS = 1.7f

    fun strokePath(icon: Design.Icon): Path? {
        val p = Path()
        when (icon) {
            Design.Icon.ZOOM -> {
                p.addCircle(10f, 10f, 5.5f, Path.Direction.CW)
                p.moveTo(14f, 14f); p.lineTo(20f, 20f)
                p.moveTo(8f, 10f); p.lineTo(12f, 10f)
                p.moveTo(10f, 8f); p.lineTo(10f, 12f)
            }
            Design.Icon.BACK -> { p.moveTo(14.5f, 5f); p.lineTo(7.5f, 12f); p.lineTo(14.5f, 19f) }
            Design.Icon.CHEVRON_DOWN -> { p.moveTo(6f, 9f); p.lineTo(12f, 15f); p.lineTo(18f, 9f) }
            Design.Icon.BOLT -> {
                p.moveTo(13.5f, 3f); p.lineTo(6f, 13f); p.lineTo(11f, 13f)
                p.lineTo(10.5f, 21f); p.lineTo(18f, 11f); p.lineTo(13f, 11f); p.close()
            }
            Design.Icon.SHARE -> {
                p.moveTo(12f, 14f); p.lineTo(12f, 4f)
                p.moveTo(8f, 8f); p.lineTo(12f, 4f); p.lineTo(16f, 8f)
                p.moveTo(5f, 12f); p.lineTo(5f, 20f); p.lineTo(19f, 20f); p.lineTo(19f, 12f)
            }
            Design.Icon.MORE -> return null
            Design.Icon.PEN -> {
                p.moveTo(4f, 20f); p.lineTo(5f, 15f); p.lineTo(16f, 4f)
                p.quadTo(17f, 3f, 18f, 4f); p.lineTo(20f, 6f); p.quadTo(21f, 7f, 20f, 8f)
                p.lineTo(9f, 19f); p.close()
                p.moveTo(14f, 6f); p.lineTo(18f, 10f)
            }
            Design.Icon.MARKER -> {
                p.moveTo(5f, 14f); p.lineTo(14f, 5f); p.lineTo(20f, 11f); p.lineTo(11f, 20f); p.close()
                p.moveTo(5f, 14f); p.lineTo(3f, 19f); p.lineTo(7f, 21f); p.lineTo(11f, 20f)
            }
            Design.Icon.ERASER -> {
                p.moveTo(4f, 14f); p.lineTo(13f, 5f); p.lineTo(20f, 12f)
                p.lineTo(12f, 20f); p.lineTo(10f, 20f); p.close()
                p.moveTo(8f, 10f); p.lineTo(16f, 18f)
                p.moveTo(12f, 20f); p.lineTo(21f, 20f)
            }
            Design.Icon.LASSO -> {   /* the loop is dots (fillPath), 2026-11-14: "lasso tool icon needs to be a dotted icon" */
                p.moveTo(7.6f, 15.0f); p.cubicTo(6.2f, 17.0f, 7.0f, 19.8f, 9.8f, 20.0f)
                p.cubicTo(11.6f, 20.1f, 12.6f, 21.0f, 12.4f, 22.2f)
            }
            Design.Icon.TEXT -> {
                p.moveTo(5f, 7f); p.lineTo(5f, 5f); p.lineTo(19f, 5f); p.lineTo(19f, 7f)
                p.moveTo(12f, 5f); p.lineTo(12f, 20f); p.moveTo(8f, 20f); p.lineTo(16f, 20f)
            }
            Design.Icon.UNDO -> {
                p.moveTo(8f, 5f); p.lineTo(4f, 9f); p.lineTo(8f, 13f)
                p.moveTo(4f, 9f); p.lineTo(14f, 9f); p.cubicTo(21f, 9f, 21f, 19f, 14f, 19f); p.lineTo(11f, 19f)
            }
            Design.Icon.REDO -> {
                p.moveTo(16f, 5f); p.lineTo(20f, 9f); p.lineTo(16f, 13f)
                p.moveTo(20f, 9f); p.lineTo(10f, 9f); p.cubicTo(3f, 9f, 3f, 19f, 10f, 19f); p.lineTo(13f, 19f)
            }
            Design.Icon.COPY -> {
                p.addRoundRect(RectF(8f, 4f, 20f, 16f), 2f, 2f, Path.Direction.CW)
                p.moveTo(16f, 20f); p.lineTo(6f, 20f); p.quadTo(4f, 20f, 4f, 18f); p.lineTo(4f, 8f)
            }
            Design.Icon.MOVE -> {
                p.moveTo(12f, 3f); p.lineTo(12f, 21f); p.moveTo(3f, 12f); p.lineTo(21f, 12f)
                p.moveTo(9f, 6f); p.lineTo(12f, 3f); p.lineTo(15f, 6f)
                p.moveTo(9f, 18f); p.lineTo(12f, 21f); p.lineTo(15f, 18f)
                p.moveTo(6f, 9f); p.lineTo(3f, 12f); p.lineTo(6f, 15f)
                p.moveTo(18f, 9f); p.lineTo(21f, 12f); p.lineTo(18f, 15f)
            }
            Design.Icon.MOVE_DOWN -> {
                // send behind: layers, the lower ones showing under the top sheet
                p.moveTo(12f, 3.5f); p.lineTo(20.5f, 8f); p.lineTo(12f, 12.5f); p.lineTo(3.5f, 8f); p.close()
                p.moveTo(3.5f, 12f); p.lineTo(12f, 16.5f); p.lineTo(20.5f, 12f)
                p.moveTo(3.5f, 16f); p.lineTo(12f, 20.5f); p.lineTo(20.5f, 16f)
            }
            Design.Icon.DELETE -> {
                p.moveTo(4f, 7f); p.lineTo(20f, 7f)
                p.moveTo(9f, 7f); p.lineTo(9f, 3f); p.lineTo(15f, 3f); p.lineTo(15f, 7f)
                p.moveTo(6f, 7f); p.lineTo(7f, 21f); p.lineTo(17f, 21f); p.lineTo(18f, 7f)
                p.moveTo(12f, 11f); p.lineTo(12f, 17f)
            }
            Design.Icon.PIN -> {
                p.moveTo(6f, 3f); p.lineTo(18f, 3f); p.lineTo(18f, 21f)
                p.lineTo(12f, 17f); p.lineTo(6f, 21f); p.close()
            }
            Design.Icon.CHECK -> { p.moveTo(4f, 12f); p.lineTo(9f, 17f); p.lineTo(20f, 6f) }
            Design.Icon.SEARCH -> {
                p.addCircle(10f, 10f, 5.5f, Path.Direction.CW)
                p.moveTo(14f, 14f); p.lineTo(20f, 20f)
            }
            Design.Icon.ADD -> {
                p.moveTo(12f, 5f); p.lineTo(12f, 19f); p.moveTo(5f, 12f); p.lineTo(19f, 12f)
            }
            Design.Icon.PAGES -> {
                p.addRoundRect(RectF(4f, 7f, 16f, 21f), 1.5f, 1.5f, Path.Direction.CW)
                p.moveTo(8f, 3f); p.lineTo(20f, 3f); p.lineTo(20f, 17f)
                p.moveTo(8f, 12f); p.lineTo(12f, 12f); p.moveTo(8f, 16f); p.lineTo(12f, 16f)
            }
            Design.Icon.SETTINGS -> {
                // Round the source gear's corners with quadratic segments, without adding fine teeth.
                val v = ArrayList<Pair<Float, Float>>(24)
                for (k in 0 until 12) {
                    val r = if (k % 2 == 0) 8.8 else 6.8
                    for (j in 0..1) {
                        val a = Math.PI * (k + j) / 6 - Math.PI / 2
                        v.add((12 + r * Math.cos(a)).toFloat() to (12 + r * Math.sin(a)).toFloat())
                    }
                }
                p.moveTo((v.last().first + v[0].first) / 2f, (v.last().second + v[0].second) / 2f)
                for (i in v.indices) {
                    val a = v[i]; val b = v[(i + 1) % v.size]
                    p.quadTo(a.first, a.second, (a.first + b.first) / 2f, (a.second + b.second) / 2f)
                }
                p.close(); p.addCircle(12f, 12f, 3f, Path.Direction.CW)
            }
            Design.Icon.CLOSE -> {
                p.moveTo(6f, 6f); p.lineTo(18f, 18f); p.moveTo(18f, 6f); p.lineTo(6f, 18f)
            }
            Design.Icon.SAVE -> {
                p.moveTo(5.5f, 3.5f); p.lineTo(16f, 3.5f); p.lineTo(20.5f, 8f); p.lineTo(20.5f, 18.5f); p.quadTo(20.5f, 20.5f, 18.5f, 20.5f)
                p.lineTo(5.5f, 20.5f); p.quadTo(3.5f, 20.5f, 3.5f, 18.5f); p.lineTo(3.5f, 5.5f); p.quadTo(3.5f, 3.5f, 5.5f, 3.5f); p.close()
                p.moveTo(7.5f, 20.5f); p.lineTo(7.5f, 14.5f); p.quadTo(7.5f, 13.5f, 8.5f, 13.5f); p.lineTo(15.5f, 13.5f); p.quadTo(16.5f, 13.5f, 16.5f, 14.5f); p.lineTo(16.5f, 20.5f)
                p.moveTo(7.5f, 3.5f); p.lineTo(7.5f, 7.5f); p.lineTo(14f, 7.5f)
            }
            Design.Icon.CHEVRON_RIGHT -> { p.moveTo(9f, 6f); p.lineTo(15f, 12f); p.lineTo(9f, 18f) }
            Design.Icon.FOLDER -> {
                p.moveTo(3f, 7f); p.quadTo(3f, 5f, 5f, 5f); p.lineTo(9f, 5f); p.lineTo(12f, 8f)
                p.lineTo(19f, 8f); p.quadTo(21f, 8f, 21f, 10f); p.lineTo(21f, 18f)
                p.quadTo(21f, 20f, 19f, 20f); p.lineTo(5f, 20f); p.quadTo(3f, 20f, 3f, 18f); p.close()
            }
            Design.Icon.PDF -> {
                p.moveTo(5f, 3f); p.lineTo(15f, 3f); p.lineTo(19f, 7f); p.lineTo(19f, 21f); p.lineTo(5f, 21f); p.close()
                p.moveTo(15f, 3f); p.lineTo(15f, 7f); p.lineTo(19f, 7f)
                p.moveTo(9f, 17f); p.lineTo(9f, 11f); p.lineTo(12f, 11f)
                p.cubicTo(16f, 11f, 16f, 15f, 12f, 15f); p.lineTo(9f, 15f)
            }
            Design.Icon.SORT -> {
                p.moveTo(7f, 19f); p.lineTo(7f, 5f); p.moveTo(4f, 8f); p.lineTo(7f, 5f); p.lineTo(10f, 8f)
                p.moveTo(14f, 6f); p.lineTo(21f, 6f); p.moveTo(14f, 12f); p.lineTo(19f, 12f)
                p.moveTo(14f, 18f); p.lineTo(17f, 18f)
            }
            Design.Icon.NOTE -> {
                p.addRoundRect(RectF(5f, 3f, 21f, 21f), 1.5f, 1.5f, Path.Direction.CW)
                p.moveTo(9f, 3f); p.lineTo(9f, 21f)
                p.moveTo(2f, 7f); p.lineTo(5f, 7f); p.moveTo(2f, 12f); p.lineTo(5f, 12f)
                p.moveTo(2f, 17f); p.lineTo(5f, 17f)
                p.moveTo(13f, 9f); p.lineTo(17f, 9f); p.moveTo(13f, 14f); p.lineTo(17f, 14f)
            }
            Design.Icon.ARROW_UP -> {
                p.moveTo(12f, 20f); p.lineTo(12f, 4f)
                p.moveTo(6f, 10f); p.lineTo(12f, 4f); p.lineTo(18f, 10f)
            }
            Design.Icon.ARROW_DOWN -> {
                p.moveTo(12f, 4f); p.lineTo(12f, 20f)
                p.moveTo(6f, 14f); p.lineTo(12f, 20f); p.lineTo(18f, 14f)
            }
        }
        return p
    }

    fun fillPath(icon: Design.Icon): Path? = when (icon) {
        Design.Icon.LASSO -> Path().apply {   /* the loop's dots, 10 along an oval 3..21 x 4..15.5, a gap where the tail leaves */
            addCircle(5.11f, 13.45f, 1.15f, Path.Direction.CW)
            addCircle(3.00f, 9.58f, 1.15f, Path.Direction.CW)
            addCircle(5.38f, 5.86f, 1.15f, Path.Direction.CW)
            addCircle(9.59f, 4.21f, 1.15f, Path.Direction.CW)
            addCircle(14.15f, 4.17f, 1.15f, Path.Direction.CW)
            addCircle(18.42f, 5.72f, 1.15f, Path.Direction.CW)
            addCircle(20.98f, 9.33f, 1.15f, Path.Direction.CW)
            addCircle(19.09f, 13.29f, 1.15f, Path.Direction.CW)
            addCircle(14.97f, 15.18f, 1.15f, Path.Direction.CW)
            addCircle(10.44f, 15.41f, 1.15f, Path.Direction.CW)
        }
        Design.Icon.MORE -> Path().apply {
            addCircle(12f, 5f, 1.4f, Path.Direction.CW)
            addCircle(12f, 12f, 1.4f, Path.Direction.CW)
            addCircle(12f, 19f, 1.4f, Path.Direction.CW)
        }
        else -> null
    }
}
