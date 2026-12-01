// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Editing the Quick Panel (2026-10-08, asked: "no massive list to keep clicking to change order. you click the pencil to
 * edit then there's a - symbol for each section, setting, app etc and can drag them around then there's an add button
 * that gives you all of the options with type to search").
 *
 * Two pages in one window. The panel as it is laid out ([PanelEditView]): a minus on every item, a held press lifts an
 * item and it is put where a bar shows, Add at the foot. Add: a search field over every option not on the panel (the
 * built-ins, then every app with its quick menu options and its Quick Settings tiles), a tap puts one on the panel and
 * comes back. Every change is kept at once; Done, or Back, opens the panel as it now is.
 */
class QuickPanelEditActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private var items = listOf<String>()
    private val ink get() = Ink.fg(this)
    private val paper get() = Ink.bg(this)

    private lateinit var editPage: View
    private lateinit var addPage: View
    private lateinit var board: PanelEditView
    private lateinit var search: EditText
    private lateinit var addList: LinearLayout
    private lateinit var addScroll: ScrollView
    private var adding = false

    private fun icon(item: PanelItem) = when (item) {
        PanelItem.STATUS -> R.drawable.ic_st_mode
        PanelItem.BRIGHTNESS -> R.drawable.ic_tile_bright
        PanelItem.WARMTH -> R.drawable.ic_qp_warm
        PanelItem.REFRESH -> R.drawable.ic_qp_refresh
        PanelItem.ROTATE -> R.drawable.ic_qp_rotate
        PanelItem.WIFI -> R.drawable.ic_qp_wifi
        PanelItem.BLUETOOTH -> R.drawable.ic_qp_bt
        PanelItem.AIRPLANE -> R.drawable.ic_qp_plane
        PanelItem.CLEAN -> R.drawable.ic_tile_clean
        PanelItem.EINK -> R.drawable.ic_drop
        PanelItem.SLEEP -> R.drawable.ic_tile_sleep
        PanelItem.POWER -> R.drawable.ic_tile_power
        PanelItem.SETTINGS -> R.drawable.ic_qp_settings
        PanelItem.NIGHT -> R.drawable.ic_qp_invert
        PanelItem.INK -> R.drawable.ic_qp_sliders
        PanelItem.ADJUST -> R.drawable.ic_qp_wrench
        PanelItem.ALERTS -> R.drawable.ic_qp_bell
        PanelItem.DARK -> R.drawable.ic_qp_dark
        PanelItem.DND -> R.drawable.ic_st_dnd
        PanelItem.SAVER -> R.drawable.ic_qp_saver
        PanelItem.LOCATION -> R.drawable.ic_st_location
    }

    /** Every app's Quick Settings tile on the device (this app's own are the panel's built-ins), by panel key. */
    private val appTiles: Map<String, android.content.pm.ServiceInfo> by lazy {
        try {
            packageManager.queryIntentServices(Intent("android.service.quicksettings.action.QS_TILE"), 0).mapNotNull { it.serviceInfo }
                .filter { it.packageName != packageName && it.exported }
                .associateBy { PanelLayout.appTile(android.content.ComponentName(it.packageName, it.name)) }
        } catch (_: Exception) { emptyMap() }
    }

    /** Every app that can be opened, by package (this one's own pages are the panel's built-ins). */
    private val launchable: Map<String, String> by lazy {
        try {
            packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .mapNotNull { it.activityInfo?.packageName }.filter { it != packageName }.distinct()
                .associateWith { p -> appLabel(p) }
        } catch (_: Exception) { emptyMap() }
    }
    private fun appLabel(pkg: String) = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
    private fun appIcon(pkg: String) = try { packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
    private val options = HashMap<String, List<AppShortcuts.Option>>()
    private fun optionsOf(pkg: String) = options.getOrPut(pkg) { AppShortcuts.of(this, pkg) }

    /** A key's name, icon, the app it comes from, and whether its icon is drawn in the page's ink. */
    private data class Shown(val title: String, val icon: android.graphics.drawable.Drawable?, val from: String, val tint: Boolean = true)
    private val shownCache = HashMap<String, Shown?>()
    private fun shown(key: String): Shown? = shownCache.getOrPut(key) {
        PanelItem.of(key)?.let { Shown(it.title, getDrawable(icon(it)), "") }
            ?: appTiles[key]?.let { si -> Shown(si.loadLabel(packageManager).toString(), si.loadIcon(packageManager), si.applicationInfo.loadLabel(packageManager).toString()) }
            ?: PanelLayout.appOf(key)?.let { pkg ->
                val id = PanelLayout.shortcutIdOf(key)
                if (id == null) Shown(appLabel(pkg), appIcon(pkg), "", tint = false)
                else optionsOf(pkg).firstOrNull { it.id == id }?.let { o -> val g = o.glyph(this); Shown(o.label, g ?: o.icon(this), appLabel(pkg), tint = g != null) }
            }
    }

    // ---------------------------------------------------------------- changes

    private fun change(next: List<String>) { items = next; PanelLayout.save(this, next); board.keys = next }

    /** An item put where the bar showed: [index] counts the drawn items (an app since uninstalled is kept, at the end). */
    private fun move(key: String, index: Int) {
        val drawn = items.filter { shown(it) != null }
        change(PanelLayout.moveTo(drawn, key, index) + items.filter { shown(it) == null })
    }

    /** An app tile added: SystemUI binds it now (the bridge puts it in its tile list), so the first tap on it works. */
    private fun add(key: String) {
        PanelLayout.componentOf(key)?.let { EinkEventService.emit(this, "QS_ADD ${it.flattenToString()}") }
        change(items + key)
        showEdit()
    }

    // ---------------------------------------------------------------- the two pages

    private fun header(title: String, vararg actions: Pair<String, () -> Unit>) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, 0, dp(2))
        addView(TextView(this@QuickPanelEditActivity).apply { text = title; textSize = 14f; setTextColor(ink); letterSpacing = 0.16f; typeface = Typeface.DEFAULT_BOLD; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) })
        actions.forEachIndexed { i, (t, f) ->
            addView(TextView(this@QuickPanelEditActivity).apply {
                text = t; textSize = 14f; setTextColor(ink); if (i == actions.size - 1) typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER; setPadding(dp(14), dp(10), dp(14), dp(10)); setOnClickListener { f() }
            })
        }
    }

    private fun rule(h: Int = 2) = View(this).apply { setBackgroundColor(ink); layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(h)) }

    private fun buildEdit(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(header("EDIT QUICK PANEL", "Reset" to { PanelLayout.reset(this@QuickPanelEditActivity); items = PanelLayout.load(this@QuickPanelEditActivity); board.keys = items }, "Done" to { done() }))
        addView(rule())
        board = PanelEditView(this@QuickPanelEditActivity) { k -> shown(k)?.let { PanelEditView.Item(it.title, it.icon, it.tint) } }.apply {
            ink = this@QuickPanelEditActivity.ink; paper = this@QuickPanelEditActivity.paper
            keys = items
            listener = object : PanelEditView.Listener {
                override fun onRemove(key: String) = change(items - key)
                override fun onMove(key: String, index: Int) = move(key, index)
                override fun onAdd() = showAdd()
                override fun onDrag(active: Boolean) = EinkEventService.emit(this@QuickPanelEditActivity, "DRAG ${if (active) 1 else 0}")
            }
        }
        addView(ScrollView(this@QuickPanelEditActivity).apply {
            isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addView(board); layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        })
    }

    private fun buildAdd(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(header("ADD TO QUICK PANEL", "Back" to { showEdit() }))
        addView(rule())
        search = EditText(this@QuickPanelEditActivity).apply {
            hint = "Search"; textSize = 17f; setTextColor(ink); setHintTextColor(ink); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setStroke(dp(2), ink); setColor(paper) }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(4), dp(12), dp(4), dp(6)) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { fillAdd(); addScroll.scrollTo(0, 0) }
            })
            setOnEditorActionListener { v, _, _ -> getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0); true }
        }
        addView(search)
        addList = LinearLayout(this@QuickPanelEditActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(24)) }
        addScroll = ScrollView(this@QuickPanelEditActivity).apply {
            isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addView(addList); layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        addView(addScroll)
    }

    /** One option to add: the whole line is the button. */
    private fun option(item: Shown, key: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(4), dp(4), dp(4))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56))
        addView(ImageView(this@QuickPanelEditActivity).apply { setImageDrawable(item.icon?.mutate()); if (item.tint) setColorFilter(ink); layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) } })
        addView(LinearLayout(this@QuickPanelEditActivity).apply {
            orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@QuickPanelEditActivity).apply { text = item.title; textSize = 15f; setTextColor(ink); typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            if (item.from.isNotEmpty()) addView(TextView(this@QuickPanelEditActivity).apply { text = item.from; textSize = 12f; setTextColor(ink); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        })
        addView(TextView(this@QuickPanelEditActivity).apply { text = "+"; textSize = 22f; setTextColor(ink); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)) })
        contentDescription = "Add ${item.title}"
        setOnClickListener { add(key) }
    }

    private fun caps(text: String) = TextView(this).apply { this.text = text; textSize = 11f; setTextColor(ink); letterSpacing = 0.16f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(4), dp(14), 0, dp(6)) }

    /** One line of the Add list, the names it answers to, and the rule drawn above it. */
    private class AddRow(val view: View, val rule: View?, val names: List<String>, val apps: Boolean)
    private var addRows: List<AddRow>? = null
    private var settingsCaps: View? = null; private var appsCaps: View? = null; private var addEmpty: TextView? = null

    /** The Add list, built once each time the page opens: every option not on the panel, its icon looked up once. Typing
     *  in Search only shows and hides these lines (2026-11-13: "typing in the search when adding to the Quick Panel
     *  renders slowly": each key rebuilt every line and asked the package manager for every app's icon again). */
    private fun buildAddRows() {
        addList.removeAllViews()
        val rows = mutableListOf<AddRow>()
        val more = PanelLayout.hidden(items)
        if (more.isNotEmpty()) {
            settingsCaps = caps("SETTINGS").also { addList.addView(it) }
            more.forEachIndexed { i, item ->
                val r = if (i > 0) rule(1).also { addList.addView(it) } else null
                val v = option(Shown(item.title, getDrawable(icon(item)), ""), item.key).also { addList.addView(it) }
                rows += AddRow(v, r, listOf(item.title), false)
            }
        } else settingsCaps = null
        val tilesByPkg = appTiles.keys.filter { it !in items }.groupBy { PanelLayout.componentOf(it)?.packageName ?: "" }
        val pkgs = (launchable.keys + tilesByPkg.keys.filter { it.isNotEmpty() }).distinct().sortedBy { (launchable[it] ?: appLabel(it)).lowercase() }
        appsCaps = caps("APPS").also { addList.addView(it) }
        for (pkg in pkgs) {
            val name = launchable[pkg] ?: appLabel(pkg)
            val appKey = PanelLayout.app(pkg)
            val lines = mutableListOf<Triple<Shown, String, List<String>>>()
            if (pkg in launchable && appKey !in items) lines += Triple(Shown(name, appIcon(pkg), "", tint = false), appKey, listOf(name))
            if (pkg in launchable) for (o in optionsOf(pkg)) {
                val key = PanelLayout.shortcut(pkg, o.id)
                if (key !in items) { val g = o.glyph(this); lines += Triple(Shown(o.label, g ?: o.icon(this), name, tint = g != null), key, listOf(o.label, name)) }
            }
            for (key in tilesByPkg[pkg] ?: emptyList()) shown(key)?.let { t -> lines += Triple(Shown(t.title, t.icon, name), key, listOf(t.title, name)) }
            for ((s, key, names) in lines) {
                val r = rule(1).also { addList.addView(it) }
                val v = option(s, key).also { addList.addView(it) }
                rows += AddRow(v, r, names, true)
            }
        }
        addEmpty = TextView(this).apply { textSize = 15f; setTextColor(ink); setPadding(dp(4), dp(16), 0, dp(8)) }.also { addList.addView(it) }
        addRows = rows
    }

    /** Every option not on the panel whose name, or whose app's name, holds what is typed. */
    private fun fillAdd() {
        val rows = addRows ?: run { buildAddRows(); addRows!! }
        val q = search.text.toString().trim().lowercase()
        var settingsSeen = false; var appsSeen = false
        for (row in rows) {
            val on = q.isEmpty() || row.names.any { it.lowercase().contains(q) }
            val vis = if (on) View.VISIBLE else View.GONE
            if (row.view.visibility != vis) row.view.visibility = vis
            // a rule between lines: in Settings only under the first shown line, in Apps above every shown line
            val ruleOn = on && (row.apps || settingsSeen)
            row.rule?.let { val rv = if (ruleOn) View.VISIBLE else View.GONE; if (it.visibility != rv) it.visibility = rv }
            if (on) { if (row.apps) appsSeen = true else settingsSeen = true }
        }
        settingsCaps?.visibility = if (settingsSeen) View.VISIBLE else View.GONE
        appsCaps?.visibility = if (appsSeen) View.VISIBLE else View.GONE
        addEmpty?.let {
            it.visibility = if (settingsSeen || appsSeen) View.GONE else View.VISIBLE
            it.text = if (q.isEmpty()) "Everything is on the panel" else "Nothing matches"
        }
    }

    private fun showAdd() {
        adding = true; addRows = null; search.setText(""); fillAdd()
        editPage.visibility = View.GONE; addPage.visibility = View.VISIBLE
        addScroll.scrollTo(0, 0); addPage.requestFocus()   // the list first; the keyboard comes with a tap on Search
    }

    private fun showEdit() {
        adding = false
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
        addPage.visibility = View.GONE; editPage.visibility = View.VISIBLE
    }

    private fun done() { startActivity(Intent(this, QuickPanelActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = if (Ink.night(this)) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        window.statusBarColor = paper
        overridePendingTransition(0, 0)
        items = PanelLayout.load(this)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(paper); setPadding(dp(12), dp(8), dp(12), 0); isFocusableInTouchMode = true }
        editPage = buildEdit(); addPage = buildAdd().apply { visibility = View.GONE; isFocusableInTouchMode = true }
        page.addView(editPage, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
        page.addView(addPage, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
        // the bars and the keyboard are insets this page keeps clear itself (edge to edge): Search's results stay above the keyboard
        page.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
            v.setPadding(dp(12) + b.left, dp(8) + b.top, dp(12) + b.right, b.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(page)
        // Back: from Add to the panel, from the panel to Done (Android 13+ asks the back callback, not onBackPressed)
        if (android.os.Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { if (adding) showEdit() else done() }
    }

    @Deprecated("Android 12 and older")
    override fun onBackPressed() { if (adding) showEdit() else done() }
}
