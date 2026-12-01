// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The logical-partition table of Android's "super" partition (dynamic partitions), written from the format's public
 * definition: little-endian, 512-byte sectors.
 *
 *   super:  4096 reserved | geometry (4096) | geometry copy (4096) | primary slots | backup slots | ... partitions
 *   a slot: header (128 bytes, or 256 from version 10.2) + four tables (partitions, extents, groups, block devices),
 *           each protected by SHA-256.
 *
 * This class is the table of one slot, held as plain values. Edits return a new table; nothing is written here
 * (LpIo writes). The edits an update needs: create the spare system partition, swap two names, remove a partition.
 */
data class LpExtent(
    val sectors: Long,
    /** 0 linear (a run of sectors on a block device), 1 zero. */
    val type: Int,
    /** Linear: the first sector on the block device. */
    val start: Long,
    /** Linear: index of the block device. */
    val source: Int,
)

data class LpPartition(val name: String, val attributes: Int, val group: Int, val extents: List<LpExtent>) {
    val sectors: Long get() = extents.sumOf { it.sectors }
    val bytes: Long get() = sectors * LpTable.SECTOR
}

data class LpGroup(val name: String, val flags: Int, val maximumSize: Long)

data class LpBlockDevice(val firstLogicalSector: Long, val alignment: Int, val alignmentOffset: Int, val size: Long, val partitionName: String, val flags: Int)

/** A free run of sectors on block device 0: [start, end). */
data class LpRegion(val start: Long, val end: Long) {
    val sectors: Long get() = end - start
}

class LpException(message: String) : Exception(message)

data class LpTable(
    val major: Int,
    val minor: Int,
    val headerFlags: Int,
    val partitions: List<LpPartition>,
    val groups: List<LpGroup>,
    val blockDevices: List<LpBlockDevice>,
) {
    fun partition(name: String): LpPartition? = partitions.firstOrNull { it.name == name }

    /** Bytes used by the partitions of a group. */
    fun groupBytes(group: Int): Long = partitions.filter { it.group == group }.sumOf { it.bytes }

    /** Free runs on the first block device, in order, each starting on the device's alignment. */
    fun freeRegions(): List<LpRegion> {
        val dev = blockDevices[0]
        val used = partitions.flatMap { it.extents }.filter { it.type == LINEAR && it.source == 0 }.sortedBy { it.start }
        val out = ArrayList<LpRegion>()
        var at = dev.firstLogicalSector
        val end = dev.size / SECTOR
        for (e in used) {
            if (e.start > at) region(at, e.start, dev)?.let { out.add(it) }
            at = maxOf(at, e.start + e.sectors)
        }
        if (end > at) region(at, end, dev)?.let { out.add(it) }
        return out
    }

    private fun region(from: Long, to: Long, dev: LpBlockDevice): LpRegion? {
        var start = from
        if (dev.alignment > 0) {
            val a = dev.alignment.toLong() / SECTOR
            val off = dev.alignmentOffset.toLong() / SECTOR
            val rem = Math.floorMod(start - off, a)
            if (rem != 0L) start += a - rem
        }
        return if (to > start) LpRegion(start, to) else null
    }

    /**
     * A new partition of at least [bytes] in the free space (first fit, across several runs if one is not enough).
     * [blockSize] is the geometry's logical block size: the size is rounded up to it.
     */
    fun create(name: String, bytes: Long, groupName: String, attributes: Int, blockSize: Int): LpTable {
        checkName(name)
        if (partition(name) != null) throw LpException("$name already exists")
        val group = groups.indexOfFirst { it.name == groupName }
        if (group < 0) throw LpException("no group $groupName")
        if (bytes <= 0) throw LpException("size must be above 0")
        val unit = blockSize.toLong() / SECTOR
        var need = (bytes + SECTOR - 1) / SECTOR
        need = (need + unit - 1) / unit * unit
        val cap = groups[group].maximumSize
        if (cap > 0 && groupBytes(group) + need * SECTOR > cap) throw LpException("$name does not fit the group: ${groupBytes(group) + need * SECTOR} of $cap bytes")
        val extents = ArrayList<LpExtent>()
        for (r in freeRegions()) {
            if (need == 0L) break
            val take = minOf(need, r.sectors / unit * unit)
            if (take <= 0) continue
            extents.add(LpExtent(take, LINEAR, r.start, 0))
            need -= take
        }
        if (need > 0) throw LpException("not enough free space for $name: ${need * SECTOR} bytes short")
        return copy(partitions = partitions + LpPartition(name, attributes, group, extents))
    }

    fun remove(name: String): LpTable {
        if (partition(name) == null) throw LpException("no partition $name")
        return copy(partitions = partitions.filter { it.name != name })
    }

    /** The two partitions trade names: what was [a] is now [b] and the other way round. Their data does not move. */
    fun swapNames(a: String, b: String): LpTable {
        if (a == b || partition(a) == null || partition(b) == null) throw LpException("swap needs two different existing partitions")
        return copy(partitions = partitions.map { when (it.name) { a -> it.copy(name = b); b -> it.copy(name = a); else -> it } })
    }

    /** Everything a reader would refuse: a partition outside the device, two partitions on the same sectors, a group over its cap. */
    fun validate() {
        if (blockDevices.isEmpty()) throw LpException("no block device")
        val names = HashSet<String>()
        val runs = ArrayList<Triple<Long, Long, String>>()
        for (p in partitions) {
            checkName(p.name)
            if (!names.add(p.name)) throw LpException("${p.name} is listed twice")
            if (p.group !in groups.indices) throw LpException("${p.name}: no such group")
            for (e in p.extents) {
                if (e.type != LINEAR) continue
                if (e.source !in blockDevices.indices) throw LpException("${p.name}: no such block device")
                val dev = blockDevices[e.source]
                if (e.sectors <= 0 || e.start < dev.firstLogicalSector || e.start + e.sectors > dev.size / SECTOR) throw LpException("${p.name}: an extent lies outside the device")
                if (e.source == 0) runs.add(Triple(e.start, e.start + e.sectors, p.name))
            }
        }
        runs.sortBy { it.first }
        for (i in 1 until runs.size) if (runs[i].first < runs[i - 1].second) throw LpException("${runs[i - 1].third} and ${runs[i].third} overlap")
        for ((g, group) in groups.withIndex()) if (group.maximumSize > 0 && groupBytes(g) > group.maximumSize) throw LpException("group ${group.name} is over its cap")
    }

    /** The slot's bytes: header and tables with their checksums. */
    fun toBytes(): ByteArray {
        validate()
        val extents = partitions.flatMap { it.extents }
        val tablesSize = partitions.size * PARTITION_SIZE + extents.size * EXTENT_SIZE + groups.size * GROUP_SIZE + blockDevices.size * DEVICE_SIZE
        val tables = ByteBuffer.allocate(tablesSize).order(ByteOrder.LITTLE_ENDIAN)
        var first = 0
        for (p in partitions) {
            name(tables, p.name); tables.putInt(p.attributes); tables.putInt(first); tables.putInt(p.extents.size); tables.putInt(p.group)
            first += p.extents.size
        }
        for (e in extents) { tables.putLong(e.sectors); tables.putInt(e.type); tables.putLong(e.start); tables.putInt(e.source) }
        for (g in groups) { name(tables, g.name); tables.putInt(g.flags); tables.putLong(g.maximumSize) }
        for (d in blockDevices) {
            tables.putLong(d.firstLogicalSector); tables.putInt(d.alignment); tables.putInt(d.alignmentOffset); tables.putLong(d.size)
            name(tables, d.partitionName); tables.putInt(d.flags)
        }
        val headerSize = if (minor >= 2) HEADER_SIZE_V2 else HEADER_SIZE_V0
        val h = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(HEADER_MAGIC); h.putShort(major.toShort()); h.putShort(minor.toShort()); h.putInt(headerSize)
        h.position(h.position() + 32)   // header checksum, filled below
        h.putInt(tablesSize); h.put(Bytes.sha256(tables.array()))
        var off = 0
        for ((count, size) in listOf(partitions.size to PARTITION_SIZE, extents.size to EXTENT_SIZE, groups.size to GROUP_SIZE, blockDevices.size to DEVICE_SIZE)) {
            h.putInt(off); h.putInt(count); h.putInt(size); off += count * size
        }
        if (minor >= 2) h.putInt(headerFlags)   // the rest of the header is reserved and stays zero
        val sum = Bytes.sha256(h.array())
        System.arraycopy(sum, 0, h.array(), CHECKSUM_AT, 32)
        return h.array() + tables.array()
    }

    companion object {
        const val SECTOR = 512L
        const val LINEAR = 0
        const val ATTR_READONLY = 1
        const val HEADER_MAGIC = 0x414C5030
        const val MAJOR = 10
        const val MINOR_MAX = 2
        private const val HEADER_SIZE_V0 = 128
        private const val HEADER_SIZE_V2 = 256
        private const val CHECKSUM_AT = 12
        private const val NAME_SIZE = 36
        private const val PARTITION_SIZE = 52
        private const val EXTENT_SIZE = 24
        private const val GROUP_SIZE = 48
        private const val DEVICE_SIZE = 64
        private val NAME = Regex("[A-Za-z0-9_-]{1,35}")

        private fun checkName(n: String) { if (!NAME.matches(n)) throw LpException("bad partition name \"$n\"") }

        private fun name(b: ByteBuffer, s: String) {
            val raw = s.toByteArray(Charsets.US_ASCII)
            if (raw.size > NAME_SIZE) throw LpException("name too long: $s")
            b.put(raw); b.position(b.position() + NAME_SIZE - raw.size)
        }

        private fun name(b: ByteBuffer): String {
            val raw = ByteArray(NAME_SIZE); b.get(raw)
            val n = raw.indexOf(0).let { if (it < 0) NAME_SIZE else it }
            return String(raw, 0, n, Charsets.US_ASCII)
        }

        /**
         * Reads a slot's bytes (the slot's whole region or just the used part). Throws LpException when the magic,
         * the version, a size or a checksum is wrong, which is how a torn or blank copy shows.
         */
        fun parse(slot: ByteArray): LpTable {
            if (slot.size < HEADER_SIZE_V0) throw LpException("slot too short")
            val h = ByteBuffer.wrap(slot).order(ByteOrder.LITTLE_ENDIAN)
            if (h.getInt() != HEADER_MAGIC) throw LpException("no table here (magic)")
            val major = h.getShort().toInt() and 0xffff
            val minor = h.getShort().toInt() and 0xffff
            if (major != MAJOR || minor > MINOR_MAX) throw LpException("table version $major.$minor is not understood")
            val headerSize = h.getInt()
            if (headerSize != (if (minor >= 2) HEADER_SIZE_V2 else HEADER_SIZE_V0) || headerSize > slot.size) throw LpException("bad header size")
            val headerSum = ByteArray(32); h.get(headerSum)
            val head = slot.copyOfRange(0, headerSize)
            java.util.Arrays.fill(head, CHECKSUM_AT, CHECKSUM_AT + 32, 0)
            if (!Bytes.sha256(head).contentEquals(headerSum)) throw LpException("header checksum does not match")
            val tablesSize = h.getInt()
            val tablesSum = ByteArray(32); h.get(tablesSum)
            if (tablesSize < 0 || headerSize.toLong() + tablesSize > slot.size) throw LpException("bad tables size")
            val tables = slot.copyOfRange(headerSize, headerSize + tablesSize)
            if (!Bytes.sha256(tables).contentEquals(tablesSum)) throw LpException("tables checksum does not match")
            val desc = Array(4) { Triple(h.getInt(), h.getInt(), h.getInt()) }
            val flags = if (minor >= 2) h.getInt() else 0
            val sizes = intArrayOf(PARTITION_SIZE, EXTENT_SIZE, GROUP_SIZE, DEVICE_SIZE)
            for ((i, d) in desc.withIndex()) {
                if (d.third != sizes[i] || d.first < 0 || d.second < 0 || d.first.toLong() + d.second.toLong() * d.third > tablesSize) throw LpException("bad table descriptor $i")
            }
            val t = ByteBuffer.wrap(tables).order(ByteOrder.LITTLE_ENDIAN)
            t.position(desc[1].first)
            val extents = List(desc[1].second) { LpExtent(t.getLong(), t.getInt(), t.getLong(), t.getInt()) }
            t.position(desc[2].first)
            val groups = List(desc[2].second) { LpGroup(name(t), t.getInt(), t.getLong()) }
            t.position(desc[3].first)
            val devices = List(desc[3].second) { LpBlockDevice(t.getLong(), t.getInt(), t.getInt(), t.getLong(), name(t), t.getInt()) }
            t.position(desc[0].first)
            val partitions = List(desc[0].second) {
                val n = name(t); val attrs = t.getInt(); val first = t.getInt(); val count = t.getInt(); val group = t.getInt()
                if (first < 0 || count < 0 || first.toLong() + count > extents.size) throw LpException("$n: extents out of range")
                LpPartition(n, attrs, group, extents.subList(first, first + count).toList())
            }
            return LpTable(major, minor, flags, partitions, groups, devices).also { it.validate() }
        }
    }
}
