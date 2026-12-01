// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.epd.UpdateQuality
import com.bookedos.reader.plugin.ReaderPlugin
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.Eink
import com.bookedos.reader.ui.PanelClean
import com.bookedos.reader.ui.ReaderActivity
import com.bookedos.reader.ui.InkScroll

/**
 * Libby, a screen of its own, opened from Add books (2026-09-24: "There is no more tabs ... Libby opens all of the
 * features worked on for Libby"): every card's library searched, the lists to browse, the filter, your loans and holds,
 * and your libraries. What it shows is [LibbyTab]'s, as it was on the shelf's tab; this is its frame: a header with Back,
 * a search field of its own, and a progress line at the foot.
 *
 * Back goes from results to Browse first, then leaves (the arrow in the header does the same).
 */
class LibbyActivity : Activity() {

    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var searchField: EditText
    private lateinit var statusLine: TextView
    /** The foot (a rule, and the progress line under it): nothing below the page moves, so a repaint of the page ends at its top. */
    private lateinit var foot: LinearLayout
    private var tab: LibbyTab? = null
    private var host: Host? = null
    /** The palette this screen was built in: Settings can change it underneath. */
    private var builtDark = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        builtDark = Prefs(this).darkMode
        Design.setDark(builtDark)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Design.PAPER) }
        Eink.insetForStatusBar(root)
        root.addView(Design.header(this, "Libby") { @Suppress("DEPRECATION") onBackPressed() })

        val search = Design.field(this, "Search", Design.Icon.SEARCH)
        searchField = Design.fieldEdit(search).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            // Libby is searched on the search key, not once a letter
            setOnEditorActionListener { v, _, event ->
                // a hardware Enter comes twice, down and up: one search, on the down
                if (event != null && event.action != android.view.KeyEvent.ACTION_DOWN) return@setOnEditorActionListener true
                tab?.search(v.text.toString())
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                true
            }
        }
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(this, 48f)).apply {
            setMargins(Design.dp(this@LibbyActivity, 20f), Design.dp(this@LibbyActivity, 6f), Design.dp(this@LibbyActivity, 20f), 0)
        })

        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = InkScroll(this).apply { addView(body); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f); isVerticalScrollBarEnabled = false }
        root.addView(scroll)

        foot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        foot.addView(Design.hairline(this))
        statusLine = Design.text(this, "", 12.5f, 400, Design.SECONDARY).apply {
            setPadding(Design.dp(context, 20f), Design.dp(context, 8f), Design.dp(context, 20f), Design.dp(context, 10f)); visibility = View.GONE
        }
        foot.addView(statusLine)
        root.addView(foot)
        setContentView(root)

        val h = Host(); host = h
        tab = LibbyTab(h)
        // drawn in onResume, which follows at once (drawn here as well, it was built twice as it opened)
    }

    override fun onResume() {
        super.onResume()
        // Dark App switched in Settings while this screen waited underneath: built again, whole, in the new palette
        if (Prefs(this).darkMode != builtDark) { recreate(); return }
        // back from Libraries, a sign-in or a book: shown as things are now (a card added, a loan read)
        refresh()
        tab?.resumed()
    }

    /** Back: results give way to Browse first (the arrow on their heading, the search key on an empty field do the same). */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (tab?.back() != true) @Suppress("DEPRECATION") super.onBackPressed() }

    override fun onDestroy() { host?.live = false; tab?.close(); super.onDestroy() }

    private fun refresh() {
        val t = tab ?: return
        body.removeAllViews()
        searchField.hint = t.searchHint
        t.render(body)
    }

    /**
     * What the Libby screen's tab may ask of it. A job still finishing once the screen has gone (its last progress line,
     * its redraw) draws nothing.
     */
    private inner class Host : ReaderPlugin.Host {
        var live = true
        override val activity: Activity get() = this@LibbyActivity
        override fun redraw() = redraw(false)
        override fun redraw(clean: Boolean) {
            if (!live) return
            // a page swapped for another (results shown or put away) opens at its top, and is cleaned; a change within the
            // page is a partial of it, asked for by the screen (the daemon's settle misses a lone frame after a still moment)
            if (clean) scroll.scrollTo(0, 0)
            refresh()
            if (clean) PanelClean.changed(this@LibbyActivity, UpdateQuality.CLEAN) { pageArea() }
            else PanelClean.changed(this@LibbyActivity, UpdateQuality.TEXT, pageArea()) { pageArea() }
        }
        override fun openBook(id: Long) = ReaderActivity.open(this@LibbyActivity, id)
        override fun status(text: String?) {
            if (!live) return
            val was = statusLine.text.toString() to statusLine.visibility
            statusLine.text = text ?: ""; statusLine.visibility = if (text == null) View.GONE else View.VISIBLE
            if (was != (statusLine.text.toString() to statusLine.visibility)) lineChanged()
        }
        override fun setQuery(text: String) { if (live && searchField.text.toString() != text) searchField.setText(text) }
    }

    /**
     * The part of the screen the tab redraws: from the search field to the foot, the whole width. Under nine tenths of the
     * panel's height, so it goes as a partial, never a flash. Null before it has been laid out.
     */
    private fun pageArea(): android.graphics.Rect? {
        val box = searchField.parent as? View ?: return null
        if (!box.isLaidOut || !foot.isLaidOut) return null
        val top = IntArray(2).also { box.getLocationOnScreen(it) }[1]
        val bottom = IntArray(2).also { foot.getLocationOnScreen(it) }[1]
        val screen = window.decorView.height
        return android.graphics.Rect(0, top, window.decorView.width, minOf(bottom, top + screen * 9 / 10 - 1))
    }

    /**
     * The progress line came, went or changed (a download's percentage): a partial of a fixed band at the foot, the line,
     * its rule and the edge of the page it moves, as the shelf's. Measured from the foot before the new layout, the line
     * coming for the first time fell partly outside the box (review, S9).
     */
    private fun lineChanged() {
        val h = window.decorView.height
        if (h <= 0) return
        PanelClean.changed(this, UpdateQuality.TEXT, android.graphics.Rect(0, h - Design.dp(this, LINE_BAND_DP), window.decorView.width, h))
    }

    private companion object {
        /** The band at the foot a progress line coming or going changes (the shelf's own). */
        const val LINE_BAND_DP = 72f
    }
}
