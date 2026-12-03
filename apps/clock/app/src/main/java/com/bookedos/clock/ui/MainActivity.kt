// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.clock.engine.Stopwatches
import com.bookedos.clock.engine.Timers
import com.bookedos.clock.model.Store

/**
 * The app: four pages behind a tab bar at the foot, Alarms, Clock, Timer and Stopwatch, with the settings
 * behind the sliders in the header.
 *
 * Page geometry (plan section 2): a 56 dp header, the page (its display at the top, a paged body under it), the page's
 * main action in a fixed 64 dp area directly above the 64 dp tab bar, and the tab bar. The action area is the same place
 * on every page that has one, so "add" or "start" is never a bare + that means something else on the next tab.
 *
 * One window. The pages swap in place and the editors are sheets laid over the page inside the same window,
 * so nothing here opens or closes a window of its own (the source of every ghost this panel has shown).
 */
class MainActivity : Activity() {

    companion object {
        const val EXTRA_TAB = "tab"
        /** Open the alarm editor on a new alarm (the AlarmClock API's SET_ALARM with no time). */
        const val EXTRA_NEW_ALARM = "new_alarm"
        const val TAB_ALARMS = 0
        const val TAB_CLOCK = 1
        const val TAB_TIMER = 2
        const val TAB_STOPWATCH = 3
        private val TAB_NAMES = listOf("Alarms", "Clock", "Timer", "Stopwatch")
        private val TAB_ICONS = listOf(Design.Icon.ALARM, Design.Icon.CLOCK, Design.Icon.TIMER, Design.Icon.STOPWATCH)
        const val REQ_EXPORT = 7
    }

    lateinit var store: Store; private set
    /** The pages' channel to the e-ink daemon, for digits that change by themselves (see [Panel]). */
    lateinit var panel: Panel; private set
    private lateinit var root: FrameLayout
    private lateinit var title: TextView
    private lateinit var actions: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var column: LinearLayout
    /** The fixed action area above the tab bar; holds the shown page's [Page.action], hidden when it has none. */
    private lateinit var actionSlot: FrameLayout
    private lateinit var tabBar: LinearLayout
    private lateinit var pages: List<Page>
    private var tab = TAB_ALARMS
    private var resumed = false
    private val sheets = ArrayList<View>()

    private val onChange: () -> Unit = { if (resumed) page().render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.get(this)
        panel = Panel(this) { resumed && sheets.isEmpty() }
        pages = listOf(AlarmsPage(this), ClockPage(this), TimerPage(this), StopwatchPage(this))

        root = FrameLayout(this).apply { setBackgroundColor(Design.PAPER) }
        column = Design.vertical(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val head = Design.horizontal(this).apply {
            setBackgroundColor(Design.PAPER)
            setPadding(Design.dp(context, 20f), 0, Design.dp(context, 6f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, Design.HEADER_DP))
        }
        title = Design.text(this, "", 24f, 700).apply { layoutParams = Design.weighted() }
        actions = Design.horizontal(this)
        head.addView(title); head.addView(actions)
        head.addView(Design.iconButton(this, Design.Icon.SETTINGS, 23f) { openSheet(SettingsSheet(this)) })
        column.addView(head)
        content = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        column.addView(content)
        actionSlot = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, Design.ACTION_DP))
        }
        column.addView(actionSlot)
        column.addView(Design.hairline(this))
        tabBar = Design.horizontal(this).apply {
            setBackgroundColor(Design.CHROME)
            setPadding(Design.dp(context, 8f), Design.dp(context, 6f), Design.dp(context, 8f), Design.dp(context, 6f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, Design.TABS_DP))
        }
        column.addView(tabBar)
        root.addView(column)
        Design.insetForSystemBars(root)
        setContentView(root)
        Design.holdKeyFocus(root)

        tab = intent.getIntExtra(EXTRA_TAB, getPreferences(MODE_PRIVATE).getInt("tab", TAB_ALARMS)).coerceIn(0, 3)
        show(tab)
        handleExtras(intent)
        askForNotifications()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasExtra(EXTRA_TAB)) { closeAllSheets(); show(intent.getIntExtra(EXTRA_TAB, tab).coerceIn(0, 3)) }
        handleExtras(intent)
    }

    private fun handleExtras(i: Intent) {
        if (i.getBooleanExtra(EXTRA_NEW_ALARM, false)) {
            i.removeExtra(EXTRA_NEW_ALARM)
            if (tab != TAB_ALARMS) show(TAB_ALARMS)
            openSheet(AlarmEditor(this, null))
        }
    }

    override fun onResume() {
        super.onResume()
        // The timer and stopwatch against the clocks now (R2), in case the app is opened before the boot broadcast ran.
        Timers.settle(this); Stopwatches.settle(this)
        resumed = true
        store.observe(onChange)
        page().render(); page().onShow()
        sheets.lastOrNull()?.let { (it as? Refreshable)?.refresh() }
    }

    override fun onPause() {
        resumed = false
        store.forget(onChange)
        page().onHide()
        super.onPause()
    }

    /** Going to the background: a running stopwatch writes its reading down (R2's checkpoint). */
    override fun onStop() {
        Stopwatches.checkpoint(this)
        super.onStop()
    }

    fun page(): Page = pages[tab]

    fun show(t: Int) {
        if (resumed) page().onHide()
        tab = t
        getPreferences(MODE_PRIVATE).edit().putInt("tab", t).apply()
        content.removeAllViews()
        content.addView(page().view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        title.text = page().title
        actions.removeAllViews()
        page().actions(actions)
        actionSlot.removeAllViews()
        page().action?.let { a -> (a.parent as? ViewGroup)?.removeView(a); actionSlot.addView(a) }
        actionSlot.visibility = if (page().action != null) View.VISIBLE else View.GONE
        buildTabs()
        page().render()
        if (resumed) page().onShow()
    }

    private fun buildTabs() {
        tabBar.removeAllViews()
        TAB_NAMES.forEachIndexed { i, name ->
            val on = i == tab
            tabBar.addView(Design.vertical(this).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i > 0) leftMargin = Design.dp(context, 6f)
                }
                background = if (on) Design.rounded(context, Design.INK, null, 14f) else null
                isClickable = true
                contentDescription = name
                setOnClickListener { if (i != tab) show(i) }
                isSelected = on
                addView(ImageView(context).apply {
                    setImageDrawable(Design.IconDrawable(TAB_ICONS[i], Design.dp(context, 22f), if (on) Design.PAPER else Design.INK))
                    layoutParams = LinearLayout.LayoutParams(Design.dp(context, 22f), Design.dp(context, 22f))
                })
                addView(Design.text(context, name, 13f, if (on) 700 else 500, if (on) Design.PAPER else Design.INK).apply {
                    gravity = Gravity.CENTER          // under its icon, not against the cell's left edge
                    setPadding(0, Design.dp(context, 4f), 0, 0)
                })
            })
        }
    }

    // ------------------------------------------------------------------ sheets

    /**
     * A sheet over the page, in this window. What it covers loses input and accessibility focus until it closes (plan
     * section 8: sheet focus isolation), so a key or a screen reader cannot reach the page under it.
     */
    fun openSheet(v: View) {
        hideKeyboard()
        sheets += v
        root.addView(v)
        isolate()
    }

    private fun isolate() {
        val covered = sheets.isNotEmpty()
        column.importantForAccessibility = if (covered) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        column.descendantFocusability = if (covered) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        for (s in sheets.dropLast(1)) {
            s.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            (s as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        sheets.lastOrNull()?.let { s ->
            s.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            (s as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
    }

    fun closeSheet() {
        val v = sheets.removeLastOrNull() ?: return
        hideKeyboard()
        (v as? Closable)?.onClosed()
        root.removeView(v)
        isolate()
        sheets.lastOrNull()?.let { (it as? Refreshable)?.refresh() } ?: page().render()
    }

    /** The page buttons page the list on the page in front (not the volume keys, which stay the system's). */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val d = when (keyCode) { KeyEvent.KEYCODE_PAGE_DOWN -> 1; KeyEvent.KEYCODE_PAGE_UP -> -1; else -> 0 }
        if (d != 0 && sheets.isEmpty() && page().pageBy(d)) return true
        return super.onKeyDown(keyCode, event)
    }

    // ------------------------------------------------------------------ lap export

    /** The system's create-document screen for the laps file (a platform picker, which the plan allows). */
    fun exportLaps(name: String) {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/csv").putExtra(Intent.EXTRA_TITLE, name), REQ_EXPORT)
        } catch (_: Exception) { (pages[TAB_STOPWATCH] as StopwatchPage).exported(null) }
    }

    @Deprecated("the platform's result path, kept: no AndroidX here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_EXPORT && resultCode == RESULT_OK) (pages[TAB_STOPWATCH] as StopwatchPage).exported(data?.data)
    }

    private fun closeAllSheets() { while (sheets.isNotEmpty()) closeSheet() }

    fun hideKeyboard() {
        currentFocus?.let { getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0); it.clearFocus() }
    }

    @Deprecated("the platform's back path; the manifest keeps it in force (enableOnBackInvokedCallback=false)")
    override fun onBackPressed() {
        if (sheets.isNotEmpty()) closeSheet() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    /**
     * Alarms ring whatever this answer is (the ring service is a foreground service, and the ring screen is started
     * directly). Notifications add the missed-alarm notice and the running timer in the shade. Baked into the image
     * the permission is granted in advance, so this only ever asks on a hand-installed copy.
     */
    private fun askForNotifications() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    /** A sheet that redraws from the store when it comes back to the top. */
    interface Refreshable { fun refresh() }
    /** A sheet that needs to let go of something (a playing preview) when it closes. */
    interface Closable { fun onClosed() }

    /** One of the four pages. */
    abstract class Page(val host: MainActivity) {
        abstract val title: String
        abstract val view: View
        /** Icon buttons for the header, left of the settings. */
        open fun actions(bar: LinearLayout) {}
        /** The page's row in the fixed action area above the tabs, or null for none. Built once; the page refills it. */
        open val action: View? = null
        /** Page its list by [d] (the page buttons); false if there is nothing to page. */
        open fun pageBy(d: Int): Boolean = false
        /** Redraw from the store. */
        abstract fun render()
        /** On screen and in front: start any ticking. */
        open fun onShow() {}
        open fun onHide() {}
    }
}
