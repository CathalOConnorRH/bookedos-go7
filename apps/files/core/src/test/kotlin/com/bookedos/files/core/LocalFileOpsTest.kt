// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.FileTime

class LocalFileOpsTest {
    private val w = World()
    @After fun done() = w.close()

    private fun run(plan: Plan, ops: LocalFileOps = w.ops(), cancel: CancelToken = CancelToken()): JobRecord = ops.run(ops.start(plan), cancel)

    @Test fun copyTreeSameHashes() {
        val src = w.fixture()
        val before = w.snapshot(src.resolve("A"))
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        val r = run(w.planner().copy(listOf(src.resolve("A")), dest))
        assertEquals(JobState.DONE, r.state)
        assertEquals("Copied 1 item", r.message)
        assertEquals(before, w.snapshot(dest.resolve("A")))
        assertEquals(before, w.snapshot(src.resolve("A")))           // the source untouched
        assertTrue(w.parts().isEmpty())
    }

    @Test fun copyKeepsModifiedTime() {
        val f = w.write(w.volA.resolve("t.txt"), "t")
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_600_000_000_000))
        val dest = Files.createDirectories(w.volB.resolve("d"))
        run(w.planner().copy(listOf(f), dest))
        assertEquals(1_600_000_000_000, Files.getLastModifiedTime(dest.resolve("t.txt")).toMillis())
    }

    @Test fun copyIntoSameFolderKeepsBoth() {
        val src = w.fixture()
        run(w.planner().copy(listOf(src.resolve("single.txt"), src.resolve("A")), src))
        assertTrue(Files.exists(src.resolve("single (2).txt")))
        assertEquals(w.snapshot(src.resolve("A")), w.snapshot(src.resolve("A (2)")))
        run(w.planner().copy(listOf(src.resolve("single.txt")), src))
        assertTrue(Files.exists(src.resolve("single (3).txt")))
    }

    @Test fun clashesAreReported() {
        val src = w.fixture()
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        w.write(dest.resolve("single.txt"), "other")
        assertEquals(listOf("single.txt"), w.planner().clashes(listOf(src.resolve("single.txt"), src.resolve("A")), dest))
    }

    @Test fun skipLeavesExisting() {
        val src = w.fixture()
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        w.write(dest.resolve("single.txt"), "other")
        val plan = w.planner().copy(listOf(src.resolve("single.txt"), src.resolve("A")), dest, Clash.SKIP)
        assertEquals(1, plan.skipped.size)
        run(plan)
        assertEquals("other", Files.readString(dest.resolve("single.txt")))
        assertTrue(Files.isDirectory(dest.resolve("A")))
    }

    @Test fun replaceMovesOldFileToTrashFirst() {
        val src = w.fixture()
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        w.write(dest.resolve("single.txt"), "old contents")
        val oldHash = Hash.of(dest.resolve("single.txt")).first
        val plan = w.planner().copy(listOf(src.resolve("single.txt")), dest, Clash.REPLACE)
        assertEquals(StepKind.TRASH, plan.steps[0].kind)
        assertEquals(JobState.DONE, run(plan).state)
        assertEquals("single file", Files.readString(dest.resolve("single.txt")))
        assertEquals(listOf(oldHash), w.trashHashes())
        val e = LocalTrash(w.volA).list().single()
        assertEquals("dest/single.txt", e.originalPath)
        assertEquals("Replace", e.operation)
    }

    @Test fun replaceRefusedForSeveralOrFolders() {
        val src = w.fixture()
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        w.write(dest.resolve("single.txt"), "x"); Files.createDirectories(dest.resolve("A"))
        assertThrows(PolicyException::class.java) { w.planner().copy(listOf(src.resolve("single.txt"), src.resolve("A")), dest, Clash.REPLACE) }
        assertThrows(PolicyException::class.java) { w.planner().copy(listOf(src.resolve("A")), dest, Clash.REPLACE) }
    }

    @Test fun moveSameVolumeIsRename() {
        val src = w.fixture()
        val key = Files.readAttributes(src.resolve("A/big.bin"), java.nio.file.attribute.BasicFileAttributes::class.java).fileKey()
        val before = w.snapshot(src.resolve("A"))
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        val plan = w.planner().copy(listOf(src.resolve("A")), dest, move = true)
        assertEquals(listOf(StepKind.RENAME), plan.steps.map { it.kind })
        assertEquals(JobState.DONE, run(plan).state)
        assertFalse(Files.exists(src.resolve("A")))
        assertEquals(before, w.snapshot(dest.resolve("A")))
        assertEquals(key, Files.readAttributes(dest.resolve("A/big.bin"), java.nio.file.attribute.BasicFileAttributes::class.java).fileKey())
    }

    @Test fun moveIntoSameFolderRefused() {
        val src = w.fixture()
        assertEquals("Already in this folder", assertThrows(PolicyException::class.java) { w.planner().copy(listOf(src.resolve("single.txt")), src, move = true) }.message)
    }

    @Test fun moveAcrossVolumesCopiesThenDeletes() {
        val src = w.fixture()
        val before = w.snapshot(src.resolve("A"))
        val dest = Files.createDirectories(w.volB.resolve("dest"))
        val plan = w.planner().copy(listOf(src.resolve("A")), dest, move = true)
        // every copy before any deletion
        val kinds = plan.steps.map { it.kind }
        assertTrue(kinds.indexOfFirst { it == StepKind.DELETE_SOURCE } > kinds.indexOfLast { it == StepKind.COPY_FILE })
        assertEquals(JobState.DONE, run(plan).state)
        assertFalse(Files.exists(src.resolve("A")))
        assertEquals(before, w.snapshot(dest.resolve("A")))
        assertTrue(w.parts().isEmpty())
    }

    @Test fun failedSourceDeleteLeavesCopiedOriginalRemains() {
        val src = w.fixture()
        val dest = Files.createDirectories(w.volB.resolve("dest"))
        val fault = FaultHook { pt, st, p -> if (pt == Point.BEFORE && st == Stage.DELETE_SOURCE && p?.fileName.toString() == "a.txt") throw IOException("EACCES") }
        val r = run(w.planner().copy(listOf(src.resolve("A")), dest, move = true), w.ops(fault))
        assertEquals(JobState.PARTIAL, r.state)
        assertEquals("Copied; original remains", r.message)
        assertTrue(Files.exists(src.resolve("A/a.txt")))
        assertFalse(Files.exists(src.resolve("A/big.bin")))
        assertEquals("hello", Files.readString(dest.resolve("A/a.txt")))
    }

    @Test fun originalChangedAfterCopyIsKept() {
        val src = w.fixture()
        val dest = Files.createDirectories(w.volB.resolve("dest"))
        val fault = FaultHook { pt, st, p ->
            if (pt == Point.AFTER && st == Stage.PUBLISH && p?.fileName.toString() == "single.txt") {
                Files.writeString(src.resolve("single.txt"), "edited after the copy, longer")
            }
        }
        val r = run(w.planner().copy(listOf(src.resolve("single.txt")), dest, move = true), w.ops(fault))
        assertEquals(JobState.PARTIAL, r.state)
        assertEquals("edited after the copy, longer", Files.readString(src.resolve("single.txt")))
    }

    @Test fun sourceChangedMidCopyIsThrownAway() {
        val src = w.fixture()
        val big = src.resolve("A/big.bin")
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        var once = true
        val fault = FaultHook { pt, st, _ ->
            if (pt == Point.AFTER && st == Stage.COPY_CHUNK && once) { once = false; Files.write(big, ByteArray(700_000)) }
        }
        val r = run(w.planner().copy(listOf(big), dest), w.ops(fault))
        assertEquals(JobState.FAILED, r.state)
        assertEquals("Source changed while copying", r.message)
        assertFalse(Files.exists(dest.resolve("big.bin")))
        assertTrue(w.parts().isEmpty())
    }

    @Test fun notEnoughSpaceAtPlan() {
        val src = w.fixture()
        w.free = 100_000
        val e = assertThrows(NoSpaceException::class.java) { w.planner().copy(listOf(src.resolve("A")), w.volB) }
        assertTrue(e.message!!.startsWith("Not enough space"))
    }

    @Test fun spaceRunsOutMidJob() {
        val src = w.fixture()
        val before = w.snapshot(src)
        val dest = Files.createDirectories(w.volB.resolve("dest"))
        val plan = w.planner().copy(listOf(src.resolve("A")), dest, move = true)
        // another app fills the card after the first file
        val fault = FaultHook { pt, st, _ -> if (pt == Point.AFTER && st == Stage.PUBLISH) w.free = 1000 }
        val r = run(plan, w.ops(fault))
        assertEquals(JobState.FAILED, r.state)
        assertEquals("Not enough space", r.message)
        assertEquals(before, w.snapshot(src))        // no source deleted
        assertTrue(w.parts().isEmpty())
    }

    @Test fun diskFullWhileWriting() {
        val src = w.fixture()
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        val fault = FaultHook { pt, st, _ -> if (pt == Point.AFTER && st == Stage.COPY_CHUNK) throw IOException("write failed: ENOSPC (No space left on device)") }
        val r = run(w.planner().copy(listOf(src.resolve("A/big.bin")), dest), w.ops(fault))
        assertEquals(JobState.FAILED, r.state)
        assertEquals("Not enough space", r.message)
        assertFalse(Files.exists(dest.resolve("big.bin")))
        assertTrue(w.parts().isEmpty())
    }

    @Test fun cancelMidCopyLeavesNothingHalfDone() {
        val src = w.fixture()
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        val cancel = CancelToken()
        val fault = FaultHook { pt, st, _ -> if (pt == Point.AFTER && st == Stage.COPY_CHUNK) cancel.cancel() }
        val r = run(w.planner().copy(listOf(src.resolve("A/big.bin")), dest), w.ops(fault), cancel)
        assertEquals(JobState.CANCELLED, r.state)
        assertFalse(Files.exists(dest.resolve("big.bin")))
        assertTrue(w.parts().isEmpty())
    }

    @Test fun cancelStopsBeforeAnySourceIsDeleted() {
        val src = w.fixture()
        val before = w.snapshot(src)
        val dest = Files.createDirectories(w.volB.resolve("dest"))
        val plan = w.planner().copy(listOf(src.resolve("A")), dest, move = true)
        val lastCopy = plan.steps.last { it.kind == StepKind.COPY_FILE }.dest!!
        val cancel = CancelToken()
        val fault = FaultHook { pt, st, p -> if (pt == Point.AFTER && st == Stage.PUBLISH && p.toString() == lastCopy) cancel.cancel() }
        val r = run(plan, w.ops(fault), cancel)
        assertEquals(JobState.CANCELLED, r.state)
        assertEquals("Cancelled; 3 of 3 files copied", r.message)
        assertEquals(before, w.snapshot(src))
    }

    @Test fun linksInsideAFolderAreNotFollowed() {
        val src = w.fixture()
        w.write(w.outside.resolve("secret.txt"), "secret")
        Files.createSymbolicLink(src.resolve("A/out"), w.outside)
        Files.createSymbolicLink(src.resolve("A/s.txt"), w.outside.resolve("secret.txt"))
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        val plan = w.planner().copy(listOf(src.resolve("A")), dest)
        assertEquals(2, plan.skipped.size)
        run(plan)
        assertFalse(Files.exists(dest.resolve("A/out"), LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(dest.resolve("A/s.txt"), LinkOption.NOFOLLOW_LINKS))
        assertFalse(w.allHashes().contains(Hash.of(w.outside.resolve("secret.txt")).first))
    }

    @Test fun movedFolderWithLinkLeavesOriginal() {
        val src = w.fixture()
        Files.createSymbolicLink(src.resolve("A/out"), w.outside)
        val dest = Files.createDirectories(w.volB.resolve("dest"))
        val r = run(w.planner().copy(listOf(src.resolve("A")), dest, move = true))
        assertEquals(JobState.PARTIAL, r.state)
        assertTrue(Files.isSymbolicLink(src.resolve("A/out")))                  // the folder stays with its link
        assertFalse(Files.exists(src.resolve("A/a.txt")))
    }

    @Test fun nameTakenAfterPlanningKeepsBoth() {
        val src = w.fixture()
        val dest = Files.createDirectories(w.volA.resolve("dest"))
        val plan = w.planner().copy(listOf(src.resolve("single.txt")), dest)
        w.write(dest.resolve("single.txt"), "arrived meanwhile")
        run(plan)
        assertEquals("arrived meanwhile", Files.readString(dest.resolve("single.txt")))
        assertEquals("single file", Files.readString(dest.resolve("single (2).txt")))
    }

    @Test fun trashAndRestore() {
        val src = w.fixture()
        val before = w.snapshot(src)
        run(w.planner().trash(listOf(src.resolve("A"), src.resolve("single.txt"))))
        assertFalse(Files.exists(src.resolve("A")))
        val t = LocalTrash(w.volA)
        assertEquals(2, t.list().size)
        assertEquals(600_000L + 5 + 8, t.list().first { it.isDir }.size)
        run(w.planner().restore(w.volA, t.list().map { it.id }))
        assertEquals(before, w.snapshot(src))
        assertTrue(t.list().isEmpty())
    }

    @Test fun deleteForeverOnlyFromTrash() {
        val src = w.fixture()
        run(w.planner().trash(listOf(src.resolve("A"))))
        val t = LocalTrash(w.volA)
        val r = run(w.planner().deleteForever(w.volA, t.list().map { it.id }))
        assertEquals(JobState.DONE, r.state)
        assertTrue(t.list().isEmpty())
        assertEquals(0, w.trashHashes().size)
    }

    @Test fun trashOneMissingItemStillTrashesTheRest() {
        val src = w.fixture()
        val plan = w.planner().trash(listOf(src.resolve("A"), src.resolve("single.txt")))
        Files.delete(src.resolve("single.txt"))
        val r = run(plan)
        assertEquals(JobState.PARTIAL, r.state)
        assertFalse(Files.exists(src.resolve("A")))
    }

    @Test fun journalRecordsHashesAndStages() {
        val src = w.fixture()
        val ops = w.ops()
        val id = ops.start(w.planner().copy(listOf(src.resolve("single.txt")), w.volB))
        ops.run(id)
        val s = ops.journal.steps(id).single()
        assertEquals(StepStage.PUBLISHED, s.stage)
        assertEquals(Hash.of(src.resolve("single.txt")).first, s.hash)
        assertNotEquals(0L, s.destModified)
    }
}

/** Trash's own model: the manifest, restore never overwriting, half-written entries. */
class TrashTest {
    private val w = World()
    @After fun done() = w.close()

    @Test fun manifestRoundTrip() {
        val e = TrashEntry("1-ab", "Books/odd = name%\nline.txt", "odd = name%\nline.txt", 42, 1234, "Trash", false)
        assertEquals(e, TrashManifest.parse("1-ab", TrashManifest.format(e)))
        assertEquals(null, TrashManifest.parse("x", "garbage"))
    }

    @Test fun restoreNeverOverwrites() {
        val f = w.write(w.volA.resolve("Docs/n.txt"), "first")
        val t = LocalTrash(w.volA)
        val e = t.put(f, "Trash")
        w.write(w.volA.resolve("Docs/n.txt"), "second")
        val back = t.restore(e.id)
        assertEquals("n (2).txt", back.fileName.toString())
        assertEquals("second", Files.readString(w.volA.resolve("Docs/n.txt")))
        assertEquals("first", Files.readString(back))
    }

    @Test fun restoreRecreatesMissingFolder() {
        val f = w.write(w.volA.resolve("Gone/Deep/n.txt"), "x")
        val t = LocalTrash(w.volA)
        val e = t.put(f, "Trash")
        Tree.delete(w.volA.resolve("Gone"))
        assertEquals(w.volA.resolve("Gone/Deep/n.txt"), t.restore(e.id))
    }

    @Test fun tamperedManifestCannotRestoreOutside() {
        val f = w.write(w.volA.resolve("n.txt"), "x")
        val t = LocalTrash(w.volA)
        val e = t.put(f, "Trash")
        Files.writeString(t.info.resolve("${e.id}.info"), TrashManifest.format(e.copy(originalPath = "../outside/n.txt")))
        val back = t.restore(e.id)
        assertTrue(back.startsWith(w.volA))
    }

    @Test fun halfWrittenEntriesAreTidied() {
        val f = w.write(w.volA.resolve("n.txt"), "x")
        val t = LocalTrash(w.volA)
        val crash = LocalTrash(w.volA, FaultHook { pt, st, _ -> if (pt == Point.AFTER && st == Stage.TRASH_INFO) throw Crash() })
        assertThrows(Crash::class.java) { crash.put(f, "Trash") }
        assertTrue(Files.exists(f))
        t.reconcile()
        assertEquals(0, Files.list(t.info).use { it.count() })
        assertTrue(t.list().isEmpty())
    }

    @Test fun itemWithoutManifestIsStillListed() {
        val f = w.write(w.volA.resolve("n.txt"), "x")
        val t = LocalTrash(w.volA)
        val e = t.put(f, "Trash")
        Files.delete(t.info.resolve("${e.id}.info"))
        val l = t.list().single()
        assertEquals(null, l.originalPath)
        assertEquals(w.volA.resolve(e.id), t.restore(e.id))
    }

    @Test fun linkIsTrashedNotItsTarget() {
        val target = w.write(w.volA.resolve("real.txt"), "real")
        val link = Files.createSymbolicLink(w.volA.resolve("l.txt"), target)
        LocalTrash(w.volA).put(link, "Trash")
        assertEquals("real", Files.readString(target))
        assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS))
    }

    @Test fun emptyTrashTotal() {
        val t = LocalTrash(w.volA)
        t.put(w.write(w.volA.resolve("a"), ByteArray(1000)), "Trash")
        t.put(w.write(w.volA.resolve("b"), ByteArray(500)), "Trash")
        assertEquals(1500, t.totalSize())
        t.list().forEach { t.deleteForever(it.id) }
        assertEquals(0, t.totalSize())
    }
}
