// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater

import android.content.Context
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.StaticLayout
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.ui.Icon
import com.bookedos.ui.IconDrawable
import com.bookedos.ui.Palette
import com.bookedos.ui.Ui

/**
 * Release notes that page instead of scroll (agreed design, contract 3): the text is measured at its real width, type
 * and font scale and cut at line ends into pages that fit. The Previous / n of m / Next bar shows only when the notes
 * need more than one page; one page gives the whole height to the text. A change of size keeps the first character of
 * the page on screen, so every character stays reachable.
 */
class PagedText(ctx: Context, sizeSp: Float = Ui.BODY_SP) : LinearLayout(ctx) {
    private val body: TextView = Ui.text(ctx, "", sizeSp).apply {
        gravity = Gravity.TOP or Gravity.START
        setLineSpacing(0f, SPACING)
        layoutParams = Ui.fill()
    }
    private val count: TextView = Ui.digits(ctx, "", Ui.SMALL_SP, 500).apply { gravity = Gravity.CENTER }
    private val prev: View = Ui.button(ctx, "Previous", false, Icon.PREVIOUS, heightDp = Ui.TAP_DP, labelSp = 15f) { turn(-1) }
    private val next: View = Ui.button(ctx, "Next", false, Icon.NEXT, heightDp = Ui.TAP_DP, labelSp = 15f) { turn(1) }
    private val bar: LinearLayout = Ui.horizontal(ctx).apply {
        gravity = Gravity.CENTER
        setPadding(0, Ui.dp(ctx, 4f), 0, Ui.dp(ctx, 4f))
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 56f))
        visibility = View.GONE
    }
    private var text: CharSequence = ""
    private var starts: IntArray = intArrayOf(0)
    var page = 0; private set
    /** The first character of the page shown, kept across a change of size. */
    private var anchor = 0

    init {
        orientation = VERTICAL
        addView(body)
        count.layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        count.minWidth = Ui.dp(ctx, 88f)
        count.setPadding(Ui.dp(ctx, 8f), 0, Ui.dp(ctx, 8f), 0)
        bar.addView(prev); bar.addView(count); bar.addView(next)
        addView(bar)
    }

    val pageCount: Int get() = starts.size

    fun setText(t: CharSequence, keepPlace: Boolean = false) {
        if (t.toString() == text.toString()) return
        text = t
        if (!keepPlace) anchor = 0
        anchor = anchor.coerceIn(0, t.length)
        paginate()
    }

    /** The whole text this view holds (for the tests: nothing is lost between pages). */
    fun allText(): CharSequence = text

    /** The text of page [i] (for the tests). */
    fun pageText(i: Int): CharSequence = text.subSequence(starts[i], if (i + 1 < starts.size) starts[i + 1] else text.length)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) post { paginate() }
    }

    private fun paginate() {
        val w = width - paddingLeft - paddingRight - body.paddingLeft - body.paddingRight
        val h = height - paddingTop - paddingBottom - body.paddingTop - body.paddingBottom
        if (w <= 0 || h <= 0) { body.text = text; return }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, body.paint, w)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, SPACING)
            .setIncludePad(false)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .build()
        var paged = layout.height > h
        starts = cut(layout, if (paged) h - bar.layoutParams.height else h)
        if (starts.size == 1) paged = false
        bar.visibility = if (paged) View.VISIBLE else View.GONE
        page = starts.indexOfLast { it <= anchor }.coerceAtLeast(0)
        show()
    }

    /** Line starts where a page begins: as many whole lines as fit in [avail] px, at least one. */
    private fun cut(layout: StaticLayout, avail: Int): IntArray {
        val out = ArrayList<Int>().apply { add(0) }
        var top = 0
        for (line in 0 until layout.lineCount) {
            val bottom = layout.getLineBottom(line)
            if (bottom - top > maxOf(1, avail) && line > 0 && layout.getLineStart(line) != out.last()) {
                out.add(layout.getLineStart(line)); top = layout.getLineTop(line)
            }
        }
        return out.toIntArray()
    }

    private fun show() {
        val end = if (page + 1 < starts.size) starts[page + 1] else text.length
        val s = text.subSequence(starts[page], end).toString().trimEnd()
        if (body.text.toString() != s) body.text = s
        count.text = "${page + 1} of ${starts.size}"
        count.contentDescription = "Page ${page + 1} of ${starts.size}"
        enable(prev, page > 0); enable(next, page < starts.size - 1)
    }

    fun turn(by: Int) {
        val to = (page + by).coerceIn(0, starts.size - 1)
        if (to != page) { page = to; anchor = starts[page]; show() }
    }

    /** KEYCODE_PAGE_UP / PAGE_DOWN turn the page when it has more than one; volume keys are never ours. */
    fun onPageKey(keyCode: Int): Boolean = when {
        starts.size < 2 || !isShown -> false
        keyCode == KeyEvent.KEYCODE_PAGE_DOWN -> { turn(1); true }
        keyCode == KeyEvent.KEYCODE_PAGE_UP -> { turn(-1); true }
        else -> false
    }

    private fun enable(b: View, on: Boolean) {
        b.isEnabled = on; b.isClickable = on
        val ink = if (on) Palette.INK else Palette.DISABLED
        b.background = Ui.rounded(context, Palette.PAPER, ink, 12f)
        (b as? ViewGroup)?.let { g ->
            for (i in 0 until g.childCount) when (val c = g.getChildAt(i)) {
                is TextView -> c.setTextColor(ink)
                is android.widget.ImageView -> (c.drawable as? IconDrawable)?.recolor(ink)
            }
        }
    }

    private companion object { const val SPACING = 1.3f }
}
