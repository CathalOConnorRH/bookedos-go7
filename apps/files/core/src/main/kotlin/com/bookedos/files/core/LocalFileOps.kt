// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime

data class Progress(val step: Int, val steps: Int, val bytesDone: Long, val bytesTotal: Long, val current: String?)

/**
 * The file engine for plain filesystems (internal storage and mounted cards, with All files access).
 *
 * A copy is written to a hidden temporary sibling, flushed to disk, read back and checked by SHA-256 and size against
 * the bytes read from the source, and only then given its name by a rename that never replaces anything. The source is
 * checked before and after it is read; if it changed, the copy is thrown away. A move on one volume is a rename. A move
 * across volumes copies everything first and deletes each source only after its copy is published and both are
 * checked again; a delete that fails leaves "Copied; original remains". Every stage is written to the journal before it
 * starts and after it ends, so [Recovery] can tell what really happened after a crash. Cancel stops mid-copy (the
 * temporary file is removed) or before the next step; nothing is half-deleted by it.
 */
class LocalFileOps(
    private val policy: PathPolicy,
    val journal: Journal,
    private val fault: FaultHook = FaultHook.NONE,
    private val space: SpaceProbe = SpaceProbe.REAL,
    private val limits: ArchiveLimits = ArchiveLimits(),
) {

    fun start(plan: Plan): Long = journal.create(plan.job, plan.steps)

    /** A step's record as it changes; a failure moves the latest one to FAILED. */
    private inner class Ctx(var rec: StepRecord) {
        fun set(to: StepStage, change: (StepRecord) -> StepRecord = { it }) { rec = journal.setStep(rec, to, change) }
    }

    fun run(jobId: Long, cancel: CancelToken = CancelToken(), progress: (Progress) -> Unit = {}): JobRecord {
        var job = journal.setJob(jobId, JobState.RUNNING)
        val steps = journal.steps(jobId).toMutableList()
        val total = steps.filter { it.kind == StepKind.COPY_FILE }.sumOf { it.size }
        var done = steps.filter { it.kind == StepKind.COPY_FILE && it.stage.terminal }.sumOf { it.size }
        var remains = false; var itemFailures = 0; var lastError: String? = null
        val perItem = job.kind == JobKind.TRASH || job.kind == JobKind.RESTORE || job.kind == JobKind.DELETE

        for (i in steps.indices) {
            if (steps[i].stage.terminal) continue
            if (cancel.cancelled) return finish(jobId, JobState.CANCELLED, cancelledText(steps))
            val c = Ctx(steps[i])
            if (c.rec.stage == StepStage.FAILED) c.set(StepStage.PENDING) { it.copy(error = null) }
            progress(Progress(i, steps.size, done, total, c.rec.src ?: c.rec.dest))
            try {
                when (c.rec.kind) {
                    StepKind.MKDIR -> mkdir(c)
                    StepKind.COPY_FILE -> { val base = done; copyFile(c, job, cancel) { n -> progress(Progress(i, steps.size, base + n, total, c.rec.src)) }; done += c.rec.size }
                    StepKind.RENAME -> rename(c)
                    StepKind.DELETE_SOURCE -> deleteSource(c, steps[c.rec.link], job)
                    StepKind.RMDIR_SOURCE -> rmdirSource(c)
                    StepKind.TRASH -> trash(c, if (job.kind == JobKind.TRASH) "Trash" else "Replace")
                    StepKind.RESTORE -> restore(c)
                    StepKind.DELETE_FOREVER -> deleteForever(c, cancel)
                    StepKind.EXTRACT -> extract(c, cancel)
                    StepKind.COMPRESS -> compress(c, job, cancel)
                }
                steps[i] = c.rec
            } catch (x: CancelledException) {
                if (c.rec.stage == StepStage.STARTED || c.rec.stage == StepStage.STAGED) c.set(StepStage.PENDING) { it.copy(temp = null) }
                steps[i] = c.rec
                return finish(jobId, JobState.CANCELLED, cancelledText(steps))
            } catch (x: Exception) {
                if (x !is IOException && x !is SecurityException && x !is IllegalArgumentException) throw x
                // the error may have come after the stage took effect (a rename done, then a failure): the disk decides
                val settled = try { settle(c.rec, steps) } catch (_: Exception) { c.rec }
                if (settled.stage.terminal) {
                    steps[i] = settled
                    if (settled.kind == StepKind.COPY_FILE) done += settled.size
                    continue
                }
                c.rec = settled
                val msg = words(x)
                c.set(StepStage.FAILED) { it.copy(error = msg) }
                steps[i] = c.rec
                lastError = msg
                when {
                    c.rec.kind == StepKind.DELETE_SOURCE || c.rec.kind == StepKind.RMDIR_SOURCE -> remains = true
                    perItem -> itemFailures++
                    else -> return finish(jobId, JobState.FAILED, msg)
                }
            }
        }
        job = journal.job(jobId)
        return when {
            remains -> finish(jobId, JobState.PARTIAL, "Copied; original remains")
            itemFailures > 0 -> finish(jobId, JobState.PARTIAL, "$itemFailures not done: $lastError")
            else -> finish(jobId, JobState.DONE, doneText(job, steps))
        }
    }

    private fun finish(jobId: Long, state: JobState, message: String): JobRecord = journal.setJob(jobId, state, message)

    private fun has(s: String?) = s != null && Files.exists(p(s), LinkOption.NOFOLLOW_LINKS)

    /**
     * Brings one unfinished step in line with what is on disk, and returns its record. A staged copy whose rename
     * happened is published only if the file under its name has the recorded hash; a temporary file that does not
     * match is removed. Never deletes or moves a user's file. Used after an error inside a step and by [Recovery].
     */
    fun settle(st: StepRecord, all: List<StepRecord> = journal.steps(st.jobId)): StepRecord {
        if (st.stage.terminal || st.stage == StepStage.PENDING || st.stage == StepStage.FAILED) return st
        fun to(s: StepStage, change: (StepRecord) -> StepRecord = { it }) = journal.setStep(st, s, change)
        return when (st.kind) {
            StepKind.COPY_FILE -> when (st.stage) {
                StepStage.STAGED -> {
                    val temp = st.temp?.let { p(it) }
                    if (temp != null && Files.exists(temp, LinkOption.NOFOLLOW_LINKS)) {
                        if (Hash.of(temp).first == st.hash) st
                        else { Files.deleteIfExists(temp); to(StepStage.PENDING) { it.copy(temp = null, hash = null) } }
                    } else {
                        val dest = p(st.dest!!); val ds = Stat.of(dest)
                        if (ds != null && ds.isFile && ds.size == st.size && Hash.of(dest).first == st.hash) to(StepStage.PUBLISHED) { it.copy(destModified = ds.modified) }
                        else to(StepStage.PENDING) { it.copy(temp = null, hash = null) }
                    }
                }
                else -> st      // STARTED: a fragment at most, removed by Resume, Keep or Remove
            }
            StepKind.MKDIR -> to(if (Files.isDirectory(p(st.dest!!), LinkOption.NOFOLLOW_LINKS)) StepStage.DONE else StepStage.PENDING)
            StepKind.RENAME -> to(if (!has(st.src) && has(st.dest)) StepStage.DONE else StepStage.PENDING)
            StepKind.DELETE_SOURCE -> {
                val copy = all.getOrNull(st.link)
                to(if (!has(st.src) && copy != null && copy.stage == StepStage.PUBLISHED && has(copy.dest)) StepStage.DONE else StepStage.PENDING)
            }
            StepKind.RMDIR_SOURCE -> to(if (has(st.src)) StepStage.PENDING else StepStage.DONE)
            StepKind.TRASH -> {
                val t = LocalTrash(p(st.dest!!)); t.reconcile()
                to(if (!has(st.src) && t.has(st.extra!!)) StepStage.DONE else StepStage.PENDING)
            }
            StepKind.RESTORE, StepKind.DELETE_FOREVER -> {
                val t = LocalTrash(p(st.src!!)); t.reconcile()
                to(if (t.has(st.extra!!)) StepStage.PENDING else StepStage.DONE)
            }
            StepKind.EXTRACT, StepKind.COMPRESS -> {
                if (st.stage == StepStage.STAGED && !has(st.temp) && has(st.dest) &&
                    (st.kind == StepKind.EXTRACT || Hash.of(p(st.dest!!)).first == st.hash)) to(StepStage.PUBLISHED) { it.copy(destModified = Stat.of(p(it.dest!!))?.modified ?: 0) }
                else st
            }
        }
    }

    private fun cancelledText(steps: List<StepRecord>): String {
        val copied = steps.count { it.kind == StepKind.COPY_FILE && it.stage == StepStage.PUBLISHED }
        val all = steps.count { it.kind == StepKind.COPY_FILE }
        return if (all > 0 && copied > 0) "Cancelled; $copied of $all files copied" else "Cancelled"
    }

    private fun doneText(job: JobRecord, steps: List<StepRecord>): String {
        val n = maxOf(job.sources.size, steps.size.takeIf { job.kind == JobKind.RESTORE || job.kind == JobKind.DELETE } ?: 0)
        return when (job.kind) {
            JobKind.COPY -> "Copied ${Sizes.items(n)}"
            JobKind.MOVE -> "Moved ${Sizes.items(n)}"
            JobKind.TRASH -> "Moved ${Sizes.items(n)} to Trash"
            JobKind.RESTORE -> "Restored ${Sizes.items(n)}"
            JobKind.DELETE -> "Deleted ${Sizes.items(n)}"
            JobKind.EXTRACT -> "Extracted"
            JobKind.COMPRESS -> "Compressed"
        }
    }

    // ------------------------------------------------------------------ steps

    private fun p(s: String?): Path = Paths.get(s ?: throw IllegalArgumentException("missing path"))

    private fun mkdir(c: Ctx) {
        val dest = policy.check(p(c.rec.dest))
        c.set(StepStage.STARTED)
        fault.at(Point.BEFORE, Stage.MKDIR, dest)
        if (!Files.isDirectory(dest, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) throw FilesException("Name taken")
            Files.createDirectory(dest)
        }
        fault.at(Point.AFTER, Stage.MKDIR, dest)
        c.set(StepStage.DONE)
    }

    private fun tempFor(dest: Path, r: StepRecord): Path = dest.resolveSibling("$PART_MARK${r.jobId}-${r.index}")

    private fun copyFile(c: Ctx, job: JobRecord, cancel: CancelToken, onBytes: (Long) -> Unit) {
        val src = policy.check(p(c.rec.src))
        var dest = policy.check(p(c.rec.dest))
        // what an earlier run left: a checked staged copy is published as it is, anything else is thrown away
        c.rec.temp?.let { t ->
            val tp = p(t)
            if (c.rec.stage == StepStage.STAGED && c.rec.hash != null && Files.exists(tp, LinkOption.NOFOLLOW_LINKS) && Hash.of(tp).let { it.first == c.rec.hash && it.second == c.rec.size }) {
                publish(c, tp); return
            }
            Files.deleteIfExists(tp)
        }
        if (c.rec.stage != StepStage.PENDING) c.set(StepStage.PENDING) { it.copy(temp = null, hash = null) }

        val s0 = Stat.of(src) ?: throw FilesException("Source missing")
        if (!s0.isFile) throw FilesException("Not a file")
        if (space.usable(dest.parent) - RESERVE < s0.size) throw NoSpaceException()
        val temp = tempFor(dest, c.rec)
        c.set(StepStage.STARTED) { it.copy(temp = temp.toString(), size = s0.size, srcModified = s0.modified) }
        val md = Hash.sha256(); var n = 0L
        try {
            fault.at(Point.BEFORE, Stage.COPY_OPEN, temp)
            FileChannel.open(src, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
                FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
                    val buf = ByteBuffer.allocate(Hash.BUFFER)
                    var sinceCheck = 0L
                    while (true) {
                        if (cancel.cancelled) throw CancelledException()
                        buf.clear()
                        val r = input.read(buf); if (r < 0) break
                        buf.flip()
                        md.update(buf.array(), 0, r)
                        while (buf.hasRemaining()) out.write(buf)
                        n += r; sinceCheck += r
                        fault.at(Point.AFTER, Stage.COPY_CHUNK, temp)
                        if (sinceCheck >= SPACE_CHECK_EVERY) { sinceCheck = 0; if (space.usable(dest.parent) < RESERVE / 2) throw NoSpaceException() }
                        onBytes(n)
                    }
                    fault.at(Point.BEFORE, Stage.COPY_FLUSH, temp)
                    out.force(true)
                    fault.at(Point.AFTER, Stage.COPY_FLUSH, temp)
                }
            }
            Files.setLastModifiedTime(temp, FileTime.fromMillis(s0.modified))
            val s1 = Stat.of(src)
            if (s1 == null || !s1.same(s0) || n != s0.size) throw SourceChangedException()
            val hash = Hash.hex(md.digest())
            fault.at(Point.BEFORE, Stage.COPY_VERIFY, temp)
            val (h2, n2) = Hash.of(temp, cancel)
            if (h2 != hash || n2 != n) throw VerifyException()
            fault.at(Point.AFTER, Stage.COPY_VERIFY, temp)
            c.set(StepStage.STAGED) { it.copy(hash = hash) }
        } catch (x: Exception) {
            if (x !is IOException && x !is SecurityException) throw x
            try { Files.deleteIfExists(temp) } catch (_: IOException) {}
            if (c.rec.stage == StepStage.STARTED) c.set(StepStage.PENDING) { it.copy(temp = null) }
            throw if (x is FilesException) x else translate(x)
        }
        publish(c, temp)
        dest = p(c.rec.dest)
    }

    /** The rename that gives a checked copy its name. Never over anything: a name taken since planning gets "(2)". */
    private fun publish(c: Ctx, temp: Path) {
        var dest = p(c.rec.dest)
        if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
            val parent = dest.parent
            val name = ConflictPolicy.keepBothName(dest.fileName.toString(), false) { Files.exists(parent.resolve(it), LinkOption.NOFOLLOW_LINKS) }
            dest = parent.resolve(name)
            c.set(StepStage.STAGED) { it.copy(dest = dest.toString()) }
        }
        try {
            fault.at(Point.BEFORE, Stage.PUBLISH, dest)
            try { Files.move(temp, dest) } catch (x: FileAlreadyExistsException) { throw FilesException("Name taken") }
            syncDir(dest.parent)
            fault.at(Point.AFTER, Stage.PUBLISH, dest)
        } catch (x: IOException) {
            val published = !Files.exists(temp, LinkOption.NOFOLLOW_LINKS) && Stat.of(dest)?.isFile == true && Hash.of(dest).first == c.rec.hash
            if (!published) {
                try { Files.deleteIfExists(temp) } catch (_: IOException) {}
                c.set(StepStage.PENDING) { it.copy(temp = null, hash = null) }
                throw x
            }
        }
        val ds = Stat.of(dest) ?: throw FilesException("Copy missing")
        c.set(StepStage.PUBLISHED) { it.copy(destModified = ds.modified) }
    }

    private fun rename(c: Ctx) {
        val src = policy.check(p(c.rec.src))
        var dest = policy.check(p(c.rec.dest))
        if (!Files.exists(src, LinkOption.NOFOLLOW_LINKS)) throw FilesException("Not found")
        if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
            val parent = dest.parent
            dest = parent.resolve(ConflictPolicy.keepBothName(dest.fileName.toString(), Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS)) { Files.exists(parent.resolve(it), LinkOption.NOFOLLOW_LINKS) })
        }
        val d = dest
        c.set(StepStage.STARTED) { it.copy(dest = d.toString()) }
        fault.at(Point.BEFORE, Stage.RENAME, dest)
        try { Files.move(src, dest, LinkOption.NOFOLLOW_LINKS) } catch (x: IOException) { throw translate(x) }
        syncDir(dest.parent)
        fault.at(Point.AFTER, Stage.RENAME, dest)
        c.set(StepStage.DONE)
    }

    private fun deleteSource(c: Ctx, copy: StepRecord, job: JobRecord) {
        if (copy.stage != StepStage.PUBLISHED) throw FilesException("Copied; original remains")
        val src = policy.check(p(copy.src)); val dest = policy.check(p(copy.dest))
        c.set(StepStage.STARTED)
        val ds = Stat.of(dest) ?: throw FilesException("Copy missing; original kept")
        if (!ds.isFile || ds.size != copy.size || ds.modified != copy.destModified) throw FilesException("Copy changed; original kept")
        val ss = Stat.of(src)
        if (ss == null) { c.set(StepStage.DONE); return }            // already gone (a crash after the delete)
        if (!ss.isFile || ss.size != copy.size || ss.modified != copy.srcModified) throw FilesException("Original changed; kept")
        if (job.recovered) {
            // after an interruption nothing is taken on trust: both sides are read again in full
            if (Hash.of(dest).first != copy.hash) throw FilesException("Copy changed; original kept")
            if (Hash.of(src).first != copy.hash) throw FilesException("Original changed; kept")
        }
        fault.at(Point.BEFORE, Stage.DELETE_SOURCE, src)
        try { Files.delete(src) } catch (x: IOException) { throw FilesException("Copied; original remains", x) }
        fault.at(Point.AFTER, Stage.DELETE_SOURCE, src)
        c.set(StepStage.DONE)
    }

    private fun rmdirSource(c: Ctx) {
        val dir = policy.check(p(c.rec.src))
        c.set(StepStage.STARTED)
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            fault.at(Point.BEFORE, Stage.RMDIR_SOURCE, dir)
            try { Files.delete(dir) } catch (x: DirectoryNotEmptyException) { throw FilesException("Copied; original remains") }
            catch (x: IOException) { throw FilesException("Copied; original remains", x) }
            fault.at(Point.AFTER, Stage.RMDIR_SOURCE, dir)
        }
        c.set(StepStage.DONE)
    }

    private fun trash(c: Ctx, op: String) {
        val src = policy.check(p(c.rec.src))
        val t = LocalTrash(p(c.rec.dest), fault)
        val id = c.rec.extra ?: throw IllegalArgumentException("no trash id")
        c.set(StepStage.STARTED)
        if (!Files.exists(src, LinkOption.NOFOLLOW_LINKS)) {
            if (t.has(id)) { c.set(StepStage.DONE); return }
            throw FilesException("Not found")
        }
        if (t.has(id)) throw FilesException("Trash id taken")
        t.put(src, op, id)
        c.set(StepStage.DONE)
    }

    private fun restore(c: Ctx) {
        val t = LocalTrash(policy.checkFolder(p(c.rec.src)), fault)
        val id = c.rec.extra ?: throw IllegalArgumentException("no trash id")
        val wasStarted = c.rec.stage == StepStage.STARTED
        c.set(StepStage.STARTED)
        if (!t.has(id)) { if (wasStarted) { c.set(StepStage.DONE); return }; throw FilesException("Not in Trash") }
        val where = t.restore(id)
        c.set(StepStage.DONE) { it.copy(dest = where.toString()) }
    }

    private fun deleteForever(c: Ctx, cancel: CancelToken) {
        val t = LocalTrash(policy.checkFolder(p(c.rec.src)), fault)
        val id = c.rec.extra ?: throw IllegalArgumentException("no trash id")
        c.set(StepStage.STARTED)
        if (t.has(id)) t.deleteForever(id, cancel)
        c.set(StepStage.DONE)
    }

    private fun extract(c: Ctx, cancel: CancelToken) {
        val zip = policy.check(p(c.rec.src))
        val dest = policy.check(p(c.rec.dest))
        val staging = tempFor(dest, c.rec)
        c.rec.temp?.let { Tree.delete(p(it)) }
        if (c.rec.stage != StepStage.PENDING) c.set(StepStage.PENDING) { it.copy(temp = null) }
        c.set(StepStage.STARTED) { it.copy(temp = staging.toString()) }
        try {
            ZipExtractor(limits, space, fault).extractInto(zip, staging, cancel)
        } catch (x: Exception) {
            if (x !is IOException && x !is SecurityException) throw x
            try { Tree.delete(staging) } catch (_: IOException) {}
            c.set(StepStage.PENDING) { it.copy(temp = null) }
            throw x
        }
        c.set(StepStage.STAGED)
        publishTree(c, staging)
    }

    private fun publishTree(c: Ctx, staging: Path) {
        var dest = p(c.rec.dest)
        if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
            val parent = dest.parent
            dest = parent.resolve(ConflictPolicy.keepBothName(dest.fileName.toString(), true) { Files.exists(parent.resolve(it), LinkOption.NOFOLLOW_LINKS) })
            val d = dest
            c.set(StepStage.STAGED) { it.copy(dest = d.toString()) }
        }
        try {
            fault.at(Point.BEFORE, Stage.PUBLISH, dest)
            Files.move(staging, dest)
            fault.at(Point.AFTER, Stage.PUBLISH, dest)
        } catch (x: IOException) {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(dest, LinkOption.NOFOLLOW_LINKS)) {
                try { Tree.delete(staging) } catch (_: IOException) {}
                c.set(StepStage.PENDING) { it.copy(temp = null) }
                throw x
            }
        }
        c.set(StepStage.PUBLISHED) { it.copy(destModified = Stat.of(dest)?.modified ?: 0) }
    }

    private fun compress(c: Ctx, job: JobRecord, cancel: CancelToken) {
        val dest = policy.check(p(c.rec.dest))
        val sources = job.sources.map { policy.checkItem(p(it)) }
        val temp = tempFor(dest, c.rec)
        c.rec.temp?.let { Files.deleteIfExists(p(it)) }
        if (c.rec.stage != StepStage.PENDING) c.set(StepStage.PENDING) { it.copy(temp = null) }
        c.set(StepStage.STARTED) { it.copy(temp = temp.toString()) }
        try {
            ZipCompressor(fault, space).write(sources, temp, cancel)
            // read back: every entry inflated and its CRC checked
            SafeZipReader(temp, ArchiveLimits(maxEntries = Int.MAX_VALUE, maxTotalBytes = Long.MAX_VALUE)).use { it.verifyAll(cancel) }
        } catch (x: Exception) {
            if (x !is IOException && x !is SecurityException) throw x
            try { Files.deleteIfExists(temp) } catch (_: IOException) {}
            c.set(StepStage.PENDING) { it.copy(temp = null) }
            throw x
        }
        c.set(StepStage.STAGED) { it.copy(hash = Hash.of(temp).first) }
        publish(c, temp)
    }

    private fun syncDir(dir: Path) {
        try { FileChannel.open(dir, StandardOpenOption.READ).use { it.force(true) } } catch (_: Exception) {}
    }

    companion object {
        /** Marks the hidden temporary siblings and staging folders. Never a user's name (PathPolicy refuses it). */
        const val PART_MARK = ".bookedos-part-"
        /** Kept free on any volume a job writes to, for the system. */
        const val RESERVE = 32L * 1024 * 1024
        private const val SPACE_CHECK_EVERY = 8L * 1024 * 1024

        fun translate(x: Exception): FilesException = when {
            x is FilesException -> x
            x is NoSuchFileException -> FilesException("Not found", x)
            x is AccessDeniedException || x is SecurityException -> FilesException("No access", x)
            x is FileAlreadyExistsException -> FilesException("Name taken", x)
            (x.message ?: "").contains("No space", ignoreCase = true) || (x.message ?: "").contains("ENOSPC") -> NoSpaceException()
            (x.message ?: "").contains("cross-device", ignoreCase = true) || (x.message ?: "").contains("EXDEV") -> FilesException("Can't move between these", x)
            else -> FilesException("Could not finish", x)
        }

        fun words(x: Exception): String = translate(x).message ?: "Could not finish"
    }
}
