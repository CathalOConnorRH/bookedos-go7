// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Hand-made archives, so a test can say exactly what the archive lies about. */
object RawZip {
    class E(
        val name: String,
        val data: ByteArray = ByteArray(0),
        val deflate: Boolean = false,
        val declaredSize: Long? = null,
        val crc: Long? = null,
        val madeBy: Int = 20,
        val ext: Long = 0,
        val flags: Int = 0x800,
    )

    fun write(p: Path, entries: List<E>) {
        val out = ByteArrayOutputStream(); val central = ByteArrayOutputStream()
        fun le(n: Int, v: Long) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).apply { if (n == 2) putShort(v.toShort()) else putInt(v.toInt()) }.array()
        for (e in entries) {
            val name = e.name.toByteArray()
            val body = if (e.deflate) Deflater(9, true).run { setInput(e.data); finish(); val b = ByteArray(e.data.size + 1024); val n = deflate(b); end(); b.copyOf(n) } else e.data
            val crc = e.crc ?: CRC32().apply { update(e.data) }.value
            val usize = e.declaredSize ?: e.data.size.toLong()
            val offset = out.size().toLong()
            val method = if (e.deflate) 8L else 0L
            out.write(le(4, 0x04034b50)); out.write(le(2, 20)); out.write(le(2, e.flags.toLong())); out.write(le(2, method))
            out.write(le(2, 0)); out.write(le(2, 0x21)); out.write(le(4, crc)); out.write(le(4, body.size.toLong())); out.write(le(4, usize))
            out.write(le(2, name.size.toLong())); out.write(le(2, 0)); out.write(name); out.write(body)
            central.write(le(4, 0x02014b50)); central.write(le(2, e.madeBy.toLong())); central.write(le(2, 20)); central.write(le(2, e.flags.toLong()))
            central.write(le(2, method)); central.write(le(2, 0)); central.write(le(2, 0x21)); central.write(le(4, crc))
            central.write(le(4, body.size.toLong())); central.write(le(4, usize)); central.write(le(2, name.size.toLong()))
            central.write(le(2, 0)); central.write(le(2, 0)); central.write(le(2, 0)); central.write(le(2, 0)); central.write(le(4, e.ext))
            central.write(le(4, offset)); central.write(name)
        }
        val cdOffset = out.size().toLong(); val cd = central.toByteArray()
        out.write(cd)
        out.write(le(4, 0x06054b50)); out.write(le(2, 0)); out.write(le(2, 0)); out.write(le(2, entries.size.toLong())); out.write(le(2, entries.size.toLong()))
        out.write(le(4, cd.size.toLong())); out.write(le(4, cdOffset)); out.write(le(2, 0))
        Files.write(p, out.toByteArray())
    }
}

class ZipTest {
    private val w = World()
    @After fun done() = w.close()

    private fun zip(vararg e: RawZip.E): Path = w.volA.resolve("t.zip").also { RawZip.write(it, e.toList()) }
    private fun rejected(p: Path, limits: ArchiveLimits = ArchiveLimits()): String =
        assertThrows(ZipRejectedException::class.java) { SafeZipReader(p, limits).use { it.verifyAll() } }.message!!

    @Test fun roundTripKeepsEveryByte() {
        val src = w.fixture()
        val z = w.volA.resolve("a.zip")
        ZipCompressor().write(listOf(src.resolve("A"), src.resolve("single.txt")), z)
        SafeZipReader(z).use { r ->
            assertEquals(listOf("A/", "A/a.txt", "A/big.bin", "A/sub/", "A/sub/c.txt", "A/sub/empty/", "single.txt"), r.entries.map { it.name })
            assertEquals(600_000L + 5 + 8 + 11, r.totalBytes)
        }
        val ops = w.ops()
        val dest = Files.createDirectories(w.volA.resolve("out"))
        assertEquals(JobState.DONE, ops.run(ops.start(w.planner().extract(z, dest))).state)
        assertEquals(w.snapshot(src.resolve("A")), w.snapshot(dest.resolve("a/A")))
        assertEquals("single file", Files.readString(dest.resolve("a/single.txt")))
    }

    @Test fun extractNameClashKeepsBoth() {
        val src = w.fixture()
        val z = w.volA.resolve("a.zip")
        ZipCompressor().write(listOf(src.resolve("single.txt")), z)
        Files.createDirectories(w.volA.resolve("a"))
        val ops = w.ops()
        ops.run(ops.start(w.planner().extract(z, w.volA)))
        assertTrue(Files.exists(w.volA.resolve("a (2)/single.txt")))
    }

    @Test fun traversalRefused() {
        for (bad in listOf("../evil.txt", "a/../../evil.txt", "/abs.txt", "C:/x.txt", "a\\b.txt", "./a.txt", "a//b.txt", "a/./b.txt", "..")) {
            assertEquals(bad, "Unsafe name in zip", rejected(zip(RawZip.E(bad, "x".toByteArray()))))
        }
        assertFalse(Files.exists(w.base.resolve("evil.txt")))
    }

    @Test fun linksRefused() {
        val link = RawZip.E("l", "/etc/passwd".toByteArray(), madeBy = (3 shl 8) or 20, ext = 0xA1FFL shl 16)
        assertEquals("Zip has links", rejected(zip(link)))
        // the same mode bits from a non-Unix maker mean nothing
        SafeZipReader(zip(RawZip.E("l", "x".toByteArray(), madeBy = 20, ext = 0xA1FFL shl 16))).use { it.verifyAll() }
    }

    @Test fun encryptedRefused() = assertEquals("Encrypted zip not supported", rejected(zip(RawZip.E("a", "x".toByteArray(), flags = 0x801))))

    @Test fun duplicatesRefused() = assertEquals("Zip has the same name twice", rejected(zip(RawZip.E("a.txt"), RawZip.E("A.TXT"))))

    @Test fun fileAndFolderOfOneName() = assertEquals("Zip has a file and folder of one name", rejected(zip(RawZip.E("a", "x".toByteArray()), RawZip.E("a/b", "y".toByteArray()))))

    @Test fun tooManyEntries() {
        val z = w.volA.resolve("many.zip")
        ZipOutputStream(Files.newOutputStream(z)).use { o -> for (i in 0..10_000) { o.putNextEntry(ZipEntry("f$i")); o.closeEntry() } }
        assertEquals("Too many files in zip", rejected(z))
        SafeZipReader(z, ArchiveLimits(maxEntries = 10_001)).use { assertEquals(10_001, it.entries.size) }
    }

    @Test fun declaredTooLargeRefusedBeforeReading() {
        assertEquals("Zip too large when unpacked", rejected(zip(RawZip.E("big", "x".toByteArray(), declaredSize = 2L shl 30))))
    }

    @Test fun honestBombRefusedByLimit() {
        val z = zip(RawZip.E("zeros", ByteArray(5_000_000), deflate = true))
        assertTrue(Files.size(z) < 20_000)
        assertEquals("Zip too large when unpacked", rejected(z, ArchiveLimits(maxTotalBytes = 1_000_000)))
    }

    @Test fun lyingBombStopsWhereTheLieShows() {
        val zeros = ByteArray(5_000_000)
        val z = zip(RawZip.E("zeros", zeros, deflate = true, declaredSize = 1000, crc = CRC32().apply { update(zeros, 0, 1000) }.value))
        assertEquals("Zip entry larger than it says", rejected(z))
        // and through the engine: nothing is left behind
        val ops = w.ops()
        val r = ops.run(ops.start(w.planner().extract(z, w.volA)))
        assertEquals(JobState.FAILED, r.state)
        assertEquals("Zip entry larger than it says", r.message)
        assertFalse(Files.exists(w.volA.resolve("t")))
        assertTrue(w.parts().isEmpty())
    }

    @Test fun crcMismatchRefused() = assertEquals("Damaged zip", rejected(zip(RawZip.E("a", "hello".toByteArray(), crc = 1234))))

    @Test fun truncatedAndNotZip() {
        val src = w.fixture()
        val z = w.volA.resolve("a.zip")
        ZipCompressor().write(listOf(src.resolve("A")), z)
        val bytes = Files.readAllBytes(z)
        Files.write(z, bytes.copyOf(bytes.size - 10))
        rejected(z)
        Files.write(z, ByteArray(100) { it.toByte() })
        assertEquals("Not a zip", rejected(z))
        Files.write(z, ByteArray(3))
        assertEquals("Not a zip", rejected(z))
    }

    @Test fun lowSpaceAtPlanAndWhileExtracting() {
        val z = zip(RawZip.E("zeros", ByteArray(10_000_000), deflate = true))
        w.free = LocalFileOps.RESERVE + 1000
        assertThrows(NoSpaceException::class.java) { w.planner().extract(z, w.volA) }
        // enough at the start, gone half way
        w.free = 1L shl 30
        val plan = w.planner().extract(z, w.volA)
        var calls = 0
        val ops = LocalFileOps(w.policy, Journal(w.store), FaultHook.NONE, SpaceProbe { if (calls++ < 1) 1L shl 30 else 0 })
        val r = ops.run(ops.start(plan))
        assertEquals(JobState.FAILED, r.state)
        assertEquals("Not enough space", r.message)
        assertTrue(w.parts().isEmpty())
    }

    @Test fun treeListsImpliedFolders() {
        val z = zip(RawZip.E("a/b/c.txt", "c".toByteArray()), RawZip.E("a/d.txt", "d".toByteArray()), RawZip.E("top.txt", "t".toByteArray()))
        SafeZipReader(z).use { r ->
            val t = ZipTree(r.entries)
            assertEquals(listOf("a" to true, "top.txt" to false), t.list("").map { it.name to it.isDir })
            assertEquals(listOf("b", "d.txt"), t.list("a").map { it.name })
            assertEquals("c", String(r.open(t.list("a/b").single().item!!).readBytes()))
        }
    }

    @Test fun compressLeavesLinksOut() {
        val src = w.fixture()
        Files.createSymbolicLink(src.resolve("A/out"), w.outside)
        val z = w.volA.resolve("a.zip")
        ZipCompressor().write(listOf(src.resolve("A")), z)
        SafeZipReader(z).use { r -> assertFalse(r.entries.any { it.name.contains("out") }) }
    }
}

class CapabilityTest {
    private val full = ProviderCaps(write = true, createFolder = true, rename = true, delete = true, reread = true)

    @Test fun localOffersTrashNotPermanentDelete() {
        val a = ActionPolicy.local()
        assertTrue(Action.TRASH in a && Action.MOVE in a && Action.REPLACE in a)
        assertFalse(Action.DELETE_PERMANENT in a)
        assertEquals(setOf(Action.PROPERTIES, Action.DELETE_PERMANENT), ActionPolicy.local(inTrash = true))
    }

    @Test fun safNeverOffersTrashOrReplaceWithoutRecoverableDelete() {
        val a = ActionPolicy.saf(full)
        assertFalse(Action.TRASH in a); assertFalse(Action.REPLACE in a)
        assertTrue(Action.DELETE_PERMANENT in a); assertTrue(Action.MOVE in a); assertTrue(Action.COPY in a)
    }

    @Test fun providerWithoutRename() {
        val a = ActionPolicy.saf(full.copy(rename = false))
        assertFalse(Action.RENAME in a); assertFalse(Action.REPLACE in a); assertTrue(Action.COPY in a)
    }

    @Test fun providerWithoutReread() {
        val a = ActionPolicy.saf(full.copy(reread = false))
        assertFalse(Action.MOVE in a); assertTrue(Action.COPY in a)
        assertTrue(Action.MOVE in ActionPolicy.saf(full.copy(reread = false, nativeMove = true)))
    }

    @Test fun providerWithoutDelete() {
        val a = ActionPolicy.saf(full.copy(delete = false))
        assertFalse(Action.MOVE in a); assertFalse(Action.DELETE_PERMANENT in a); assertFalse(Action.TRASH in a)
        assertTrue(Action.COPY in a)
    }

    @Test fun providerWithRecoverableDelete() {
        val a = ActionPolicy.saf(full.copy(recoverableDelete = true))
        assertTrue(Action.TRASH in a); assertTrue(Action.REPLACE in a); assertFalse(Action.DELETE_PERMANENT in a)
    }
}
