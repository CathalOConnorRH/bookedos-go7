// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Sheets in the same window: an app's own decisions and editors are laid over the page inside this frame, never in a
 * dialog (a window of its own leaves a ghost on the panel when it goes, and toasts and dialogs are out of the house
 * style). Platform permission, picker and share screens are the only other windows.
 *
 * Focus isolation: while a sheet is open, everything under it loses input, keyboard focus and accessibility focus
 * (descendants blocked and hidden from accessibility services), and gets them back when the sheet closes.
 */
class SheetHost(ctx: Context) : FrameLayout(ctx) {
    private val stack = ArrayList<View>()
    private val saved = HashMap<View, Pair<Int, Int>>()
    /** Called after a sheet closes and the page under it is in front again. */
    var onTopChanged: () -> Unit = {}

    init { setBackgroundColor(Palette.PAPER) }

    val isOpen: Boolean get() = stack.isNotEmpty()
    val top: View? get() = stack.lastOrNull()

    /** The page: the frame's first child, under every sheet. */
    fun setContent(v: View) {
        closeAll()
        removeAllViews()
        addView(v, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    fun open(sheet: View) {
        hideKeyboard()
        for (i in 0 until childCount) isolate(getChildAt(i))
        stack += sheet
        addView(sheet, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sheet.isClickable = true          // taps never fall through to the page
    }

    fun close() {
        val v = stack.removeLastOrNull() ?: return
        hideKeyboard()
        (v as? Sheet)?.onClosed?.invoke()
        removeView(v)
        val under = if (childCount > 0) getChildAt(childCount - 1) else null
        under?.let { restore(it) }
        onTopChanged()
    }

    fun closeAll() { while (stack.isNotEmpty()) close() }

    /** The back key: closes the top sheet and says so, or false when there is none. */
    fun onBack(): Boolean { if (stack.isEmpty()) return false; close(); return true }

    /**
     * An in-window confirm for a decision the app owns: [message], then fixed [confirm] and Cancel at the foot.
     */
    fun confirm(title: String, message: String, confirm: String, onConfirm: () -> Unit) {
        val s = Sheet(context, title, onCloseTap = { close() })
        s.body.addView(Ui.text(context, message, Ui.BODY_SP).apply {
            setPadding(Ui.dp(context, Ui.MARGIN_DP), Ui.dp(context, 20f), Ui.dp(context, Ui.MARGIN_DP), Ui.dp(context, 20f))
        })
        s.footer(confirm) { close(); onConfirm() }
        open(s)
    }

    private fun isolate(v: View) {
        if (saved.containsKey(v)) return
        val focus = (v as? ViewGroup)?.descendantFocusability ?: ViewGroup.FOCUS_BEFORE_DESCENDANTS
        saved[v] = v.importantForAccessibility to focus
        v.findFocus()?.clearFocus()
        v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        (v as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }

    private fun restore(v: View) {
        val (a11y, focus) = saved.remove(v) ?: return
        v.importantForAccessibility = a11y
        (v as? ViewGroup)?.descendantFocusability = focus
    }

    /** True while [v] (a page or a lower sheet) is cut off from input by a sheet over it. */
    fun isIsolated(v: View): Boolean = saved.containsKey(v)

    private fun hideKeyboard() {
        val f = findFocus() ?: return
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(f.windowToken, 0)
        f.clearFocus()
    }
}

/**
 * A sheet: a header with its title and a close, a body, and an optional fixed foot with Confirm and Cancel. The body
 * scrolls by drag only when large type needs it; it never flings. A sheet that holds a [PagedListView] passes
 * [scrolls] false: the body then fills the sheet and the list pages.
 */
open class Sheet(ctx: Context, title: String, scrolls: Boolean = true, private val onCloseTap: () -> Unit) : LinearLayout(ctx) {
    val body: LinearLayout = Ui.vertical(ctx)
    private val foot: LinearLayout = Ui.horizontal(ctx).apply {
        setPadding(Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 10f), Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 14f))
        layoutParams = Ui.matchWrap()
        visibility = View.GONE
    }
    /** Called when the host takes the sheet down, however it was closed. */
    var onClosed: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(Palette.PAPER)
        isClickable = true
        val head = Ui.horizontal(ctx).apply {
            setBackgroundColor(Palette.CHROME)
            setPadding(Ui.dp(ctx, Ui.MARGIN_DP), 0, Ui.dp(ctx, 6f), 0)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, Ui.HEADER_DP))
            addView(Ui.text(ctx, title, 20f, 700).apply { layoutParams = Ui.weighted(); maxLines = 1; isAccessibilityHeading = true })
            addView(Ui.iconButton(ctx, Icon.CLOSE, "Close") { onCloseTap() })
        }
        addView(head)
        addView(Ui.hairline(ctx))
        if (scrolls) addView(NoFlingScroll(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
            addView(body)
            layoutParams = Ui.fill()
        }) else addView(body.apply { layoutParams = Ui.fill() })
        addView(foot)
    }

    /** The fixed foot: Cancel (closes) and [confirm] (filled). */
    fun footer(confirm: String, cancel: String = "Cancel", onConfirm: () -> Unit) {
        foot.removeAllViews(); foot.visibility = View.VISIBLE
        foot.addView(Ui.button(context, cancel, false) { onCloseTap() })
        foot.addView(Ui.button(context, confirm, true) { onConfirm() }.apply {
            (layoutParams as LayoutParams).leftMargin = Ui.dp(context, 12f)
        })
    }

    /** A plain row in the body: a label, an optional line under it, the whole row the target. */
    fun row(label: String, sub: String = "", right: View? = null, onClick: (() -> Unit)? = null): LinearLayout =
        Rows.row(context, label, sub, right, onClick).also { body.addView(it) }

    private class NoFlingScroll(ctx: Context) : ScrollView(ctx) {
        override fun fling(velocityY: Int) {}
    }
}

/** List and settings rows: 60 dp at least, 20 dp margins, the whole row the target. */
object Rows {
    fun row(ctx: Context, label: String, sub: String = "", right: View? = null, onClick: (() -> Unit)? = null): LinearLayout =
        Ui.horizontal(ctx).apply {
            setPadding(Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 10f), Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 10f))
            minimumHeight = Ui.dpText(ctx, 60f)
            layoutParams = Ui.matchWrap()
            if (onClick != null) { isClickable = true; isFocusable = true; setOnClickListener { onClick() } }
            addView(Ui.vertical(ctx).apply {
                layoutParams = Ui.weighted()
                addView(Ui.text(ctx, label, Ui.BODY_SP))
                if (sub.isNotEmpty()) addView(Ui.text(ctx, sub, Ui.SMALL_SP).apply { setPadding(0, Ui.dp(ctx, 4f), 0, 0) })
            })
            if (right != null) addView(right)
        }

    /**
     * An on and off switch: the track fills with ink when on. One view, so a flip is one small update; it reports its
     * state to accessibility as a switch.
     */
    class Toggle(ctx: Context, on: Boolean, private val label: String) : View(ctx) {
        var on: Boolean = on
            set(v) { if (field != v) { field = v; invalidate() } }
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val r = android.graphics.RectF()
        init {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 52f), Ui.dp(ctx, 30f))
            contentDescription = label
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Switch::class.java.name
                    @Suppress("DEPRECATION") run { info.isCheckable = true; info.isChecked = this@Toggle.on }
                }
            }
        }
        override fun onDraw(c: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val line = Ui.dpf(context, 1.5f)
            r.set(line / 2, line / 2, w - line / 2, h - line / 2)
            p.style = android.graphics.Paint.Style.FILL; p.color = if (on) Palette.INK else Palette.PAPER
            c.drawRoundRect(r, h / 2, h / 2, p)
            p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = line; p.color = Palette.INK
            c.drawRoundRect(r, h / 2, h / 2, p)
            val knob = h / 2 - Ui.dpf(context, 5f)
            p.style = android.graphics.Paint.Style.FILL; p.color = if (on) Palette.PAPER else Palette.INK
            c.drawCircle(if (on) w - h / 2 else h / 2, h / 2, knob, p)
        }
    }
}
