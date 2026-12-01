// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PatchApplierTest {
    private val work = T.tempDir("applier")

    /** A small system: a tool, an old app, a file nobody touches. */
    private fun system(name: String): File {
        val root = File(work, name)
        T.write(root, "/system/bin/tool", "old tool")
        T.write(root, "/system/app/Old/Old.apk", "old app")
        T.write(root, "/system/etc/keep.txt", "keep")
        return root
    }

    private val entries = listOf(
        T.Entry("/system/bin/tool", "replace", "new tool".toByteArray(), "0755", gid = 2000),
        T.Entry("/system/priv-app/New/New.apk", "add", "new app".toByteArray()),
        T.Entry("/system/app/Old/Old.apk", "delete"),
        T.Entry("/system/etc/bookedos/version.json", "add", "{\"build\":7}".toByteArray()),
        T.Entry("/system/app/Gone/Gone.apk", "delete"),                    // never existed: nothing to do
    )

    private fun bundle(e: List<T.Entry> = entries) = PatchBundle.open(T.bundle(File(work, "b${System.nanoTime()}.zip"), 7, "a17-1", e))

    private fun expectApplied(root: File) {
        assertEquals("new tool", T.read(root, "/system/bin/tool"))
        assertEquals("new app", T.read(root, "/system/priv-app/New/New.apk"))
        assertEquals("{\"build\":7}", T.read(root, "/system/etc/bookedos/version.json"))
        assertFalse(File(root, "system/app/Old/Old.apk").exists())
        assertEquals("keep", T.read(root, "/system/etc/keep.txt"))
    }

    @Test
    fun appliesThenCommits() {
        val root = system("apply")
        val meta = ArrayList<String>()
        val fs = DirFsOps(root) { f, mode, uid, gid, label -> meta.add("${f.name} ${Integer.toOctalString(mode)} $uid:$gid $label") }
        val a = PatchApplier(fs)
        bundle().use { a.apply(it) }
        expectApplied(root)
        assertEquals(PatchApplier.State.DONE, a.state())
        // the old files are kept until commit
        assertEquals("old tool", T.read(root, "/system/.bookedos/rollback/0"))
        assertEquals("old app", T.read(root, "/system/.bookedos/rollback/2"))
        // owner, mode and label are set on the staged file, before it takes its place
        assertTrue(meta.toString(), "tool.bookedos-new 755 0:2000 ${T.LABEL}" in meta)
        assertTrue(meta.toString(), "New.apk.bookedos-new 644 0:0 ${T.LABEL}" in meta)
        assertTrue(meta.toString(), "New 755 0:0 ${T.LABEL}" in meta)
        a.commit()
        assertEquals(PatchApplier.State.NONE, a.state())
        expectApplied(root)
        assertFalse(File(root, "system/.bookedos").exists())
        assertTrue(T.tree(root).keys.none { it.endsWith(PatchApplier.STAGED) })
    }

    @Test
    fun undoPutsEveryFileBack() {
        val root = system("undo")
        val before = T.tree(root)
        val a = PatchApplier(DirFsOps(root))
        bundle().use { a.apply(it) }
        a.undo()
        assertEquals(before, T.tree(root))
        assertEquals(PatchApplier.State.NONE, a.state())
    }

    @Test
    fun prepareLeavesTheSystemFilesAlone() {
        val root = system("prepare")
        val a = PatchApplier(DirFsOps(root))
        bundle().use { b ->
            a.prepare(b)
            assertEquals(PatchApplier.State.SWITCHING, a.state())
            assertEquals("old tool", T.read(root, "/system/bin/tool"))
            assertEquals("old app", T.read(root, "/system/app/Old/Old.apk"))
            assertTrue(File(root, "system/.bookedos/rollback/undo.list").isFile)
            a.switch(b)
        }
        expectApplied(root)
    }

    @Test
    fun wrongContentChangesNothing() {
        val root = system("wrong")
        val before = T.tree(root)
        val bad = entries.toMutableList().also { it[1] = it[1].copy(sha = "00".repeat(32)) }
        val a = PatchApplier(DirFsOps(root))
        bundle(bad).use { b -> assertThrows(SecurityException::class.java) { a.apply(b) } }
        assertEquals(before, T.tree(root))
        assertEquals(PatchApplier.State.NONE, a.state())
    }

    @Test
    fun refusesASecondPatchBeforeCommit() {
        val root = system("second")
        val a = PatchApplier(DirFsOps(root))
        bundle().use { a.apply(it) }
        bundle().use { b -> assertThrows(IllegalStateException::class.java) { a.apply(b) } }
    }

    @Test
    fun refusesAFolderWhereAFileShouldGo() {
        val root = system("folder")
        File(root, "system/bin/tool").delete(); File(root, "system/bin/tool").mkdirs()
        val before = T.tree(root)
        bundle().use { b -> assertThrows(IllegalStateException::class.java) { PatchApplier(DirFsOps(root)).apply(b) } }
        assertEquals(before, T.tree(root))
    }

    @Test
    fun aLinkOutOfTheRootIsRefused() {
        val root = system("link")
        val outside = File(work, "outside").apply { mkdirs() }
        Files.createSymbolicLink(File(root, "system/escape").toPath(), outside.toPath())
        val fs = DirFsOps(root)
        assertThrows(SecurityException::class.java) { fs.write("/system/escape/x", "x".byteInputStream()) }
        assertThrows(SecurityException::class.java) { fs.delete("/system/escape/x") }
        assertTrue(outside.list()!!.isEmpty())
    }

    /**
     * Power is cut at every single change of an apply, both just before and just after the change lands.
     * From each of those states: resume must reach exactly the applied tree, and undo exactly the original tree.
     */
    @Test
    fun aPowerCutAnywhereCanBeFinishedOrUndone() {
        val clean = system("clean")
        val original = T.tree(clean)
        val counter = CrashingFs(DirFsOps(clean), Int.MAX_VALUE, false)
        bundle().use { PatchApplier(counter).apply(it) }
        val total = counter.changes
        assertTrue("an apply makes many changes ($total)", total > 15)
        PatchApplier(DirFsOps(clean)).commit()
        val applied = T.tree(clean)

        var cuts = 0
        for (after in listOf(false, true)) for (cut in 1..total) {
            for (finish in listOf("resume", "undo")) {
                val root = system("cut-$cut-$after-$finish")
                bundle().use { b -> assertThrows(PowerCut::class.java) { PatchApplier(CrashingFs(DirFsOps(root), cut, after)).apply(b) } }
                val a = PatchApplier(DirFsOps(root))
                if (finish == "resume") {
                    bundle().use { a.resume(it) }
                    assertEquals("cut $cut after=$after", PatchApplier.State.DONE, a.state())
                    a.commit()
                    assertEquals("resume after cut $cut after=$after", applied, T.tree(root))
                } else {
                    a.undo()
                    assertEquals("undo after cut $cut after=$after", original, T.tree(root))
                    assertEquals(PatchApplier.State.NONE, a.state())
                }
                root.deleteRecursively()
                cuts++
            }
        }
        assertEquals(total * 4, cuts)
    }

    /** The same for a commit cut short: running it again finishes it, and the applied files stay. */
    @Test
    fun aCommitCutShortFinishesOnTheNextRun() {
        val clean = system("commit-clean")
        bundle().use { PatchApplier(DirFsOps(clean)).apply(it) }
        val counter = CrashingFs(DirFsOps(clean), Int.MAX_VALUE, false)
        PatchApplier(counter).commit()
        val applied = T.tree(clean)
        for (after in listOf(false, true)) for (cut in 1..counter.changes) {
            val root = system("commit-$cut-$after")
            bundle().use { PatchApplier(DirFsOps(root)).apply(it) }
            assertThrows(PowerCut::class.java) { PatchApplier(CrashingFs(DirFsOps(root), cut, after)).commit() }
            val a = PatchApplier(DirFsOps(root))
            if (a.state() == PatchApplier.State.DONE) a.commit()
            // whatever is left of the rollback folder, a later patch must still go through and commit cleanly
            val next = listOf(T.Entry("/system/etc/keep.txt", "replace", "kept, changed".toByteArray()))
            bundle(next).use { a.apply(it) }
            a.commit()
            assertEquals("kept, changed", T.read(root, "/system/etc/keep.txt"))
            T.write(root, "/system/etc/keep.txt", "keep")
            assertEquals("commit cut $cut after=$after", applied, T.tree(root))
            root.deleteRecursively()
        }
    }
}
