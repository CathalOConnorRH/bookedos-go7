// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** The keyboard's icons, drawn on a 24 unit grid at one stroke weight, as the other apps of the build draw theirs. */
enum class Icon { SHIFT, SHIFT_ON, SHIFT_LOCKED, BACKSPACE, RETURN, SEARCH, SEND, NEXT, PREVIOUS, DONE, GO }

object Icons {

    private class Shape(val stroke: Path, val fill: Path?)

    private val shapes = HashMap<Icon, Shape>()

    private fun shape(icon: Icon): Shape = shapes.getOrPut(icon) {
        val s = Path(); var f: Path? = null
        when (icon) {
            Icon.SHIFT, Icon.SHIFT_ON, Icon.SHIFT_LOCKED -> {
                // an arrow up with a stem: outlined when off, filled when on, filled and underlined when locked
                val a = Path().apply {
                    moveTo(12f, 3.5f); lineTo(20.5f, 12.5f); lineTo(15.5f, 12.5f); lineTo(15.5f, 18f)
                    lineTo(8.5f, 18f); lineTo(8.5f, 12.5f); lineTo(3.5f, 12.5f); close()
                }
                s.addPath(a)
                if (icon != Icon.SHIFT) f = Path(a)
                if (icon == Icon.SHIFT_LOCKED) { s.moveTo(8.5f, 21f); s.lineTo(15.5f, 21f) }
            }
            Icon.BACKSPACE -> {
                s.moveTo(8.5f, 5.5f); s.lineTo(20.5f, 5.5f); s.lineTo(20.5f, 18.5f); s.lineTo(8.5f, 18.5f); s.lineTo(3f, 12f); s.close()
                s.moveTo(11.5f, 9f); s.lineTo(17.5f, 15f); s.moveTo(17.5f, 9f); s.lineTo(11.5f, 15f)
            }
            Icon.RETURN -> {
                s.moveTo(19.5f, 5f); s.lineTo(19.5f, 13.5f); s.lineTo(5f, 13.5f)
                s.moveTo(9f, 9.5f); s.lineTo(5f, 13.5f); s.lineTo(9f, 17.5f)
            }
            Icon.SEARCH -> {
                s.addCircle(10.5f, 10.5f, 6f, Path.Direction.CW)
                s.moveTo(15f, 15f); s.lineTo(20.5f, 20.5f)
            }
            Icon.SEND -> {
                s.moveTo(3.5f, 4f); s.lineTo(21f, 12f); s.lineTo(3.5f, 20f); s.lineTo(6.5f, 12f); s.close()
                s.moveTo(6.5f, 12f); s.lineTo(13f, 12f)
            }
            Icon.NEXT -> {
                s.moveTo(4f, 12f); s.lineTo(17f, 12f); s.moveTo(12.5f, 7.5f); s.lineTo(17f, 12f); s.lineTo(12.5f, 16.5f)
                s.moveTo(20.5f, 6f); s.lineTo(20.5f, 18f)
            }
            Icon.PREVIOUS -> {
                s.moveTo(20f, 12f); s.lineTo(7f, 12f); s.moveTo(11.5f, 7.5f); s.lineTo(7f, 12f); s.lineTo(11.5f, 16.5f)
                s.moveTo(3.5f, 6f); s.lineTo(3.5f, 18f)
            }
            Icon.DONE -> { s.moveTo(4.5f, 12.5f); s.lineTo(9.5f, 17.5f); s.lineTo(19.5f, 6.5f) }
            Icon.GO -> { s.moveTo(4f, 12f); s.lineTo(19.5f, 12f); s.moveTo(14f, 6.5f); s.lineTo(19.5f, 12f); s.lineTo(14f, 17.5f) }
        }
        Shape(s, f)
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** [icon] centred in [box], [sizePx] square, in [color]. */
    fun draw(canvas: Canvas, icon: Icon, box: RectF, sizePx: Float, color: Int) {
        val sh = shape(icon)
        val k = sizePx / 24f
        stroke.color = color; fill.color = color; stroke.strokeWidth = Tokens.ICON_STROKE
        val save = canvas.save()
        canvas.translate(box.centerX() - sizePx / 2f, box.centerY() - sizePx / 2f)
        canvas.scale(k, k)
        sh.fill?.let { canvas.drawPath(it, fill) }
        canvas.drawPath(sh.stroke, stroke)
        canvas.restoreToCount(save)
    }
}
