// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.bookedos.adblock.core.Mode
import com.bookedos.adblock.core.Recent
import com.bookedos.adblock.core.Rules
import com.bookedos.adblock.core.Sources
import com.bookedos.adblock.core.Status
import com.bookedos.ui.ActionRow
import com.bookedos.ui.DaemonRegion
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Icon
import com.bookedos.ui.IconDrawable
import com.bookedos.ui.PagedListView
import com.bookedos.ui.Palette
import com.bookedos.ui.Rows
import com.bookedos.ui.Sheet
import com.bookedos.ui.SheetHost
import com.bookedos.ui.Ui

/**
 * Blocker: ads and trackers blocked on this device by its own DNS filter (FilterService), no router involved.
 *
 * One main page, made simple for anyone (2026-11-17: "too complex for an end user"; the fuller agreed
 * design was cut down to this):
 * - at the top, On or Off with the switch, and one line;
 * - two boxes, Blocked and Allowed, each with today's count; the chosen one is filled, and its list is right under it,
 *   newest first, paged; it keeps itself current;
 * - tap a name: a sheet with one button, Allow or Block (or Remove your own rule), and Cancel;
 * - at the foot, Pause 15 min (or Resume, or Turn on);
 * - Settings (top right): the block lists, your own blocks and allows, Clear logs.
 * Ink on paper, no motion, no dialogs or toasts: what happened is a line on the page. No lock: no fingerprint sensor.
 */
class MainActivity : Activity() {
    enum class Page(val title: String) { HOME("Blocker"), SETTINGS("Settings"), LISTS("Block lists"), RULES("Your blocks and allows") }

    private lateinit var host: SheetHost
    private lateinit var header: HeaderView
    private lateinit var body: LinearLayout
    private lateinit var actions: ActionRow
    private lateinit var region: DaemonRegion
    var page = Page.HOME; private set
    /** The Home list shown: false = Blocked, true = Allowed. */
    var showAllowed = false; private set
    private var shown = false
    private var shape: String? = null
    /** A line about what just happened ("Allowed ads.example.com."), shown on the page until it changes. */
    private var said: String? = null
    private var tabs: LinearLayout? = null
    private var log: PagedListView<Recent.Entry>? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastLive = 0L
    private var lastTouch = 0L
    private val listener: () -> Unit = { if (shown) render() }
    private val back = OnBackInvokedCallback { navigateBack() }
    private val tick = Runnable { if (shown) render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        Blocker.init(this)
        header = HeaderView(this)
        body = Ui.vertical(this)
        actions = ActionRow(this)
        val root = Ui.vertical(this).apply {
            setBackgroundColor(Palette.PAPER)
            addView(header)
            addView(FrameLayout(this@MainActivity).apply { layoutParams = Ui.fill(); addView(body, FrameLayout.LayoutParams(-1, -1)) })
            addView(actions)
        }
        host = SheetHost(this).apply { setContent(root) }
        // the bars and the keyboard inset the host, so a sheet sits under the status bar and its foot above the keyboard
        Ui.insetForSystemBars(host)
        setContentView(host)
        region = DaemonRegion(this) { shown }
        region.attach()
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        page = savedInstanceState?.getString("page")?.let { runCatching { Page.valueOf(it) }.getOrNull() } ?: Page.HOME
        showAllowed = savedInstanceState?.getBoolean("allowed") ?: false
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("page", page.name); out.putBoolean("allowed", showAllowed) }

    override fun onResume() {
        super.onResume()
        shown = true; shape = null
        // the filter was wanted but is not running (the app was updated, or the process was ended): start it again
        if (Blocker.wanted && !Blocker.running && VpnService.prepare(this) == null) FilterService.start(this)
        Blocker.listen(listener)
        render()
    }

    override fun onPause() { super.onPause(); shown = false; Blocker.unlisten(listener); main.removeCallbacks(tick) }

    override fun onDestroy() { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back); super.onDestroy() }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean { lastTouch = SystemClock.uptimeMillis(); return super.dispatchTouchEvent(ev) }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val list = body.findPaged()
        if (!host.isOpen && list != null && list.onPageKey(keyCode)) return true
        return super.onKeyDown(keyCode, event)
    }

    private fun View.findPaged(): PagedListView<*>? {
        if (this is PagedListView<*>) return this
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).findPaged()?.let { return it }
        return null
    }

    @Deprecated("Activity result for Android's VPN OK")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_VPN) return
        if (resultCode == RESULT_OK) turnOn() else { said = "Not turned on: Android needs your OK first."; shape = null; render() }
    }

    // ------------------------------------------------------------------ pages

    fun open(p: Page) { page = p; said = null; shape = null; render() }

    fun navigateBack() {
        if (host.onBack()) return
        when (page) {
            Page.HOME -> finish()
            Page.SETTINGS -> open(Page.HOME)
            Page.LISTS, Page.RULES -> open(Page.SETTINGS)
        }
    }

    /**
     * Rebuilds the page when its shape changed (state, page, tab, rules, lists). Traffic only changes the two counts and
     * the list: those are updated in place, at most every 10 s, and never while a finger is on the screen.
     */
    fun render() {
        val now = System.currentTimeMillis()
        val mode = Blocker.mode(now)
        val key = listOf(page, showAllowed, mode, Blocker.list.size, Blocker.syncing, Blocker.listUpdated, Blocker.listProblem, Blocker.privateDns,
            Blocker.offWhy, Blocker.pausedUntil, said, Blocker.rules, Sources.ALL.map { Blocker.sourceOn(it) }).toString()
        if (key == shape) { live(now); return }
        shape = key
        header.setTitle(page.title)
        header.setNavigation("Back") { navigateBack() }
        header.clearActions()
        body.removeAllViews(); tabs = null; log = null
        when (page) {
            Page.HOME -> home(mode, now)
            Page.SETTINGS -> settingsPage(now)
            Page.LISTS -> listsPage(now)
            Page.RULES -> rulesPage()
        }
        lastLive = now
        // paused: show the blocking state again when the pause ends
        main.removeCallbacks(tick)
        if (mode == Mode.PAUSED) main.postDelayed(tick, Blocker.pausedUntil - now + 500)
    }

    /** Home only: the two counts and the list, kept current in place (one small panel update each, at most every 10 s). */
    private fun live(now: Long) {
        if (page != Page.HOME) return
        val wait = 10_000 - (now - lastLive)
        val touched = SystemClock.uptimeMillis() - lastTouch < 3_000
        if (wait > 0 || touched) { main.removeCallbacks(tick); main.postDelayed(tick, maxOf(wait, 3_000)); return }
        lastLive = now
        tabs?.let { t -> fillTabs(t, now); t.post { region.region(t) } }
        log?.let { l ->
            val items = entries(now)
            if (items != l.tag) { l.tag = items; l.setItems(items); l.post { region.region(l) } }
        }
    }

    // ------------------------------------------------------------------ building blocks

    private val m get() = Ui.dp(this, Ui.MARGIN_DP)

    private fun section(top: Float = 0f): LinearLayout = Ui.vertical(this).apply { setPadding(m, Ui.dp(context, top), m, 0); body.addView(this) }

    private fun heading(s: String, line: String) = section(12f).apply {
        addView(Ui.text(context, s, 26f, 700).apply { isAccessibilityHeading = true; maxLines = 3 })
        addView(Ui.text(context, line, Ui.BODY_SP).apply { setLineSpacing(0f, 1.2f) }, Ui.matchWrap().apply { topMargin = Ui.dp(context, 8f) })
    }

    /** An outlined box: something to know now (why it is off, what a tap just did). */
    private fun notice(s: String?) {
        if (s.isNullOrEmpty()) return
        section(12f).addView(Ui.text(this, s, Ui.BODY_SP, 500).apply {
            setPadding(Ui.dp(context, 14f), Ui.dp(context, 10f), Ui.dp(context, 14f), Ui.dp(context, 10f))
            background = Ui.rounded(context, Palette.PAPER, Palette.INK, 10f, 2f)
            setLineSpacing(0f, 1.2f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
    }

    private fun chevron(): View = android.widget.ImageView(this).apply {
        setImageDrawable(IconDrawable(Icon.NEXT, Ui.dp(context, 22f), Palette.INK))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun rule() = body.addView(Ui.hairline(this).apply { (layoutParams as? LinearLayout.LayoutParams)?.setMargins(m, 0, m, 0) })

    // ------------------------------------------------------------------ Home

    private fun home(mode: Mode, now: Long) {
        // the full 48 dp target (the shared header draws worded buttons 40 dp tall)
        header.addText("Settings") { open(Page.SETTINGS) }.apply { layoutParams = layoutParams.apply { height = Ui.dpText(context, Ui.TAP_DP) } }
        // the state and the switch, in one row: tap anywhere on it to switch
        val (title, line) = Status.words(mode, Blocker.list.size, Blocker.pausedUntil, Blocker.privateDns, Blocker.offWhy.takeIf { !Blocker.wanted })
        val on = Blocker.wanted && mode != Mode.OFF
        body.addView(Ui.horizontal(this).apply {
            setPadding(m, Ui.dp(context, 12f), m, Ui.dp(context, 4f))
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            setOnClickListener { if (on) turnOff() else askToTurnOn() }
            addView(Ui.vertical(context).apply {
                layoutParams = Ui.weighted()
                addView(Ui.text(context, title, 26f, 700).apply { isAccessibilityHeading = true; maxLines = 2 })
                addView(Ui.text(context, line, Ui.SMALL_SP).apply { setLineSpacing(0f, 1.15f); maxLines = 4 }, Ui.matchWrap().apply { topMargin = Ui.dp(context, 4f) })
            })
            addView(Rows.Toggle(context, on, "Blocker").apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = Ui.dp(context, 16f) })
        })
        notice(said)
        // the two boxes: Blocked and Allowed, today's counts; the chosen one is filled and its list is below
        val t = Ui.horizontal(this).apply { setPadding(m, Ui.dp(context, 14f), m, Ui.dp(context, 8f)) }
        fillTabs(t, now); tabs = t; body.addView(t)
        val list = PagedListView<Recent.Entry>(this, 64f) { e, _ ->
            Rows.row(this, e.name, "${if (e.count == 1) "Once, " else "${Status.count(e.count)} times, last "}${Status.whenShort(e.last, now)}", chevron()) { nameSheet(e) }
        }.apply {
            emptyText = when {
                !Blocker.running -> "Turn Blocker on to start."
                mode == Mode.PAUSED -> "Paused: lookups are not checked, so none are listed until ${Status.time(Blocker.pausedUntil)}."
                showAllowed -> "Names show here as apps look them up."
                else -> "Nothing blocked yet. Blocked names show here."
            }
            layoutParams = Ui.fill(); hideSinglePage = true
        }
        val items = entries(now)
        list.tag = items
        body.addView(list); list.setItems(items, PagedListView.Place.FIRST); log = list
        when (mode) {
            Mode.OFF -> actions.set(ActionRow.Action("Turn on", filled = true) { askToTurnOn() })
            Mode.PAUSED -> actions.set(ActionRow.Action("Resume", filled = true) { Blocker.pausedUntil = 0; said = null })
            else -> actions.set(ActionRow.Action("Pause 15 min") { Blocker.pausedUntil = System.currentTimeMillis() + PAUSE_MS; said = null })
        }
    }

    private fun entries(now: Long): List<Recent.Entry> = if (showAllowed) Blocker.allowedNames(now) else Blocker.recent.list()

    private fun fillTabs(t: LinearLayout, now: Long) {
        t.removeAllViews()
        val c = Blocker.today(now)
        listOf(false to ("Blocked" to c.blocked), true to ("Allowed" to c.allowed)).forEachIndexed { i, (allowed, lc) ->
            val chosen = allowed == showAllowed
            val fg = if (chosen) Palette.PAPER else Palette.INK
            t.addView(Ui.vertical(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = Ui.dp(context, 12f) }
                setPadding(Ui.dp(context, 16f), Ui.dp(context, 10f), Ui.dp(context, 16f), Ui.dp(context, 12f))
                minimumHeight = Ui.dp(context, Ui.TAP_DP)
                background = Ui.rounded(context, if (chosen) Palette.INK else Palette.PAPER, Palette.INK, 10f, 1.5f)
                isClickable = true; isFocusable = true; isSelected = chosen
                contentDescription = "${lc.first}, ${Status.count(lc.second)} today"
                setOnClickListener { if (!chosen) { showAllowed = allowed; said = null; shape = null; render() } }
                addView(Ui.text(context, lc.first, Ui.BODY_SP, 700, fg).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
                addView(Ui.digits(context, "${Status.count(lc.second)} today", 22f, 500, fg).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            })
        }
    }

    /** One name: what happened, and one thing to do about it. */
    private fun nameSheet(e: Recent.Entry) {
        val r = Blocker.rules
        val yourBlock = e.name in r.blocked
        val yourAllow = e.name in r.allowed
        val s = Sheet(this, if (showAllowed) "Allowed" else "Blocked", onCloseTap = { host.close() })
        s.body.addView(Ui.vertical(this).apply {
            setPadding(m, Ui.dp(context, 16f), m, Ui.dp(context, 8f))
            addView(Ui.text(context, e.name, 22f, 700))
            val times = if (e.count == 1) "once" else "${Status.count(e.count)} times"
            addView(Ui.text(context, "${if (showAllowed) "Allowed" else "Blocked"} $times, last ${Status.whenShort(e.last, System.currentTimeMillis())}.", Ui.BODY_SP),
                Ui.matchWrap().apply { topMargin = Ui.dp(context, 8f) })
            val what = when {
                !showAllowed && yourBlock -> "You blocked this name. Remove your block to let it through again."
                !showAllowed -> "Allow lets this name and the names under it through from now on."
                yourAllow -> "You allowed this name. Remove your allow to let the lists decide again."
                else -> "Block stops this name and the names under it from now on."
            }
            addView(Ui.text(context, what, Ui.BODY_SP).apply { setLineSpacing(0f, 1.2f) }, Ui.matchWrap().apply { topMargin = Ui.dp(context, 12f) })
        })
        val (label, act) = when {
            !showAllowed && yourBlock -> "Remove your block" to { Blocker.removeRule(e.name); "Removed your block on ${e.name}." }
            !showAllowed -> "Allow" to { Blocker.allow(e.name); "Allowed ${e.name}. It may take a minute to work." }
            yourAllow -> "Remove your allow" to { Blocker.removeRule(e.name); "Removed your allow on ${e.name}." }
            else -> "Block" to { Blocker.block(e.name); "Blocked ${e.name}. It may take a minute to work." }
        }
        s.footer(label) { said = act(); host.close(); shape = null; render() }
        host.open(s)
    }

    private fun askToTurnOn() {
        val i = VpnService.prepare(this)
        if (i == null) { turnOn(); return }
        @Suppress("DEPRECATION") runCatching { startActivityForResult(i, REQ_VPN) }
    }

    private fun turnOn() {
        Blocker.offWhy = null; Blocker.pausedUntil = 0; Blocker.wanted = true
        FilterService.start(this); ListJob.schedule(this)
        said = null; shape = null; render()
    }

    private fun turnOff() {
        Blocker.wanted = false; Blocker.offWhy = null
        FilterService.stop(this); ListJob.cancel(this)
        said = null; shape = null; render()
    }

    // ------------------------------------------------------------------ Settings

    private fun settingsPage(now: Long) {
        notice(said)
        section(8f)
        body.addView(Rows.row(this, "Block lists", listsLine(now), chevron()) { open(Page.LISTS) })
        rule()
        val r = Blocker.rules
        body.addView(Rows.row(this, "Your blocks and allows", if (r.blocked.isEmpty() && r.allowed.isEmpty()) "None" else "${r.blocked.size} blocked, ${r.allowed.size} allowed", chevron()) { open(Page.RULES) })
        rule()
        body.addView(Rows.row(this, "Clear logs", "Empties the Blocked and Allowed lists") {
            host.confirm("Clear logs?", "The Blocked and Allowed lists are emptied. Your blocks and allows stay.", "Clear") {
                Blocker.clearLogs(); said = "Logs cleared."; shape = null; render()
            }
        })
        rule()
        section(16f).addView(Ui.text(this, "Blocker checks the names apps look up, on this device only. Allowed names are kept for 24 hours. Not covered: apps with their own secure DNS, and other VPNs.", Ui.SMALL_SP).apply { setLineSpacing(0f, 1.2f) })
        about()
        actions.set()
    }

    /** The app's name and version and who made it, in a settings row's type. */
    private fun about() {
        section(28f).addView(Ui.text(this, "About", Ui.BODY_SP, 700).apply { isAccessibilityHeading = true })
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        section(10f).apply {
            addView(Ui.text(context, getString(R.string.app_name), Ui.BODY_SP))
            for (s in listOf("Version $version", "A BookedOS Development app, made in 2026"))
                addView(Ui.text(context, s, Ui.SMALL_SP).apply { setPadding(0, Ui.dp(context, 4f), 0, 0) })
        }
    }

    private fun listsLine(now: Long): String {
        if (Blocker.syncing) return "Updating…"
        if (Blocker.chosenSources.isEmpty()) return "No lists chosen"
        if (Blocker.downloadedSize == 0) return if (Blocker.listProblem.isNotEmpty()) Blocker.listProblem else "Not downloaded yet"
        return "${Status.count(Blocker.downloadedSize)} domains, updated ${Status.whenShort(Blocker.listUpdated, now)}"
    }

    // ------------------------------------------------------------------ Block lists

    private fun listsPage(now: Long) {
        heading(when {
            Blocker.syncing -> "Updating…"
            Blocker.chosenSources.isEmpty() -> "No lists chosen"
            Blocker.downloadedSize == 0 -> "Not downloaded yet"
            else -> "${Status.count(Blocker.downloadedSize)} domains"
        }, when {
            Blocker.chosenSources.isEmpty() -> "Only your own blocks apply. Choose a list to block ads and trackers."
            Blocker.downloadedSize == 0 -> "The lists download when you turn the blocker on, then once a day on Wi-Fi."
            else -> "Updated ${Status.whenShort(Blocker.listUpdated, now)}. The lists update once a day on Wi-Fi while the blocker is on."
        })
        notice(Blocker.listProblem.takeIf { it.isNotEmpty() }?.let { "$it (${Status.whenShort(Blocker.listProblemAt, now)})" })
        section(18f).addView(Ui.hairline(this))
        for (s in Sources.ALL) {
            val on = Blocker.sourceOn(s)
            body.addView(Rows.row(this, s.name, java.net.URI(s.url).host ?: "", Rows.Toggle(this, on, s.name)) {
                Blocker.setSource(s, !on)
                if (Blocker.chosenSources.isEmpty()) Blocker.dropDownloaded()
                said = null
            })
            rule()
        }
        section(16f).addView(Ui.text(this, "Each list comes straight from its publisher to this device. A change of lists takes effect at the next update.", Ui.SMALL_SP).apply { setLineSpacing(0f, 1.2f) })
        actions.set(ActionRow.Action(if (Blocker.syncing) "Updating…" else "Update now", filled = true, enabled = !Blocker.syncing && Blocker.chosenSources.isNotEmpty()) {
            Thread({ Blocker.sync() }, "list-now").start()
        })
    }

    // ------------------------------------------------------------------ Your blocks and allows

    private fun rulesPage() {
        val r = Blocker.rules
        notice(said)
        data class Item(val name: String, val blocked: Boolean)
        val items = r.blocked.map { Item(it, true) } + r.allowed.map { Item(it, false) }
        val list = PagedListView<Item>(this, 72f) { e, _ ->
            Rows.row(this, e.name, if (e.blocked) "Blocked by you" else "Allowed by you",
                Ui.button(this, "Remove", false, heightDp = Ui.TAP_DP, labelSp = 15f) {
                    Blocker.rules = Blocker.rules.remove(e.name); said = "Removed ${e.name}."; shape = null; render()
                }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpText(context, Ui.TAP_DP)) })
        }.apply {
            emptyText = "Nothing yet. Block a name the lists miss, or allow one they block. A name covers its subdomains."
            layoutParams = Ui.fill(); hideSinglePage = true
        }
        body.addView(list)
        list.setItems(items)
        actions.set(ActionRow.Action("Block a name") { askName(block = true) }, ActionRow.Action("Allow a name") { askName(block = false) })
    }

    /** The sheet for one name: typed or pasted (an address works: its host is taken), checked before it is kept. */
    private fun askName(block: Boolean) {
        val s = Sheet(this, if (block) "Block a name" else "Allow a name", onCloseTap = { hideKeyboard(); host.close() })
        val problem = Ui.text(this, "", Ui.SMALL_SP, 500).apply { visibility = View.GONE; setPadding(0, Ui.dp(context, 10f), 0, 0) }
        val field = EditText(this).apply {
            hint = "ads.example.com"; setSingleLine(); textSize = 18f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(Palette.INK); setHintTextColor(Palette.DISABLED)
            background = Ui.rounded(context, Palette.PAPER, Palette.INK, 10f, 1.5f)
            setPadding(Ui.dp(context, 14f), Ui.dp(context, 12f), Ui.dp(context, 14f), Ui.dp(context, 12f))
            gravity = Gravity.CENTER_VERTICAL
        }
        val keep = {
            val (next, c) = if (block) Blocker.rules.block(field.text.toString()) else Blocker.rules.allow(field.text.toString())
            when (c) {
                is Rules.Check.Bad -> { problem.text = c.why; problem.visibility = View.VISIBLE }
                is Rules.Check.Ok -> {
                    Blocker.rules = next; hideKeyboard(); host.close()
                    said = if (block) "Blocked ${c.name} and its subdomains." else "Allowed ${c.name} and its subdomains."
                    shape = null; render()
                }
            }
        }
        field.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { keep(); true } else false }
        s.body.addView(Ui.vertical(this).apply {
            setPadding(m, Ui.dp(context, 16f), m, Ui.dp(context, 8f))
            addView(Ui.text(context, if (block) "Blocks the name and everything under it, in every app." else "Lets the name and everything under it through, even when a list blocks it.", Ui.BODY_SP).apply { setLineSpacing(0f, 1.2f) })
            addView(field, Ui.matchWrap().apply { topMargin = Ui.dp(context, 14f) })
            addView(problem)
        })
        s.footer(if (block) "Block" else "Allow") { keep() }
        host.open(s)
        field.requestFocus()
        field.post { getSystemService(InputMethodManager::class.java).showSoftInput(field, 0) }
    }

    private fun hideKeyboard() { currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) } }

    companion object {
        private const val REQ_VPN = 7
        private const val PAUSE_MS = 15 * 60_000L
    }
}
