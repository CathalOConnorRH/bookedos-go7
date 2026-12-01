// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusFacts
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.StatusTone
import com.bookedos.reader.data.StatusZone
import kotlin.math.roundToInt

/**
 * The status line settings (data/StatusLayout.kt), one sheet for the reading screen, the Libby window and Settings.
 *
 * Rebuilt 2026-11-18 ("Editing what's on the status lines is confusing. You click one and it removes itself").
 * The old sheet was chips to drag, or to tap and then tap a place: the first tap silently picked a chip up and the next
 * tap anywhere put it down, so a tap on a second chip (above all one in "Not shown") moved or hid the first.
 *
 * Now it is two plain pages in the one sheet, and a tap on the main page never changes the line:
 *  - The main page: the preview (a real PageView drawn small), then each line, Top line and Bottom line, as a switch
 *    with its three places (Left, Center, Right) under it, each a box naming what is there ("Nothing" when empty). A
 *    line that is off hides its places; its items are kept for when it comes back. Then When the clock and battery update
 *    (only while either is on the page), the progress line, and Reset to default.
 *  - A place's page (a tap on a place): every item as a button, the place's own filled and the rest outlined, each item
 *    shown somewhere else saying where ("In top right"). A tap on one puts it in this place alone and goes back (an item
 *    is in one place, so it leaves the other); Nothing empties the place. "Add another item" shows a second item in the
 *    same place, after the first (the line joins them with a dot). Under the buttons, each of the place's items' shade
 *    and size, a page of two at a time.
 *
 * Every change is saved and the preview repaints at once. The page behind is not touched until the sheet goes: a relayout
 * costs a page render, and the Libby window's reflow more, so [onDone] runs once, when the sheet leaves the window
 * (closed, Back, or another sheet), saying whether anything changed, and the host lays out and cleans once.
 *
 * E-ink: nothing animates, nothing scrolls; a page change is one repaint.
 */
class StatusConfigurator(
    private val ctx: Context,
    private val prefs: Prefs,
    onClose: () -> Unit,
    private val onDone: (changed: Boolean) -> Unit,
) {
    val sheet = Design.Sheet(ctx, "Status Line Options", full = true, onClose = onClose)

    /** The layout being edited. Saved at every change; compared with the one the sheet opened on when it goes. */
    var status: StatusLayout = prefs.statusLayout; private set
    private val before = status.copy()
    private val progressBefore = prefs.showProgressLine
    private val turnsBefore = prefs.clockWithTurns

    /** The place whose page is open, or null on the main page. */
    var open: StatusZone? = null; private set
    /** On the place's page: picking an item to add after the ones there, rather than to put there alone. */
    var adding = false; private set
    /** the page of the open place's shade-and-size rows */
    private var stylePage = 0

    val preview = Preview(ctx, { status }, { prefs.showProgressLine })
    private val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private var done = false

    private fun d(v: Float) = Design.dp(ctx, v)

    init {
        sheet.content.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        sheet.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { finish() }
        })
        build()
    }

    /**
     * Back from a place's page (or from adding, to the place's page). False on the main page: the host closes the sheet.
     */
    fun back(): Boolean {
        when {
            adding -> adding = false
            open != null -> open = null
            else -> return false
        }
        build(); return true
    }

    /**
     * Once, when the sheet has gone: whether the line (or the progress line, or when the clock updates) is not what it was
     * when the sheet opened.
     */
    private fun finish() {
        if (done) return
        done = true
        onDone(status != before || prefs.showProgressLine != progressBefore || prefs.clockWithTurns != turnsBefore)
    }

    // ------------------------------------------------------------------ changes

    private fun changed() { prefs.statusLayout = status; build() }

    private fun openPlace(zone: StatusZone) { open = zone; adding = false; stylePage = 0; build() }

    /**
     * [item] in [zone]: alone (the items there go off the page, keeping their shade and size), or after them when
     * [adding]; null empties the place. An item is in one place, so it leaves the one it was in. Back to the main page.
     */
    private fun pick(zone: StatusZone, item: StatusItem?, adding: Boolean) {
        if (!adding) for (other in status.items(zone)) if (other != item) status.remove(other)
        if (item != null && (adding || status.zoneOf(item) != zone)) status.move(item, zone)
        this.adding = false; open = null
        changed()
    }

    /** A new install's line, the progress line on, and the clock drawn every minute. */
    private fun reset() { status = StatusLayout.default(); prefs.showProgressLine = true; prefs.clockWithTurns = false; open = null; adding = false; changed() }

    /** The page on show, built again in one pass, and the preview. */
    private fun build() {
        body.removeAllViews()
        val zone = open
        if (zone == null) buildMain() else if (adding) buildAdd(zone) else buildPlace(zone)
        preview.update()
    }

    // ------------------------------------------------------------------ the main page

    private fun buildMain() {
        (preview.parent as? ViewGroup)?.removeView(preview)
        body.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(d(SIDE), d(12f), d(SIDE), d(4f)) })
        for (top in listOf(true, false)) {
            body.addView(Design.switchRow(ctx, if (top) "Top line" else "Bottom line", status.on(top), true) { status.setOn(top, !status.on(top)); changed() }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(ROW))
            })
            if (status.on(top)) body.addView(places(top))
        }
        body.addView(View(ctx), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        body.addView(Design.rowRule(ctx))
        if (TICKING.any { status.zoneOf(it) != null }) body.addView(updates())
        body.addView(Design.switchRow(ctx, "Progress line at the bottom", prefs.showProgressLine, true) { prefs.showProgressLine = !prefs.showProgressLine; build() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(ROW))
        })
        body.addView(button("Reset to default", filled = false) { reset() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(Design.TAP_DP)).apply { setMargins(d(SIDE), d(4f), d(SIDE), d(SIDE)) }
        })
    }

    /** A line's three places, Left, Center and Right, each a box naming what is there; a tap opens its page. */
    private fun places(top: Boolean): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(d(SIDE), 0, d(SIDE), d(14f))
        for ((i, zone) in StatusZone.bar(top).withIndex()) addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(Design.text(ctx, SIDES[i], 13f, 500).apply { setPadding(0, 0, 0, d(6f)) })
            val items = status.items(zone)
            addView(Design.text(ctx, if (items.isEmpty()) "Nothing" else items.joinToString(", ") { it.label }, 15f, 400).apply {
                tag = zone; contentDescription = placeName(zone)
                gravity = Gravity.CENTER; maxLines = 3; ellipsize = TextUtils.TruncateAt.END
                setPadding(d(8f), d(6f), d(8f), d(6f)); minHeight = d(PLACE_H)
                background = box(filled = false)
                setOnClickListener { openPlace(zone) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = d(GAP) })
    }

    /**
     * When the clock and the battery are drawn (one choice for both): every minute, as they always were, or only with the
     * next page (and when the menu opens), so a page at rest is never repainted by the minute (Prefs.clockWithTurns).
     */
    private fun updates(): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(d(SIDE), 0, d(SIDE), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(ROW))
        addView(Design.text(ctx, "Clock and battery", 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = d(12f) })
        addView(Design.segmented(ctx, listOf("Every minute", "With page turns"), if (prefs.clockWithTurns) 1 else 0) { i ->
            if (prefs.clockWithTurns != (i == 1)) { prefs.clockWithTurns = i == 1; build() }
        }, LinearLayout.LayoutParams(0, d(Design.TAP_DP), 1.6f))
    }

    // ------------------------------------------------------------------ a place's page

    /** Back and the page's name, in place of nothing: the sheet's own head stays over it. */
    private fun pageHead(name: String): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(d(8f), 0, d(SIDE), 0)
        addView(Design.IconButton(ctx, Design.Icon.BACK, 22f, Design.TAP_DP, Design.TAP_DP).apply { contentDescription = "Back"; setOnClickListener { back() } })
        addView(Design.text(ctx, name, 17f, 500).apply { setPadding(d(6f), 0, 0, 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(ROW))
    }

    private fun buildPlace(zone: StatusZone) {
        body.addView(pageHead(placeName(zone)))
        body.addView(Design.rowRule(ctx))
        val here = status.items(zone)
        val choices: List<StatusItem?> = listOf<StatusItem?>(null) + StatusItem.entries
        body.addView(grid(choices.map { item ->
            val chosen = if (item == null) here.isEmpty() else item in here
            choice(item, chosen, zone) { pick(zone, item, adding = false) }
        }))
        if (here.isNotEmpty() && StatusItem.entries.any { it !in here })
            body.addView(button("Add another item", filled = false) { adding = true; build() }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(Design.TAP_DP)).apply { setMargins(d(SIDE), d(GAP), d(SIDE), 0) }
            })
        if (here.isNotEmpty()) styles(here)
    }

    /** Adding to a place: the items not in it yet; a tap puts one after those there and goes back to the main page. */
    private fun buildAdd(zone: StatusZone) {
        body.addView(pageHead("Add to ${placeName(zone).lowercase()}"))
        body.addView(Design.rowRule(ctx))
        val here = status.items(zone)
        body.addView(grid(StatusItem.entries.filter { it !in here }.map { item -> choice(item, false, zone) { pick(zone, item, adding = true) } }))
    }

    /** Buttons two to a row, each a row of [ROW] dp. */
    private fun grid(buttons: List<View>): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; setPadding(d(SIDE), d(14f), d(SIDE), 0)
        for (row in buttons.chunked(2)) addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((i, b) in row.withIndex()) addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = d(GAP) })
            if (row.size == 1) addView(View(ctx), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = d(GAP) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(ROW)).apply { if (childCount > 0) topMargin = d(GAP) })
    }

    /**
     * One item to pick ([item] null: Nothing), filled when [chosen]. One shown in another place says where, as picking it
     * moves it from there.
     */
    private fun choice(item: StatusItem?, chosen: Boolean, zone: StatusZone, onPick: () -> Unit): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        tag = item ?: NOTHING; contentDescription = item?.label ?: "Nothing"
        isSelected = chosen
        background = box(chosen)
        setPadding(d(10f), 0, d(10f), 0)
        val colour = if (chosen) Design.PAPER else Design.INK
        addView(Design.text(ctx, item?.label ?: "Nothing", 15f, if (chosen) 500 else 400, colour).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        val at = item?.let { status.zoneOf(it) }
        if (at != null && at != zone) addView(Design.text(ctx, "In ${placeName(at).lowercase()}", 12.5f, 400, colour).apply { gravity = Gravity.CENTER; maxLines = 1; setPadding(0, d(3f), 0, 0) })
        setOnClickListener { onPick() }
    }

    /**
     * Each of the place's items' shade and size, two to a page (a place rarely holds more than one), with Previous, n of m
     * and Next when it holds more.
     */
    private fun styles(items: List<StatusItem>) {
        val pages = items.chunked(STYLES_PER_PAGE)
        stylePage = stylePage.coerceIn(0, pages.size - 1)
        for (item in pages[stylePage]) {
            body.addView(Design.text(ctx, item.label, 13f, 500).apply { setPadding(d(SIDE), d(14f), d(SIDE), d(8f)) })
            body.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(d(SIDE), 0, d(SIDE), 0)
                addView(Design.segmented(ctx, listOf(if (Design.dark) "White" else "Black", "Grey"), if (status.tone(item) == StatusTone.INK) 0 else 1) { i ->
                    status.setTone(item, if (i == 0) StatusTone.INK else StatusTone.GREY); changed()
                }.apply { layoutParams = LinearLayout.LayoutParams(0, d(Design.TAP_DP), 1f) })
                addView(sizeControl(item), LinearLayout.LayoutParams(0, d(Design.TAP_DP), 1f).apply { leftMargin = d(12f) })
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(Design.TAP_DP)))
        }
        if (pages.size > 1) body.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(d(SIDE), d(14f), d(SIDE), 0)
            addView(button("Previous", filled = false, enabled = stylePage > 0) { stylePage--; build() }, LinearLayout.LayoutParams(0, d(Design.TAP_DP), 1f))
            addView(Design.text(ctx, "${stylePage + 1} of ${pages.size}", 15f).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, d(Design.TAP_DP), 1f))
            addView(button("Next", filled = false, enabled = stylePage < pages.size - 1) { stylePage++; build() }, LinearLayout.LayoutParams(0, d(Design.TAP_DP), 1f))
        })
    }

    /**
     * Smaller, a sample, larger. The sample is "Aa" at the very pixel size and in the tone the line will use, so the size
     * is shown as it looks rather than as a number; either end's button goes faint and does nothing.
     */
    private fun sizeControl(item: StatusItem): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = box(filled = false, radius = 8f)
        val at = StatusLayout.SIZES.indexOf(status.size(item))
        fun step(icon: Design.Icon, name: String, can: Boolean, by: Int) = ImageView(ctx).apply {
            setImageDrawable(Design.IconDrawable(icon, d(20f), if (can) Design.INK else Design.DISABLED)); scaleType = ImageView.ScaleType.CENTER
            contentDescription = name; isEnabled = can
            if (can) setOnClickListener { if (status.step(item, by)) changed() }
        }
        fun rule() = View(ctx).apply { setBackgroundColor(Design.INK) }
        val stroke = d(1.5f).coerceAtLeast(1)
        addView(step(Design.Icon.MINUS, "Smaller", at > 0, -1), LinearLayout.LayoutParams(d(Design.TAP_DP), ViewGroup.LayoutParams.MATCH_PARENT))
        addView(rule(), LinearLayout.LayoutParams(stroke, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(TextView(ctx).apply {
            text = "Aa"; gravity = Gravity.CENTER; includeFontPadding = false; contentDescription = "Size sample"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, status.size(item).toFloat()); setTextColor(PageView.toneColour(status.tone(item), Design.dark))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        addView(rule(), LinearLayout.LayoutParams(stroke, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(step(Design.Icon.ADD, "Larger", at < StatusLayout.SIZES.size - 1, 1), LinearLayout.LayoutParams(d(Design.TAP_DP), ViewGroup.LayoutParams.MATCH_PARENT))
    }

    // ------------------------------------------------------------------ pieces

    /** Chosen: filled with ink. Not chosen: paper outlined in ink. */
    private fun box(filled: Boolean, radius: Float = 10f): GradientDrawable = GradientDrawable().apply {
        cornerRadius = Design.dpf(ctx, radius)
        setColor(if (filled) Design.INK else Design.PAPER)
        setStroke(d(1.5f).coerceAtLeast(1), Design.INK)
    }

    private fun button(label: String, filled: Boolean, enabled: Boolean = true, onClick: () -> Unit): TextView =
        Design.text(ctx, label, 15f, 500, if (!enabled) Design.DISABLED else if (filled) Design.PAPER else Design.INK).apply {
            gravity = Gravity.CENTER; maxLines = 1; contentDescription = label
            background = GradientDrawable().apply {
                cornerRadius = Design.dpf(ctx, 10f); setColor(if (filled) Design.INK else Design.PAPER)
                setStroke(d(1.5f).coerceAtLeast(1), if (enabled) Design.INK else Design.DISABLED)
            }
            isEnabled = enabled
            if (enabled) setOnClickListener { onClick() }
        }

    // ------------------------------------------------------------------ the preview

    /**
     * The status line as it will be drawn: a real PageView with sample words, as wide as the panel's page and scaled to
     * this view's width, the two bars at its top and foot and grey lines of "text" between. Its height is fixed, as tall
     * as the largest bars need, so a size step repaints the preview and moves nothing under it.
     */
    class Preview(ctx: Context, private val layout: () -> StatusLayout, private val progressLine: () -> Boolean) : View(ctx) {
        /** the page drawn small; laid out once at the panel's page width */
        val page = PageView(ctx)
        /** the reading page is the whole panel */
        private val pageW = ctx.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Design.OUTLINE; style = Paint.Style.STROKE; strokeWidth = 2f }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Design.HAIRLINE; strokeWidth = 8f; strokeCap = Paint.Cap.ROUND }

        init {
            contentDescription = "Preview"
            page.measure(MeasureSpec.makeMeasureSpec(pageW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(PAGE_H, MeasureSpec.EXACTLY))
            page.layout(0, 0, pageW, PAGE_H)
            update()
        }

        /** The line from the layout again, and one repaint. */
        fun update() {
            val l = layout()
            page.dark = Design.dark
            page.progress = if (progressLine()) 0.35f else -1f
            page.setStatus(l, l.texts(SAMPLE))
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, (PAGE_H * w / pageW.toFloat()).roundToInt())
        }

        override fun onDraw(c: Canvas) {
            val s = width / pageW.toFloat()
            val box = RectF(1f, 1f, width - 1f, height - 1f); val r = Design.dpf(context, 10f)
            c.save()
            c.clipPath(Path().apply { addRoundRect(box, r, r, Path.Direction.CW) })
            c.scale(s, s)
            page.draw(c)
            val b = PageView.bands(layout())
            val left = PageView.INSET; val right = pageW - PageView.INSET
            val end = PAGE_H - b.bottom - 20f
            var y = b.top + 30f
            while (y < end) { c.drawLine(left, y, if (y + 32f >= end) left + (right - left) * 0.6f else right, y, line); y += 32f }
            c.restore()
            c.drawRoundRect(box, r, r, frame)
        }

        companion object {
            /**
             * the sample page's height, page pixels: both bars at the largest size, and room for a line or two between
             * (70 px again: the bars pinned to their edges are shorter at the large sizes than the ones that grew in
             * proportion, and the sheet has the room).
             */
            val PAGE_H: Int = PageView.bands(StatusLayout.empty().move(StatusItem.CLOCK, StatusZone.TOP_LEFT).move(StatusItem.PAGE, StatusZone.BOTTOM_LEFT)
                .setSize(StatusItem.CLOCK, StatusLayout.SIZES.last()).setSize(StatusItem.PAGE, StatusLayout.SIZES.last())).let { it.top + it.bottom + 70 }
            /** what the preview's items say */
            val SAMPLE = StatusFacts(clock = "12:54 PM", battery = "84%", title = "Book title", chapter = "3", page = 96, pages = 270, percent = 35, chapterLeft = "12 min left", bookLeft = "3 h 40 min left")
        }
    }

    companion object {
        private const val SIDE = 20f
        private const val GAP = 8f
        /** a row: a switch, a page's head, a row of buttons, dp */
        private const val ROW = 56f
        /** a place's box at its smallest, dp */
        private const val PLACE_H = 64f
        private const val STYLES_PER_PAGE = 2
        /** the tag of the Nothing button */
        const val NOTHING = "nothing"
        /** the items drawn by the minute's tick, whose updates can wait for the next page instead */
        private val TICKING = setOf(StatusItem.CLOCK, StatusItem.BATTERY)
        private val SIDES = listOf("Left", "Center", "Right")

        /** "Top left" .. "Bottom right", as the sheet names the places. */
        fun placeName(z: StatusZone): String = (if (z.top) "Top " else "Bottom ") + when (StatusZone.bar(z.top).indexOf(z)) { 0 -> "left"; 1 -> "center"; else -> "right" }
    }
}
