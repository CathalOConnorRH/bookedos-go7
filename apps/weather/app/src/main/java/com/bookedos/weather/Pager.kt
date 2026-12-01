// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.ui.Icon
import com.bookedos.ui.IconDrawable
import com.bookedos.ui.Palette
import com.bookedos.ui.Ui

/**
 * Pages of blocks, never scrolled: the blocks are measured at the page's width and laid on pages in order, as many as
 * fit. A block marked [Block.whole] takes a page to itself and fills it (the hour chart). When there is more than one
 * page, the slim bar of booked-ui's PagedListView sits at the foot (Previous, "1 of 2", Next), and the device's page
 * keys turn too. Large type makes more pages, never smaller text.
 *
 * A block may carry a [Block.key] (an hour's time, a section): after new data the page that holds the same key is shown
 * again ([showKey]), so an update never moves the reader. [pageHeader] repeats a heading at the top of every page
 * (the Hours table's date and column names); its height is kept free on each page.
 */
class Pager(ctx: Context) : LinearLayout(ctx) {
    /** [keepWithNext]: a heading that never ends a page alone. */
    class Block(val view: View, val whole: Boolean = false, val keepWithNext: Boolean = false, val key: Any? = null)

    private val area = Ui.vertical(ctx).apply { layoutParams = Ui.fill() }
    private val count: TextView = Ui.digits(ctx, "", Ui.SMALL_SP, 500).apply { gravity = Gravity.CENTER }
    private val bar: LinearLayout
    private val prev: ImageView
    private val next: ImageView
    private var blocks: List<Block> = emptyList()
    private var pages: List<List<Int>> = emptyList()
    private var packedFor = -1 to -1
    var page = 0; private set
    var onPageShown: (Int) -> Unit = {}
    /** Called after each packing with the number of pages (Now tries its smaller type when it would not fit). */
    var onPacked: (Int) -> Unit = {}
    /** A heading for the page that starts with block [first], or null; repeated on every page. */
    var pageHeader: ((first: Int) -> View?)? = null
    private var wantKey: Any? = null
    private var wantPage = -1

    init {
        orientation = VERTICAL
        addView(area)
        fun arrow(icon: Icon, label: String, by: Int) = ImageView(ctx).apply {
            setImageDrawable(IconDrawable(icon, Ui.dp(ctx, 22f), Palette.INK))
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = LayoutParams(Ui.dp(ctx, 72f), Ui.dp(ctx, Ui.TAP_DP))
            isClickable = true; isFocusable = true; contentDescription = label
            setOnClickListener { turn(by) }
        }
        prev = arrow(Icon.PREVIOUS, "Previous page", -1); next = arrow(Icon.NEXT, "Next page", 1)
        count.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        bar = Ui.horizontal(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 2f), Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 2f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 56f))
            addView(prev); addView(count); addView(next)
            visibility = View.GONE
        }
        addView(bar)
    }

    val pageCount: Int get() = maxOf(1, pages.size)

    /** The key of the first keyed block on the page shown, to show again after new data. */
    fun firstKey(): Any? = pages.getOrNull(page)?.firstNotNullOfOrNull { blocks.getOrNull(it)?.key }

    /** After the next packing, show the page holding [key] (else the page before the first later key, else the first). */
    fun showKey(key: Any?) { wantKey = key; if (pages.isNotEmpty() && width > 0) { applyWant(); render() } }

    /** After the next packing, show page [p] (clamped). */
    fun showPage(p: Int) { wantPage = p; if (pages.isNotEmpty() && width > 0) { applyWant(); render() } }

    private fun applyWant() {
        wantKey?.let { k ->
            val i = blocks.indexOfFirst { it.key == k }.takeIf { it >= 0 }
                ?: (k as? Long)?.let { t -> blocks.indexOfFirst { (it.key as? Long)?.let { b -> b >= t } == true }.takeIf { it >= 0 } }
            if (i != null) page = pages.indexOfFirst { i in it }.coerceAtLeast(0)
        }
        if (wantPage >= 0) page = wantPage.coerceIn(0, pageCount - 1)
        wantKey = null; wantPage = -1
    }

    /** Show [list]; [keep] stays on the page shown (clamped), else the first. */
    fun setBlocks(list: List<Block>, keep: Boolean = false) {
        blocks = list
        if (!keep) page = 0
        packedFor = -1 to -1
        if (width > 0 && height > 0) { pack(width, height); render() }
    }

    fun turn(by: Int) {
        val to = (page + by).coerceIn(0, pageCount - 1)
        if (to != page) { page = to; render() }
    }

    fun onPageKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_PAGE_DOWN -> { turn(1); true }
        KeyEvent.KEYCODE_PAGE_UP -> { turn(-1); true }
        else -> false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && packedFor != w to h) post { pack(w, h); render() }
    }

    private fun heightOf(b: Block, w: Int): Int {
        val v = b.view
        (v.parent as? ViewGroup)?.removeView(v)
        val lp = v.layoutParams
        val hSpec = if (lp != null && lp.height > 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), hSpec)
        val m = lp as? MarginLayoutParams
        return v.measuredHeight + (m?.topMargin ?: 0) + (m?.bottomMargin ?: 0)
    }

    private fun headerHeight(first: Int, w: Int): Int = pageHeader?.invoke(first)?.let { heightOf(Block(it), w) } ?: 0

    private fun packInto(avail: Int, w: Int): List<List<Int>> {
        val out = ArrayList<List<Int>>(); var cur = ArrayList<Int>(); var used = 0
        blocks.forEachIndexed { i, b ->
            if (b.whole) { if (cur.isNotEmpty()) { out += cur; cur = ArrayList(); used = 0 }; out += listOf(i); return@forEachIndexed }
            val hh = heightOf(b, w)
            val after = blocks.getOrNull(i + 1)?.takeIf { b.keepWithNext && !it.whole }?.let { heightOf(it, w) } ?: 0
            if (cur.isNotEmpty() && used + hh + after > avail) { out += cur; cur = ArrayList(); used = 0 }
            if (cur.isEmpty()) used = headerHeight(i, w)
            cur += i; used += hh
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    private fun pack(w: Int, h: Int) {
        packedFor = w to h
        val barH = (bar.layoutParams as LayoutParams).height
        var p = packInto(h - paddingTop - paddingBottom, w)
        if (p.size > 1) p = packInto(h - paddingTop - paddingBottom - barH, w)
        pages = p
        page = page.coerceIn(0, pageCount - 1)
        applyWant()
        onPacked(pageCount)
    }

    private fun render() {
        area.removeAllViews()
        val shown = pages.getOrNull(page) ?: emptyList()
        shown.firstOrNull()?.let { f -> pageHeader?.invoke(f)?.let { hv -> (hv.parent as? ViewGroup)?.removeView(hv); area.addView(hv, (hv.layoutParams as? LayoutParams) ?: Ui.matchWrap()) } }
        for (i in shown) {
            val b = blocks[i]
            (b.view.parent as? ViewGroup)?.removeView(b.view)
            val lp = (b.view.layoutParams as? LayoutParams) ?: Ui.matchWrap()
            if (b.whole) { lp.width = ViewGroup.LayoutParams.MATCH_PARENT; lp.height = 0; lp.weight = 1f }
            area.addView(b.view, lp)
        }
        val many = pageCount > 1
        bar.visibility = if (many) View.VISIBLE else View.GONE
        count.text = "${page + 1} of $pageCount"
        count.contentDescription = "Page ${page + 1} of $pageCount"
        enable(prev, page > 0); enable(next, page < pageCount - 1)
        onPageShown(page)
    }

    private fun enable(b: ImageView, on: Boolean) {
        b.isEnabled = on; b.isClickable = on
        val ink = if (on) Palette.INK else Palette.DISABLED
        // outlined, as PagedListView's slim bar draws its arrows
        b.background = Ui.rounded(context, Palette.PAPER, ink, 12f)
        (b.drawable as? IconDrawable)?.recolor(ink)
    }
}
