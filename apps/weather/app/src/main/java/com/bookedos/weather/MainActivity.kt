// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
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
import com.bookedos.ui.TabBarView
import com.bookedos.ui.Ui
import com.bookedos.weather.core.Freshness
import com.bookedos.weather.core.IpApi
import com.bookedos.weather.core.OpenMeteo
import com.bookedos.weather.core.Place
import com.bookedos.weather.core.PlaceList
import com.bookedos.weather.core.Policy
import com.bookedos.weather.core.Present
import com.bookedos.weather.core.Search
import com.bookedos.weather.core.Times
import com.bookedos.weather.core.Towns
import com.bookedos.weather.core.Units
import com.bookedos.weather.core.Wake
import com.bookedos.weather.core.WidgetUpdates
import com.bookedos.weather.core.Wmo
import java.time.ZoneId

/**
 * BookedWeather (agreed 2026-11-17, redesigned 2026-11-30): tabs Now |
 * Hours | Days | Places; the header names the place shown (tap it to switch) and, on the forecast tabs, has the Update
 * glyph; Places' header opens Settings. First use is "Add a place".
 *
 * Ink on paper, no motion: nothing on a page changes by itself except arriving data. When an update starts only the
 * status line changes; when it is done the page is drawn once more, on the same page, hour or day the reader was on.
 * After the tablet wakes the saved forecast shows at once with "Waiting for Wi-Fi", and the one pending update runs
 * when the network is back (Wake). Lists and long text page with the page keys; nothing scrolls.
 */
class MainActivity : Activity() {
    enum class Tab(val label: String, val glyph: WeatherIcons.Tab) {
        NOW("Now", WeatherIcons.Tab.NOW), HOURS("Hours", WeatherIcons.Tab.HOURS), DAYS("Days", WeatherIcons.Tab.DAYS), PLACES("Places", WeatherIcons.Tab.PLACES)
    }
    enum class Screen(val title: String) { MAIN(""), ADD("Add a place"), MAP("Map"), SETTINGS("Settings"), WIDGETS("Add a widget"), PRIVACY("Data & privacy") }
    /** Hours' two views: the 24 hour chart, and the 48 hour table. */
    enum class HoursView { CHART, TABLE }

    internal lateinit var host: SheetHost
    internal lateinit var header: HeaderView
    internal lateinit var body: FrameLayout
    internal lateinit var actions: ActionRow
    private lateinit var tabs: TabBarView
    private lateinit var region: DaemonRegion

    var tab = Tab.NOW; private set
    var screen = Screen.MAIN; private set
    var hoursView = HoursView.CHART; internal set
    /** The place on the forecast tabs; null shows the default place. */
    var shownId: String? = null; private set
    private var shown = false
    private var pending = false
    /** A line about what a tap just did ("Wilmington removed."), on Places and Settings until the page changes. */
    private var said: String? = null
    private var query = ""
    /** A search result, and for a town round a ZIP code how far it is ("3 mi from ZIP 14850"). */
    data class Hit(val found: OpenMeteo.Found, val note: String? = null)
    private var results: List<Hit> = emptyList()
    /** The result the map shows, a pin dropped on it, and where it was moved and zoomed to. */
    private var mapFor: OpenMeteo.Found? = null
    private var pinned: Pair<Double, Double>? = null
    private var mapView: Triple<Double, Double, Int>? = null
    /** Each search and Find my town gets a number; a late answer to an older one is dropped. */
    private var searchToken = 0
    private var townToken = 0
    private val towns by lazy { runCatching { assets.open("us_towns.tsv").bufferedReader().use { Towns.parse(it.readText()) } }.getOrDefault(emptyList()) }
    private var searchLine: String? = null
    internal var pager: Pager? = null
    internal var paged: PagedListView<*>? = null
    /** The status line under Now's headline (or the title on Hours and Days): the one thing that changes when an update starts. */
    internal var statusView: TextView? = null
    /** Now's big number: 80 sp, or 64 sp when the page would not fit on one page at standard type. */
    internal var nowTempSp = 80f

    /** The one pending update after waking, and when this screen last asked for each place (its failures are said). */
    internal val wake = Wake()
    internal val attempts = HashMap<String, Long>()

    /** What the last drawing showed, so a redraw of the same page keeps the reader's page, hour or day. */
    private var drawn: String? = null
    private var keepKey: Any? = null
    private var keepPage = -1

    private val listener = Weather.Listener { id, done -> changed(id, done) }
    private val back = OnBackInvokedCallback { navigateBack() }

    internal val m get() = Ui.dp(this, Ui.MARGIN_DP)
    internal val fs get() = Ui.fontScale(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        Weather.init(this)
        header = HeaderView(this)
        // the title keeps its own width, so the place's chevron sits right after its name; a spacer pushes Update right
        (header.getChildAt(1) as? TextView)?.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpText(this, Ui.TAP_DP))
        header.addView(View(this), 2, LinearLayout.LayoutParams(0, 1, 1f))
        body = FrameLayout(this).apply { layoutParams = Ui.fill() }
        actions = ActionRow(this)
        tabs = TabBarView(this).apply {
            setTabs(Tab.entries.map { TabBarView.Tab(it.label, Icon.INFO) }, 0)
            onSelect = { i -> openTab(Tab.entries[i]) }
        }
        val root = Ui.vertical(this).apply {
            setBackgroundColor(Palette.PAPER)
            addView(header); addView(Ui.hairline(this@MainActivity)); addView(body); addView(actions); addView(tabs)
        }
        host = SheetHost(this).apply { setContent(root); onTopChanged = { if (pending) { pending = false; render() } } }
        Ui.insetForSystemBars(host)
        setContentView(host)
        Ui.holdKeyFocus(host)
        region = DaemonRegion(this) { shown }
        region.attach()
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        savedInstanceState?.let { b ->
            b.getString("tab")?.let { t -> Tab.entries.firstOrNull { it.name == t } }?.let { tab = it }
            b.getString("screen")?.let { s -> Screen.entries.firstOrNull { it.name == s } }?.let { screen = if (it == Screen.MAP) Screen.ADD else it }
            b.getString("hours")?.let { h -> HoursView.entries.firstOrNull { it.name == h } }?.let { hoursView = it }
            shownId = b.getString("place")
            // a theme change or rotation keeps the reader's page
            drawn = b.getString("drawn"); keepPage = b.getInt("page", -1)
            if (b.containsKey("key")) keepKey = b.getLong("key")
        }
        takeIntent(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); takeIntent(i); if (shown) { render(); checkDue() } }

    /** A widget's tap: its place, on its page. */
    private fun takeIntent(i: Intent?) {
        i ?: return
        i.getStringExtra(EXTRA_PAGE)?.let { p -> Tab.entries.firstOrNull { it.name == p } }?.let { tab = it; screen = Screen.MAIN }
        i.getStringExtra(EXTRA_PLACE)?.let { shownId = it }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("tab", tab.name); out.putString("screen", screen.name); out.putString("place", shownId); out.putString("hours", hoursView.name)
        out.putString("drawn", drawn)
        pager?.let { p -> (p.firstKey() as? Long)?.let { out.putLong("key", it) }; out.putInt("page", p.page) }
        paged?.let { out.putInt("page", it.page) }
    }

    override fun onResume() {
        super.onResume()
        shown = true
        Weather.listen(listener)
        Weather.netWatch.start(this) { n, usable -> onNetwork(n, usable) }
        render()
        checkDue()
    }

    override fun onPause() {
        super.onPause()
        shown = false
        Weather.unlisten(listener)
        Weather.netWatch.stop()
        wake.clear()
    }

    override fun onDestroy() { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back); super.onDestroy() }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!host.isOpen) {
            pager?.let { if (it.onPageKey(keyCode)) return true }
            paged?.let { if (it.onPageKey(keyCode)) return true }
        } else host.top?.let { top ->
            findPager(top)?.let { if (it.onPageKey(keyCode)) return true }
            findPaged(top)?.let { if (it.onPageKey(keyCode)) return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun findPager(v: View): Pager? {
        if (v is Pager) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findPager(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun findPaged(v: View): PagedListView<*>? {
        if (v is PagedListView<*>) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findPaged(v.getChildAt(i))?.let { return it }
        return null
    }

    // ------------------------------------------------------------------ navigation

    /** The place the forecast tabs show. */
    fun place(): Place? = Weather.places[shownId] ?: Weather.places.default

    fun openTab(t: Tab) { screen = Screen.MAIN; tab = t; said = null; nowTempSp = 80f; render(); checkDue() }

    fun openScreen(s: Screen) { screen = s; said = null; if (s == Screen.ADD && mapFor == null) { results = emptyList(); searchLine = null }; render(); checkDue() }

    fun showPlace(id: String) { if (id != shownId) wake.clear(); shownId = id; openTab(Tab.NOW) }

    fun navigateBack() {
        if (host.onBack()) return
        when (screen) {
            Screen.MAIN -> finish()
            Screen.ADD -> if (Weather.places.isEmpty) finish() else { mapFor = null; openScreen(Screen.MAIN) }
            Screen.MAP -> { mapFor = null; pinned = null; screen = Screen.ADD; render() }
            Screen.SETTINGS -> { screen = Screen.MAIN; tab = Tab.PLACES; said = null; render() }
            Screen.WIDGETS, Screen.PRIVACY -> openScreen(Screen.SETTINGS)
        }
    }

    /** On a forecast tab: update the shown place when it is due, or wait for the network when there is none yet. */
    private fun checkDue() {
        val p = place()
        if (p == null || screen != Screen.MAIN || tab == Tab.PLACES) { if (wake.waiting) { wake.clear(); refreshStatus() }; return }
        val (network, usable) = Weather.netWatch.state()
        val go = wake.shown(p.id, Policy.dueOnOpen(Weather.snapshot(p.id)?.forecastAt, Weather.clock()), network, usable)
        if (go != null) start(p) else refreshStatus()
    }

    /** The network changed while shown: the pending update runs once on the way to a usable network. */
    private fun onNetwork(network: Long?, usable: Boolean) {
        if (!shown) return
        val was = wake.waiting
        val id = wake.network(network, usable) { Policy.dueOnOpen(Weather.snapshot(it)?.forecastAt, Weather.clock()) }
        val p = id?.let { Weather.places[it] }?.takeIf { it.id == place()?.id && screen == Screen.MAIN && tab != Tab.PLACES }
        if (p != null) start(p) else if (was != wake.waiting) refreshStatus()
    }

    private fun start(p: Place) { attempts[p.id] = Weather.clock(); Weather.update(p) }

    /** The Update glyph: the shown place, once a minute at most (a second tap within 60 s does nothing new). */
    internal fun manualUpdate(p: Place) {
        val now = Weather.clock()
        if (Weather.cooldown.tap(p.id, now)) { wake.clear(); start(p) }
    }

    /** Data arrived or an update started. Start: the status line only. Done: one redraw, on the same page. */
    private fun changed(id: String?, done: Boolean) {
        if (!shown) return
        val visible = id == null || id == place()?.id
        if (!done) { if (visible) refreshStatus(); return }
        // an attempt from here that found no network waits for the next one (once)
        if (id != null && visible && screen == Screen.MAIN && tab != Tab.PLACES) Weather.snapshot(id)?.let { s ->
            val f = s.failedAt; val a = attempts[id]
            val ok = s.forecastAt
            if (s.offline && f != null && a != null && f >= a && (ok == null || f > ok)) wake.failedOffline(id)
        }
        if (host.isOpen) { pending = true; return }
        // the search and its map hold typed text and a moved map: forecasts arriving do not redraw them
        if (id != null && (screen == Screen.ADD || screen == Screen.MAP)) return
        render()   // the daemon paints what changed; the whole-screen Regal pass that followed (4.2 days) was a second refresh of every page (2026-12-02)
    }

    /** The status text for [p] now. */
    internal fun statusFor(p: Place): String {
        val s = Weather.snapshot(p.id); val now = Weather.clock()
        val h = Present.of(Weather.forecast(p.id), s?.forecastAt, now)
        return Present.status(s, now, ZoneId.systemDefault(), Weather.isUpdating(p.id), wake.pending == p.id, h.estimate, attempts[p.id])
    }

    private fun refreshStatus() {
        val v = statusView ?: return
        val p = place() ?: return
        if (screen != Screen.MAIN || tab == Tab.PLACES) return
        val t = statusFor(p)
        if (v.text.toString() != t) { v.text = t; v.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE }
    }

    // ------------------------------------------------------------------ the frame

    fun render() {
        if (Weather.places.isEmpty && screen != Screen.ADD && screen != Screen.MAP && screen != Screen.SETTINGS && screen != Screen.PRIVACY && screen != Screen.WIDGETS) screen = Screen.ADD
        if (shownId != null && Weather.places[shownId] == null) shownId = null
        // the same page drawn again (new data, units, theme): keep the reader's page, hour or day
        val sig = "$screen/$tab/${place()?.id}/$hoursView"
        if (sig == drawn) {
            pager?.let { p -> keepKey = p.firstKey(); keepPage = p.page }
            paged?.let { keepPage = it.page; keepKey = null }
        } else if (drawn != null) { keepKey = null; keepPage = -1 }
        drawn = sig
        body.removeAllViews(); pager = null; paged = null; statusView = null
        header.clearActions(); header.setNavigation(onClick = null)
        title(null)
        actions.set()
        val main = screen == Screen.MAIN
        tabs.visibility = if (main) View.VISIBLE else View.GONE
        if (main) { tabs.select(tab.ordinal); patchTabs() }
        when (screen) {
            Screen.MAIN -> when (tab) {
                Tab.NOW, Tab.HOURS, Tab.DAYS -> forecastFrame()
                Tab.PLACES -> placesPage()
            }
            Screen.ADD -> addPage()
            Screen.MAP -> mapPage()
            Screen.SETTINGS -> settingsPage()
            Screen.WIDGETS -> widgetsPage()
            Screen.PRIVACY -> privacyPage()
        }
        // put the reader back where they were
        pager?.let { p -> keepKey?.let { p.showKey(it) } ?: run { if (keepPage >= 0) p.showPage(keepPage) } }
        paged?.let { l -> if (keepPage >= 0) l.showIndex(l.paging().range(keepPage).first.coerceAtLeast(0)) }
        keepKey = null; keepPage = -1
    }

    /** The tab bar's glyphs: booked-ui's cells, with this app's own drawings in them. */
    private fun patchTabs() {
        for (i in 0 until tabs.childCount) {
            val cell = tabs.getChildAt(i) as? ViewGroup ?: continue
            val img = cell.getChildAt(0) as? ImageView ?: continue
            val fg = if (cell.isSelected) Palette.PAPER else Palette.INK
            img.setImageDrawable(WeatherIconDrawable(WeatherIcons.tab(Tab.entries[i].glyph), Ui.dp(this, 25f), fg, Ui.dpf(this, 1.8f)))
        }
    }

    /** The header's title, and when [onTap] is given a 48 dp target with a chevron that opens the place sheet. */
    private fun title(s: String?, onTap: (() -> Unit)? = null) {
        header.setTitle(s ?: screen.title)
        val t = header.getChildAt(1) as? TextView ?: return
        t.maxWidth = resources.displayMetrics.widthPixels - Ui.dp(this, 150f)
        if (onTap != null) {
            t.setCompoundDrawablesRelative(null, null, IconDrawable(Icon.CHEVRON_DOWN, Ui.dp(this, 22f), Palette.INK).apply { setBounds(0, 0, Ui.dp(this@MainActivity, 22f), Ui.dp(this@MainActivity, 22f)) }, null)
            t.compoundDrawablePadding = Ui.dp(this, 6f)
            t.isClickable = true; t.isFocusable = true
            t.contentDescription = "$s. Switch place"
            t.setOnClickListener { onTap() }
        } else {
            t.setCompoundDrawablesRelative(null, null, null, null)
            t.setOnClickListener(null); t.isClickable = false; t.isFocusable = false; t.contentDescription = null
        }
    }

    internal fun txt(s: CharSequence, sp: Float = Ui.BODY_SP, weight: Int = 400): TextView = Ui.text(this, s, sp, weight)

    internal fun line(s: CharSequence, sp: Float = Ui.BODY_SP, weight: Int = 400, top: Float = 0f): TextView =
        txt(s, sp, weight).apply { setPadding(m, Ui.dp(context, top), m, 0); setLineSpacing(0f, 1.15f); layoutParams = Ui.matchWrap() }

    internal fun icon(i: Wmo.Icon, sizeDp: Float, strokeDp: Float = 2f): ImageView = ImageView(this).apply {
        setImageDrawable(WeatherIconDrawable(i, Ui.dp(context, sizeDp), Palette.INK, Ui.dpf(context, strokeDp)))
        layoutParams = LinearLayout.LayoutParams(Ui.dp(context, sizeDp), Ui.dp(context, sizeDp))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    internal fun chevron(): View = ImageView(this).apply {
        setImageDrawable(IconDrawable(Icon.NEXT, Ui.dp(context, 22f), Palette.INK))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** An outlined line: something to know now (an action's result, a failure). */
    private fun notice(s: String?): View? {
        if (s.isNullOrEmpty()) return null
        return Ui.vertical(this).apply {
            setPadding(m, Ui.dp(context, 12f), m, 0); layoutParams = Ui.matchWrap()
            addView(txt(s, Ui.BODY_SP, 500).apply {
                setPadding(Ui.dp(context, 14f), Ui.dp(context, 10f), Ui.dp(context, 14f), Ui.dp(context, 10f))
                background = Ui.rounded(context, Palette.PAPER, Palette.INK, 10f, 2f)
                setLineSpacing(0f, 1.15f)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, Ui.matchWrap())
        }
    }

    internal fun newPager(): Pager = Pager(this).also { pager = it }

    // ------------------------------------------------------------------ Now, Hours, Days

    private fun forecastFrame() {
        val p = place() ?: return
        title(p.name) { switchSheet() }
        header.addIcon(Icon.REFRESH, "Update") { manualUpdate(p) }
        val f = Weather.forecast(p.id)
        val now = Weather.clock()
        when (tab) {
            Tab.NOW -> nowPage(p, f, now)
            Tab.HOURS -> hoursPage(p, f, now)
            Tab.DAYS -> daysPage(p, f, now)
            else -> {}
        }
    }

    /** The header's place name: a sheet of the saved places to switch to. */
    private fun switchSheet() {
        val s = Sheet(this, "Show the weather for", scrolls = false, onCloseTap = { host.close() })
        val cur = place()?.id
        val list = PagedListView<Place>(this, 84f) { p, _ ->
            placeRow(p, switcher = true, selected = p.id == cur) { host.close(); showPlace(p.id) }
        }.apply { layoutParams = Ui.fill(); hideSinglePage = true }
        s.body.addView(list)
        list.setItems(Weather.places.places)
        // a new place straight from here (2026-11-18: "add a button so end user can add a location easily")
        s.footer("Add a place", cancel = "Close") { host.close(); openScreen(Screen.ADD) }
        host.open(s)
    }

    /**
     * One place as a row, shared by Places and the switcher: its name, region and role on the left; on the right the
     * temperature with what it is (now, a labelled estimate with its saved time, "Forecast ended", "No saved forecast").
     * The switcher adds the condition and today's high and low, and a check on the place shown; Places adds Edit.
     */
    private fun placeRow(p: Place, switcher: Boolean, selected: Boolean = false, onTap: () -> Unit): View {
        val u = Weather.units; val now = Weather.clock()
        val f = Weather.forecast(p.id)
        val h = Present.of(f, Weather.snapshot(p.id)?.forecastAt, now)
        val today = f?.day(Freshness.today(f, now))
        val state = Present.rowState(h, ZoneId.systemDefault(), now)
        val isDefault = p.id == Weather.places.default?.id
        val sub = if (switcher) {
            when {
                h.hasNumber -> "${Wmo.words(h.conditions?.code)}, High ${u.t(today?.high)} Low ${u.t(today?.low)}"
                today != null -> "Today High ${u.t(today.high)} Low ${u.t(today.low)}"
                else -> if (p.here) "Here, approximate" else p.subtitle
            }
        } else listOfNotNull(if (isDefault) "Default" else null, if (p.here) "Here, approximate" else p.subtitle.ifEmpty { null }).joinToString(". ")
        return Ui.horizontal(this).apply {
            setPadding(m, 0, if (switcher) Ui.dp(context, 12f) else m, 0)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            if (selected) isSelected = true
            setOnClickListener { onTap() }
            contentDescription = listOfNotNull(p.name, sub, if (h.hasNumber) u.tFull(h.temp) else null, state, if (selected) "shown now" else null).joinToString(", ")
            if (switcher) addView(if (h.hasNumber) icon(Wmo.icon(h.conditions?.code, h.conditions?.isDay ?: true), 40f, 2.2f).apply {
                (layoutParams as LinearLayout.LayoutParams).rightMargin = Ui.dp(context, 14f)
            } else android.widget.Space(context).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(context, 54f), 1) })
            addView(Ui.vertical(context).apply {
                layoutParams = Ui.weighted()
                addView(txt(p.name, 18f, 700).apply { maxLines = 2 })
                if (sub.isNotEmpty()) addView(txt(sub, Ui.SMALL_SP).apply { maxLines = 2; setPadding(0, Ui.dp(context, 3f), 0, 0) })
                for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(Ui.vertical(context).apply {
                gravity = Gravity.END
                setPadding(Ui.dp(context, 8f), 0, Ui.dp(context, 10f), 0)
                if (h.hasNumber) addView(Ui.digits(context, u.t(h.temp), if (switcher) 28f else 24f, 700).apply { gravity = Gravity.END })
                addView(txt(state, Ui.SMALL_SP).apply { gravity = Gravity.END; maxLines = 2; maxWidth = Ui.dpText(context, 112f) })
                for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            if (switcher) addView(ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(context, 24f), Ui.dp(context, 24f))
                if (selected) setImageDrawable(IconDrawable(Icon.CHECK, Ui.dp(context, 24f), Palette.INK))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }) else addView(Ui.button(context, "Edit", false, heightDp = Ui.TAP_DP, labelSp = 15f) { editSheet(p) }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpText(context, Ui.TAP_DP))
                contentDescription = "Edit ${p.name}"
            })
        }
    }

    // ------------------------------------------------------------------ Places

    private fun placesPage() {
        title("Places")
        header.addIcon(Icon.SETTINGS, "Settings") { openScreen(Screen.SETTINGS) }
        val col = Ui.vertical(this)
        notice(said)?.let { col.addView(it) }
        val l = Weather.places
        // opening Places reads the saved forecasts only; "Update saved places" asks for the ones that are due
        col.addView(Ui.button(this, "Update saved places", false, Icon.REFRESH, heightDp = 48f, labelSp = 16f) {
            val n = Weather.updateDue()
            said = when (n) { 0 -> "Every saved place is up to date."; 1 -> "Updating 1 place."; else -> "Updating $n places." }
            render()
        }.apply { layoutParams = LinearLayout.LayoutParams(-1, Ui.dpText(context, 48f)).apply { setMargins(m, Ui.dp(context, 10f), m, Ui.dp(context, 4f)) } })
        val list = PagedListView<Place>(this, 80f) { p, _ -> placeRow(p, switcher = false) { showPlace(p.id) } }
            .apply { layoutParams = Ui.fill(); hideSinglePage = true; compactBar() }
        paged = list
        col.addView(list)
        body.addView(col, FrameLayout.LayoutParams(-1, -1))
        list.setItems(l.places)
        val full = l.places.size >= Policy.MAX_PLACES
        actions.set(ActionRow.Action("Add a place", filled = true, enabled = !full) { openScreen(Screen.ADD) },
            ActionRow.Action("Find my town") { findTownSheet() })
    }

    private fun editSheet(p: Place) {
        val l = Weather.places
        val s = Sheet(this, p.name, onCloseTap = { host.close() })
        fun act(label: String, enabled: Boolean, run: () -> Unit) {
            s.body.addView(Ui.button(this, label, false, heightDp = 52f, enabled = enabled) { run() }.apply {
                layoutParams = LinearLayout.LayoutParams(-1, Ui.dpText(context, 52f)).apply { setMargins(m, Ui.dp(context, 14f), m, 0) }
            })
        }
        act(if (p.id == l.default?.id) "The default place" else "Make default", p.id != l.default?.id) {
            Weather.change(Weather.places.makeDefault(p.id)); said = "${p.name} is the default."; host.close(); render()
        }
        act("Move up", l.canMoveUp(p.id)) { Weather.change(Weather.places.moveUp(p.id)); said = null; host.close(); render() }
        act("Move down", l.canMoveDown(p.id)) { Weather.change(Weather.places.moveDown(p.id)); said = null; host.close(); render() }
        act("Remove", true) { host.close(); removeSheet(p) }
        host.open(s)
    }

    /** Removing a place: the widgets that show it are named; they then say "Choose a place". */
    private fun removeSheet(p: Place) {
        val hit = Weather.places.affected(p.id, Weather.bindings).mapNotNull { Widgets.nameOf(this, it.widgetId) }
        val msg = buildString {
            append("Its saved forecast goes too.")
            if (p.id == Weather.places.default?.id) Weather.places.remove(p.id).default?.let { append(" ${it.name} becomes the default.") }
            if (hit.isNotEmpty()) append(" Widgets showing it: ${hit.joinToString(", ")}. They will say Choose a place.")
        }
        host.confirm("Remove ${p.name}?", msg, "Remove") {
            Weather.remove(p.id); said = "${p.name} removed."
            if (shownId == p.id) shownId = null
            render()
        }
    }

    // ------------------------------------------------------------------ Add a place, the map, Find my town

    private fun addPage() {
        if (!Weather.places.isEmpty) header.setNavigation("Back") { navigateBack() }
        title(if (Weather.places.isEmpty) "Weather" else "Add a place")
        val col = Ui.vertical(this)
        if (Weather.places.isEmpty) col.addView(line("Add a place", 26f, 700, 16f).apply { isAccessibilityHeading = true })
        val field = EditText(this).apply {
            hint = "City or ZIP code"; setSingleLine(); textSize = 18f
            setText(query)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(Palette.INK); setHintTextColor(Palette.INK)
            background = Ui.rounded(context, Palette.PAPER, Palette.INK, 10f, 1.5f)
            setPadding(Ui.dp(context, 14f), 0, Ui.dp(context, 14f), 0)
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "City or ZIP code"
            layoutParams = LinearLayout.LayoutParams(0, Ui.dpText(context, 52f), 1f)
            // what is typed survives a redraw
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) { query = e?.toString() ?: "" }
            })
        }
        val go = { query = field.text.toString(); hideKeyboard(); search(query) }
        field.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEARCH) { go(); true } else false }
        col.addView(Ui.horizontal(this).apply {
            setPadding(m, Ui.dp(context, 16f), m, 0); layoutParams = Ui.matchWrap()
            addView(field)
            addView(Ui.button(context, "Search", true, heightDp = 52f) { go() }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpText(context, 52f)).apply { leftMargin = Ui.dp(context, 12f) }
            })
        })
        searchLine?.let { col.addView(line(it, Ui.BODY_SP, 500, 14f)) }
        val list = PagedListView<Hit>(this, 68f) { h, _ ->
            val r = h.found
            Rows.row(this, r.name, h.note ?: listOf(r.region, r.country).filter { it.isNotEmpty() }.joinToString(", "), chevron()) { choose(Place.of(r)) }
        }.apply { layoutParams = Ui.fill().apply { topMargin = Ui.dp(context, 8f) }; hideSinglePage = true; compactBar() }
        paged = list
        col.addView(list)
        body.addView(col, FrameLayout.LayoutParams(-1, -1))
        list.setItems(results, PagedListView.Place.FIRST)
        val main = results.firstOrNull()?.found
        if (main != null) actions.set(ActionRow.Action("View map") { mapFor = main; pinned = null; mapView = null; screen = Screen.MAP; render() },
            ActionRow.Action("Find my town") { findTownSheet() })
        else actions.set(ActionRow.Action("Find my town") { findTownSheet() })
    }

    /**
     * The map round a result, on its own page (agreed plan 2026-11-30, Search): a real map in ink, + and -, drag, tap a
     * town to use it, or drop a pin and "Use this spot". Back returns to the results as they were.
     */
    private fun mapPage() {
        val main = mapFor ?: run { screen = Screen.ADD; addPage(); return }
        header.setNavigation("Back") { navigateBack() }
        title(main.name)
        val col = Ui.vertical(this)
        val miles = Weather.units.wind == Units.Wind.MPH
        val map = InkMap(this).apply {
            this.miles = miles
            show(main.lat, main.lon, main.name)
            mapView?.let { (la, lo, z) -> moveTo(la, lo, z) }
            pinned?.let { (la, lo) -> dropPin(la, lo) }
            layoutParams = Ui.fill().apply { setMargins(m, Ui.dp(context, 12f), m, 0) }
            onPlace = { name, la, lo -> pinned = null; mapFor = null; choose(Place.of(OpenMeteo.Found(name, main.region, main.country, main.countryCode, la, lo, main.zone))) }
            onPin = { la, lo -> pinned = la to lo; render() }
            onView = { la, lo, z -> mapView = Triple(la, lo, z) }
        }
        col.addView(map)
        val pin = pinned
        if (pin == null) col.addView(line("Tap a town to use it, or tap a spot to drop a pin.", Ui.BODY_SP, 400, 8f).apply { setPadding(m, Ui.dp(context, 8f), m, Ui.dp(context, 8f)) })
        else {
            val (la, lo) = pin
            // from the nearest town people know (a counted town or one with its own ZIP code), from the built-in list
            val known = Towns.near(towns, la, lo, except = "", radiusKm = 25.0, limit = 400).filter { it.first.known }
                .take(3).map { it.first.name to (it.first.lat to it.first.lon) }
            val spot = map.describe(la, lo, known)
            col.addView(line("Pin: $spot", Ui.BODY_SP, 700, 8f).apply { setPadding(m, Ui.dp(context, 8f), m, Ui.dp(context, 8f)) })
            actions.set(ActionRow.Action("Use this spot", filled = true) {
                pinned = null; mapFor = null
                // the result's own country: a pin in a known region is in that country, never assumed to be the US
                choose(Place.of(OpenMeteo.Found(spot, main.region, main.country, main.countryCode, la, lo, main.zone)))
            })
        }
        body.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun search(q: String) {
        if (!Search.usable(q)) { searchLine = "Type a city or a ZIP code."; render(); return }
        val token = ++searchToken
        searchLine = "Searching"; results = emptyList(); pinned = null; mapView = null; mapFor = null; render()
        Weather.runner(Runnable {
            val (r, msg) = try {
                val found = Weather.search(q).map { Hit(it) }
                towns.size // read the place list here, off the screen's thread, before the map needs it
                withTowns(q, found) to if (found.isEmpty()) "No places found. Try a city and country." else null
            } catch (e: NetError) {
                emptyList<Hit>() to if (e.offline) "Connect to Wi-Fi to find a place." else "Search unavailable. Try again when connected."
            } catch (e: Exception) {
                emptyList<Hit>() to "Search unavailable. Try again when connected."
            }
            runOnUiThread { if (token == searchToken) { results = r; searchLine = msg; if (screen == Screen.ADD) render() } }
        })
    }

    /**
     * A US ZIP code's search lists the smaller towns round it too (2026-11-18): the ZIP code's own place first,
     * then the places within 10 mi (towns, hamlets, a city's neighborhoods), nearest first, each saying how far it is. Offline (us_towns.tsv).
     */
    private fun withTowns(q: String, found: List<Hit>): List<Hit> {
        val zip = Search.zip5(q) ?: return found
        val main = found.firstOrNull()?.found?.takeIf { it.countryCode == "US" } ?: return found
        val miles = Weather.units.wind == Units.Wind.MPH
        // towns people know first (a village with its own post office, 9 mi), then the hamlets and neighborhoods; nearest first in each
        val near = Towns.near(towns, main.lat, main.lon, except = main.name, limit = 400)
            .sortedWith(compareBy({ !it.first.known }, { it.second })).take(20).map { (t, km) ->
            val far = if (miles) "${maxOf(1, Math.round(km / 1.609344))} mi" else "${maxOf(1, Math.round(km))} km"
            Hit(OpenMeteo.Found(t.name, t.state, main.country, "US", t.lat, t.lon, main.zone), "${t.state}, $far from ZIP $zip")
        }
        return found + near.filter { n -> found.none { it.found.name == n.found.name && it.found.region == n.found.region } }
    }

    /** A result or a confirmed guess becomes a place; the first one becomes the default. */
    private fun choose(p: Place) {
        when (Weather.add(p)) {
            PlaceList.Added.FULL -> { searchLine = "You have 10 places. Remove one to add another."; screen = Screen.ADD; render() }
            else -> {
                val id = if (p.here) Place.HERE_ID else p.id
                query = ""; results = emptyList(); searchLine = null; mapFor = null
                showPlace(id)
            }
        }
    }

    /**
     * Find my town: a tap does it (2026-11-18: "no need to have that statement. It's just you click find my town,
     * it does the thing and a simple explanation how it was determined"). One request to ipapi.co; the town found becomes
     * Here at once, and the sheet says what it is and how it was found, with Search instead if it is wrong.
     */
    fun findTownSheet() {
        val token = ++townToken
        val s = Sheet(this, "Find my town", onCloseTap = { townToken++; host.close() })
        s.body.addView(line("Finding your town", 20f, 700, 20f))
        host.open(s)
        Weather.runner(Runnable {
            val g: IpApi.Guess? = try { Weather.guessTown() } catch (e: NetError) {
                if (e.offline) { runOnUiThread { if (token == townToken) townFailed("Connect to Wi-Fi to find your town.") }; return@Runnable } else null
            } catch (_: Exception) { null }
            runOnUiThread { if (token == townToken) { if (g == null) townFailed("Could not find your town. Search for a city or ZIP code.") else townFound(g) } }
        })
    }

    private fun townFound(g: IpApi.Guess) {
        host.close()
        choose(Place.here(g))
        val s = Sheet(this, "Find my town", onCloseTap = { host.close() })
        s.body.addView(line(g.question.removeSuffix(". Use it?"), 22f, 700, 20f))
        s.body.addView(line("Found from where your internet connection is.", Ui.BODY_SP, 400, 10f))
        s.body.addView(Ui.horizontal(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, Ui.dpText(context, 52f)).apply { setMargins(m, Ui.dp(context, 24f), m, 0) }
            addView(Ui.button(context, "Search instead", false, heightDp = 52f) { host.close(); if (screen != Screen.ADD) openScreen(Screen.ADD) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
            })
            addView(Ui.button(context, "Done", true, heightDp = 52f) { host.close() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = Ui.dp(context, 12f) }
            })
        })
        host.open(s)
    }

    private fun townFailed(why: String) {
        host.close()
        val s = Sheet(this, "Find my town", onCloseTap = { host.close() })
        s.body.addView(line(why, 20f, 700, 20f))
        s.footer("Search", cancel = "Close") { host.close(); if (screen != Screen.ADD) openScreen(Screen.ADD) }
        host.open(s)
    }

    // ------------------------------------------------------------------ Settings

    private fun settingsPage() {
        header.setNavigation("Back") { navigateBack() }
        title("Settings")
        val col = Ui.vertical(this)
        notice(said)?.let { col.addView(it) }
        col.addView(View(this), LinearLayout.LayoutParams(1, Ui.dp(this, 8f)))
        fun value(s: String): View = Ui.horizontal(this).apply {
            addView(txt(s, Ui.BODY_SP, 700).apply { setPadding(0, 0, Ui.dp(context, 8f), 0) })
            addView(chevron())
        }
        col.addView(Rows.row(this, "Units", "", value(Weather.units.preset)) { unitsSheet() })
        col.addView(Ui.hairline(this))
        col.addView(Rows.row(this, "Widget updates", "", value(Weather.widgetUpdates.label)) { widgetUpdatesSheet() })
        col.addView(Ui.hairline(this))
        col.addView(Rows.row(this, "Add a widget", "", chevron()) { openScreen(Screen.WIDGETS) })
        col.addView(Ui.hairline(this))
        col.addView(Rows.row(this, "Data & privacy", "", chevron()) { openScreen(Screen.PRIVACY) })
        col.addView(Ui.hairline(this))
        col.addView(line("About", 18f, 700, 24f).apply { isAccessibilityHeading = true })
        col.addView(about())
        body.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    /** The app's name and version, who made it, and the credit the town list's licence asks for, in a row's type. */
    private fun about(): View = Ui.vertical(this).apply {
        setPadding(m, Ui.dp(context, 10f), m, Ui.dp(context, 10f))
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        addView(txt(getString(R.string.app_name)))
        for (s in listOf("Version $version", "A BookedOS Development app, made in 2026", "Town names: GeoNames (CC BY 4.0)"))
            addView(txt(s, Ui.SMALL_SP).apply { setPadding(0, Ui.dp(context, 4f), 0, 0) })
    }

    private fun check(on: Boolean): View? = if (on) ImageView(this).apply { setImageDrawable(IconDrawable(Icon.CHECK, Ui.dp(context, 24f), Palette.INK)) } else null

    fun unitsSheet() {
        val s = Sheet(this, "Units", onCloseTap = { host.close() })
        fun fill() {
            s.body.removeAllViews()
            val u = Weather.units
            s.body.addView(Rows.row(this, "US", "°F, mph, in, inHg", check(u == Units.US)) { Weather.setUnits(Units.US); fill(); render() }.apply { isSelected = u == Units.US })
            s.body.addView(Ui.hairline(this))
            s.body.addView(Rows.row(this, "Metric", "°C, km/h, mm, hPa", check(u == Units.METRIC)) { Weather.setUnits(Units.METRIC); fill(); render() }.apply { isSelected = u == Units.METRIC })
            s.body.addView(Ui.hairline(this))
            s.body.addView(Rows.row(this, "Custom", "", check(u.preset == "Custom")))
            fun pair(label: String, a: String, b: String, aOn: Boolean, setA: () -> Units, setB: () -> Units) {
                s.body.addView(Ui.horizontal(this).apply {
                    setPadding(m, Ui.dp(context, 6f), m, Ui.dp(context, 6f)); layoutParams = Ui.matchWrap()
                    addView(txt(label).apply { layoutParams = Ui.weighted(1.2f) })
                    addView(Ui.button(context, a, aOn, heightDp = Ui.TAP_DP) { Weather.setUnits(setA()); fill(); render() })
                    addView(Ui.button(context, b, !aOn, heightDp = Ui.TAP_DP) { Weather.setUnits(setB()); fill(); render() }.apply {
                        (layoutParams as LinearLayout.LayoutParams).leftMargin = Ui.dp(context, 10f)
                    })
                })
            }
            pair("Temperature", "°F", "°C", u.temp == Units.Temp.F, { Weather.units.copy(temp = Units.Temp.F) }, { Weather.units.copy(temp = Units.Temp.C) })
            pair("Wind", "mph", "km/h", u.wind == Units.Wind.MPH, { Weather.units.copy(wind = Units.Wind.MPH) }, { Weather.units.copy(wind = Units.Wind.KMH) })
            pair("Rain", "in", "mm", u.rain == Units.Rain.IN, { Weather.units.copy(rain = Units.Rain.IN) }, { Weather.units.copy(rain = Units.Rain.MM) })
            pair("Pressure", "inHg", "hPa", u.pressure == Units.Pressure.INHG, { Weather.units.copy(pressure = Units.Pressure.INHG) }, { Weather.units.copy(pressure = Units.Pressure.HPA) })
        }
        fill()
        host.open(s)
    }

    fun widgetUpdatesSheet() {
        val s = Sheet(this, "Widget updates", onCloseTap = { host.close() })
        for (w in WidgetUpdates.entries) {
            s.body.addView(Rows.row(this, w.label, "", check(Weather.widgetUpdates == w)) { Weather.setWidgetUpdates(w); host.close(); render() }.apply { isSelected = Weather.widgetUpdates == w })
            s.body.addView(Ui.hairline(this))
        }
        host.open(s)
    }

    private fun widgetsPage() {
        header.setNavigation("Back") { navigateBack() }
        title("Add a widget")
        val col = Ui.vertical(this)
        notice(said)?.let { col.addView(it) }
        val list = PagedListView<Widgets.Kind>(this, 76f) { k, _ ->
            Rows.row(this, "${k.label}, ${k.size}", k.shows, Ui.button(this, "Add", false, heightDp = Ui.TAP_DP, labelSp = 15f) { pin(k) }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpText(context, Ui.TAP_DP)).apply { leftMargin = Ui.dp(context, 12f) }
                contentDescription = "Add ${k.label}"
            })
        }.apply { layoutParams = Ui.fill(); hideSinglePage = true; compactBar() }
        paged = list
        col.addView(list)
        body.addView(col, FrameLayout.LayoutParams(-1, -1))
        list.setItems(Widgets.Kind.entries)
    }

    /** Add to home: the launcher's own pin request. Where it has none, the launcher's widget list works too. */
    private fun pin(k: Widgets.Kind) {
        val awm = getSystemService(AppWidgetManager::class.java)
        said = if (awm != null && awm.isRequestPinAppWidgetSupported && awm.requestPinAppWidget(ComponentName(this, k.provider), null, null))
            "Place the ${k.label} widget on the home screen."
        else "Add it from the home screen's widget list."
        render()
    }

    /** Data & privacy: what is sent where, and for the place shown its own last updates and failures. */
    private fun privacyPage() {
        header.setNavigation("Back") { navigateBack() }
        title("Data & privacy")
        val now = Weather.clock()
        val p = place()
        val s = p?.let { Weather.snapshot(it.id) }
        fun at(t: Long?) = t?.let { Times.stamp(it, ZoneId.systemDefault(), now) } ?: "Never"
        fun failed(t: Long?, ok: Long?) = t?.takeIf { ok == null || it > ok }?.let { ". Last failed ${Times.stamp(it, ZoneId.systemDefault(), now)}" } ?: ""
        val blocks = ArrayList<View>()
        blocks += line("Sources", 18f, 700, 16f).apply { isAccessibilityHeading = true }
        blocks += line("Forecast and air quality: Open-Meteo (open-meteo.com).", top = 6f)
        blocks += line("Alerts in the US: the National Weather Service (weather.gov).", top = 6f)
        blocks += line("Find my town: ipapi.co.", top = 6f)
        blocks += line("The map in Add a place: OpenFreeMap (openfreemap.org), tiles © OpenMapTiles, map data © OpenStreetMap contributors.", top = 6f)
        blocks += line("What is sent", 18f, 700, 18f).apply { isAccessibilityHeading = true }
        blocks += line("Open-Meteo gets each place's position rounded to 0.01° and what you type in Search.", top = 6f)
        blocks += line("weather.gov gets the rounded position of US places.", top = 6f)
        blocks += line("ipapi.co gets your internet address, only when you tap Find my town.", top = 6f)
        blocks += line("openfreemap.org gets which squares of map are shown, only while the map is open.", top = 6f)
        blocks += line("Only when a server's usual address does not answer: Cloudflare's 1.1.1.1 is asked for its other addresses (it gets the server's name, not your place).", top = 6f)
        blocks += line("No account, no ids, no cookies. Nothing is kept in a backup.", top = 6f)
        if (p != null) {
            blocks += line("Last updates for ${p.name}", 18f, 700, 18f).apply { isAccessibilityHeading = true }
            blocks += line("Forecast: ${at(s?.forecastAt)}${failed(s?.failedAt, s?.forecastAt)}", top = 6f)
            blocks += line("Air quality: ${at(s?.airAt)}", top = 6f)
            blocks += line(if (p.us) "Alerts: ${at(s?.alertsAt)}${failed(s?.alertsFailedAt, s?.alertsAt)}" else "Alerts: not available outside the US", top = 6f)
        }
        val col = Ui.vertical(this)
        notice(said)?.let { col.addView(it) }
        val pg = newPager().apply { layoutParams = Ui.fill() }
        col.addView(pg)
        body.addView(col, FrameLayout.LayoutParams(-1, -1))
        pg.setBlocks(blocks.map { Pager.Block(it) })
        actions.set(ActionRow.Action("Delete all weather data") {
            host.confirm("Delete all weather data?", "Your places, saved forecasts and settings are deleted. Widgets will say Tap to set up.", "Delete") {
                Weather.deleteAll(); shownId = null; query = ""; results = emptyList(); searchLine = null; mapFor = null
                screen = Screen.ADD; render()
            }
        })
    }

    private fun hideKeyboard() { currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0); it.clearFocus() } }

    companion object {
        const val EXTRA_PAGE = "com.bookedos.weather.PAGE"
        const val EXTRA_PLACE = "com.bookedos.weather.PLACE"
    }
}
