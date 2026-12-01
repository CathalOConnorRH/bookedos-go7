// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

/**
 * Applies a patch bundle so that a power cut at any moment leaves something that can be finished or undone.
 *
 *   1. Plan: note which files exist now, write undo.list, start the journal.
 *   2. Stage: write every new file beside its destination as <name>.bookedos-new and check its SHA-256.
 *      Until every file has passed, the system's own files are untouched.
 *   3. Switch, one file at a time: keep the old file under a second name in the rollback folder, then rename the
 *      staged file over it (one atomic step, so the destination is never missing). A DELETE moves the file there.
 *   4. Journal "done". The old files stay until commit(), after the device has started on the new ones.
 *
 * The rollback folder sits on the same filesystem as the files (under /system/.bookedos), so keeping and restoring a
 * file is a rename, never a copy. undo.list is plain text the early-boot guard script can replay without this code:
 *     restore <n> <path>     put rollback/<n> back at <path>
 *     delete <path>          remove a file the patch added
 *     rmdir <path>           remove a folder the patch created (only if empty)
 */
class PatchApplier(private val fs: FsOps, private val rollbackDir: String = "${PatchBundle.OWN_DIR}/rollback") {
    enum class State { NONE, STAGING, SWITCHING, DONE }

    private val journal = "$rollbackDir/journal"
    private val undoList = "$rollbackDir/undo.list"
    private val committed = "$rollbackDir/undo.committed"

    fun state(): State {
        val lines = fs.readLines(journal) ?: return State.NONE
        return when {
            lines.any { it == "done" } -> State.DONE
            lines.any { it == "staged" } -> State.SWITCHING
            lines.any { it.startsWith("begin ") } -> State.STAGING
            else -> State.NONE
        }
    }

    /** The build the journal belongs to, or null. */
    fun journalBuild(): Long? = fs.readLines(journal)?.firstOrNull { it.startsWith("begin ") }?.removePrefix("begin ")?.toLongOrNull()

    /** Steps 1 and 2. The system's own files are untouched after this; undo.list is fresh, so the boot guard may be armed. */
    fun prepare(bundle: PatchBundle) {
        check(state() == State.NONE) { "another patch is in progress or not yet committed: resume, undo or commit it first" }
        plan(bundle)
        stage(bundle)
    }

    /** Steps 3 and 4, after prepare(). */
    fun switch(bundle: PatchBundle) {
        check(state() == State.SWITCHING && journalBuild() == bundle.build) { "prepare this bundle first" }
        switchFiles(bundle)
    }

    fun apply(bundle: PatchBundle) {
        prepare(bundle)
        switch(bundle)
    }

    /** Finishes an apply that was cut short. Before the switch began nothing of the system changed, so it starts over. */
    fun resume(bundle: PatchBundle) {
        when (state()) {
            State.NONE -> apply(bundle)
            State.STAGING -> { check(journalBuild() == bundle.build) { "the journal is for another build" }; undo(); apply(bundle) }
            State.SWITCHING -> switch(bundle)
            State.DONE -> {}
        }
    }

    private fun plan(bundle: PatchBundle) {
        val undo = ArrayList<String>()
        val newDirs = LinkedHashSet<String>()
        for ((n, f) in bundle.files.withIndex()) {
            val there = fs.exists(f.path)
            if (there && !fs.isFile(f.path)) throw IllegalStateException("${f.path} exists and is not a plain file")
            when {
                there -> undo.add("restore $n ${f.path}")
                f.op != Op.DELETE -> undo.add("delete ${f.path}")
            }
            if (f.op != Op.DELETE) for (d in parents(f.path)) if (!fs.isDir(d)) {
                if (fs.exists(d)) throw IllegalStateException("$d exists and is not a folder")
                newDirs.add(d)
            }
        }
        for (d in newDirs.reversed()) undo.add("rmdir $d")
        mkdirs(rollbackDir)
        // leftovers of a run that never reached its journal, or of a commit cut short
        for (n in bundle.files.indices) fs.delete("$rollbackDir/$n")
        fs.delete(committed)
        fs.writeText(undoList, undo.joinToString("") { it + "\n" })
        fs.appendLine(journal, "begin ${bundle.build}")
        for (d in newDirs) { fs.mkdir(d); fs.setMeta(d, DIR_MODE, 0, 0, DIR_LABEL) }
    }

    private fun stage(bundle: PatchBundle) {
        for ((n, f) in bundle.files.withIndex()) {
            if (f.op == Op.DELETE) continue
            val staged = f.path + STAGED
            val sha = bundle.open(n).use { fs.write(staged, it) }
            if (sha != f.sha256 || fs.size(staged) != f.size) {
                undo()
                throw SecurityException("${f.path}: content does not match the bundle's file list")
            }
            fs.setMeta(staged, f.mode, f.uid, f.gid, f.label)
        }
        fs.sync()
        fs.appendLine(journal, "staged")
    }

    private fun switchFiles(bundle: PatchBundle) {
        val kept = restoreLines(undoList).keys
        for ((n, f) in bundle.files.withIndex()) {
            val backup = "$rollbackDir/$n"
            if (f.op == Op.DELETE) {
                if (n in kept && !fs.exists(backup) && fs.exists(f.path)) fs.rename(f.path, backup)
                continue
            }
            val staged = f.path + STAGED
            if (!fs.exists(staged)) continue   // already in place (a resumed switch)
            if (n in kept && !fs.exists(backup)) fs.link(f.path, backup)
            fs.rename(staged, f.path)
        }
        fs.sync()
        fs.appendLine(journal, "done")
    }

    /** Puts every file back as it was before the patch, from any state. */
    fun undo() {
        val lines = fs.readLines(undoList)
        if (lines != null) {
            for (l in lines) {
                val w = l.split(' ')
                when (w[0]) {
                    "restore" -> {
                        val backup = "$rollbackDir/${w[1]}"
                        // When the cut came before the new file took its place, the backup is still a second name of the
                        // file at the destination: a rename onto itself does nothing, so the spare name is removed after.
                        if (fs.exists(backup)) { fs.rename(backup, w[2]); fs.delete(backup) }
                        fs.delete(w[2] + STAGED)
                    }
                    "delete" -> { fs.delete(w[1]); fs.delete(w[1] + STAGED) }
                    "rmdir" -> fs.rmdir(w[1])
                }
            }
        }
        fs.sync()
        clear()
    }

    /**
     * Drops the kept files once the device has started on the new ones. After this there is no undo.
     * undo.list is renamed away first: from then on nothing (this class or the boot guard) can replay it.
     */
    fun commit() {
        check(state() == State.DONE) { "nothing finished to commit" }
        if (fs.exists(undoList)) fs.rename(undoList, committed)
        for (n in restoreLines(committed).keys) fs.delete("$rollbackDir/$n")
        clear()
    }

    private fun clear() {
        fs.delete(journal)
        fs.delete(undoList)
        fs.delete(committed)
        fs.delete("$undoList.tmp")
        fs.rmdir(rollbackDir)
        fs.rmdir(rollbackDir.substringBeforeLast('/'))
    }

    private fun restoreLines(list: String): Map<Int, String> =
        (fs.readLines(list) ?: emptyList()).mapNotNull { l -> l.split(' ').takeIf { it[0] == "restore" }?.let { it[1].toInt() to it[2] } }.toMap()

    /** The folders above [path], outermost first, below /system. */
    private fun parents(path: String): List<String> {
        val out = ArrayList<String>()
        var d = path.substringBeforeLast('/')
        while (d.length > "/system".length) { out.add(d); d = d.substringBeforeLast('/') }
        return out.reversed()
    }

    private fun mkdirs(path: String) {
        for (d in parents("$path/x")) if (!fs.isDir(d)) { fs.mkdir(d); fs.setMeta(d, DIR_MODE, 0, 0, DIR_LABEL) }
    }

    companion object {
        /** A new file waits under this name, beside its destination, until the switch. */
        const val STAGED = ".bookedos-new"
        const val DIR_MODE = 0b111_101_101   // 0755
        const val DIR_LABEL = "u:object_r:system_file:s0"
    }
}
