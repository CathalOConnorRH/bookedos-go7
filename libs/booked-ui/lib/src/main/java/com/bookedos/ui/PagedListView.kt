// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.ui

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** The page arithmetic of a paged list, kept apart from the views so it is tested on the Mac. */
class Paging(val total: Int, perPage: Int) {
    val perPage: Int = maxOf(1, perPage)
    val pageCount: Int = maxOf(1, (total + this.perPage - 1) / this.perPage)
    fun clamp(page: Int): Int = page.coerceIn(0, pageCount - 1)
    /** The items on [page], as a range of indices. */
    fun range(page: Int): IntRange { val p = clamp(page); return (p * perPage) until minOf(total, (p + 1) * perPage) }
    /** The page that holds item [index]. */
    fun pageOf(index: Int): Int = clamp(if (index < 0) 0 else index / perPage)
    /** "2 of 5". */
    fun label(page: Int): String = "${clamp(page) + 1} of $pageCount"
}

/**
 * A list that pages instead of scrolling: as many rows as fit, then a bar with Previous, "n of m" and Next. Rows have a
 * fixed height that grows with the font scale, so large type shows fewer rows, never smaller ones. The device's page
 * buttons turn pages too ([onPageKey], for the activity to call); volume keys are not taken.
 */
class PagedListView<T>(ctx: Context, private val rowDp: Float, private val bind: (item: T, index: Int) -> View) : LinearLayout(ctx) {
    private val rows: LinearLayout = Ui.vertical(ctx).apply { layoutParams = Ui.fill() }
    private var prev: View
    private var next: View
    private val count: TextView = Ui.digits(ctx, "", Ui.SMALL_SP, 500).apply { gravity = Gravity.CENTER }
    private val bar: LinearLayout
    private var items: List<T> = emptyList()
    private var perPage = 0
    var page = 0; private set
    /** Shown in place of the rows when there are no items. */
    var emptyText: String = ""
    /** Hide the Previous / n of m / Next bar while everything fits on one page (the rows get its height). */
    var hideSinglePage = false
    /** Called after a page is drawn (for a region request, or to save the place). */
    var onPageShown: (Int) -> Unit = {}

    init {
        orientation = VERTICAL
        addView(rows)
        bar = Ui.horizontal(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 2f), Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 2f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 56f))
        }
        prev = Ui.button(ctx, "Previous", false, Icon.PREVIOUS, heightDp = Ui.TAP_DP, labelSp = 15f) { turn(-1) }
        next = Ui.button(ctx, "Next", false, Icon.NEXT, heightDp = Ui.TAP_DP, labelSp = 15f) { turn(1) }
        count.layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        count.minWidth = Ui.dp(ctx, 88f)
        count.setPadding(Ui.dp(ctx, 8f), 0, Ui.dp(ctx, 8f), 0)
        bar.addView(prev); bar.addView(count); bar.addView(next)
        addView(bar)
    }

    /**
     * The slimmer bar: two 48 dp arrow buttons at the ends and "2 of 5" between them, so the page keeps its height for
     * rows (Calculator's Units, 2026-11-18: "the pagination setup need to be better"). Call once, before items are set.
     */
    fun compactBar() {
        bar.removeAllViews()
        fun arrow(icon: Icon, label: String, by: Int) = android.widget.ImageView(context).apply {
            setImageDrawable(IconDrawable(icon, Ui.dp(context, 22f), Palette.INK))
            scaleType = android.widget.ImageView.ScaleType.CENTER
            layoutParams = LayoutParams(Ui.dp(context, 72f), Ui.dp(context, Ui.TAP_DP))
            isClickable = true; isFocusable = true; contentDescription = label
            setOnClickListener { turn(by) }
        }
        prev = arrow(Icon.PREVIOUS, "Previous page", -1); next = arrow(Icon.NEXT, "Next page", 1)
        count.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        bar.addView(prev); bar.addView(count); bar.addView(next)
        bar.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(context, 56f))
        render()
    }

    private fun rowPx(): Int = Ui.dpText(context, rowDp)

    fun paging(): Paging = Paging(items.size, if (perPage > 0) perPage else 1)

    /**
     * Show [list]. [at] picks the page: KEEP stays on the current page (clamped), FIRST and LAST jump. A list whose rows
     * only get added (a tape) uses LAST.
     */
    fun setItems(list: List<T>, at: Place = Place.KEEP) {
        items = list
        page = when (at) {
            Place.KEEP -> page
            Place.FIRST -> 0
            Place.LAST -> Int.MAX_VALUE
        }
        render()
    }

    enum class Place { KEEP, FIRST, LAST }

    private var wanted = -1

    /** Show the page that holds item [index] (now, or once the list knows how many rows fit). */
    fun showIndex(index: Int) {
        if (perPage <= 0) { wanted = index; return }
        page = paging().pageOf(index); render()
    }

    fun turn(by: Int) {
        val p = paging()
        val to = p.clamp(page + by)
        if (to != page) { page = to; render() }
    }

    /** KEYCODE_PAGE_UP / PAGE_DOWN turn the page; anything else (volume keys included) is not ours. */
    fun onPageKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_PAGE_DOWN -> { turn(1); true }
        KeyEvent.KEYCODE_PAGE_UP -> { turn(-1); true }
        else -> false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val withBar = h - bar.layoutParams.height - paddingTop - paddingBottom
        val whole = h - paddingTop - paddingBottom
        // one page with no bar when the list fits the whole height and the bar may go
        val avail = if (hideSinglePage && items.size * rowPx() <= whole) whole else withBar
        val fit = maxOf(1, avail / maxOf(1, rowPx()))
        if (fit != perPage) {
            // keep the first item of the current page on screen across a change of size
            val last = page == Int.MAX_VALUE
            val first = if (!last && perPage > 0) page * perPage else 0
            perPage = fit
            page = when {
                wanted >= 0 -> wanted / fit
                last -> Int.MAX_VALUE
                else -> first / fit
            }
            wanted = -1
            post { render() }
        }
    }

    fun render() {
        if (perPage <= 0) return                 // not measured yet; onSizeChanged renders
        val p = paging()
        page = p.clamp(page)
        rows.removeAllViews()
        if (items.isEmpty() && emptyText.isNotEmpty()) {
            rows.addView(Ui.text(context, emptyText, Ui.BODY_SP).apply {
                setPadding(Ui.dp(context, Ui.MARGIN_DP), Ui.dp(context, 16f), Ui.dp(context, Ui.MARGIN_DP), 0)
                gravity = Gravity.TOP
            })
        }
        for (i in p.range(page)) {
            rows.addView(bind(items[i], i).apply {
                layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowPx())
            })
        }
        bar.visibility = if (hideSinglePage && p.pageCount == 1) View.GONE else View.VISIBLE
        count.text = p.label(page)
        count.contentDescription = "Page ${page + 1} of ${p.pageCount}"
        setEnabled(prev, page > 0)
        setEnabled(next, page < p.pageCount - 1)
        onPageShown(page)
    }

    private fun setEnabled(b: View, on: Boolean) {
        b.isEnabled = on; b.isClickable = on
        val ink = if (on) Palette.INK else Palette.DISABLED
        b.background = Ui.rounded(context, Palette.PAPER, ink, 12f)
        ((b as? android.widget.ImageView)?.drawable as? IconDrawable)?.recolor(ink)
        (b as? ViewGroup)?.let { g ->
            for (i in 0 until g.childCount) when (val c = g.getChildAt(i)) {
                is TextView -> c.setTextColor(ink)
                is android.widget.ImageView -> (c.drawable as? IconDrawable)?.recolor(ink)
            }
        }
    }
}
