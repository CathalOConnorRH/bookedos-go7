// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** The pins, microG's signed list as published on 2026-11-12 (test resources), F-Droid's answer and the journal. */
class CoreTest {
    private fun res(name: String) = File(javaClass.classLoader.getResource(name)!!.toURI())

    private inline fun <reified T : Throwable> refuses(block: () -> Unit): T {
        try { block() } catch (e: Throwable) { if (e is T) return e; throw e }
        fail("expected ${T::class.simpleName}"); throw IllegalStateException()
    }

    @Test fun microgEntryIsSignedByTheRepositoryKey() {
        val e = MicrogIndex.entry(res("entry.jar"))
        assertEquals(1794490658000, e.timestamp)
        assertEquals("/index-v2.json", e.indexName)
        assertEquals(105378, e.indexSize)
    }

    @Test fun anotherKeyIsRefused() {
        refuses<SourceException> { MicrogIndex.entry(res("entry.jar"), key = Catalog.FDROID_CLIENT_KEY) }
    }

    @Test fun anOlderListThanOneSeenIsRefused() {
        refuses<SourceException> { MicrogIndex.entry(res("entry.jar"), notBefore = 1794490658001) }
    }

    @Test fun aChangedEntryLosesItsSignature() {
        // the same jar with entry.json edited (a different index hash): the jar's signature no longer covers it
        val tmp = Files.createTempFile("entry", ".jar").toFile()
        ZipFile(res("entry.jar")).use { z ->
            ZipOutputStream(tmp.outputStream()).use { out ->
                for (e in z.entries()) {
                    out.putNextEntry(ZipEntry(e.name))
                    val b = z.getInputStream(e).readBytes()
                    out.write(if (e.name == "entry.json") String(b).replace("a68f3de6", "00000000").toByteArray() else b)
                    out.closeEntry()
                }
            }
        }
        refuses<SecurityException> { MicrogIndex.entry(tmp) }
    }

    @Test fun releasesComeFromTheCheckedIndex() {
        val e = MicrogIndex.entry(res("entry.jar"))
        val rs = MicrogIndex.releases(e, res("index-v2.json").readBytes(), Catalog.of(Group.MICROG), sdk = 37)
        assertEquals(listOf("com.google.android.gms", "com.android.vending"), rs.map { it.pkg.id })
        val gms = rs[0]
        assertEquals(252432036, gms.versionCode)
        assertEquals("0.3.18.252432", gms.versionName)
        assertEquals("https://repo.microg.org/fdroid/repo/com.google.android.gms-252432036.apk", gms.url)
        assertEquals("1094fa60ace2367ac52bd08d1bd4f33fa8144ba930e355121b28234b8ebbf382", gms.sha256)
        assertEquals(108520063, gms.size)
        assertEquals(84022636, rs[1].versionCode)
    }

    @Test fun anIndexThatDoesNotMatchTheEntryIsRefused() {
        val e = MicrogIndex.entry(res("entry.jar"))
        val bytes = res("index-v2.json").readBytes().also { it[100] = (it[100] + 1).toByte() }
        refuses<SourceException> { MicrogIndex.releases(e, bytes, Catalog.of(Group.MICROG), 37) }
    }

    @Test fun nothingBelowTheFloor() {
        val e = MicrogIndex.entry(res("entry.jar"))
        refuses<SourceException> {
            MicrogIndex.releases(e, res("index-v2.json").readBytes(), listOf(Catalog.GMS), 37, floors = mapOf(Catalog.GMS.id to 252432037))
        }
    }

    @Test fun fdroidAnswer() {
        val json = """{"packageName":"com.aurora.store","suggestedVersionCode":76,"packages":[{"versionName":"4.8.4","versionCode":76},{"versionName":"4.8.3","versionCode":75}]}"""
        val r = FdroidApi.release(json, Catalog.AURORA)
        assertEquals("4.8.4", r.versionName)
        assertEquals("https://f-droid.org/repo/com.aurora.store_76.apk", r.url)
        assertNull(r.sha256)
        refuses<SourceException> { FdroidApi.release(json, Catalog.FDROID) }
        refuses<SourceException> { FdroidApi.release(json.replace(":76,", ":70,"), Catalog.AURORA) }
        refuses<SourceException> { FdroidApi.release(json, Catalog.AURORA, floors = mapOf(Catalog.AURORA.id to 77)) }
    }

    @Test fun journalRoundTripAndFloors() {
        val r = Release(Catalog.AURORA, 76, "4.8.4", "u", null, 0)
        val j = Journal().begin(listOf("com.aurora.store")).introducing("com.aurora.store").installed(r, 5).copy(microgStamp = 9)
        val back = Journal.parse(j.toJson())
        assertEquals(j, back)
        assertTrue(back.owns(Group.AURORA))
        assertEquals(76L, back.floors["com.aurora.store"])
        assertEquals(76L, back.seen(r.copy(versionCode = 70)).floors["com.aurora.store"])
        assertEquals(emptyMap<String, Journal.Owned>(), back.removed(listOf("com.aurora.store")).owned)
        assertEquals(Journal(owned = back.owned, floors = back.floors, microgStamp = 9), back.finished())
    }

    /** Build review 1 and re-review 1: only a package absent just before our own install becomes ours. */
    @Test fun anUpdatedPackageIsNotClaimed() {
        val gms = Release(Catalog.GMS, 252432036, "0.3.18", "u", "x", 1)
        val vending = Release(Catalog.VENDING, 84022636, "0.3.18", "u", "x", 1)
        // Services was on the device (older) just before its install, Companion was not
        val j = Journal().begin(listOf(gms.pkg.id, vending.pkg.id)).installed(gms, 1).introducing(vending.pkg.id).installed(vending, 2)
        assertEquals(setOf(vending.pkg.id), j.owned.keys)
        assertEquals(252432036L, j.floors[gms.pkg.id])
        // and something already ours stays ours across an update
        assertEquals(setOf(vending.pkg.id), j.finished().begin(listOf(vending.pkg.id)).installed(vending.copy(versionCode = 84022637), 3).owned.keys)
    }

    /** Build review 2 and re-review 1: after a crash, claimed only with Android's word that we installed it. */
    @Test fun aCrashBeforeRecordingIsReconciledOnlyWithEvidence() {
        val j = Journal().begin(listOf(Catalog.GMS.id, Catalog.VENDING.id, Catalog.AURORA.id)).introducing(Catalog.GMS.id)
            .introducing(Catalog.VENDING.id).introducing(Catalog.AURORA.id)
        val device = mapOf(Catalog.GMS.id to OnDevice(252432036, "0.3.18", true), Catalog.VENDING.id to OnDevice(1, "x", false),
            Catalog.AURORA.id to OnDevice(76, "4.8.4", true))
        // Services: installed by us; Companion: another key; Aurora: installed some other way after the run stopped
        val r = j.reconcile(device, 7) { it == Catalog.GMS.id }
        assertEquals(setOf(Catalog.GMS.id), r.owned.keys)
        // a continued run keeps what was noted before
        assertEquals(j.fresh, r.begin(listOf(Catalog.VENDING.id)).fresh)
        // a new run starts with nothing noted
        assertEquals(emptySet<String>(), r.finished().begin(listOf(Catalog.VENDING.id)).fresh)
    }

    /** Build review 4 and re-review 2: a damaged journal never replaces the good copy, at any step. */
    @Test fun journalSurvivesADamagedFile() {
        val dir = Files.createTempDirectory("j").toFile()
        val f = File(dir, "journal.json"); val bak = File(dir, "journal.json.bak")
        val a = Journal(floors = mapOf("x" to 1)); val b = Journal(floors = mapOf("x" to 2)); val c = Journal(floors = mapOf("x" to 3))
        Journal.write(f, a); Journal.write(f, b)
        assertEquals(b, Journal.read(f))
        f.writeText("{not json")
        assertEquals("falls back to the copy before", a, Journal.read(f))
        Journal.write(f, c)
        assertEquals(c, Journal.read(f))
        assertEquals("the damaged file did not replace the good copy", a, Journal.parse(bak.readText()))
        f.delete()
        assertEquals("a write cut between its renames still reads", a, Journal.read(f))
        assertEquals(Journal(), Journal.read(File(dir, "none.json")))
    }

    @Test fun groupState() {
        val ok = OnDevice(1, "1", true)
        assertEquals(GroupState.NONE, Status.of(Group.MICROG, emptyMap()))
        assertEquals(GroupState.PARTLY, Status.of(Group.MICROG, mapOf(Catalog.GMS.id to ok)))
        assertEquals(GroupState.READY, Status.of(Group.MICROG, Catalog.of(Group.MICROG).associate { it.id to ok }))
        assertEquals(GroupState.OTHER_KEY, Status.of(Group.MICROG, mapOf(Catalog.GMS.id to ok.copy(rightKey = false))))
        assertEquals("108.5 MB", Status.size(108520063))
        assertEquals("22 KB", Status.size(21872))
    }
}
