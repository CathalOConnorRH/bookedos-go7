// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.view.View
import com.bookedos.files.core.LocalFileOps
import com.bookedos.files.core.LocalTrash
import com.bookedos.files.core.OperationPlanner
import com.bookedos.files.core.Plan
import com.bookedos.files.core.Sizes
import com.bookedos.files.core.SpaceProbe
import com.bookedos.files.core.TrashEntry
import com.bookedos.files.data.Access
import com.bookedos.files.data.Volume
import com.bookedos.files.data.Volumes
import com.bookedos.files.engine.Jobs
import com.bookedos.files.engine.Work

/**
 * Trash, on every mounted volume (each keeps its own, so nothing is copied to be trashed). Restore never overwrites;
 * Delete forever and Empty trash ask first and say how much goes. Nothing is ever removed by time.
 */
class TrashPage(host: FilesActivity) : FilesActivity.Page(host) {

    private class Row(val volume: Volume, val entry: TrashEntry)

    private val ctx = host
    private val list = PagedListView<Row>(ctx, Design.rowPx(ctx)) { bind(it) }
    private var rows: List<Row> = emptyList()
    override val title = "Trash"
    override val view: View = list

    init { list.empty = Design.para(ctx, "Trash is empty", 18f, 500) }

    override fun onResume() {
        host.load({
            if (!Access.allFiles()) emptyList() else Volumes.list(ctx).flatMap { v ->
                val t = LocalTrash(v.root.toPath()); t.reconcile(); t.list().map { Row(v, it) }
            }.sortedByDescending { it.entry.time }
        }) { r -> r.onSuccess { rows = it; list.setItems(it, keepPage = true); host.chrome() }; r.onFailure { host.notice("Can't read Trash", host.words(it)) } }
    }

    override fun pageKey(dir: Int) { if (dir > 0) list.next() else list.prev() }

    override fun actions(): List<View> = if (rows.isEmpty()) emptyList() else
        listOf(Design.pill(ctx, "Empty trash (${Sizes.format(rows.sumOf { it.entry.size })})", true, Design.Icon.TRASH) { empty() })

    private fun from(e: TrashEntry, v: Volume): String = e.originalPath?.let { p -> (v.label + "/" + p.substringBeforeLast('/', "")).trimEnd('/') } ?: "Place unknown"

    private fun bind(r: Row): View {
        val e = r.entry
        val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(e.time)
        return Design.row(ctx, e.name, "From ${from(e, r.volume)}, ${Sizes.format(e.size)}, $date",
            if (e.isDir) Design.Icon.FOLDER else Design.Icon.FILE) { item(r) }
    }

    private fun item(r: Row) {
        val e = r.entry
        val s = Sheet(ctx, e.name, bottom = true) { host.closeSheet() }
        s.body.addView(Design.para(ctx, "From ${from(e, r.volume)}\n${Sizes.format(e.size)}", 16f))
        s.footer(
            Design.pill(ctx, "Delete forever", false) {
                host.closeSheet()
                confirmSheet(host, "Delete ${e.name} forever?", "${Sizes.format(e.size)}. It can't be restored after this.", "Delete") {
                    run { OperationPlanner(Volumes.policy(ctx), SpaceProbe.REAL).deleteForever(r.volume.root.toPath(), listOf(e.id)) }
                }
            },
            Design.pill(ctx, "Restore", true, Design.Icon.RESTORE) {
                host.closeSheet()
                run { OperationPlanner(Volumes.policy(ctx), SpaceProbe.REAL).restore(r.volume.root.toPath(), listOf(e.id)) }
            })
        host.openSheet(s)
    }

    private fun empty() {
        val total = rows.sumOf { it.entry.size }
        confirmSheet(host, "Empty trash?", "${Sizes.items(rows.size)}, ${Sizes.format(total)}, deleted forever. It can't be undone.", "Empty trash") {
            for ((v, rs) in rows.groupBy { it.volume }) run { OperationPlanner(Volumes.policy(ctx), SpaceProbe.REAL).deleteForever(v.root.toPath(), rs.map { it.entry.id }) }
        }
    }

    private fun run(make: () -> Plan) {
        host.load({ val p = make(); LocalFileOps(Volumes.policy(ctx), host.app.journal).start(p) to p }) { r ->
            r.onFailure { host.notice("Can't start", host.words(it)) }
            r.onSuccess { (id, p) -> Jobs.submit(host, Work.Journaled(p.job.title, id)); host.push(JobPage(host)) }
        }
    }
}
