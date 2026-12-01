// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * The logical-partition table code against the real table of the Go 7: super-head.bin is the first 405,504 bytes of
 * downloads/gsi/a17-booxos-20261007-api35o/super-gsi.img (reserved block, both geometry copies, all six slot copies).
 * Edits are cross-checked with Android's own lpdump when docker is there.
 */
class LpTableTest {
    companion object {
        const val SUPER_SIZE = 6442450944L
        const val GROUP = "qti_dynamic_partitions"
        const val GROUP_CAP = 6438256640L
        const val MIB = 1048576L

        fun head(): ByteArray = LpTableTest::class.java.getResourceAsStream("/super-head.bin")!!.use { it.readBytes() }

        /** A stand-in for the super partition: the real leading bytes in a sparse file of the device's size. */
        fun superImage(file: File): File {
            file.parentFile.mkdirs()
            RandomAccessFile(file, "rw").use { f -> f.setLength(0); f.setLength(SUPER_SIZE); f.seek(0); f.write(head()) }
            return file
        }
    }

    private val work = T.tempDir("lp")
    private fun image(name: String) = superImage(File(work, name))

    @Test
    fun readsTheRealTable() {
        RandomAccessFile(image("read.img"), "r").use { dev ->
            val g = LpIo.readGeometry(dev)
            assertEquals(LpGeometry(65536, 3, 4096), g)
            assertEquals(12288L, g.primaryOffset(0)); assertEquals(208896L, g.backupOffset(0))
            val t = LpIo.readSlot(dev, g, 0)
            assertEquals(10, t.major); assertEquals(2, t.minor); assertEquals(1, t.headerFlags)       // virtual A/B flag
            // lpdump's reading of the same image: name, sectors, first sector
            val want = listOf(
                Triple("system_a", 9011200L, 2048L), Triple("system_ext_a", 944464L, 9013248L), Triple("product_a", 1269320L, 9959424L),
                Triple("vendor_a", 1161208L, 11229184L), Triple("odm_a", 2064L, 12390400L),
            )
            assertEquals(want, t.partitions.map { Triple(it.name, it.sectors, it.extents.single().start) })
            assertEquals(listOf(1, 1, 1, 1, 1), t.partitions.map { it.attributes })
            assertEquals(listOf(LpGroup("default", 0, 0), LpGroup(GROUP, 0, GROUP_CAP)), t.groups)
            val d = t.blockDevices.single()
            assertEquals("super", d.partitionName); assertEquals(SUPER_SIZE, d.size); assertEquals(2048L, d.firstLogicalSector)
            assertEquals(1048576, d.alignment); assertEquals(0, d.alignmentOffset)
            assertEquals(4613734400L, t.partition("system_a")!!.bytes)
            assertEquals(6342787072L, t.groupBytes(1))
            // every slot, primary and backup, holds the same table
            for (slot in 0..2) for (backup in listOf(false, true)) assertEquals(t, LpTable.parse(LpIo.readSlotRaw(dev, g, slot, backup)))
        }
    }

    @Test
    fun writesBackTheSameBytes() {
        RandomAccessFile(image("same.img"), "r").use { dev ->
            val g = LpIo.readGeometry(dev)
            val raw = LpIo.readSlotRaw(dev, g, 0)
            val bytes = LpIo.readSlot(dev, g, 0).toBytes()
            assertEquals(796, bytes.size)                                   // lpdump: "Metadata size: 796 bytes"
            assertArrayEquals(raw.copyOf(bytes.size), bytes)
            assertArrayEquals(ByteArray(raw.size - bytes.size), raw.copyOfRange(bytes.size, raw.size))
        }
    }

    @Test
    fun findsTheFreeSpaceAndCreatesInIt() {
        RandomAccessFile(image("free.img"), "r").use { dev ->
            val g = LpIo.readGeometry(dev)
            val t = LpIo.readSlot(dev, g, 0)
            // the gaps between today's partitions are smaller than the 1 MiB alignment: one run, at the end
            assertEquals(listOf(LpRegion(12394496, 12582912)), t.freeRegions())
            val made = t.create("system_x", 64 * MIB, GROUP, LpTable.ATTR_READONLY, g.logicalBlockSize)
            val p = made.partition("system_x")!!
            assertEquals(listOf(LpExtent(64 * MIB / 512, LpTable.LINEAR, 12394496, 0)), p.extents)
            assertEquals(1, p.group)
            made.validate()
            // a size that is not whole blocks is rounded up to the 4096-byte block
            assertEquals(8L, t.create("tiny", 1, GROUP, 0, g.logicalBlockSize).partition("tiny")!!.sectors)
            // today's layout has 91 MiB to spare in its group: a second system cannot fit, which is why the layout changes
            assertThrows(LpException::class.java) { t.create("system_x", 92 * MIB, GROUP, 1, g.logicalBlockSize) }
            assertThrows(LpException::class.java) { t.create("system_x", 2700 * MIB, GROUP, 1, g.logicalBlockSize) }
            assertThrows(LpException::class.java) { t.create("system_a", MIB, GROUP, 1, g.logicalBlockSize) }           // exists
            assertThrows(LpException::class.java) { t.create("bad name", MIB, GROUP, 1, g.logicalBlockSize) }
            assertThrows(LpException::class.java) { t.create("x", MIB, "nogroup", 1, g.logicalBlockSize) }
        }
    }

    @Test
    fun removeAndSwap() {
        RandomAccessFile(image("swap.img"), "r").use { dev ->
            val g = LpIo.readGeometry(dev)
            val t = LpIo.readSlot(dev, g, 0).create("system_x", 64 * MIB, GROUP, 1, g.logicalBlockSize)
            val s = t.swapNames("system_a", "system_x")
            assertEquals(t.partition("system_x")!!.extents, s.partition("system_a")!!.extents)
            assertEquals(t.partition("system_a")!!.extents, s.partition("system_x")!!.extents)
            assertEquals(t, s.swapNames("system_a", "system_x"))
            assertThrows(LpException::class.java) { t.swapNames("system_a", "system_a") }
            assertThrows(LpException::class.java) { t.swapNames("system_a", "nothing") }
            val r = t.remove("product_a")
            assertEquals(null, r.partition("product_a"))
            // product_a's sectors are free again, from the next 1 MiB mark after system_ext_a
            assertEquals(LpRegion(9959424, 11229184), r.freeRegions().first())
            assertThrows(LpException::class.java) { t.remove("nothing") }
        }
    }

    @Test
    fun refusesATableAReaderWouldRefuse() {
        val t = LpTable.parse(head().copyOfRange(12288, 12288 + 65536))
        val sys = t.partition("system_a")!!
        val overlap = t.copy(partitions = t.partitions + LpPartition("clash", 1, 1, listOf(LpExtent(8, 0, 4096, 0))))
        assertThrows(LpException::class.java) { overlap.toBytes() }
        val outside = t.copy(partitions = t.partitions.map { if (it.name == "odm_a") it.copy(extents = listOf(LpExtent(8, 0, SUPER_SIZE / 512, 0))) else it })
        assertThrows(LpException::class.java) { outside.toBytes() }
        val twice = t.copy(partitions = t.partitions + sys.copy(extents = emptyList()))
        assertThrows(LpException::class.java) { twice.toBytes() }
        // damaged bytes: every single flipped byte of the used part must be caught by a checksum or a check
        val raw = head().copyOfRange(12288, 12288 + 796)
        for (i in raw.indices step 7) {
            val bad = raw.clone().also { it[i] = (it[i] + 1).toByte() }
            assertThrows("byte $i", LpException::class.java) { LpTable.parse(bad) }
        }
        assertThrows(LpException::class.java) { LpTable.parse(ByteArray(65536)) }
        assertThrows(LpException::class.java) { LpTable.parse(raw.copyOf(400)) }
    }

    @Test
    fun aTornWriteLeavesTheOldTableInForce() {
        val img = image("torn.img")
        RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val old = LpIo.readSlot(dev, g, 0)
            val new = old.create("system_x", 64 * MIB, GROUP, 1, g.logicalBlockSize).swapNames("system_a", "system_x")
            // power goes halfway through the primary copy: the first 400 bytes of the new table land, the rest is old
            val bytes = new.toBytes()
            dev.seek(g.primaryOffset(0)); dev.write(bytes, 0, 400)
            assertEquals(old, LpIo.readSlot(dev, g, 0))
            assertArrayEquals(LpIo.readSlotRaw(dev, g, 0, backup = true), LpIo.readSlotRawInForce(dev, g, 0))
            // the primary copy landed whole, the backup not yet: the new table is in force
            dev.seek(g.primaryOffset(0)); dev.write(bytes.copyOf(g.metadataMaxSize))
            assertEquals(new, LpIo.readSlot(dev, g, 0))
            assertEquals(old, LpTable.parse(LpIo.readSlotRaw(dev, g, 0, backup = true)))
            // a full write sets both
            LpIo.writeSlot(dev, g, 0, new)
            assertEquals(new, LpTable.parse(LpIo.readSlotRaw(dev, g, 0, backup = true)))
            // the other slots were not touched
            assertEquals(old, LpIo.readSlot(dev, g, 1)); assertEquals(old, LpIo.readSlot(dev, g, 2))
            assertThrows(LpException::class.java) { LpIo.writeSlot(dev, g, 3, new) }
            assertThrows(LpException::class.java) { LpIo.writeSlotRaw(dev, g, 0, ByteArray(g.metadataMaxSize)) }      // not a table
        }
    }

    @Test
    fun savedBytesPutTheOldTableBack() {
        val img = image("undo.img")
        val keep = File(work, "keep")
        RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val old = LpIo.readSlot(dev, g, 0)
            val oldRaw = LpIo.readSlotRaw(dev, g, 0)
            LpIo.saveRollback(dev, g, 0, keep, "/dev/block/by-name/super")
            assertArrayEquals(oldRaw, File(keep, LpIo.ROLLBACK_BIN).readBytes())
            assertEquals(
                "SUPER=/dev/block/by-name/super\nSIZE=65536\nPRIMARY=12288\nBACKUP=208896\nSHA256=${Bytes.sha256Hex(oldRaw)}\n",
                File(keep, LpIo.ROLLBACK_ENV).readText(),
            )
            LpIo.writeSlot(dev, g, 0, old.create("system_x", 64 * MIB, GROUP, 1, g.logicalBlockSize).swapNames("system_a", "system_x"))
            LpIo.writeSlotRaw(dev, g, 0, File(keep, LpIo.ROLLBACK_BIN).readBytes())
            assertEquals(old, LpIo.readSlot(dev, g, 0))
            assertArrayEquals(oldRaw, LpIo.readSlotRaw(dev, g, 0)); assertArrayEquals(oldRaw, LpIo.readSlotRaw(dev, g, 0, backup = true))
        }
    }

    /** The layout the design proposes, built from the real table's device and group, fits with room to spare. */
    @Test
    fun thePlannedLayoutFits() {
        val g = LpGeometry(65536, 3, 4096)
        val planned = plannedLayout(g)
        planned.validate()
        val total = planned.groupBytes(1)
        assertEquals(2 * 2700 * MIB + 594538496L + 1056768L + 2 * 4 * MIB, total)
        assertEquals(5976L, total / MIB)
        assertEquals(true, total <= GROUP_CAP)
        assertEquals(true, planned.toBytes().size <= g.metadataMaxSize)
        // what is left would still take 150 MiB more, and the two systems are the same size, so either can be the spare
        planned.create("more", 150 * MIB, GROUP, 1, g.logicalBlockSize).validate()
        assertEquals(planned.partition("system_a")!!.bytes, planned.partition("system_x")!!.bytes)
        // with the stock product_a and system_ext_a kept at full size (1081 MiB) the same two systems do not fit
        val stock = LpTable.parse(head().copyOfRange(12288, 12288 + 65536)).remove("system_a")
        val one = stock.create("system_a", 2700 * MIB, GROUP, 1, g.logicalBlockSize)
        assertThrows(LpException::class.java) { one.create("system_x", 2700 * MIB, GROUP, 1, g.logicalBlockSize) }
    }

    private fun plannedLayout(g: LpGeometry): LpTable {
        var t = LpTable.parse(head().copyOfRange(12288, 12288 + 65536))
        for (p in t.partitions.map { it.name }) t = t.remove(p)
        t = t.create("system_a", 2700 * MIB, GROUP, 1, g.logicalBlockSize)
        t = t.create("system_x", 2700 * MIB, GROUP, 1, g.logicalBlockSize)
        t = t.create("vendor_a", 594538496, GROUP, 1, g.logicalBlockSize)
        t = t.create("odm_a", 1056768, GROUP, 1, g.logicalBlockSize)
        t = t.create("product_a", 4 * MIB, GROUP, 1, g.logicalBlockSize)
        return t.create("system_ext_a", 4 * MIB, GROUP, 1, g.logicalBlockSize)
    }

    // ---- cross-checks with Android's lpdump (docker image boox-tools:1, through downloads/tools/boox-tools) ----

    private val repo = File(System.getProperty("repo.dir"))
    private val tool = File(repo, "downloads/tools/boox-tools")

    /** lpdump's partition table for an image inside the repository: name to extents (sectors, first sector). */
    private fun lpdump(image: File): Map<String, List<Pair<Long, Long>>>? {
        if (!tool.isFile) return null
        val pb = ProcessBuilder(tool.path, "lpdump", image.relativeTo(repo).path).directory(repo).redirectErrorStream(true)
        pb.environment()["PATH"] = "/opt/homebrew/bin:/usr/local/bin:" + (pb.environment()["PATH"] ?: "")
        val p = try { pb.start() } catch (_: Exception) { return null }
        val text = p.inputStream.bufferedReader().readText()
        if (p.waitFor() != 0 || !text.contains("Partition table:")) { println("lpdump not usable here: ${text.take(300)}"); return null }
        val out = LinkedHashMap<String, MutableList<Pair<Long, Long>>>()
        var name: String? = null
        val extent = Regex("\\s*(\\d+) \\.\\. (\\d+) linear super (\\d+)")
        for (line in text.substringAfter("Partition table:").substringBefore("Super partition layout:").lines()) {
            if (line.trim().startsWith("Name:")) { name = line.substringAfter("Name:").trim(); out[name] = ArrayList() }
            extent.matchEntire(line)?.let { m -> out[name!!]!!.add((m.groupValues[2].toLong() - m.groupValues[1].toLong() + 1) to m.groupValues[3].toLong()) }
        }
        return out
    }

    private fun ours(t: LpTable) = t.partitions.associate { p -> p.name to p.extents.map { it.sectors to it.start } }

    /** The image must sit inside the repository for the docker tool to see it; build/ is not tracked. */
    private fun repoImage(name: String) = superImage(File(System.getProperty("updater.dir"), "core/build/lptest/$name"))

    @Test
    fun lpdumpAgreesWithAnEditedTable() {
        val img = repoImage("edited.img")
        val new = RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val t = LpIo.readSlot(dev, g, 0).create("system_x", 64 * MIB, GROUP, 1, g.logicalBlockSize).swapNames("system_a", "system_x")
            LpIo.writeSlot(dev, g, 0, t)
            t
        }
        val seen = lpdump(img)
        assumeTrue("docker and the boox-tools image are needed for this cross-check", seen != null)
        assertEquals(ours(new), seen)
        assertEquals(listOf(131072L to 12394496L), seen!!["system_a"])            // the 64 MiB partition now carries the name system_a
        assertEquals(listOf(9011200L to 2048L), seen["system_x"])
    }

    @Test
    fun lpdumpAcceptsThePlannedLayout() {
        val img = repoImage("planned.img")
        val planned = RandomAccessFile(img, "rw").use { dev ->
            val g = LpIo.readGeometry(dev)
            val t = plannedLayout(g)
            for (slot in 0 until g.slotCount) LpIo.writeSlot(dev, g, slot, t)
            t
        }
        val seen = lpdump(img)
        assumeTrue("docker and the boox-tools image are needed for this cross-check", seen != null)
        assertEquals(ours(planned), seen)
        assertEquals(setOf("system_a", "system_x", "vendor_a", "odm_a", "product_a", "system_ext_a"), seen!!.keys)
    }

    /** The fixture is the real image's leading bytes (checked whenever the image is on this Mac). */
    @Test
    fun theFixtureIsTheRealImagesHead() {
        val real = File(repo, "downloads/gsi/a17-booxos-20261007-api35o/super-gsi.img")
        assumeTrue("the 6 GiB image is not tracked", real.isFile)
        val h = head()
        val got = ByteArray(h.size)
        RandomAccessFile(real, "r").use { it.readFully(got) }
        assertArrayEquals(h, got)
    }
}
