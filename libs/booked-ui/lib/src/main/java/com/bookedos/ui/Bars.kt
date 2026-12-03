// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The page header: a 56 dp row with the page title (24 sp) on the left and its buttons on the right. */
class HeaderView(ctx: Context) : LinearLayout(ctx) {
    private val title: TextView = Ui.text(ctx, "", Ui.TITLE_SP, 700).apply {
        layoutParams = Ui.weighted(); maxLines = 1
        isAccessibilityHeading = true
    }
    private val actions: LinearLayout = Ui.horizontal(ctx)
    /** The back arrow's slot, left of the title; hidden (and the header as it always was) until [setNavigation]. */
    private val navigation: LinearLayout = Ui.horizontal(ctx).apply { visibility = View.GONE }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Palette.PAPER)
        setPaddingRelative(Ui.dp(ctx, Ui.MARGIN_DP), 0, Ui.dp(ctx, 6f), 0)
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, Ui.HEADER_DP))
        addView(navigation); addView(title); addView(actions)
    }

    /**
     * The system pages' back arrow at the left of the title (Settings, setup), a 48 dp target. [onClick] null hides it.
     * [description] says where it goes, for accessibility ("Back", "Back to Update history").
     */
    fun setNavigation(description: String = "Back", onClick: (() -> Unit)?) {
        navigation.removeAllViews()
        if (onClick == null) {
            navigation.visibility = View.GONE
            setPaddingRelative(Ui.dp(context, Ui.MARGIN_DP), 0, Ui.dp(context, 6f), 0)
            return
        }
        navigation.visibility = View.VISIBLE
        setPaddingRelative(Ui.dp(context, 8f), 0, Ui.dp(context, 6f), 0)
        navigation.addView(Ui.iconButton(context, Icon.ARROW_BACK, description, sizeDp = 26f) { onClick() }.apply {
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info); info.className = android.widget.Button::class.java.name
                }
            }
        })
        (navigation.layoutParams as? LayoutParams)?.marginEnd = Ui.dp(context, 12f)
    }

    fun setTitle(s: CharSequence) { title.text = s }

    fun clearActions() = actions.removeAllViews()

    fun addIcon(icon: Icon, description: String, onClick: () -> Unit): ImageView =
        Ui.iconButton(context, icon, description) { onClick() }.also { actions.addView(it) }

    /** A worded header button, a full 48 dp target; [chosen] fills it (a mode that is on, such as Functions). */
    fun addText(label: String, chosen: Boolean = false, onClick: () -> Unit): View =
        Ui.button(context, label, chosen, heightDp = Ui.TAP_DP, labelSp = 15f) { onClick() }.also {
            it.layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpText(context, Ui.TAP_DP)).apply { rightMargin = Ui.dp(context, 6f) }
            actions.addView(it)
        }
}

/**
 * The action area: 60 to 64 dp directly above the tab bar, holding a page's main action (filled) and its others
 * (outlined), side by side with even widths.
 */
class ActionRow(ctx: Context) : LinearLayout(ctx) {
    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 6f), Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 6f))
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, Ui.ACTION_DP))
    }

    class Action(val label: String, val filled: Boolean = false, val icon: Icon? = null, val enabled: Boolean = true, val onClick: () -> Unit)

    fun set(vararg actions: Action) {
        removeAllViews()
        actions.forEachIndexed { i, a ->
            val b = Ui.button(context, a.label, a.filled, a.icon, heightDp = 50f, enabled = a.enabled, onClick = a.onClick)
            if (i > 0) (b.layoutParams as LayoutParams).leftMargin = Ui.dp(context, 12f)
            addView(b)
        }
        visibility = if (actions.isEmpty()) View.GONE else View.VISIBLE
    }
}

/**
 * The tab bar at the foot: 64 dp, one cell per page with its icon and name; the chosen tab is filled with ink and is
 * marked selected for accessibility too, so the state is never carried by fill alone.
 */
class TabBarView(ctx: Context) : LinearLayout(ctx) {
    class Tab(val label: String, val icon: Icon)

    private var tabs: List<Tab> = emptyList()
    var selected = 0; private set
    var onSelect: (Int) -> Unit = {}

    init {
        orientation = HORIZONTAL
        // plain paper with the header's hairline on top (2026-12-02, the owner: "why is there a grey background behind the
        // tabs"): the near-white CHROME fill read as a grey band on e-paper
        setBackgroundColor(Palette.PAPER)
        setWillNotDraw(false)
        setPadding(Ui.dp(ctx, 8f), Ui.dp(ctx, 6f), Ui.dp(ctx, 8f), Ui.dp(ctx, 6f))
        // 64 dp in all, its 6 dp padding inside it (the house rule; it was 76 dp until 2026-11-18)
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, Ui.TABS_DP))
    }

    private val line = android.graphics.Paint().apply { color = Palette.HAIRLINE }
    override fun onDraw(c: android.graphics.Canvas) { super.onDraw(c); c.drawRect(0f, 0f, width.toFloat(), maxOf(1f, resources.displayMetrics.density), line) }

    fun setTabs(list: List<Tab>, chosen: Int) { tabs = list; selected = chosen; build() }

    /** Fill [i] without telling the listener (the page is already shown). */
    fun select(i: Int) { if (i != selected) { selected = i; build() } }

    private fun build() {
        removeAllViews()
        tabs.forEachIndexed { i, t ->
            val on = i == selected
            val fg = if (on) Palette.PAPER else Palette.INK
            addView(Ui.vertical(context).apply {
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = Ui.dp(context, 6f) }
                background = if (on) Ui.rounded(context, Palette.INK, null, 14f) else null
                isClickable = true; isFocusable = true
                isSelected = on
                contentDescription = t.label
                setOnClickListener { if (i != selected) { selected = i; build(); onSelect(i) } }
                addView(ImageView(context).apply {
                    setImageDrawable(IconDrawable(t.icon, Ui.dp(context, 25f), fg))
                    layoutParams = LayoutParams(Ui.dp(context, 25f), Ui.dp(context, 25f))
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                addView(Ui.text(context, t.label, 13f, if (on) 700 else 500, fg).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, Ui.dp(context, 5f), 0, 0)
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                })
            })
        }
    }
}
