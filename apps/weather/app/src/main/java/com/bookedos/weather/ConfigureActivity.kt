// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.ImageView
import com.bookedos.ui.ActionRow
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Icon
import com.bookedos.ui.IconDrawable
import com.bookedos.ui.PagedListView
import com.bookedos.ui.Palette
import com.bookedos.ui.Rows
import com.bookedos.ui.Ui

/**
 * A widget's place, chosen when it is placed (and again from the launcher's Reconfigure): the default place (it then
 * follows whichever place is the default), or one saved place.
 */
class ConfigureActivity : Activity() {
    private var id = AppWidgetManager.INVALID_APPWIDGET_ID
    private var list: PagedListView<Pair<String?, String>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        Weather.init(this)
        id = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        val header = HeaderView(this).apply { setTitle("Widget place"); setNavigation("Cancel") { finish() } }
        val body = FrameLayout(this).apply { layoutParams = Ui.fill() }
        val actions = ActionRow(this)
        val root = Ui.vertical(this).apply {
            setBackgroundColor(Palette.PAPER)
            addView(header); addView(Ui.hairline(this@ConfigureActivity)); addView(body); addView(actions)
        }
        Ui.insetForSystemBars(root)
        setContentView(root)
        val places = Weather.places
        if (places.isEmpty) {
            body.addView(Ui.text(this, "Add a place in Weather first. The widget shows it once you do.", Ui.BODY_SP).apply {
                setPadding(Ui.dp(context, Ui.MARGIN_DP), Ui.dp(context, 20f), Ui.dp(context, Ui.MARGIN_DP), 0); setLineSpacing(0f, 1.15f)
            }, FrameLayout.LayoutParams(-1, -2))
            actions.set(ActionRow.Action("Open Weather", filled = true) { done(null); startActivity(Intent(this, MainActivity::class.java)) })
            return
        }
        val current = Weather.binding(id)?.placeId
        val items = listOf<Pair<String?, String>>(null to "The default place (${places.default?.name})") + places.places.map { it.id to (if (it.here) "Here: ${it.name}" else it.name) }
        list = PagedListView<Pair<String?, String>>(this, 64f) { (pid, label), _ ->
            val chosen = Weather.binding(id) != null && pid == current
            Rows.row(this, label, if (pid == null) "Follows the default" else places[pid]?.subtitle ?: "",
                if (chosen) ImageView(this).apply { setImageDrawable(IconDrawable(Icon.CHECK, Ui.dp(context, 24f), Palette.INK)) } else null) { done(pid) }
                .apply { isSelected = chosen }
        }.apply { hideSinglePage = true; compactBar() }
        body.addView(list, FrameLayout.LayoutParams(-1, -1))
        list!!.setItems(items)
        actions.set()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
        list?.onPageKey(keyCode)?.takeIf { it } ?: super.onKeyDown(keyCode, event)

    private fun done(placeId: String?) {
        Weather.bind(id, placeId)
        val awm = AppWidgetManager.getInstance(this)
        Widgets.kindOf(this, id)?.let { k -> runCatching { awm.updateAppWidget(id, Widgets.views(this, k, id, awm.getAppWidgetOptions(id))) } }
        WidgetJob.sync(this); WidgetJob.soon(this)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        finish()
    }
}
