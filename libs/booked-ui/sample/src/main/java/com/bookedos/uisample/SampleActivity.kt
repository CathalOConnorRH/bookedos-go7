// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.uisample

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import com.bookedos.ui.ActionRow
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Icon
import com.bookedos.ui.PagedListView
import com.bookedos.ui.Palette
import com.bookedos.ui.Rows
import com.bookedos.ui.Sheet
import com.bookedos.ui.SheetHost
import com.bookedos.ui.TabBarView
import com.bookedos.ui.Ui

/** Every part of com.bookedos.ui on one screen: header, paged list, action area, tab bar, a sheet and a confirm. */
class SampleActivity : Activity() {
    private lateinit var host: SheetHost
    private lateinit var list: PagedListView<Int>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        host = SheetHost(this)
        val column = Ui.vertical(this)
        val header = HeaderView(this).apply {
            setTitle("Sample")
            addText("Mode", chosen = true) {}
            addIcon(Icon.SETTINGS, "Settings") { openSettings() }
        }
        list = PagedListView(this, 60f) { n, _ -> Rows.row(this, "Row ${n + 1}", "A line under it") {} }
        list.layoutParams = Ui.fill()
        list.setItems((0 until 40).toList())
        val actions = ActionRow(this).apply {
            set(ActionRow.Action("Clear") { host.confirm("Clear", "Clear every row?", "Clear") {} },
                ActionRow.Action("Add", filled = true, icon = Icon.ADD) {})
        }
        val tabs = TabBarView(this).apply {
            setTabs(listOf(TabBarView.Tab("Tape", Icon.TAPE), TabBarView.Tab("Currency", Icon.CURRENCY), TabBarView.Tab("Units", Icon.UNITS)), 0)
        }
        column.addView(header); column.addView(Ui.hairline(this)); column.addView(list)
        column.addView(actions); column.addView(Ui.hairline(this)); column.addView(tabs)
        host.setContent(column)
        Ui.insetForSystemBars(host)
        setContentView(host)
    }

    private fun openSettings() {
        val s = Sheet(this, "Settings", onCloseTap = { host.close() })
        s.row("A switch", right = Rows.Toggle(this, true, "A switch"))
        s.row("A plain row", "With a line under it") {}
        host.open(s)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && !host.isOpen && list.onPageKey(event.keyCode)) return true
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("the platform back path; the manifest keeps it in force")
    override fun onBackPressed() {
        if (!host.onBack()) @Suppress("DEPRECATION") super.onBackPressed()
    }
}
