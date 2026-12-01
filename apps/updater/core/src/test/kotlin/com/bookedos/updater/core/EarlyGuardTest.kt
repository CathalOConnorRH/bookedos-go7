// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every BootGuardTest again, with each `check` run by the static early guard (system/earlyguard/bookedos-earlyguard.c,
 * compiled here for this Mac) instead of the shell script: same files, same results. Plus its own watch-bootstrap.
 */
class EarlyGuardTest : BootGuardTest() {
    companion object {
        val binary: File by lazy {
            val src = File(System.getProperty("updater.dir"), "system/earlyguard/bookedos-earlyguard.c")
            val out = File(T.tempDir("earlyguard-bin"), "bookedos-earlyguard")
            val p = ProcessBuilder("cc", "-O2", "-Wall", "-Werror", "-o", out.path, src.path).redirectErrorStream(true).start()
            val log = p.inputStream.bufferedReader().readText()
            check(p.waitFor() == 0) { "cc failed: $log" }
            out
        }
    }

    override val earlyGuard: File get() = binary

    private val dir = T.tempDir("early")
    private val handoff = File(dir, "late-watch")
    private val restarted = File(T.tempDir("early-restart"), "restarted")   // outside dir: one test makes dir read-only
    private val kmsg = File(dir, "kmsg").apply { writeText("6,1,4700000,-;apexd-bootstrap: Failed to activate: test\n") }
    private val mounts = File(dir, "mounts").apply { writeText("/dev/block/dm-1 / ext4 ro 0 0\n/dev/block/by-name/metadata /metadata ext4 rw 0 0\n") }

    private fun run(vararg args: String, capture: Boolean = false): Int {
        val pb = ProcessBuilder(listOf(binary.path) + args).redirectErrorStream(true)
        pb.environment().apply {
            put("BOOTGUARD_DIR", dir.path); put("BOOTGUARD_HANDOFF", handoff.path); put("BOOTGUARD_WAIT", "3")
            put("BOOTGUARD_REBOOT_FILE", restarted.path); put("BOOTGUARD_MOUNTS", mounts.path); put("BOOTGUARD_KMSG", kmsg.path)
            if (!capture) put("BOOTGUARD_NO_KMSG", "1")
            put("BOOTGUARD_DEVKMSG", File(dir, "printk_devkmsg").path)
        }
        return pb.start().also { it.inputStream.readBytes() }.waitFor()
    }

    private fun log() = File(dir, "log").takeIf { it.exists() }?.readText() ?: ""

    /** Nothing pending, or the start reached the late watchdog: no restart. Pending and never handed off: restart,
     *  with the marker the late watchdog acts on if the restart does not happen. */
    @Test
    fun watchBootstrapRestartsOnlyAPendingStartThatNeverReachesTheLateWatchdog() {
        assertEquals(0, run("watch-bootstrap")); assertFalse(restarted.exists())                 // nothing pending
        File(dir, "pending").writeText("kind=system\nbuild=5\n"); File(dir, "starts").writeText("1\n")
        handoff.writeText(""); assertEquals(0, run("watch-bootstrap")); assertFalse(restarted.exists())
        handoff.delete()
        assertEquals(0, run("watch-bootstrap")); assertTrue(restarted.exists())                  // a hang: restart
        assertTrue(log(), log().contains("never reached the late watchdog"))
        assertTrue(File(dir, "restart-needed").exists())
    }

    /** No hard restart while anything besides /metadata is writable (here /data). */
    @Test
    fun noHardRestartWithDataMounted() {
        File(dir, "pending").writeText("kind=system\nbuild=5\n"); File(dir, "starts").writeText("1\n")
        mounts.appendText("/dev/block/mmcblk0p80 /data f2fs rw,lazytime 0 0\n")
        assertEquals(0, run("watch-bootstrap")); assertFalse(restarted.exists())
        assertTrue(log(), log().contains("not restarting"))
        File(dir, "starts").writeText("2\n")
        assertEquals(0, run("check")); assertTrue(File(dir, "pending").exists())                 // start 3: no undo either
        assertTrue(log(), log().contains("not undoing now"))
    }

    /** The kernel log of the start lands in kmsg-start<N>.txt, N the start the early check just counted. */
    @Test
    fun theKernelLogOfAStartIsKept() {
        File(dir, "pending").writeText("kind=system\nbuild=5\n"); File(dir, "starts").writeText("2\n")
        handoff.writeText("")
        assertEquals(0, run("watch-bootstrap", capture = true))
        assertEquals(kmsg.readText(), File(dir, "kmsg-start2.txt").readText())
        File(dir, "starts").writeText("7\n")                                                    // beyond the limit: not kept
        assertEquals(0, run("watch-bootstrap", capture = true)); assertFalse(File(dir, "kmsg-start7.txt").exists())
    }

    /** A start whose count cannot be written (here: a read-only state folder) is undone at once, not counted forever. */
    @Test
    fun aStartThatCannotBeCountedIsUndoneAtOnce() {
        val img = LpTableTest.superImage(File(dir, "super.img"))
        java.io.RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val old = LpIo.readSlot(dev, g, 0)
            LpIo.saveRollback(dev, g, 0, dir, img.path)
            File(dir, "pending").writeText("kind=system\nbuild=5\n"); File(dir, "starts").writeText("0\n")
            LpIo.writeSlot(dev, g, 0, old.create("system_x", 64 * LpTableTest.MIB, LpTableTest.GROUP, 1, g.logicalBlockSize).swapNames("system_a", "system_x"))
            dir.setWritable(false)
            try { assertEquals(0, run("check")) } finally { dir.setWritable(true) }
            assertEquals(old, LpIo.readSlot(dev, g, 0))
            assertTrue(restarted.exists())
        }
    }

    /** With an update pending, the guard turns off the kernel's rate limit for userspace log lines. */
    @Test
    fun aPendingStartKeepsEveryLogLine() {
        File(dir, "printk_devkmsg").writeText("ratelimit\n")                 // it always exists on the device
        File(dir, "pending").writeText("kind=system\nbuild=5\n"); File(dir, "starts").writeText("0\n")
        assertEquals(0, run("check"))
        assertEquals("on\n", File(dir, "printk_devkmsg").readText())
    }

    /** A trial start puts the previous table back at once, does not restart, and its log is kept. */
    @Test
    fun aTrialStartRestoresAtOnceAndKeepsItsLog() {
        val img = LpTableTest.superImage(File(dir, "super-trial.img"))
        java.io.RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val old = LpIo.readSlot(dev, g, 0)
            LpIo.saveRollback(dev, g, 0, dir, img.path)
            File(dir, "pending").writeText("kind=system\nbuild=7\ntrial=1\n"); File(dir, "starts").writeText("0\n")
            LpIo.writeSlot(dev, g, 0, old.create("system_x", 64 * LpTableTest.MIB, LpTableTest.GROUP, 1, g.logicalBlockSize).swapNames("system_a", "system_x"))
            assertEquals(0, run("check"))
            assertEquals(old, LpIo.readSlot(dev, g, 0))
        }
        assertFalse(restarted.exists())
        assertFalse(File(dir, "pending").exists())
        assertEquals("kind=system\nbuild=7\nstarts=1\nreason=trial\n", File(dir, "rolled-back").readText())
        assertEquals("1", File(dir, "capture").readText().trim())
        assertEquals(0, run("watch-bootstrap", capture = true))
        assertEquals(kmsg.readText(), File(dir, "kmsg-trial.txt").readText())
        assertFalse(restarted.exists())
    }

    /** A diagnostic image marks itself as a trial: the same restore at the first start, no pending flag needed. */
    @Test
    fun aDiagnosticImageIsATrialByItsOwnMark() {
        val img = LpTableTest.superImage(File(dir, "super-mark.img"))
        java.io.RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val old = LpIo.readSlot(dev, g, 0)
            LpIo.saveRollback(dev, g, 0, dir, img.path)
            File(dir, "pending").writeText("kind=system\nbuild=8\n"); File(dir, "starts").writeText("0\n")
            LpIo.writeSlot(dev, g, 0, old.create("system_x", 64 * LpTableTest.MIB, LpTableTest.GROUP, 1, g.logicalBlockSize).swapNames("system_a", "system_x"))
            val pb = ProcessBuilder(binary.path, "check").redirectErrorStream(true)
            pb.environment().apply {
                put("BOOTGUARD_DIR", dir.path); put("BOOTGUARD_REBOOT_FILE", restarted.path); put("BOOTGUARD_MOUNTS", mounts.path)
                put("BOOTGUARD_NO_KMSG", "1"); put("BOOTGUARD_DEVKMSG", File(dir, "printk_devkmsg").path)
                put("BOOTGUARD_TRIAL_MARK", File(dir, "trial-mark").apply { writeText("") }.path)
            }
            assertEquals(0, pb.start().also { it.inputStream.readBytes() }.waitFor())
            assertEquals(old, LpIo.readSlot(dev, g, 0))
        }
        assertFalse(restarted.exists())
        assertTrue(File(dir, "rolled-back").readText().contains("reason=trial"))
    }

    /** A start the check could not count (starts still 0) still gets its log. */
    @Test
    fun anUncountedStartStillKeepsItsLog() {
        File(dir, "pending").writeText("kind=system\nbuild=5\n"); File(dir, "starts").writeText("0\n")
        handoff.writeText("")
        assertEquals(0, run("watch-bootstrap", capture = true))
        assertEquals(kmsg.readText(), File(dir, "kmsg-start0.txt").readText())
    }

    /** The guard leaves what it saw on entry: its domain and mounts. */
    @Test
    fun theGuardLeavesABreadcrumb() {
        assertEquals(0, run("check"))
        assertTrue(File(dir, "bc-guard-entry").readText().startsWith("up="))
    }

    /** A new start removes the restart marker of the one before; the early check writes it before an undo restart. */
    @Test
    fun theRestartMarkerLivesForOneStart() {
        File(dir, "restart-needed").writeText("9\n")
        assertEquals(0, run("check")); assertFalse(File(dir, "restart-needed").exists())
    }
}
