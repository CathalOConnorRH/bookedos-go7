// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** A job worked out in full before anything is touched: every step, in order, with the names already chosen. */
class Plan(val job: JobRecord, val steps: List<StepRecord>, val skipped: List<String>) {
    val bytes: Long get() = steps.filter { it.kind == StepKind.COPY_FILE }.sumOf { it.size }
}

/**
 * Turns "copy these here" into steps. Copies are listed first (folders made, files staged and published), and for a
 * move across volumes the source deletions come after every copy, so a cancel or a crash in the copy phase leaves
 * every original where it was. Links inside a folder are not followed and not copied (listed as skipped).
 */
class OperationPlanner(private val policy: PathPolicy, private val space: SpaceProbe = SpaceProbe.REAL) {

    /** Names among [sources] already present in [destDir]: the question the clash sheet asks. */
    fun clashes(sources: List<Path>, destDir: Path): List<String> {
        val dest = policy.checkFolder(destDir)
        return sources.map { it.fileName.toString() }.filter { Files.exists(dest.resolve(it), LinkOption.NOFOLLOW_LINKS) }
    }

    fun copy(sources: List<Path>, destDir: Path, clash: Clash = Clash.KEEP_BOTH, move: Boolean = false): Plan {
        require(sources.isNotEmpty())
        val dest = policy.checkFolder(destDir)
        val items = sources.map { policy.checkItem(it) }
        for (it in items) policy.checkNotInto(it, dest)
        if (move && items.any { it.parent == dest }) throw PolicyException("Already in this folder")
        if (items.map { it.toString() }.toSet().size != items.size) throw PolicyException("Same item twice")

        val steps = ArrayList<StepRecord>(); val skipped = ArrayList<String>()
        val chosen = HashSet<String>()
        fun taken(n: String) = n.lowercase() in chosen || Files.exists(dest.resolve(n), LinkOption.NOFOLLOW_LINKS)
        fun add(s: StepRecord): Int { steps += s.copy(index = steps.size); if (steps.size > MAX_STEPS) throw FilesException("Too many files"); return steps.size - 1 }
        val copies = ArrayList<Int>(); val dirs = ArrayList<Path>()

        fun expand(src: Path, target: Path) {
            val s = Stat.of(src) ?: throw FilesException("Not found")
            when {
                s.isLink -> skipped += src.toString()
                s.isFile -> copies += add(StepRecord(index = 0, kind = StepKind.COPY_FILE, src = src.toString(), dest = target.toString(), size = s.size, srcModified = s.modified))
                s.isDir -> {
                    add(StepRecord(index = 0, kind = StepKind.MKDIR, src = src.toString(), dest = target.toString()))
                    dirs.add(src)
                    val children = Files.newDirectoryStream(src).use { ds -> ds.toList() }.sortedBy { it.fileName.toString() }
                    for (c in children) expand(c, target.resolve(c.fileName.toString()))
                }
                else -> skipped += src.toString()
            }
        }

        for (item in items) {
            val s = Stat.of(item) ?: throw FilesException("Not found")
            var name = item.fileName.toString()
            if (taken(name)) {
                when (clash) {
                    Clash.SKIP -> { skipped += item.toString(); continue }
                    Clash.KEEP_BOTH -> name = ConflictPolicy.keepBothName(name, s.isDir) { taken(it) }
                    Clash.REPLACE -> {
                        val old = dest.resolve(name)
                        val os = Stat.of(old) ?: throw FilesException("Not found")
                        if (!ConflictPolicy.canReplace(items.size, s.isDir || s.isLink, os.isDir || os.isLink)) throw PolicyException("Replace is for one file only")
                        if (old == item) throw PolicyException("Same file")
                        val root = policy.rootOf(old)!!
                        add(StepRecord(index = 0, kind = StepKind.TRASH, src = old.toString(), dest = root.toString(), extra = LocalTrash(root).newId()))
                    }
                }
            }
            chosen += name.lowercase()
            val target = dest.resolve(name)
            if (move && policy.sameVolume(item, dest)) {
                add(StepRecord(index = 0, kind = StepKind.RENAME, src = item.toString(), dest = target.toString(), size = s.size, srcModified = s.modified))
            } else if (s.isLink) {
                skipped += item.toString()
            } else {
                val firstDir = dirs.size; val firstCopy = copies.size
                expand(item, target)
                if (move) {
                    // a move across volumes: only after every copy, delete each source file, then its folders, deepest first
                    copies.subList(firstCopy, copies.size).forEach { ci -> add(StepRecord(index = 0, kind = StepKind.DELETE_SOURCE, src = steps[ci].src, dest = steps[ci].dest, size = steps[ci].size, link = ci)) }
                    dirs.subList(firstDir, dirs.size).sortedByDescending { it.nameCount }.forEach { d ->
                        add(StepRecord(index = 0, kind = StepKind.RMDIR_SOURCE, src = d.toString()))
                    }
                }
            }
        }
        // source deletions after every copy of every item
        val ordered = steps.filter { it.kind != StepKind.DELETE_SOURCE && it.kind != StepKind.RMDIR_SOURCE } +
            steps.filter { it.kind == StepKind.DELETE_SOURCE || it.kind == StepKind.RMDIR_SOURCE }
        val remap = ordered.withIndex().associate { (i, s) -> s.index to i }
        val final = ordered.mapIndexed { i, s -> s.copy(index = i, link = if (s.link >= 0) remap.getValue(s.link) else -1) }

        val need = final.filter { it.kind == StepKind.COPY_FILE }.sumOf { it.size }
        if (need > 0) {
            val free = space.usable(dest)
            if (free - LocalFileOps.RESERVE < need) throw NoSpaceException("Not enough space: needs ${Sizes.format(need)}, ${Sizes.format(maxOf(0, free))} free")
        }
        val verb = if (move) "Move" else "Copy"
        val what = if (items.size == 1) items[0].fileName.toString() else Sizes.items(items.size)
        val job = JobRecord(kind = if (move) JobKind.MOVE else JobKind.COPY, title = "$verb $what to ${dest.fileName ?: dest}",
            sources = items.map { it.toString() }, destDir = dest.toString(), clash = clash, totalBytes = need)
        return Plan(job, final, skipped)
    }

    /** Each item to the Trash of its own volume. */
    fun trash(sources: List<Path>): Plan {
        val items = sources.map { policy.checkItem(it) }
        val steps = items.mapIndexed { i, p ->
            val root = policy.rootOf(p)!!
            StepRecord(index = i, kind = StepKind.TRASH, src = p.toString(), dest = root.toString(), extra = LocalTrash(root).newId(), size = Stat.of(p)?.size ?: 0)
        }
        val what = if (items.size == 1) items[0].fileName.toString() else Sizes.items(items.size)
        return Plan(JobRecord(kind = JobKind.TRASH, title = "Move $what to Trash", sources = items.map { it.toString() }), steps, emptyList())
    }

    fun restore(volumeRoot: Path, ids: List<String>): Plan {
        val root = policy.checkFolder(volumeRoot)
        val steps = ids.mapIndexed { i, id -> StepRecord(index = i, kind = StepKind.RESTORE, src = root.toString(), extra = id) }
        return Plan(JobRecord(kind = JobKind.RESTORE, title = "Restore ${Sizes.items(ids.size)}"), steps, emptyList())
    }

    fun deleteForever(volumeRoot: Path, ids: List<String>): Plan {
        val root = policy.checkFolder(volumeRoot)
        val steps = ids.mapIndexed { i, id -> StepRecord(index = i, kind = StepKind.DELETE_FOREVER, src = root.toString(), extra = id) }
        return Plan(JobRecord(kind = JobKind.DELETE, title = "Delete ${Sizes.items(ids.size)} forever"), steps, emptyList())
    }

    /** Unpack [zip] into a new folder named after it in [destDir]. */
    fun extract(zip: Path, destDir: Path, limits: ArchiveLimits = ArchiveLimits()): Plan {
        val z = policy.checkItem(zip)
        val dest = policy.checkFolder(destDir)
        val total = SafeZipReader(z, limits).use { r -> r.totalBytes }
        val free = space.usable(dest)
        if (free - LocalFileOps.RESERVE < total) throw NoSpaceException("Not enough space: needs ${Sizes.format(total)}, ${Sizes.format(maxOf(0, free))} free")
        val base = ConflictPolicy.split(z.fileName.toString(), false).first
        val name = ConflictPolicy.keepBothName(base, true) { Files.exists(dest.resolve(it), LinkOption.NOFOLLOW_LINKS) }
        val step = StepRecord(index = 0, kind = StepKind.EXTRACT, src = z.toString(), dest = dest.resolve(name).toString(), size = total)
        return Plan(JobRecord(kind = JobKind.EXTRACT, title = "Extract ${z.fileName}", sources = listOf(z.toString()), destDir = dest.toString(), totalBytes = total), listOf(step), emptyList())
    }

    /** Pack [sources] into one new zip in [destDir]. */
    fun compress(sources: List<Path>, destDir: Path, name: String): Plan {
        val items = sources.map { policy.checkItem(it) }
        val dest = policy.checkFolder(destDir)
        PathPolicy.nameProblem(name)?.let { throw PolicyException(it) }
        val zipName = ConflictPolicy.keepBothName(if (name.lowercase().endsWith(".zip")) name else "$name.zip", false) { Files.exists(dest.resolve(it), LinkOption.NOFOLLOW_LINKS) }
        val total = items.sumOf { if (Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS)) Tree.size(it) else Stat.of(it)?.size ?: 0 }
        val free = space.usable(dest)
        if (free - LocalFileOps.RESERVE < total) throw NoSpaceException("Not enough space: needs ${Sizes.format(total)}, ${Sizes.format(maxOf(0, free))} free")
        val step = StepRecord(index = 0, kind = StepKind.COMPRESS, dest = dest.resolve(zipName).toString(), size = total)
        return Plan(JobRecord(kind = JobKind.COMPRESS, title = "Compress to $zipName", sources = items.map { it.toString() }, destDir = dest.toString(), totalBytes = total), listOf(step), emptyList())
    }

    companion object { const val MAX_STEPS = 200_000 }
}
