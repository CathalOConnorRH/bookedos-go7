// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.view.View
import com.bookedos.files.core.JobRecord
import com.bookedos.files.core.JobState
import com.bookedos.files.core.LocalFileOps
import com.bookedos.files.core.Recovery
import com.bookedos.files.core.RecoveryReport
import com.bookedos.files.data.Volumes
import com.bookedos.files.engine.Jobs
import com.bookedos.files.engine.Live
import com.bookedos.files.engine.Work

/**
 * Jobs: what is running (with Cancel, which stops before the next step that removes anything), what finished and how,
 * and what was interrupted by a crash or a restart, with Resume, Keep partial copy and Remove partial copy. The text
 * updates at most every 1.5 s while a job runs.
 */
class JobPage(host: FilesActivity) : FilesActivity.Page(host) {

    private class Row(val title: String, val sub: String, val bold: Boolean, val live: Live?, val job: JobRecord?)

    private val ctx = host
    private val list = PagedListView<Row>(ctx, Design.rowPx(ctx, 72f)) { bind(it) }
    override val title = "Jobs"
    override val view: View = list

    init { list.empty = Design.para(ctx, "No jobs", 18f, 500) }

    override fun onResume() { refresh() }
    override fun onJobsChanged() { if (!host.sheets.isOpen) refresh() }
    override fun pageKey(dir: Int) { if (dir > 0) list.next() else list.prev() }

    override fun actions(): List<View> {
        val done = Jobs.live.any { it.finished } || host.app.journal.open().any { it.state == JobState.DONE }
        return if (done) listOf(Design.pill(ctx, "Clear finished", false) { clear() }) else emptyList()
    }

    private fun refresh() {
        host.load({
            val jobs = host.app.journal.open()
            val rows = ArrayList<Row>()
            val shownIds = HashSet<Long>()
            for (l in Jobs.live.reversed()) {
                if (l.journalId != null && l.finished) continue      // the journal's row tells how it ended
                l.journalId?.let { shownIds += it }
                rows += Row(l.title, if (l.finished || Jobs.running() === l) l.line else "Waiting", l.failed, l, null)
            }
            for (j in jobs) if (j.id !in shownIds) rows += Row(j.title, words(j), j.state == JobState.INTERRUPTED || j.state == JobState.FAILED, null, j)
            rows
        }) { r -> r.onSuccess { list.setItems(it, keepPage = true); host.chrome() } }
    }

    private fun words(j: JobRecord): String = when (j.state) {
        JobState.INTERRUPTED -> "Interrupted. Tap to choose what to do"
        JobState.PLANNED -> "Waiting"
        JobState.RUNNING -> "Running"
        else -> j.message ?: j.state.name.lowercase().replaceFirstChar { it.uppercase() }
    }

    private fun bind(r: Row): View = Design.row(ctx, r.title, r.sub, Design.Icon.JOB, bold = r.bold) { open(r) }

    private fun open(r: Row) {
        val l = r.live
        if (l != null && !l.finished) {
            confirmSheet(host, "Cancel ${r.title}?", "It stops before the next step. What is already done stays.", "Cancel job") { Jobs.cancel(l) }
            return
        }
        if (l != null) { Jobs.dismiss(l); refresh(); return }
        val j = r.job ?: return
        if (j.state == JobState.DONE) { host.app.journal.setJob(j.id, JobState.CLOSED); refresh(); return }
        host.load({
            val policy = Volumes.policy(ctx)
            Recovery(policy, LocalFileOps(policy, host.app.journal)).inspect(j.id)
        }) { res ->
            res.onFailure { host.notice("Can't check this job", host.words(it)) }
            res.onSuccess { recoverySheet(it) }
        }
    }

    private fun recoverySheet(rep: RecoveryReport) {
        val j = rep.job
        val s = Sheet(ctx, j.title, bottom = true) { host.closeSheet() }
        val lines = ArrayList<String>()
        lines += words(j)
        if (rep.published > 0) lines += "${rep.published} done"
        if (rep.partialFiles > 0) lines += "${rep.partialFiles} partly copied"
        if (rep.sourcesLeft > 0) lines += "${rep.sourcesLeft} originals not yet removed"
        s.body.addView(Design.para(ctx, lines.joinToString("\n"), 17f))
        val buttons = ArrayList<View>()
        val submit = { mode: Work.Mode -> host.closeSheet(); Jobs.submit(host, Work.Journaled(j.title, j.id, mode)); refresh() }
        if (rep.canRemove) buttons += Design.pill(ctx, "Remove partial copy", false, labelSp = 14f) {
            host.closeSheet()
            confirmSheet(host, "Remove partial copy?", "Copies whose original still exists are removed. Nothing else.", "Remove") { submit(Work.Mode.REMOVE) }
        }
        if (rep.canKeep) buttons += Design.pill(ctx, if (j.state == JobState.INTERRUPTED) "Keep partial copy" else "Close", false, labelSp = 14f) {
            if (j.state == JobState.INTERRUPTED) submit(Work.Mode.KEEP) else { host.closeSheet(); host.app.journal.setJob(j.id, JobState.CLOSED); refresh() }
        }
        if (rep.canResume) buttons += Design.pill(ctx, "Resume", true, labelSp = 14f) { submit(Work.Mode.RESUME) }
        s.footer(*buttons.toTypedArray())
        host.openSheet(s)
    }

    private fun clear() {
        Jobs.live.filter { it.finished }.forEach { Jobs.dismiss(it) }
        host.load({ host.app.journal.open().filter { it.state == JobState.DONE }.forEach { host.app.journal.setJob(it.id, JobState.CLOSED) } }) { refresh() }
    }
}
