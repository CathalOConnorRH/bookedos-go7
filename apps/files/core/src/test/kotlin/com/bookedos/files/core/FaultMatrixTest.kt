// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/**
 * Every job type, stopped at every fault point a clean run passes (before and after each stage), two ways: the
 * process dying there (then restarted: Resume, Keep partial copy, Remove partial copy, each in a fresh world), and an
 * I/O error there (handled in the run, then Resume). After each: no file lost (every original's bytes still exist
 * somewhere, Trash included), no temporary fragment left, and Resume ends exactly where a clean run does.
 */
class FaultMatrixTest {

    private class Scenario(
        val name: String,
        val setup: (World) -> Unit,
        val plan: (World) -> Plan,
        /** false where losing the bytes is the point (Delete forever) */
        val keepsData: Boolean = true,
        /** extra checks after Remove partial copy, given the snapshot taken before the job */
        val afterRemove: (World, Outcome) -> Unit = { _, _ -> },
    )

    data class Outcome(val a: Map<String, String>, val b: Map<String, String>, val trash: List<String>)

    private fun outcome(w: World): Outcome = Outcome(norm(w, w.snapshot(w.volA), w.volA), norm(w, w.snapshot(w.volB), w.volB), w.trashHashes())

    /** A zip's bytes carry file times; compare its entries and CRCs instead. */
    private fun norm(w: World, m: Map<String, String>, root: Path): Map<String, String> = m.mapValues { (k, v) ->
        if (k.endsWith(".zip")) SafeZipReader(root.resolve(k)).use { r -> "zip:" + r.entries.joinToString { "${it.name}:${it.crc}" } } else v
    }

    private fun originals(w: World, includeTrash: Boolean): Set<String> =
        if (includeTrash) w.allHashes() else (w.snapshot(w.volA).values + w.snapshot(w.volB).values).filter { it != "/" }.toSet()

    private val scenarios = listOf(
        Scenario("copy tree", { w -> w.fixture(); Files.createDirectories(w.volA.resolve("dest")) },
            { w -> w.planner().copy(listOf(w.volA.resolve("src/A"), w.volA.resolve("src/single.txt")), w.volA.resolve("dest")) },
            afterRemove = { w, before -> assertEquals(before.a, outcome(w).a) }),
        Scenario("move across volumes", { w -> w.fixture(); Files.createDirectories(w.volB.resolve("dest")) },
            { w -> w.planner().copy(listOf(w.volA.resolve("src/A"), w.volA.resolve("src/single.txt")), w.volB.resolve("dest"), move = true) },
            afterRemove = { w, _ ->
                // a copy is only removed where its original is still there; never both gone, never both kept
                val dest = w.volB.resolve("dest")
                Files.walk(dest).use { s -> s.filter { Files.isRegularFile(it) }.toList() }.forEach { f ->
                    assertFalse("both kept: $f", Files.exists(w.volA.resolve("src").resolve(dest.relativize(f).toString())))
                }
            }),
        Scenario("move on one volume", { w -> w.fixture(); Files.createDirectories(w.volA.resolve("dest")) },
            { w -> w.planner().copy(listOf(w.volA.resolve("src/A"), w.volA.resolve("src/single.txt")), w.volA.resolve("dest"), move = true) },
            afterRemove = { w, before -> assertEquals(before.a, outcome(w).a) }),
        Scenario("replace", { w -> w.fixture(); w.write(w.volA.resolve("dest/single.txt"), "old contents") },
            { w -> w.planner().copy(listOf(w.volA.resolve("src/single.txt")), w.volA.resolve("dest"), Clash.REPLACE) },
            afterRemove = { w, _ -> assertEquals("old contents", Files.readString(w.volA.resolve("dest/single.txt"))) }),
        Scenario("trash", { w -> w.fixture() },
            { w -> w.planner().trash(listOf(w.volA.resolve("src/A"), w.volA.resolve("src/single.txt"))) }),
        Scenario("restore", { w -> w.fixture(); val t = LocalTrash(w.volA); t.put(w.volA.resolve("src/A"), "Trash"); t.put(w.volA.resolve("src/single.txt"), "Trash") },
            { w -> w.planner().restore(w.volA, LocalTrash(w.volA).list().map { it.id }) }),
        Scenario("delete forever", { w -> w.fixture(); val t = LocalTrash(w.volA); t.put(w.volA.resolve("src/A"), "Trash") },
            { w -> w.planner().deleteForever(w.volA, LocalTrash(w.volA).list().map { it.id }) }, keepsData = false),
        Scenario("extract", { w ->
            w.fixture(); Files.createDirectories(w.volA.resolve("dest"))
            ZipCompressor().write(listOf(w.volA.resolve("src/A")), w.volA.resolve("z.zip"))
        }, { w -> w.planner().extract(w.volA.resolve("z.zip"), w.volA.resolve("dest")) },
            afterRemove = { w, before -> assertEquals(before.a, outcome(w).a) }),
        Scenario("compress", { w -> w.fixture(); Files.createDirectories(w.volB.resolve("dest")) },
            { w -> w.planner().compress(listOf(w.volA.resolve("src/A"), w.volA.resolve("src/single.txt")), w.volB.resolve("dest"), "pack") },
            afterRemove = { w, before -> assertEquals(before.b, outcome(w).b) }),
    )

    private class Clean(val points: Int, val outcome: Outcome)

    private fun clean(s: Scenario): Clean = World().use { w ->
        s.setup(w)
        val rec = Recorder()
        val ops = w.ops(rec)
        val r = ops.run(ops.start(s.plan(w)))
        assertEquals("${s.name}: clean run", JobState.DONE, r.state)
        assertTrue(w.parts().isEmpty())
        println("fault points: ${s.name} ${rec.points.size}")
        Clean(rec.points.size, outcome(w))
    }

    private fun crashed(s: Scenario, k: Int, w: World, afterSetup: () -> Unit = {}): Long {
        s.setup(w)
        afterSetup()
        val ops = w.ops(FaultAt(k) { Crash() })
        val id = ops.start(s.plan(w))
        try { ops.run(id); fail("${s.name} k=$k: no crash") } catch (_: Crash) {}
        // the restart: a new engine over the same journal
        ops.journal.markInterrupted()
        return id
    }

    private fun checkSafe(s: Scenario, w: World, originals: Set<String>, label: String) {
        assertEquals("$label: fragments left ${w.parts()}", emptyList<Path>(), w.parts())
        if (s.keepsData) {
            val now = w.allHashes()
            val lost = originals - now
            assertTrue("$label: lost ${lost.size} file(s)", lost.isEmpty())
        }
    }

    @Test fun crashAtEveryPointThenResume() {
        for (s in scenarios) {
            val c = clean(s)
            assertTrue("${s.name}: has fault points", c.points >= 2)
            for (k in 0 until c.points) World().use { w ->
                val label = "${s.name} crash@$k resume"
                val id = crashed(s, k, w)
                val r = w.recovery().resume(id)
                assertEquals(label, JobState.DONE, r.state)
                assertEquals(label, c.outcome, outcome(w))
                assertTrue(label, w.parts().isEmpty())
            }
        }
    }

    @Test fun crashAtEveryPointThenKeepPartial() {
        for (s in scenarios) {
            val c = clean(s)
            for (k in 0 until c.points) World().use { w ->
                val label = "${s.name} crash@$k keep"
                var originals = emptySet<String>()
                val id = crashed(s, k, w) { originals = originals(w, s.keepsData) }
                val rep = w.recovery().inspect(id)
                assertEquals(label, JobState.INTERRUPTED, rep.job.state)
                if (rep.canKeep) {
                    val r = w.recovery().keepPartial(id)
                    assertEquals(label, JobState.CLOSED, r.state)
                } else w.recovery().removePartial(id)
                checkSafe(s, w, originals, label)
            }
        }
    }

    @Test fun crashAtEveryPointThenRemovePartial() {
        for (s in scenarios) {
            val c = clean(s)
            for (k in 0 until c.points) World().use { w ->
                val label = "${s.name} crash@$k remove"
                var originals = emptySet<String>(); var before = Outcome(emptyMap(), emptyMap(), emptyList())
                val id = crashed(s, k, w) { originals = originals(w, s.keepsData); before = outcome(w) }
                val rep = w.recovery().inspect(id)
                if (!rep.canRemove) return@use
                val r = w.recovery().removePartial(id)
                assertEquals(label, JobState.CLOSED, r.state)
                checkSafe(s, w, originals, label)
                s.afterRemove(w, before)
            }
        }
    }

    @Test fun ioErrorAtEveryPointThenResume() {
        for (s in scenarios) {
            val c = clean(s)
            for (k in 0 until c.points) World().use { w ->
                val label = "${s.name} io@$k"
                s.setup(w)
                val originals = originals(w, s.keepsData)
                val ops = w.ops(FaultAt(k) { IOException("injected") })
                val id = ops.start(s.plan(w))
                val r = ops.run(id)
                assertNotEquals(label, JobState.RUNNING, r.state)
                checkSafe(s, w, originals, label)
                val end = if (r.state == JobState.DONE) r else w.recovery().resume(id)
                assertEquals(label, JobState.DONE, end.state)
                assertEquals(label, c.outcome, outcome(w))
            }
        }
    }

    // ------------------------------------------------------------------ R1: crash after publication, before source deletion

    private fun movedUntilPublished(w: World, at: Stage = Stage.PUBLISH, point: Point = Point.AFTER): Long {
        w.fixture()
        val dest = Files.createDirectories(w.volB.resolve("dest"))
        val ops = w.ops(FaultHook { pt, st, _ -> if (pt == point && st == at) throw Crash() })
        val id = ops.start(w.planner().copy(listOf(w.volA.resolve("src/single.txt")), dest, move = true))
        try { ops.run(id); fail() } catch (_: Crash) {}
        ops.journal.markInterrupted()
        return id
    }

    @Test fun resumeAfterPublishDeletesSourceOnlyAfterRehash() {
        World().use { w ->
            val id = movedUntilPublished(w)
            val r = w.recovery().resume(id)
            assertEquals(JobState.DONE, r.state)
            assertFalse(Files.exists(w.volA.resolve("src/single.txt")))
            assertEquals("single file", Files.readString(w.volB.resolve("dest/single.txt")))
        }
    }

    @Test fun copyAlteredBeforeTheJournalHeardOfItIsCopiedAgain() {
        World().use { w ->
            // the rename happened, the journal never heard; the file under the name no longer matches, so it is not ours
            val id = movedUntilPublished(w)
            val copy = w.volB.resolve("dest/single.txt")
            val t = Files.getLastModifiedTime(copy)
            Files.writeString(copy, "SINGLE FILE")
            Files.setLastModifiedTime(copy, t)
            val r = w.recovery().resume(id)
            assertEquals(JobState.DONE, r.state)
            assertEquals("SINGLE FILE", Files.readString(copy))
            assertEquals("single file", Files.readString(w.volB.resolve("dest/single (2).txt")))
            assertFalse(Files.exists(w.volA.resolve("src/single.txt")))
        }
    }

    @Test fun resumeKeepsSourceWhenCopyWasAlteredUnseen() {
        World().use { w ->
            val id = movedUntilPublished(w, Stage.DELETE_SOURCE, Point.BEFORE)
            // same size, same time, different bytes: only a full re-read can tell
            val copy = w.volB.resolve("dest/single.txt")
            val t = Files.getLastModifiedTime(copy)
            Files.writeString(copy, "SINGLE FILE")
            Files.setLastModifiedTime(copy, t)
            val r = w.recovery().resume(id)
            assertEquals(JobState.PARTIAL, r.state)
            assertEquals("single file", Files.readString(w.volA.resolve("src/single.txt")))
        }
    }

    @Test fun resumeKeepsSourceWhenOriginalWasAlteredUnseen() {
        World().use { w ->
            val id = movedUntilPublished(w, Stage.DELETE_SOURCE, Point.BEFORE)
            val src = w.volA.resolve("src/single.txt")
            val t = Files.getLastModifiedTime(src)
            Files.writeString(src, "SINGLE FILE")
            Files.setLastModifiedTime(src, t)
            val r = w.recovery().resume(id)
            assertEquals(JobState.PARTIAL, r.state)
            assertEquals("SINGLE FILE", Files.readString(src))
        }
    }

    @Test fun removeAfterPublishKeepsTheOnlyCopy() {
        World().use { w ->
            w.fixture()
            val dest = Files.createDirectories(w.volB.resolve("dest"))
            // crash after the first source file is deleted
            val ops = w.ops(FaultHook { pt, st, _ -> if (pt == Point.AFTER && st == Stage.DELETE_SOURCE) throw Crash() })
            val id = ops.start(w.planner().copy(listOf(w.volA.resolve("src/A")), dest, move = true))
            try { ops.run(id); fail() } catch (_: Crash) {}
            ops.journal.markInterrupted()
            val r = w.recovery().removePartial(id)
            assertEquals("Removed partial copy; 1 kept", r.message)
            assertEquals("hello", Files.readString(dest.resolve("A/a.txt")))          // its original was gone
            assertFalse(Files.exists(dest.resolve("A/big.bin")))                       // its original is still there
            assertTrue(Files.exists(w.volA.resolve("src/A/big.bin")))
        }
    }

    @Test fun stagedCopyWithWrongBytesIsNotPublished() {
        World().use { w ->
            w.fixture()
            val ops = w.ops(FaultHook { pt, st, _ -> if (pt == Point.BEFORE && st == Stage.PUBLISH) throw Crash() })
            val id = ops.start(w.planner().copy(listOf(w.volA.resolve("src/single.txt")), w.volB))
            try { ops.run(id); fail() } catch (_: Crash) {}
            ops.journal.markInterrupted()
            // the staged file is damaged while the process is down
            val temp = w.parts().single()
            Files.writeString(temp, "damaged")
            Files.setLastModifiedTime(temp, FileTime.fromMillis(0))
            val r = w.recovery().resume(id)
            assertEquals(JobState.DONE, r.state)
            assertEquals("single file", Files.readString(w.volB.resolve("single.txt")))
            assertTrue(w.parts().isEmpty())
            assertFalse(Files.exists(w.volB.resolve("single (2).txt"), LinkOption.NOFOLLOW_LINKS))
        }
    }
}
