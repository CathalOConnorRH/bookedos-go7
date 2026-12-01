// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

/**
 * A block of typed text on the page: the second content type beside strokes.
 *
 * It shares the stroke id space, so Remove and Transform work on it unchanged and a lasso holds
 * both kinds in one selection. Position and width are in document units, exactly like stroke
 * points, so it moves and scales with the page and never has to know what zoom is.
 *
 * Immutable on purpose. Editing appends a SetText or SetStyle op; the old one stays in the log,
 * which is what makes undo of an edit exact and free.
 */
class TextBox(
    val id: Long,
    val x: Float,
    val y: Float,
    val width: Float,
    val text: String,
    /** Font size in document units. 30 is about 11 pt on this panel, the size of the ruled lines. */
    val size: Float = DEFAULT_SIZE,
    /** Index into [FONTS]. */
    val font: Int = 0,
    val bold: Boolean = false,
) {
    fun withText(t: String) = TextBox(id, x, y, width, t, size, font, bold)
    fun withStyle(size: Float, font: Int, bold: Boolean) = TextBox(id, x, y, width, text, size, font, bold)

    /** Moved and scaled by [m]. Rotation is dropped: text on a page is upright. */
    fun transformed(m: Matrix): TextBox {
        val xy = floatArrayOf(x, y); m.mapPoints(xy)
        val v = FloatArray(9).also { m.getValues(it) }
        val scale = kotlin.math.sqrt(kotlin.math.abs(v[0] * v[4] - v[1] * v[3])).takeIf { it > 0.01f } ?: 1f
        return TextBox(id, xy[0], xy[1], width * scale, text, size * scale, font, bold)
    }

    /**
     * Where the words are on the page, from the laid-out lines: the widest line, not the wrap
     * width. [width] is only where wrapping happens; a lasso, an eraser or a handle wants the ink.
     */
    fun bounds(): RectF = RectF(cachedBounds)

    /** The box never changes, so its layout is built once. Erasing probed every box per sample. */
    val layout: android.text.StaticLayout by lazy { TextRenderer.buildLayout(this) }
    private val cachedBounds: RectF by lazy {
        var w = 0f
        for (i in 0 until layout.lineCount) w = maxOf(w, layout.getLineWidth(i))
        RectF(x, y, x + w.coerceAtLeast(1f), y + layout.height)
    }

    companion object {
        const val DEFAULT_SIZE = 30f
        const val MIN_WIDTH = 120f
        /** The sizes offered in the editor, in document units: S, M, L, XL. */
        val SIZES = floatArrayOf(24f, 30f, 40f, 54f)
        val SIZE_LABELS = listOf("S", "M", "L", "XL")
        /**
         * The families offered. All four ship in every AOSP build, so a page written on this
         * device reads the same on the next one. Nothing here depends on a font file in the app.
         */
        val FONTS = listOf("sans-serif", "serif", "monospace", "cursive")
        val FONT_LABELS = listOf("Sans", "Serif", "Mono", "Script")
        fun typefaceFor(font: Int, bold: Boolean): Typeface =
            Typeface.create(FONTS.getOrElse(font) { FONTS[0] }, if (bold) Typeface.BOLD else Typeface.NORMAL)
        /** The line spacing the renderer and the editor both use, so what is typed is what is drawn. */
        const val LINE_SPACING = 1.15f
    }
}

/**
 * Draws a [TextBox] through the same transform the strokes use, so typed text sits on the page
 * under the same zoom and pan as the ink around it.
 */
object TextRenderer {

    /**
     * Typed words are page ink, black like the strokes, in either palette. The page is drawn black on white and a dark
     * note shows it inverted, so saved pages and exports stay light. Design.INK is the chrome's ink and turns white on
     * dark notes: words drawn in it were white on the white page, then black on black once inverted, and vanished the
     * moment the editor closed (2026-11-18: "in dark mode when you type a word, it vanishes").
     */
    const val PAGE_INK = 0xFF0A0A09.toInt()

    fun layoutFor(box: TextBox): StaticLayout = box.layout

    /**
     * Where the ink of [text] starts and ends across the line, at [size]: the leftmost glyph edge
     * and the rightmost over all its lines, measured from the box's left. Null for no ink.
     *
     * Not the advance width. An advance carries each letter's side bearings, the blank a font
     * leaves either side of it, so "no" set to its advance width inked only 138 of the 150 its
     * handwriting took (measured on the panel, 2026-09-23). Handwriting is measured by its ink, so
     * type has to be too.
     */
    fun inkSpan(text: String, size: Float, font: Int, bold: Boolean): Pair<Float, Float>? {
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.textSize = size
        p.typeface = TextBox.typefaceFor(font, bold)
        val r = android.graphics.Rect()
        var left = Float.MAX_VALUE; var right = -Float.MAX_VALUE
        for (line in text.lines()) {
            if (line.isBlank()) continue
            p.getTextBounds(line, 0, line.length, r)
            if (r.isEmpty) continue
            if (r.left < left) left = r.left.toFloat()
            if (r.right > right) right = r.right.toFloat()
        }
        return if (right < left) null else left to right
    }

    /** The width the longest line of [text] takes at [size], unwrapped, bearings and all: what wrapping sees. 0 for no text. */
    fun widestLine(text: String, size: Float, font: Int, bold: Boolean): Float {
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.textSize = size
        p.typeface = TextBox.typefaceFor(font, bold)
        return text.lines().maxOfOrNull { p.measureText(it) } ?: 0f
    }

    /**
     * A paint of its own for every layout. A layout keeps the paint it was built with and draws with it as it is at
     * that moment, not as it was when the lines were broken: with one paint shared by all, laying out a second box
     * of another size, family or weight redrew every earlier box in the second one's type, on its own old lines
     * (2026-10-01, found in the sweep: a 24 box drawn at 54 bold once a heading had been laid out after it).
     */
    fun buildLayout(box: TextBox): StaticLayout {
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            color = PAGE_INK
            textSize = box.size
            typeface = TextBox.typefaceFor(box.font, box.bold)
        }
        val w = box.width.coerceAtLeast(TextBox.MIN_WIDTH).toInt()
        return StaticLayout.Builder
            .obtain(box.text.ifEmpty { " " }, 0, box.text.ifEmpty { " " }.length, paint, w)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, TextBox.LINE_SPACING)
            .setIncludePad(false)
            .build()
    }

    fun draw(canvas: Canvas, box: TextBox, transform: Matrix?) {
        val layout = layoutFor(box)
        canvas.save()
        if (transform != null) canvas.concat(transform)
        canvas.translate(box.x, box.y)
        layout.draw(canvas)
        canvas.restore()
    }
}
