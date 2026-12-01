// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

enum class JobKind { COPY, MOVE, TRASH, RESTORE, DELETE, EXTRACT, COMPRESS }

/**
 * A job's life. RUNNING found in the store with no runner alive means the process died: it becomes INTERRUPTED, and
 * from there the person picks Resume (RUNNING again), Keep partial copy or Remove partial copy (both CLOSED).
 */
enum class JobState {
    PLANNED, RUNNING, DONE, PARTIAL, FAILED, CANCELLED, INTERRUPTED, CLOSED;

    val finished: Boolean get() = this == DONE || this == PARTIAL || this == FAILED || this == CANCELLED || this == CLOSED
}

enum class StepKind { MKDIR, COPY_FILE, RENAME, DELETE_SOURCE, RMDIR_SOURCE, TRASH, RESTORE, DELETE_FOREVER, EXTRACT, COMPRESS }

/**
 * One step's life. A copy goes PENDING, STARTED (temporary sibling named in the journal before it is created),
 * STAGED (written, flushed, re-read, hash recorded), PUBLISHED (renamed to its final name). Every other step goes
 * PENDING, STARTED, DONE. REMOVED is a published copy taken back by Remove partial copy.
 */
enum class StepStage {
    PENDING, STARTED, STAGED, PUBLISHED, DONE, SKIPPED, FAILED, REMOVED;

    val terminal: Boolean get() = this == PUBLISHED || this == DONE || this == SKIPPED || this == REMOVED
}

data class JobRecord(
    val id: Long = 0,
    val kind: JobKind,
    val state: JobState = JobState.PLANNED,
    val title: String,
    val sources: List<String> = emptyList(),
    val destDir: String? = null,
    val clash: Clash = Clash.KEEP_BOTH,
    val created: Long = System.currentTimeMillis(),
    val message: String? = null,
    val totalBytes: Long = 0,
    /** Set once a job has been interrupted: from then on a source is deleted only after both sides are re-hashed. */
    val recovered: Boolean = false,
)

data class StepRecord(
    val jobId: Long = 0,
    val index: Int,
    val kind: StepKind,
    val src: String? = null,
    val dest: String? = null,
    val temp: String? = null,
    val size: Long = 0,
    val srcModified: Long = 0,
    val hash: String? = null,
    val destModified: Long = 0,
    val stage: StepStage = StepStage.PENDING,
    val error: String? = null,
    /** The step this one depends on: a source deletion names the copy that made it safe. */
    val link: Int = -1,
    /** A trash entry's id, a replace marker, and similar. */
    val extra: String? = null,
)

/** The allowed moves, checked on every write, so a bug in the engine shows up as an exception, not a lost file. */
object JournalState {
    private val JOB: Map<JobState, Set<JobState>> = mapOf(
        JobState.PLANNED to setOf(JobState.RUNNING, JobState.CANCELLED, JobState.FAILED, JobState.CLOSED),
        JobState.RUNNING to setOf(JobState.RUNNING, JobState.DONE, JobState.PARTIAL, JobState.FAILED, JobState.CANCELLED, JobState.INTERRUPTED),
        JobState.INTERRUPTED to setOf(JobState.RUNNING, JobState.CLOSED),
        JobState.DONE to setOf(JobState.CLOSED),
        JobState.PARTIAL to setOf(JobState.CLOSED, JobState.RUNNING),
        JobState.FAILED to setOf(JobState.CLOSED, JobState.RUNNING),
        JobState.CANCELLED to setOf(JobState.CLOSED, JobState.RUNNING),
        JobState.CLOSED to emptySet(),
    )
    private val STEP: Map<StepStage, Set<StepStage>> = mapOf(
        StepStage.PENDING to setOf(StepStage.STARTED, StepStage.SKIPPED, StepStage.FAILED, StepStage.DONE),
        StepStage.STARTED to setOf(StepStage.STAGED, StepStage.DONE, StepStage.FAILED, StepStage.PENDING, StepStage.PUBLISHED),
        StepStage.STAGED to setOf(StepStage.PUBLISHED, StepStage.FAILED, StepStage.PENDING),
        StepStage.PUBLISHED to setOf(StepStage.REMOVED),
        StepStage.DONE to setOf(StepStage.REMOVED),
        StepStage.FAILED to setOf(StepStage.PENDING, StepStage.SKIPPED),
        StepStage.SKIPPED to emptySet(),
        StepStage.REMOVED to emptySet(),
    )

    fun canMove(from: JobState, to: JobState) = to in JOB.getValue(from)
    fun canMove(from: StepStage, to: StepStage) = from == to || to in STEP.getValue(from)
}

/** Where jobs are kept. The app keeps them in SQLite (FilesDatabase); tests in memory. Every call is durable on return. */
interface JournalStore {
    fun insertJob(job: JobRecord, steps: List<StepRecord>): Long
    fun putJob(job: JobRecord)
    fun putStep(step: StepRecord)
    fun job(id: Long): JobRecord?
    fun steps(jobId: Long): List<StepRecord>
    fun jobs(): List<JobRecord>
    fun deleteJob(id: Long)
}

class MemoryJournalStore : JournalStore {
    private val jobs = LinkedHashMap<Long, JobRecord>()
    private val steps = HashMap<Long, MutableList<StepRecord>>()
    private var next = 1L
    @Synchronized override fun insertJob(job: JobRecord, steps: List<StepRecord>): Long {
        val id = next++
        jobs[id] = job.copy(id = id)
        this.steps[id] = steps.map { it.copy(jobId = id) }.toMutableList()
        return id
    }
    @Synchronized override fun putJob(job: JobRecord) { jobs[job.id] = job }
    @Synchronized override fun putStep(step: StepRecord) { steps.getValue(step.jobId)[step.index] = step }
    @Synchronized override fun job(id: Long) = jobs[id]
    @Synchronized override fun steps(jobId: Long) = steps[jobId]?.toList() ?: emptyList()
    @Synchronized override fun jobs() = jobs.values.toList()
    @Synchronized override fun deleteJob(id: Long) { jobs.remove(id); steps.remove(id) }
}

/** The store with the state machine in front of it. */
class Journal(val store: JournalStore) {

    fun create(job: JobRecord, steps: List<StepRecord>): Long {
        require(steps.withIndex().all { (i, s) -> s.index == i }) { "steps out of order" }
        return store.insertJob(job.copy(state = JobState.PLANNED), steps.map { it.copy(stage = StepStage.PENDING) })
    }

    fun job(id: Long): JobRecord = store.job(id) ?: throw IllegalStateException("no job $id")
    fun steps(id: Long): List<StepRecord> = store.steps(id)

    fun setJob(id: Long, to: JobState, message: String? = null, recovered: Boolean? = null): JobRecord {
        val j = job(id)
        check(JournalState.canMove(j.state, to)) { "job ${j.state} -> $to" }
        val n = j.copy(state = to, message = message ?: j.message, recovered = recovered ?: j.recovered)
        store.putJob(n); return n
    }

    fun setStep(step: StepRecord, to: StepStage, change: (StepRecord) -> StepRecord = { it }): StepRecord {
        check(JournalState.canMove(step.stage, to)) { "step ${step.index} ${step.kind} ${step.stage} -> $to" }
        val n = change(step).copy(stage = to)
        store.putStep(n); return n
    }

    /** Any job still RUNNING when no runner is alive was cut short. Called once when the app starts. */
    fun markInterrupted(): List<JobRecord> = store.jobs().filter { it.state == JobState.RUNNING }.map {
        setJob(it.id, JobState.INTERRUPTED, "Interrupted", recovered = true)
    }

    /** Jobs that need the person: interrupted ones, and finished ones not yet dismissed. */
    fun open(): List<JobRecord> = store.jobs().filter { it.state != JobState.CLOSED }
}
