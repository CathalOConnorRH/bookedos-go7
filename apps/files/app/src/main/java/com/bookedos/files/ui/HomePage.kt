// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Environment
import android.view.View
import android.widget.LinearLayout
import com.bookedos.files.core.JobState
import com.bookedos.files.core.Sizes
import com.bookedos.files.data.Access
import com.bookedos.files.data.SafLocation
import com.bookedos.files.data.Volume
import com.bookedos.files.data.Volumes
import com.bookedos.files.engine.Jobs
import java.io.File

/**
 * Home: storage and its usual folders, Recent, Bookmarks, Trash, cards when mounted, selected folders by provider,
 * and jobs that need a look. Rows, not chips. When All files access is off (plan R1a: checked every time), the local
 * rows give way to one explanation, the system's grant screen, and Add folder ("Selected folders only").
 */
class HomePage(host: FilesActivity) : FilesActivity.Page(host) {

    private class Item(val title: String, val sub: String, val icon: Design.Icon, val bold: Boolean = false, val right: (() -> View)? = null,
                       val onLong: (() -> Unit)? = null, val onClick: () -> Unit)

    private val ctx = host
    private val list = PagedListView<Item>(ctx, Design.rowPx(ctx)) { bind(it) }
    override val title = "Files"
    override val view: View = list

    override fun headerButtons(): List<View> = listOf(Design.iconButton(ctx, Design.Icon.SETTINGS, "Settings") { settingsSheet(host) {} })

    override fun actions(): List<View> = if (host.pending != null) listOf(Design.pill(ctx, "Cancel", false) { host.pending = null }) else emptyList()

    override fun onResume() {
        host.load({ build() }) { r -> r.onSuccess { list.setItems(it, keepPage = true) } }
    }

    override fun onJobsChanged() = onResume()

    override fun pageKey(dir: Int) { if (dir > 0) list.next() else list.prev() }

    private fun build(): List<Item> {
        val out = ArrayList<Item>()
        val all = Access.allFiles()
        val open = host.app.journal.open().filter { it.state != JobState.DONE }
        val running = Jobs.running()
        val interrupted = open.count { it.state == JobState.INTERRUPTED }
        if (running != null || open.isNotEmpty() || Jobs.live.isNotEmpty()) {
            val sub = when {
                interrupted > 0 -> if (interrupted == 1) "1 interrupted" else "$interrupted interrupted"
                running != null -> running.title
                else -> "Finished"
            }
            out += Item("Jobs", sub, Design.Icon.JOB, bold = interrupted > 0) { host.push(JobPage(host)) }
        }
        if (!all) {
            out += Item("All files access is off", "Allow it, or add a folder", Design.Icon.INFO, bold = true) { accessSheet() }
        } else {
            val vols = Volumes.list(ctx)
            for (v in vols) out += volumeItem(v)
            val primary = vols.firstOrNull { it.primary }
            if (primary != null) {
                for ((name, icon) in listOf(Environment.DIRECTORY_DOWNLOADS to Design.Icon.DOWNLOAD, "Books" to Design.Icon.BOOK,
                        Environment.DIRECTORY_DOCUMENTS to Design.Icon.DOCUMENT, Environment.DIRECTORY_PICTURES to Design.Icon.PICTURE)) {
                    val f = File(primary.root, name)
                    if (f.isDirectory) out += Item(name, "Internal storage", icon) { host.push(FolderPage(host, Loc.Local(f.path))) }
                }
            }
        }
        out += Item("Recent", "Opened here", Design.Icon.RECENT) { host.push(FolderPage(host, Loc.Recent)) }
        out += Item("Bookmarks", "Saved folders", Design.Icon.BOOKMARK) { host.push(FolderPage(host, Loc.Bookmarks)) }
        if (all) out += Item("Trash", "Nothing is removed until you empty it", Design.Icon.TRASH) { host.push(TrashPage(host)) }
        for (l in try { host.saf.locations() } catch (_: Exception) { emptyList() }) out += safItem(l)
        out += Item("Add folder", "Selected folders only", Design.Icon.ADD) { host.pickFolder() }
        return out
    }

    private fun volumeItem(v: Volume): Item {
        val (total, free) = v.space()
        return Item(v.label, if (total > 0) "${Sizes.format(free)} free of ${Sizes.format(total)}" else "",
            if (v.primary) Design.Icon.STORAGE else Design.Icon.CARD, right = { UsageBar(ctx, if (total > 0) 1f - free.toFloat() / total else 0f) }) {
            host.push(FolderPage(host, Loc.Local(v.root.path)))
        }
    }

    private fun safItem(l: SafLocation): Item = Item(l.label, "${l.provider}, selected folder", Design.Icon.LOCATION,
        onLong = {
            confirmSheet(host, "Remove ${l.label}?", "Files stops seeing this folder. Nothing in it is deleted.", "Remove") {
                host.saf.remove(l.tree); onResume()
            }
        }) {
        host.push(FolderPage(host, Loc.Saf(l.tree.toString(), listOf(android.provider.DocumentsContract.getTreeDocumentId(l.tree) to l.label), l.provider)))
    }

    private fun bind(i: Item): View = Design.row(ctx, i.title, i.sub, i.icon, i.right?.invoke(), i.bold, onLongClick = i.onLong, onClick = i.onClick)

    /** The one explanation, then the system's own screen, or the folder picker. */
    private fun accessSheet() {
        val s = Sheet(ctx, "All files access", bottom = true) { host.closeSheet() }
        s.body.addView(Design.para(ctx, "Files needs All files access to show and manage your storage. Without it, add single folders instead.", 17f))
        s.footer(Design.pill(ctx, "Add folder", false) { host.closeSheet(); host.pickFolder() },
            Design.pill(ctx, "Allow", true) { host.closeSheet(); host.startActivity(Access.grantIntent(ctx)) })
        host.openSheet(s)
    }
}

/** Used space as an outlined bar filled with ink. */
class UsageBar(ctx: Context, private val used: Float) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    init {
        layoutParams = LinearLayout.LayoutParams(Design.dp(ctx, 96f), Design.dp(ctx, 12f)).apply { leftMargin = Design.dp(ctx, 12f) }
        contentDescription = "${(used * 100).toInt()}% used"
    }
    override fun onDraw(c: Canvas) {
        val l = Design.dpf(context, 1.5f); val h = height.toFloat(); val w = width.toFloat()
        r.set(l / 2, l / 2, w - l / 2, h - l / 2)
        p.style = Paint.Style.STROKE; p.strokeWidth = l; p.color = Design.INK
        c.drawRoundRect(r, h / 2, h / 2, p)
        p.style = Paint.Style.FILL
        r.set(0f, 0f, (w * used.coerceIn(0f, 1f)), h)
        c.drawRoundRect(r, h / 2, h / 2, p)
    }
}
