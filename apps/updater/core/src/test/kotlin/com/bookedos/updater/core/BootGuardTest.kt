// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * Runs system/bookedos-bootguard.sh for real (with sh, on temp files) together with the Kotlin code that feeds it:
 * the saved table bytes it writes back with dd, and the undo.list of a patch it replays.
 */
open class BootGuardTest {
    private val script = File(System.getProperty("updater.dir"), "system/bookedos-bootguard.sh")
    private val work = T.tempDir("guard")
    private val state = File(work, "metadata-bookedos")
    private val rebooted = File(work, "rebooted")
    private val pkgCache = File(work, "package_cache")

    /** The shell the script runs under; the device's is mksh, so the stricter shells here stand in for it. */
    private var shell = "sh"

    /** When set, every `check` runs through this binary (the static early guard) instead of the shell script. */
    protected open val earlyGuard: File? = null

    private fun guard(vararg args: String, root: File? = null, limit: Int? = null): Pair<Int, String> {
        val early = earlyGuard
        val cmd = if (early != null && args.firstOrNull() == "check") listOf(early.path) + args else listOf(shell, script.path) + args
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        val env = pb.environment()
        env["BOOTGUARD_REBOOT_FILE"] = rebooted.path
        env["BOOTGUARD_NO_REMOUNT"] = "1"
        env["BOOTGUARD_NO_KMSG"] = "1"
        env["BOOTGUARD_DEVKMSG"] = File(work, "printk_devkmsg").path
        env["BOOTGUARD_MOUNTS"] = File(work, "mounts-early").apply { if (!exists()) writeText("/dev/block/dm-1 / ext4 ro 0 0\n/dev/block/by-name/metadata /metadata ext4 rw 0 0\n") }.path
        env["BOOTGUARD_DIR"] = state.path
        env["BOOTGUARD_REBOOT"] = "touch ${rebooted.path}"
        env["BOOTGUARD_REMOUNT_RW"] = "true"
        env["BOOTGUARD_REMOUNT_RO"] = "true"
        env["BOOTGUARD_PKGCACHE"] = pkgCache.path
        if (root != null) env["BOOTGUARD_ROOT"] = root.path
        if (limit != null) env["BOOTGUARD_LIMIT"] = limit.toString()
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    private fun starts() = File(state, "starts").takeIf { it.isFile }?.readText()?.trim()

    /** A new system that never starts: two tries, and on the third start the old table is back on both copies. */
    @Test
    fun theOldTableComesBackOnTheThirdStart() {
        val img = LpTableTest.superImage(File(work, "super.img"))
        RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val old = LpIo.readSlot(dev, g, 0)
            val oldRaw = LpIo.readSlotRaw(dev, g, 0)
            val new = old.create("system_x", 64 * LpTableTest.MIB, LpTableTest.GROUP, 1, g.logicalBlockSize).swapNames("system_a", "system_x")

            // the engine's order: save the table, arm the guard, swap
            LpIo.saveRollback(dev, g, 0, state, img.path)
            assertEquals(0, guard("arm", "system", "2026110401").first)
            LpIo.writeSlot(dev, g, 0, new)
            assertTrue(guard("status").second.contains("kind=system"))

            assertEquals(0, guard("check").first); assertEquals("1", starts())
            assertEquals(0, guard("check").first); assertEquals("2", starts())
            assertEquals(new, LpIo.readSlot(dev, g, 0)); assertFalse(rebooted.exists())

            assertEquals(0, guard("check").first)
            assertEquals(old, LpIo.readSlot(dev, g, 0))
            assertArrayEquals(oldRaw, LpIo.readSlotRaw(dev, g, 0)); assertArrayEquals(oldRaw, LpIo.readSlotRaw(dev, g, 0, backup = true))
            assertEquals(old, LpIo.readSlot(dev, g, 1))                                  // nothing else on super was written
            assertEquals(LpTableTest.SUPER_SIZE, img.length())
        }
        assertTrue(rebooted.exists())
        assertFalse(File(state, "pending").exists()); assertFalse(File(state, "starts").exists()); assertFalse(File(state, LpIo.ROLLBACK_BIN).exists())
        assertEquals("kind=system\nbuild=2026110401\nstarts=3\nreason=starts\n", File(state, "rolled-back").readText())
        assertTrue(guard("status").second.contains("rolled_back=yes"))
        // the next start is an ordinary one
        rebooted.delete()
        assertEquals(0, guard("check").first); assertFalse(rebooted.exists()); assertEquals(null, starts())
        guard("ack"); assertTrue(guard("status").second.contains("rolled_back=no"))
    }

    /** A new system that starts: "ok" ends the count and later starts change nothing. */
    @Test
    fun aGoodStartEndsTheCount() {
        val img = LpTableTest.superImage(File(work, "super-ok.img"))
        RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val new = LpIo.readSlot(dev, g, 0).create("system_x", 64 * LpTableTest.MIB, LpTableTest.GROUP, 1, g.logicalBlockSize).swapNames("system_a", "system_x")
            LpIo.saveRollback(dev, g, 0, state, img.path)
            guard("arm", "system", "5")
            LpIo.writeSlot(dev, g, 0, new)
            guard("check"); guard("check")
            guard("ok")
            for (i in 1..5) guard("check")
            assertEquals(new, LpIo.readSlot(dev, g, 0))
        }
        assertFalse(rebooted.exists()); assertFalse(File(state, "pending").exists()); assertFalse(File(state, "rolled-back").exists())
        assertTrue(guard("status").second.contains("pending=no"))
    }

    /** A damaged or missing saved table is never written; the count goes on and the start is not blocked. */
    @Test
    fun aDamagedSavedTableIsNotWritten() {
        val img = LpTableTest.superImage(File(work, "super-bad.img"))
        RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val new = LpIo.readSlot(dev, g, 0).create("system_x", 64 * LpTableTest.MIB, LpTableTest.GROUP, 1, g.logicalBlockSize)
            LpIo.saveRollback(dev, g, 0, state, img.path)
            guard("arm", "system", "5")
            LpIo.writeSlot(dev, g, 0, new)
            // one byte of the saved table flips
            val bin = File(state, LpIo.ROLLBACK_BIN)
            bin.writeBytes(bin.readBytes().also { it[100] = (it[100] + 1).toByte() })
            for (i in 1..4) assertEquals(0, guard("check").first)
            assertEquals(new, LpIo.readSlot(dev, g, 0))
            assertEquals("4", starts())
        }
        assertFalse(rebooted.exists()); assertTrue(File(state, "pending").exists())
        assertTrue(File(state, "log").readText().contains("does not match its checksum"))
    }

    @Test
    fun armNeedsWhatItWillRestoreFrom() {
        assertEquals(1, guard("arm", "system", "5").first)                       // no saved table
        assertEquals(2, guard("arm", "system", "five").first)
        assertEquals(2, guard("arm", "patch", "5", "/data/x").first)             // not under /system
        assertEquals(1, guard("arm", "patch", "5", "/system/.bookedos/rollback", root = work).first)   // no undo.list
        assertEquals(2, guard("arm", "other", "5").first)
        assertEquals(2, guard("nonsense").first)
        assertFalse(File(state, "pending").exists())
        assertEquals(0, guard("check").first)                                    // nothing pending: nothing happens
    }

    /** A patch the device cannot start on: on the third start its files are renamed back, exactly as before. */
    @Test
    fun aPatchIsUndoneOnTheThirdStart() {
        val root = File(work, "root")
        T.write(root, "/system/bin/tool", "old tool")
        T.write(root, "/system/app/Old/Old.apk", "old app")
        T.write(root, "/system/etc/keep.txt", "keep")
        val before = T.tree(root)
        val entries = listOf(
            T.Entry("/system/bin/tool", "replace", "new tool".toByteArray(), "0755"),
            T.Entry("/system/priv-app/New/New.apk", "add", "new app".toByteArray()),
            T.Entry("/system/app/Old/Old.apk", "delete"),
        )
        val a = PatchApplier(DirFsOps(root))
        PatchBundle.open(T.bundle(File(work, "p.zip"), 9, "a17-1", entries)).use { b ->
            a.prepare(b)
            assertEquals(0, guard("arm", "patch", "9", "/system/.bookedos/rollback", root = root).first)
            a.switch(b)
        }
        assertEquals("new tool", T.read(root, "/system/bin/tool"))
        guard("check", root = root); guard("check", root = root)
        assertEquals("new tool", T.read(root, "/system/bin/tool")); assertFalse(rebooted.exists())
        guard("check", root = root)
        assertEquals(before, T.tree(root))
        assertEquals(PatchApplier.State.NONE, a.state())
        assertTrue(rebooted.exists())
        assertEquals("kind=patch\nbuild=9\nstarts=3\nreason=starts\n", File(state, "rolled-back").readText())
    }

    /** A file that cannot be put back keeps everything in place (list, journal, pending) and no restart; the next start finishes the undo. */
    @Test
    fun aPatchUndoThatFailsIsTriedAgainOnTheNextStart() {
        val root = File(work, "stuck")
        T.write(root, "/system/bin/tool", "old tool")
        val before = T.tree(root)
        val entries = listOf(T.Entry("/system/bin/tool", "replace", "new tool".toByteArray(), "0755"))
        val a = PatchApplier(DirFsOps(root))
        PatchBundle.open(T.bundle(File(work, "s.zip"), 9, "a17-1", entries)).use { b ->
            a.prepare(b)
            assertEquals(0, guard("arm", "patch", "9", "/system/.bookedos/rollback", root = root).first)
            a.switch(b)
        }
        val bin = File(root, "system/bin")
        val list = File(root, "system/.bookedos/rollback/undo.list")
        bin.setWritable(false)
        try {
            guard("check", root = root, limit = 1)
            assertEquals("new tool", T.read(root, "/system/bin/tool"))
            assertTrue(list.isFile); assertTrue(File(state, "pending").isFile)
            assertFalse(rebooted.exists()); assertFalse(File(state, "rolled-back").exists())
        } finally { bin.setWritable(true) }
        guard("check", root = root, limit = 1)
        assertEquals(before, T.tree(root))
        assertFalse(File(state, "pending").exists()); assertTrue(rebooted.exists())
    }

    /** The same when the power went in the middle of the switch: whatever state the files are in, the guard restores them. */
    @Test
    fun aPatchCutMidSwitchIsUndoneByTheGuard() {
        val entries = listOf(
            T.Entry("/system/bin/tool", "replace", "new tool".toByteArray(), "0755"),
            T.Entry("/system/priv-app/New/New.apk", "add", "new app".toByteArray()),
            T.Entry("/system/app/Old/Old.apk", "delete"),
        )
        for (after in listOf(false, true)) for (cut in 1..8) {
            val root = File(work, "mid-$cut-$after")
            T.write(root, "/system/bin/tool", "old tool")
            T.write(root, "/system/app/Old/Old.apk", "old app")
            val before = T.tree(root)
            var reached = true
            PatchBundle.open(T.bundle(File(work, "m.zip"), 9, "a17-1", entries)).use { b ->
                PatchApplier(DirFsOps(root)).prepare(b)
                guard("arm", "patch", "9", "/system/.bookedos/rollback", root = root)
                try { PatchApplier(CrashingFs(DirFsOps(root), cut, after)).switch(b); reached = false } catch (_: PowerCut) {}
            }
            guard("check", root = root, limit = 1)
            assertEquals("guard undo after a cut at switch change $cut after=$after", before, T.tree(root))
            if (!reached) break                                                   // the switch has fewer changes than this
        }
    }

    private fun patched(root: File, switch: Boolean = true) {
        T.write(root, "/system/bin/tool", "old tool")
        val entries = listOf(T.Entry("/system/bin/tool", "replace", "new tool".toByteArray(), "0755"), T.Entry("/system/etc/new.conf", "add", "new".toByteArray()))
        PatchBundle.open(T.bundle(File(work, "g${System.nanoTime()}.zip"), 9, "a17-1", entries)).use { b ->
            val a = PatchApplier(DirFsOps(root))
            a.prepare(b)
            assertEquals(0, guard("arm", "patch", "9", "/system/.bookedos/rollback", root = root).first)
            if (switch) a.switch(b)
        }
    }

    /** A switch that never finished is undone on the very next start, not after three: nothing runs on a mix of files. */
    @Test
    fun aSwitchCutShortIsUndoneOnTheNextStart() {
        val root = File(work, "cut")
        T.write(root, "/system/bin/tool", "old tool")
        val before = T.tree(root)
        patched(root, switch = false)
        guard("check", root = root)
        assertEquals(before, T.tree(root))
        assertTrue(rebooted.exists())
        assertEquals("kind=patch\nbuild=9\nstarts=1\nreason=interrupted\n", File(state, "rolled-back").readText())
        val status = guard("status").second
        assertTrue(status, status.contains("rolled_back=yes") && status.contains("rolled_build=9") && status.contains("rolled_reason=interrupted"))
    }

    /** The system came up but is not well: "fail" makes the very next start undo, and names why. */
    @Test
    fun failUndoesOnTheNextStart() {
        val root = File(work, "fail")
        T.write(root, "/system/bin/tool", "old tool")
        val before = T.tree(root)
        assertEquals(1, guard("fail", "health").first)                            // nothing pending
        patched(root)
        guard("check", root = root)
        assertEquals(2, guard("fail", "Not A Word").first)
        assertEquals(0, guard("fail", "health").first)
        assertEquals("new tool", T.read(root, "/system/bin/tool")); assertFalse(rebooted.exists())
        guard("check", root = root)
        assertEquals(before, T.tree(root)); assertTrue(rebooted.exists())
        assertEquals("kind=patch\nbuild=9\nstarts=3\nreason=health\n", File(state, "rolled-back").readText())
        assertFalse(File(state, "failed").exists())
    }

    /** The watchdog: nothing pending, nothing happens; an update that stays unconfirmed gets the device restarted. */
    @Test
    fun watchRestartsAStartThatNeverReportsOk() {
        val slept = File(work, "slept")
        val sleeper = File(work, "sleep.sh").apply { writeText("echo \"\$1\" >> '${slept.path}'\n") }
        fun watch(): Int {
            val pb = ProcessBuilder(listOf(shell, script.path, "watch")).redirectErrorStream(true)
            pb.environment().apply {
                put("BOOTGUARD_DIR", state.path); put("BOOTGUARD_REBOOT", "touch ${rebooted.path}"); put("BOOTGUARD_SLEEP", "sh ${sleeper.path}")
                put("BOOTGUARD_HANDOFF", File(work, "handoff").path)
            }
            return pb.start().also { it.inputStream.readBytes() }.waitFor()
        }
        assertEquals(0, watch()); assertFalse(slept.exists()); assertFalse(rebooted.exists())
        assertTrue("the late watchdog checks in for the early guard", File(work, "handoff").exists())
        val root = File(work, "watch")
        patched(root)
        assertEquals(0, watch())
        assertEquals("480", slept.readText().trim()); assertTrue(rebooted.exists())
        // a wait set for a test on a development device; anything under 30 s is ignored
        rebooted.delete(); slept.delete()
        File(state, "watch").writeText("90\n"); assertEquals(0, watch()); assertEquals("90", slept.readText().trim())
        slept.delete(); File(state, "watch").writeText("5\n"); watch(); assertEquals("480", slept.readText().trim())
        // confirmed while it waited: no restart
        rebooted.delete()
        guard("ok"); assertEquals(0, watch()); assertFalse(rebooted.exists())
        // the early guard undid an update but its restart did not happen: the late watchdog restarts at once
        File(state, "restart-needed").writeText("9\n"); slept.delete()
        assertEquals(0, watch()); assertTrue(rebooted.exists()); assertFalse(slept.exists())
    }

    private val shells = listOf("sh", "/bin/dash", "/bin/ksh", "/bin/bash").filter { it == "sh" || File(it).canExecute() }

    @Test
    fun theScriptIsValidShell() {
        for (sh in shells) {
            val p = ProcessBuilder(sh, "-n", script.path).redirectErrorStream(true).start()
            assertEquals("$sh: " + p.inputStream.bufferedReader().readText(), 0, p.waitFor())
        }
    }

    /** Both undo paths again under every shell on this Mac (dash and ksh are stricter than the default sh). */
    @Test
    fun everyShellHereRunsBothUndos() {
        for (sh in shells) {
            shell = sh
            state.deleteRecursively(); rebooted.delete()
            val img = LpTableTest.superImage(File(work, "super-shell.img"))
            RandomAccessFile(img, "rw").use { dev ->
                val g = LpIo.readGeometry(dev)
                val old = LpIo.readSlot(dev, g, 0)
                LpIo.saveRollback(dev, g, 0, state, img.path)
                assertEquals(sh, 0, guard("arm", "system", "5").first)
                LpIo.writeSlot(dev, g, 0, old.create("system_x", 64 * LpTableTest.MIB, LpTableTest.GROUP, 1, g.logicalBlockSize).swapNames("system_a", "system_x"))
                guard("check"); guard("check"); guard("check")
                assertEquals(sh, old, LpIo.readSlot(dev, g, 0))
            }
            assertTrue(sh, rebooted.exists()); rebooted.delete()

            val root = File(work, "root-" + sh.replace('/', '_'))
            T.write(root, "/system/bin/tool", "old tool")
            T.write(root, "/system/app/Old/Old.apk", "old app")
            val before = T.tree(root)
            val entries = listOf(
                T.Entry("/system/bin/tool", "replace", "new tool".toByteArray()), T.Entry("/system/priv-app/New/New.apk", "add", "new".toByteArray()),
                T.Entry("/system/app/Old/Old.apk", "delete"),
            )
            PatchBundle.open(T.bundle(File(work, "s.zip"), 9, "a17-1", entries)).use { b ->
                val a = PatchApplier(DirFsOps(root))
                a.prepare(b)
                assertEquals(sh, 0, guard("arm", "patch", "9", "/system/.bookedos/rollback", root = root).first)
                a.switch(b)
            }
            guard("check", root = root, limit = 1)
            assertEquals(sh, before, T.tree(root))
            assertTrue(sh, rebooted.exists())
        }
        shell = "sh"
    }

    /** A different system than at the last start clears the package manager's cache; the same one leaves it. */
    @Test
    fun aChangedSystemClearsThePackageCache() {
        val root = File(work, "root")
        fun version(text: String) = T.write(root, "/system/etc/bookedos/version.json", text)
        fun fill() { File(pkgCache, "abc").mkdirs(); File(pkgCache, "abc/BookedUpdater-16-1").writeText("old parse"); File(pkgCache, ".hidden").writeText("x") }
        version("{\"build\": 1}\n"); fill()
        assertEquals(0, guard("data", root = root).first)
        assertTrue(pkgCache.isDirectory)
        assertTrue(pkgCache.list()!!.isEmpty())                                  // first start with the check: cleared
        fill()
        guard("data", root = root)
        assertTrue(File(pkgCache, "abc/BookedUpdater-16-1").isFile)              // same system: kept
        version("{\"build\": 2}\n")
        guard("data", root = root)
        assertTrue(pkgCache.list()!!.isEmpty())                                  // another system: cleared
        fill(); version("{\"build\": 1}\n")
        guard("data", root = root)
        assertTrue(pkgCache.list()!!.isEmpty())                                  // back to the old one (an undo): cleared
        File(root, "system/etc/bookedos/version.json").delete(); fill()
        assertEquals(0, guard("data", root = root).first)
        assertTrue(File(pkgCache, "abc/BookedUpdater-16-1").isFile)              // no version file: nothing touched
    }
}
