// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import com.bookedos.feeds.MainActivity
import com.bookedos.feeds.Settings
import com.bookedos.feeds.data.ArticleRow
import com.bookedos.feeds.data.Scope
import com.bookedos.feeds.data.Store
import com.bookedos.ui.HeaderView
import com.bookedos.ui.PagedListView
import com.bookedos.ui.Palette
import com.bookedos.ui.Sheet
import com.bookedos.ui.Ui

/**
 * An article list (Unread, Today, a folder, a feed, ...), paged. Two row layouts: Compact (feed and time, then the title)
 * and Expansive (title, feed and time, a three-line summary, and a picture on the right when one is downloaded). Unread
 * titles are bold, read ones regular: the difference is weight, never grey. Long-press a row for its actions; the
 * header's Mark read offers all, or older than 24 hours to 30 days (Unread's Mark Old Articles Read).
 */
class ListScreen(host: MainActivity, private val title: String, private val scope: Scope) : Screen(host) {
    private var unreadOnly = Settings.unreadOnly(host) && scope !is Scope.Starred && scope !is Scope.Recent && scope !is Scope.Saved && scope !is Scope.InEdition
    private val compact = Settings.layout(host) == "compact"
    private var ids: List<Long> = emptyList()
    private val header = HeaderView(host)
    private val list = PagedListView<Long>(host, if (compact) 84f else 168f) { id, i -> row(id, i) }.apply {
        compactBar()
        emptyText = "Nothing here."
        onPageShown = { p -> pageShown(p) }
    }
    private var rows: Map<Long, ArticleRow> = emptyMap()
    private var lastPage = 0
    private var shownPage = -1

    override val view: View = Ui.vertical(host).apply {
        header.setTitle(title)
        header.setNavigation { host.back() }
        addView(header)
        addView(Ui.hairline(host))
        addView(list, Ui.fill())
    }

    private fun actions() {
        header.clearActions()
        if (scope !is Scope.Starred && scope !is Scope.Recent && scope !is Scope.InEdition)
            header.addText(if (unreadOnly) "Show all" else "Unread only", chosen = false) { unreadOnly = !unreadOnly; load(keepPlace = false) }
        header.addText("Mark read") { markReadSheet() }
        if (scope is Scope.InFeed) header.addText("Feed") { host.push(FeedScreen(host, scope.id)) }
        if (scope is Scope.InFolder) header.addText("Folder") { folderSheet(scope.id) }
    }

    override fun onShow() { actions(); load(keepPlace = true) }

    /** All ids at once (cheap), rows a page at a time when they are drawn. */
    private fun load(keepPlace: Boolean) {
        ids = host.store.ids(scope, unreadOnly, Settings.oldestFirst(host), System.currentTimeMillis())
        rows = host.store.rows(ids).associateBy { it.id }
        list.setItems(ids, if (keepPlace) com.bookedos.ui.PagedListView.Place.KEEP else com.bookedos.ui.PagedListView.Place.FIRST)
        actions()
    }

    private fun row(id: Long, index: Int): View {
        val r = rows[id] ?: return View(host)
        val meta = listOf(r.feedTitle, Format.ago(r.published, System.currentTimeMillis())).filter { it.isNotEmpty() }.joinToString("  ·  ")
        val col = Ui.vertical(host).apply { layoutParams = Ui.weighted() }
        val titleView = Ui.text(host, r.title.ifEmpty { r.summary.take(90) }, if (compact) Ui.BODY_SP else 19f, if (r.read) 400 else 700).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }
        val metaView = Ui.text(host, (if (r.starred) "Starred  ·  " else "") + meta, Ui.SMALL_SP).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        if (compact) { col.addView(metaView); col.addView(titleView.apply { setPadding(0, Ui.dp(host, 3f), 0, 0) }) }
        else {
            col.addView(titleView); col.addView(metaView.apply { setPadding(0, Ui.dp(host, 4f), 0, 0) })
            if (r.summary.isNotEmpty()) col.addView(Ui.text(host, r.summary, Ui.SMALL_SP).apply {
                maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, Ui.dp(host, 6f), 0, 0)
            })
        }
        return Ui.horizontal(host).apply {
            gravity = Gravity.TOP
            setPadding(Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 12f), Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 10f))
            isClickable = true; isFocusable = true
            setOnClickListener { open(index) }
            setOnLongClickListener { rowSheet(r, index); true }
            contentDescription = (if (r.read) "" else "Unread. ") + r.title + ". " + meta
            addView(col)
            if (!compact && r.imageUrl.isNotEmpty() && Settings.pictures(host)) host.pictures.thumb(r.imageUrl, Ui.dp(host, 104f))?.let { bmp ->
                run {
                    addView(ImageView(host).apply {
                        setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(host, 104f), Ui.dp(host, 104f)).apply { leftMargin = Ui.dp(host, 14f) }
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                }
            }
            // a hairline under each row: rows are fixed height, so the line sits at the same place on every page
            background = android.graphics.drawable.LayerDrawable(arrayOf(android.graphics.drawable.ColorDrawable(Palette.PAPER),
                android.graphics.drawable.ColorDrawable(Palette.HAIRLINE))).apply {
                setLayerInset(1, Ui.dp(host, Ui.MARGIN_DP), 0, Ui.dp(host, Ui.MARGIN_DP), 0)
                setLayerGravity(1, Gravity.BOTTOM); setLayerHeight(1, maxOf(1, Ui.dp(host, 1f)))
            }
        }
    }

    private fun open(index: Int) = host.push(ArticleScreen(host, ids, index))

    private fun rowSheet(r: ArticleRow, index: Int) {
        val now = System.currentTimeMillis()
        val sheet = Sheet(host, r.title) { host.sheets.close() }
        fun item(label: String, act: () -> Unit) = sheet.row(label) { host.sheets.close(); act(); load(true) }
        item(if (r.starred) "Remove star" else "Star") { host.store.setStarred(r.id, !r.starred, now) }
        item(if (r.read) "Mark unread" else "Mark read") { host.store.setRead(listOf(r.id), !r.read, now) }
        item("Mark everything above read") { host.store.setRead(ids.take(index), true, now) }
        item("Mark everything below read") { host.store.setRead(ids.drop(index + 1), true, now) }
        if (r.url.isNotEmpty()) {
            item("Share") { Share.link(host, r.title, r.url) }
            item("Open in browser") { Share.browser(host, r.url) }
        }
        host.sheets.open(sheet)
    }

    private fun folderSheet(id: Long) {
        val s = Sheet(host, title) { host.sheets.close() }
        s.row("Rename") {
            host.sheets.close()
            val f = Fields.field(host, "Folder name") {}.apply { setText(title) }
            val r = Sheet(host, "Rename") { host.sheets.close() }
            r.body.addView(Ui.vertical(host).apply { setPadding(Ui.dp(host, Ui.MARGIN_DP), 0, Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 12f)); addView(f, Ui.matchWrap()) })
            r.footer("Save") { val n = f.text.toString().trim(); if (n.isNotEmpty()) host.store.renameFolder(id, n); host.sheets.close(); header.setTitle(n) }
            host.sheets.open(r)
        }
        s.row("Delete folder", "Its feeds stay, in no folder") { host.sheets.close(); host.store.deleteFolder(id); host.pop() }
        host.sheets.open(s)
    }

    private fun markReadSheet() {
        val now = System.currentTimeMillis()
        val sheet = Sheet(host, "Mark read") { host.sheets.close() }
        fun item(label: String, before: Long) = sheet.row(label) {
            host.sheets.close(); host.store.markOlderRead(scope, before, now); load(keepPlace = false)
        }
        item("Everything in $title", Long.MAX_VALUE)
        for ((label, days) in listOf("Older than 24 hours" to 1, "Older than 3 days" to 3, "Older than a week" to 7, "Older than 2 weeks" to 14, "Older than 30 days" to 30))
            item(label, now - days * Store.DAY)
        host.sheets.open(sheet)
    }

    /** Mark read when the page turns (setting): turning forward past a page, by any means, marks that page's articles. */
    private fun pageShown(p: Int) {
        if (Settings.markOnTurn(host) && shownPage >= 0 && p > shownPage)
            host.store.setRead(list.paging().range(shownPage).mapNotNull { ids.getOrNull(it) }, true, System.currentTimeMillis())
        shownPage = p; lastPage = p
    }

    override fun onKey(keyCode: Int): Boolean = list.onPageKey(keyCode)
}
