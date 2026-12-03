// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.ui

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.bookedos.feeds.MainActivity
import com.bookedos.feeds.data.Scope
import com.bookedos.feeds.sync.RefreshState
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Icon
import com.bookedos.ui.PagedListView
import com.bookedos.ui.Palette
import com.bookedos.ui.Rows
import com.bookedos.ui.Ui
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Home: the lists with their unread counts (Unread, Today, Starred, Saved, Recently read), then each folder and the feeds
 * in no folder, paged. Under the header one line says when the feeds were last updated, or how far a refresh has got
 * (no spinner: a line of text changes, one small update).
 */
class HomeScreen(host: MainActivity) : Screen(host) {
    private sealed class Entry {
        data class Section(val title: String) : Entry()
        data class Item(val label: String, val count: Int, val sub: String = "", val open: () -> Unit) : Entry()
    }

    private val status = Ui.text(host, "", Ui.SMALL_SP).apply {
        setPadding(Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 6f), Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 6f))
    }
    private val list = PagedListView<Entry>(host, 60f) { e, _ -> row(e) }.apply { compactBar(); hideSinglePage = true }
    private val listener = { showStatus() }

    override val view: View = Ui.vertical(host).apply {
        addView(HeaderView(host).apply {
            setTitle("Feeds")
            addIcon(Icon.SEARCH, "Search") { host.push(SearchScreen(host)) }
            addIcon(Icon.ADD, "Add a feed") { host.push(AddScreen(host)) }
            addIcon(Icon.REFRESH, "Refresh") { RefreshState.now(host); showStatus() }
            addIcon(Icon.SETTINGS, "Settings") { host.push(SettingsScreen(host)) }
        })
        addView(status)
        addView(Ui.hairline(host))
        addView(list, Ui.fill())
    }

    private fun row(e: Entry): View = when (e) {
        is Entry.Section -> Ui.text(host, e.title, Ui.SMALL_SP, 700).apply {
            gravity = Gravity.BOTTOM
            setPadding(Ui.dp(host, Ui.MARGIN_DP), 0, Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 8f))
            isFocusable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "${e.title}, heading"
        }
        is Entry.Item -> Rows.row(host, e.label, e.sub, right = Ui.digits(host, if (e.count > 0) e.count.toString() else "", Ui.BODY_SP, 700).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            layoutParams = LinearLayout.LayoutParams(Ui.dp(host, 72f), LinearLayout.LayoutParams.MATCH_PARENT)
        }) { e.open() }.apply { contentDescription = if (e.count > 0) "${e.label}, ${e.count} unread" else e.label }
    }

    override fun onShow() {
        RefreshState.listen(listener)
        showStatus(); load()
    }

    override fun onHide() { RefreshState.unlisten(listener) }
    override fun onDestroy() { RefreshState.unlisten(listener) }

    private var wasRunning = false

    private fun showStatus() {
        val p = RefreshState.progress
        status.text = when {
            RefreshState.running && p != null && p.phase == "texts" && p.total > 0 -> "Getting article text, ${p.done + 1} of ${p.total}"
            RefreshState.running && p != null && p.total > 0 -> "Updating ${p.done + 1} of ${p.total} feeds"
            RefreshState.running -> "Updating"
            else -> host.store.meta("last_refresh")?.toLongOrNull()?.let { "Updated ${when2(it)}" } ?: "Not updated yet"
        }
        if (wasRunning && !RefreshState.running) load()
        wasRunning = RefreshState.running
    }

    private fun when2(t: Long): String {
        val today = com.bookedos.feeds.data.Store.startOfDay(System.currentTimeMillis())
        val time = SimpleDateFormat("h:mm a", Locale.US).format(Date(t))
        return if (t >= today) time else SimpleDateFormat("MMM d", Locale.US).format(Date(t)) + ", " + time
    }

    private fun load() {
        val s = host.store
        val now = System.currentTimeMillis()
        val c = s.counts(now)
        val feeds = s.feeds()
        val out = ArrayList<Entry>()
        fun open(title: String, scope: Scope) = { host.push(ListScreen(host, title, scope)) }
        if (com.bookedos.feeds.Settings.editionOn(host)) {
            val e = com.bookedos.feeds.data.Editions(s).latest()
            val nextAt = SimpleDateFormat("h:mm a", Locale.US).format(Date(com.bookedos.feeds.data.Editions(s).next(now, com.bookedos.feeds.Settings.editionTime(host))))
            if (e != null) out += Entry.Item("Edition", e.unread, "${SimpleDateFormat("EEEE", Locale.US).format(Date(e.target))}'s, ${e.count} articles. Next at $nextAt") { host.push(EditionScreen(host, e)) }
            else out += Entry.Item("Edition", 0, "The first issue comes at $nextAt") {}
        }
        out += Entry.Item("Unread", c.unread, open = open("Unread", Scope.All))
        out += Entry.Item("Today", c.today, open = open("Today", Scope.Today))
        out += Entry.Item("Starred", 0, if (c.starred > 0) "${c.starred} kept" else "", open("Starred", Scope.Starred))
        out += Entry.Item("Saved", c.saved, open = open("Saved", Scope.Saved))
        out += Entry.Item("Recently read", 0, open = open("Recently read", Scope.Recent))
        val folders = s.folders()
        if (folders.isNotEmpty()) {
            out += Entry.Section("Folders")
            for (f in folders) out += Entry.Item(f.name, c.byFolder[f.id] ?: 0, feeds.count { it.folderId == f.id }.let { n -> if (n == 1) "1 feed" else "$n feeds" }, open(f.name, Scope.InFolder(f.id)))
        }
        val loose = feeds.filter { it.folderId == null }
        if (loose.isNotEmpty()) {
            out += Entry.Section("Feeds")
            for (f in loose) out += Entry.Item(f.title, f.unread, if (f.error.isNotEmpty()) "Not updating: ${f.error}" else "", open(f.title, Scope.InFeed(f.id)))
        }
        if (feeds.isEmpty()) out += Entry.Item("Add your first feed", 0, "A site's address, a feed's address, or an OPML file") { host.push(AddScreen(host)) }
        list.setItems(out)
    }

    override fun onKey(keyCode: Int): Boolean = list.onPageKey(keyCode)
}
