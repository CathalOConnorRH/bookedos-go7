// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths

/** What an interrupted job left, and what may be done about it. */
data class RecoveryReport(
    val job: JobRecord,
    val published: Int,
    val partialFiles: Int,
    val sourcesLeft: Int,
    val canResume: Boolean,
    val canKeep: Boolean,
    val canRemove: Boolean,
)

/**
 * After a crash or a restart. The journal says what was meant; the disk says what happened. [reconcile] brings each
 * unfinished step in line with the files (a staged copy whose rename happened is marked published only if its hash
 * matches; a temporary file that does not match is thrown away). A source is never deleted on the journal's word:
 * a resumed job is marked recovered, and the engine then re-reads both the copy and the original in full before
 * deleting the original.
 */
class Recovery(private val policy: PathPolicy, private val ops: LocalFileOps) {

    private val journal get() = ops.journal
    private fun p(s: String) = Paths.get(s)
    private fun exists(s: String?) = s != null && Files.exists(p(s), LinkOption.NOFOLLOW_LINKS)

    /** Every unfinished step brought in line with the disk (LocalFileOps.settle). */
    fun reconcile(jobId: Long) {
        val all = journal.steps(jobId).toMutableList()
        for (i in all.indices) all[i] = ops.settle(all[i], all)
    }

    fun inspect(jobId: Long): RecoveryReport {
        reconcile(jobId)
        val job = journal.job(jobId)
        val steps = journal.steps(jobId)
        val published = steps.count { (it.kind == StepKind.COPY_FILE || it.kind == StepKind.RENAME) && (it.stage == StepStage.PUBLISHED || it.stage == StepStage.DONE) }
        val partial = steps.count { !it.stage.terminal && it.temp != null && exists(it.temp) }
        val left = steps.count { it.kind == StepKind.DELETE_SOURCE && !it.stage.terminal }
        val copyLike = job.kind == JobKind.COPY || job.kind == JobKind.MOVE || job.kind == JobKind.EXTRACT || job.kind == JobKind.COMPRESS
        return RecoveryReport(job, published, partial, left,
            canResume = job.state == JobState.INTERRUPTED || job.state == JobState.FAILED || job.state == JobState.CANCELLED || job.state == JobState.PARTIAL,
            canKeep = job.kind != JobKind.COMPRESS,
            canRemove = copyLike)
    }

    /** Resume: the same plan from where the disk says it is, with full re-reads before any source is deleted. */
    fun resume(jobId: Long, cancel: CancelToken = CancelToken(), progress: (Progress) -> Unit = {}): JobRecord {
        reconcile(jobId)
        dropFragments(jobId, keepStaged = true)
        val j = journal.job(jobId)
        journal.store.putJob(j.copy(recovered = true))
        return ops.run(jobId, cancel, progress)
    }

    /** Keep what was finished, throw away fragments; originals are left as they are. */
    fun keepPartial(jobId: Long): JobRecord {
        reconcile(jobId)
        for (st in journal.steps(jobId)) {
            val stagedCopy = st.kind == StepKind.COPY_FILE && st.stage == StepStage.STAGED
            val partFolder = st.kind == StepKind.EXTRACT && (st.stage == StepStage.STARTED || st.stage == StepStage.STAGED)
            if ((stagedCopy || partFolder) && st.temp != null && exists(st.temp)) {
                // a checked copy, or a partly unpacked folder, is still useful: it is given its name as it is
                val dest = p(st.dest!!); val parent = dest.parent
                val name = ConflictPolicy.keepBothName(dest.fileName.toString(), partFolder) { Files.exists(parent.resolve(it), LinkOption.NOFOLLOW_LINKS) }
                policy.check(parent.resolve(name))
                Files.move(p(st.temp), parent.resolve(name))
                journal.setStep(st, StepStage.PUBLISHED) { it.copy(dest = parent.resolve(name).toString(), destModified = Stat.of(parent.resolve(name))?.modified ?: 0) }
            }
        }
        dropFragments(jobId, keepStaged = false)
        return close(jobId, "Kept partial copy")
    }

    /**
     * Take back what the job made, but only where the original still exists and matches the copy by hash: a copy
     * whose original is gone is the only copy, and stays. A replaced file comes back from Trash. A same-volume move is
     * renamed back if its old place is free.
     */
    fun removePartial(jobId: Long): JobRecord {
        reconcile(jobId)
        dropFragments(jobId, keepStaged = false)
        var kept = 0
        val steps = journal.steps(jobId)
        for (st in steps.asReversed()) {
            try {
                when {
                    st.kind == StepKind.COPY_FILE && st.stage == StepStage.PUBLISHED -> {
                        val src = p(st.src!!); val dest = p(st.dest!!)
                        val ok = Files.exists(src, LinkOption.NOFOLLOW_LINKS) && Hash.of(src).first == st.hash
                        if (ok && Files.exists(dest, LinkOption.NOFOLLOW_LINKS) && Hash.of(dest).first == st.hash) {
                            policy.check(dest); Files.delete(dest); journal.setStep(st, StepStage.REMOVED)
                        } else if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) kept++
                    }
                    st.kind == StepKind.MKDIR && st.stage == StepStage.DONE -> {
                        val d = p(st.dest!!)
                        try { Files.delete(d); journal.setStep(st, StepStage.REMOVED) } catch (_: IOException) { }
                    }
                    st.kind == StepKind.RENAME && st.stage == StepStage.DONE -> {
                        val src = p(st.src!!); val dest = p(st.dest!!)
                        if (!Files.exists(src, LinkOption.NOFOLLOW_LINKS) && Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
                            Files.move(dest, src, LinkOption.NOFOLLOW_LINKS); journal.setStep(st, StepStage.REMOVED)
                        } else kept++
                    }
                    st.kind == StepKind.TRASH && st.stage == StepStage.DONE -> {
                        val t = LocalTrash(p(st.dest!!))
                        if (t.has(st.extra!!)) { t.restore(st.extra); journal.setStep(st, StepStage.REMOVED) }
                    }
                    (st.kind == StepKind.EXTRACT || st.kind == StepKind.COMPRESS) && st.stage == StepStage.PUBLISHED -> {
                        val d = p(st.dest!!)
                        if (Stat.of(d)?.modified == st.destModified) { Tree.delete(d); journal.setStep(st, StepStage.REMOVED) } else kept++
                    }
                }
            } catch (_: IOException) { kept++ }
        }
        return close(jobId, if (kept > 0) "Removed partial copy; $kept kept" else "Removed partial copy")
    }

    /** Temporary siblings and staging folders of steps that did not finish. Only paths the journal names. */
    private fun dropFragments(jobId: Long, keepStaged: Boolean) {
        for (st in journal.steps(jobId)) {
            if (st.stage.terminal) continue
            val t = st.temp ?: continue
            val tp = p(t)
            if (!tp.fileName.toString().startsWith(LocalFileOps.PART_MARK)) continue
            if (keepStaged && st.stage == StepStage.STAGED && st.kind == StepKind.COPY_FILE) continue     // a checked copy, kept for Resume
            try { Tree.delete(tp) } catch (_: IOException) {}
            if (st.stage == StepStage.STARTED || st.stage == StepStage.STAGED) journal.setStep(st, StepStage.PENDING) { it.copy(temp = null) }
            else if (st.stage == StepStage.FAILED) journal.store.putStep(st.copy(temp = null))
        }
    }

    private fun close(jobId: Long, message: String): JobRecord {
        val j = journal.job(jobId)
        if (j.state == JobState.RUNNING) journal.setJob(jobId, JobState.INTERRUPTED)
        return journal.setJob(jobId, JobState.CLOSED, message)
    }
}
