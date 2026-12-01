// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class PathPolicyTest {
    private val w = World()
    @After fun done() = w.close()

    @Test fun insideRootPasses() {
        val f = w.write(w.volA.resolve("Books/x.epub"), "x")
        assertEquals(f, w.policy.check(f))
        assertEquals(w.volA.resolve("Books"), w.policy.checkFolder(w.volA.resolve("Books")))
        assertEquals(w.volA, w.policy.checkFolder(w.volA))
    }

    @Test fun dotDotCannotClimbOut() {
        val p = w.volA.resolve("Books/../../outside/secret")
        assertEquals("Outside storage", assertThrows(PolicyException::class.java) { w.policy.check(p) }.message)
    }

    @Test fun outsideAndRootRefused() {
        assertThrows(PolicyException::class.java) { w.policy.check(w.outside.resolve("f")) }
        assertThrows(PolicyException::class.java) { w.policy.checkItem(w.volA) }
    }

    @Test fun appPrivateFoldersRefusedAnyCase() {
        Files.createDirectories(w.volA.resolve("Android/data/com.x"))
        assertThrows(PolicyException::class.java) { w.policy.check(w.volA.resolve("Android/data/com.x")) }
        assertThrows(PolicyException::class.java) { w.policy.check(w.volA.resolve("android/OBB/y")) }
        assertThrows(PolicyException::class.java) { w.policy.checkFolder(w.volA.resolve("Android/data")) }
        // Android/media is not private
        Files.createDirectories(w.volA.resolve("Android/media"))
        w.policy.checkFolder(w.volA.resolve("Android/media"))
    }

    @Test fun trashOnlyWhenAsked() {
        Files.createDirectories(w.volA.resolve(LocalTrash.DIR).resolve("files"))
        assertThrows(PolicyException::class.java) { w.policy.checkFolder(w.volA.resolve(LocalTrash.DIR)) }
        w.policy.checkFolder(w.volA.resolve(LocalTrash.DIR).resolve("files"), allowTrash = true)
    }

    @Test fun linkOutOfRootIsNotFollowed() {
        w.write(w.outside.resolve("secret.txt"), "s")
        val link = Files.createSymbolicLink(w.volA.resolve("escape"), w.outside)
        assertEquals("Link leaves storage", assertThrows(PolicyException::class.java) { w.policy.checkFolder(link) }.message)
        assertEquals("Link leaves storage", assertThrows(PolicyException::class.java) { w.policy.check(link.resolve("secret.txt")) }.message)
        // the link itself is an item that can be trashed or moved
        assertEquals(link, w.policy.checkItem(link))
    }

    @Test fun linkToOtherVolumeIsRefusedAsFolder() {
        Files.createDirectories(w.volB.resolve("Music"))
        val link = Files.createSymbolicLink(w.volA.resolve("music"), w.volB.resolve("Music"))
        assertThrows(PolicyException::class.java) { w.policy.checkFolder(link) }
    }

    @Test fun linkInsideRootIsFine() {
        Files.createDirectories(w.volA.resolve("Real/Deep"))
        val link = Files.createSymbolicLink(w.volA.resolve("short"), w.volA.resolve("Real"))
        w.policy.checkFolder(link)
        w.policy.check(link.resolve("Deep"))
    }

    @Test fun folderNotIntoItself() {
        val a = Files.createDirectories(w.volA.resolve("A/B/C"))
        assertThrows(PolicyException::class.java) { w.policy.checkNotInto(w.volA.resolve("A"), w.volA.resolve("A")) }
        assertThrows(PolicyException::class.java) { w.policy.checkNotInto(w.volA.resolve("A"), a) }
        w.policy.checkNotInto(w.volA.resolve("A/B"), w.volA)
        // through a link that points back into the source
        val back = Files.createSymbolicLink(w.volA.resolve("back"), w.volA.resolve("A/B"))
        assertThrows(PolicyException::class.java) { w.policy.checkNotInto(w.volA.resolve("A"), back) }
    }

    @Test fun planRefusesCopyIntoOwnDescendant() {
        w.fixture()
        val e = assertThrows(PolicyException::class.java) { w.planner().copy(listOf(w.volA.resolve("src/A")), w.volA.resolve("src/A/sub")) }
        assertEquals("Can't put a folder into itself", e.message)
    }

    @Test fun volumes() {
        assertTrue(w.policy.sameVolume(w.volA.resolve("x"), w.volA.resolve("y/z")))
        assertFalse(w.policy.sameVolume(w.volA.resolve("x"), w.volB.resolve("x")))
        assertEquals("x/y", w.policy.relative(w.volA.resolve("x/y")))
    }

    @Test fun names() {
        assertNull(PathPolicy.nameProblem("Report 2026.pdf"))
        assertNull(PathPolicy.nameProblem(".hidden"))
        assertNotNull(PathPolicy.nameProblem(""))
        assertNotNull(PathPolicy.nameProblem(".."))
        assertNotNull(PathPolicy.nameProblem("a/b"))
        assertNotNull(PathPolicy.nameProblem("a:b"))
        assertNotNull(PathPolicy.nameProblem(" lead"))
        assertNotNull(PathPolicy.nameProblem("x".repeat(256)))
        assertNotNull(PathPolicy.nameProblem(LocalTrash.DIR))
        assertNotNull(PathPolicy.nameProblem(LocalFileOps.PART_MARK + "1"))
        assertNull(PathPolicy.nameProblem("é".repeat(127)))           // 254 bytes
        assertNotNull(PathPolicy.nameProblem("é".repeat(128)))        // 256 bytes
    }
}

class ConflictPolicyTest {
    private fun taken(vararg n: String): (String) -> Boolean { val s = n.map { it.lowercase() }.toSet(); return { it.lowercase() in s } }

    @Test fun freeNameKept() = assertEquals("a.txt", ConflictPolicy.keepBothName("a.txt", false, taken()))
    @Test fun secondCopy() = assertEquals("a (2).txt", ConflictPolicy.keepBothName("a.txt", false, taken("a.txt")))
    @Test fun thirdCopy() = assertEquals("a (3).txt", ConflictPolicy.keepBothName("a.txt", false, taken("a.txt", "a (2).txt")))
    @Test fun numberedGoesOn() = assertEquals("a (3).txt", ConflictPolicy.keepBothName("a (2).txt", false, taken("a.txt", "a (2).txt")))
    @Test fun caseInsensitiveFolder() = assertEquals("Photos (2)", ConflictPolicy.keepBothName("Photos", true, taken("PHOTOS")))
    @Test fun folderWithDot() = assertEquals("v1.2 (2)", ConflictPolicy.keepBothName("v1.2", true, taken("v1.2")))
    @Test fun dotFile() = assertEquals(".bashrc (2)", ConflictPolicy.keepBothName(".bashrc", false, taken(".bashrc")))
    @Test fun doubleExtension() = assertEquals("logs (2).tar.gz", ConflictPolicy.keepBothName("logs.tar.gz", false, taken("logs.tar.gz")))
    @Test fun noExtension() = assertEquals("README (2)", ConflictPolicy.keepBothName("README", false, taken("README")))
    @Test fun trailingDot() = assertEquals("x. (2)", ConflictPolicy.keepBothName("x.", false, taken("x.")))

    @Test fun longNameStaysWithin255Bytes() {
        val name = "é".repeat(125) + ".txt"            // 254 bytes
        val out = ConflictPolicy.keepBothName(name, false, taken(name))
        assertTrue(out.toByteArray().size <= 255)
        assertTrue(out.endsWith(" (2).txt"))
    }

    @Test fun replaceOnlyOneFileOverOneFile() {
        assertTrue(ConflictPolicy.canReplace(1, false, false))
        assertFalse(ConflictPolicy.canReplace(2, false, false))
        assertFalse(ConflictPolicy.canReplace(1, true, false))
        assertFalse(ConflictPolicy.canReplace(1, false, true))
    }
}

class JournalStateTest {
    @Test fun jobMoves() {
        assertTrue(JournalState.canMove(JobState.PLANNED, JobState.RUNNING))
        assertTrue(JournalState.canMove(JobState.RUNNING, JobState.INTERRUPTED))
        assertTrue(JournalState.canMove(JobState.INTERRUPTED, JobState.RUNNING))
        assertTrue(JournalState.canMove(JobState.INTERRUPTED, JobState.CLOSED))
        assertFalse(JournalState.canMove(JobState.CLOSED, JobState.RUNNING))
        assertFalse(JournalState.canMove(JobState.DONE, JobState.RUNNING))
        assertFalse(JournalState.canMove(JobState.PLANNED, JobState.DONE))
    }

    @Test fun stepMoves() {
        assertTrue(JournalState.canMove(StepStage.PENDING, StepStage.STARTED))
        assertTrue(JournalState.canMove(StepStage.STARTED, StepStage.STAGED))
        assertTrue(JournalState.canMove(StepStage.STAGED, StepStage.PUBLISHED))
        assertFalse(JournalState.canMove(StepStage.PENDING, StepStage.PUBLISHED))   // never published without staging
        assertFalse(JournalState.canMove(StepStage.PUBLISHED, StepStage.PENDING))   // a published copy is never redone
        assertFalse(JournalState.canMove(StepStage.DONE, StepStage.PENDING))
        assertFalse(JournalState.canMove(StepStage.SKIPPED, StepStage.PENDING))
    }

    @Test fun journalRefusesBadMove() {
        val j = Journal(MemoryJournalStore())
        val id = j.create(JobRecord(kind = JobKind.COPY, title = "t"), listOf(StepRecord(index = 0, kind = StepKind.COPY_FILE)))
        val s = j.steps(id)[0]
        assertThrows(IllegalStateException::class.java) { j.setStep(s, StepStage.PUBLISHED) }
        assertThrows(IllegalStateException::class.java) { j.setJob(id, JobState.DONE) }
    }

    @Test fun runningJobsBecomeInterrupted() {
        val j = Journal(MemoryJournalStore())
        val id = j.create(JobRecord(kind = JobKind.COPY, title = "t"), emptyList())
        j.setJob(id, JobState.RUNNING)
        val other = j.create(JobRecord(kind = JobKind.COPY, title = "u"), emptyList())
        assertEquals(listOf(id), j.markInterrupted().map { it.id })
        assertEquals(JobState.INTERRUPTED, j.job(id).state)
        assertTrue(j.job(id).recovered)
        assertEquals(JobState.PLANNED, j.job(other).state)
    }

    @Test fun stepsMustBeInOrder() {
        val j = Journal(MemoryJournalStore())
        assertThrows(IllegalArgumentException::class.java) { j.create(JobRecord(kind = JobKind.COPY, title = "t"), listOf(StepRecord(index = 1, kind = StepKind.MKDIR))) }
    }
}

class SizesTest {
    @Test fun format() {
        assertEquals("0 B", Sizes.format(0))
        assertEquals("999 B", Sizes.format(999))
        assertEquals("1 KB", Sizes.format(1000))
        assertEquals("1.5 KB", Sizes.format(1500))
        assertEquals("34 KB", Sizes.format(34_000))
        assertEquals("2.3 MB", Sizes.format(2_300_000))
        assertEquals("1.1 GB", Sizes.format(1_073_741_824))
        assertEquals("1 item", Sizes.items(1))
        assertEquals("3 items", Sizes.items(3))
    }
}
