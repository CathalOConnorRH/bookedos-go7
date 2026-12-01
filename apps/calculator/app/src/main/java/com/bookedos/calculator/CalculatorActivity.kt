// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.bookedos.calculator.core.Separators
import com.bookedos.ui.ActionRow
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Icon
import com.bookedos.ui.Palette
import com.bookedos.ui.SheetHost
import com.bookedos.ui.TabBarView
import com.bookedos.ui.Ui
import java.util.concurrent.Executors

/**
 * BookedCalculator: three pages behind a tab bar at the foot, Calculator, Currency and Units (plan section 3), in the
 * shared house style (libs/booked-ui). One window: the pages swap in place and every choice the app owns is a sheet
 * inside it. No animation, ripple, toast, spinner or dialog. Light or dark from the system's Dark theme.
 */
class CalculatorActivity : Activity() {

    lateinit var host: SheetHost; private set
    lateinit var header: HeaderView; private set
    lateinit var actions: ActionRow; private set
    private lateinit var content: FrameLayout
    private lateinit var tabs: TabBarView
    lateinit var rates: RatesRepository; private set
    private lateinit var pages: List<Page>
    private var tab = 0
    var resumed = false; private set

    val main = Handler(Looper.getMainLooper())
    /** Evaluation runs here, off the UI thread, on a thread with a deep stack for nested expressions. */
    val worker = Executors.newSingleThreadExecutor { r -> Thread(null, r, "calc", 16L shl 20).apply { isDaemon = true } }
    /** File writes (exports) run here. */
    val io = Executors.newSingleThreadExecutor { r -> Thread(r, "calc-io").apply { isDaemon = true } }

    val separators: Separators get() = Separators.of(resources.configuration.locales[0])

    private var pendingExport: ((Uri) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        rates = RatesRepository(this)

        host = SheetHost(this)
        val column = Ui.vertical(this)
        header = HeaderView(this)
        content = FrameLayout(this).apply { layoutParams = Ui.fill() }
        actions = ActionRow(this).apply { visibility = View.GONE }
        tabs = TabBarView(this)
        column.addView(header)
        column.addView(Ui.hairline(this))
        column.addView(content)
        column.addView(actions)
        column.addView(Ui.hairline(this))
        column.addView(tabs)
        host.setContent(column)
        host.onTopChanged = { if (!host.isOpen) page().onTop() }
        Ui.insetForSystemBars(host)
        setContentView(host)

        pages = listOf(CalcPage(this), CurrencyPage(this), UnitsPage(this))
        tab = getPreferences(MODE_PRIVATE).getInt("tab", 0).coerceIn(0, pages.size - 1)
        tabs.setTabs(listOf(TabBarView.Tab("Calculator", Icon.CALCULATOR), TabBarView.Tab("Currency", Icon.CURRENCY), TabBarView.Tab("Units", Icon.UNITS)), tab)
        tabs.onSelect = { show(it) }
        show(tab)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        page().onShow()
    }

    override fun onPause() {
        resumed = false
        page().onHide()
        pages.forEach { it.save() }
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow(); io.shutdown()
        super.onDestroy()
    }

    fun page(): Page = pages[tab]

    fun show(t: Int) {
        if (resumed) page().onHide()
        host.closeAll()
        tab = t
        getPreferences(MODE_PRIVATE).edit().putInt("tab", t).apply()
        content.removeAllViews()
        content.addView(page().view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tabs.select(t)
        refreshChrome()
        if (resumed) page().onShow()
    }

    /** The header's title and buttons and the action area, from the page in front. */
    fun refreshChrome() {
        header.setTitle(page().title)
        header.clearActions()
        page().headerActions(header)
        header.addIcon(Icon.SETTINGS, "Settings") { host.open(SettingsSheet(this)) }
        val a = page().actions()
        actions.set(*a.toTypedArray())
    }

    // ------------------------------------------------------------------ exports through the system create-file screen

    fun createDocument(name: String, mime: String, write: (Uri) -> Unit) {
        pendingExport = write
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name)
        @Suppress("DEPRECATION") startActivityForResult(i, REQ_EXPORT)
    }

    @Deprecated("the platform's result path; no AndroidX here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_EXPORT) return
        val write = pendingExport; pendingExport = null
        val uri = data?.data
        if (resultCode == RESULT_OK && uri != null && write != null) write(uri)
    }

    // ------------------------------------------------------------------ keys and back

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && !host.isOpen && page().onPageKey(event.keyCode)) return true
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("the platform's back path; the manifest keeps it in force (enableOnBackInvokedCallback=false)")
    override fun onBackPressed() {
        if (!host.onBack()) @Suppress("DEPRECATION") super.onBackPressed()
    }

    /** One of the three pages. */
    abstract class Page(val host: CalculatorActivity) {
        abstract val title: String
        abstract val view: View
        open fun headerActions(h: HeaderView) {}
        open fun actions(): List<ActionRow.Action> = emptyList()
        /** In front and resumed. */
        open fun onShow() {}
        open fun onHide() {}
        /** A sheet over the page closed. */
        open fun onTop() {}
        /** Keep what must survive process death. */
        open fun save() {}
        open fun onPageKey(keyCode: Int): Boolean = false
    }

    companion object {
        private const val REQ_EXPORT = 7
        fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    }
}
