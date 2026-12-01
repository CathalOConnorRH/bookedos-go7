// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Where the slots are and how large: read once from the super partition's geometry block. */
data class LpGeometry(val metadataMaxSize: Int, val slotCount: Int, val logicalBlockSize: Int) {
    /** Byte offset of a slot's primary copy. */
    fun primaryOffset(slot: Int): Long = LpIo.RESERVED + 2L * LpIo.GEOMETRY_SIZE + slot.toLong() * metadataMaxSize
    /** Byte offset of a slot's backup copy. */
    fun backupOffset(slot: Int): Long = primaryOffset(slotCount) + slot.toLong() * metadataMaxSize
}

/**
 * Reads and writes the table on a super partition (a block device, or an image file in tests).
 *
 * A write goes to the primary copy first and is flushed, then to the backup copy. A reader takes the primary when its
 * checksums hold and the backup otherwise, so a power cut in the middle of the primary write leaves the OLD table in
 * force (read from the backup), and a cut after it leaves the NEW one: never a mix.
 */
object LpIo {
    const val RESERVED = 4096L
    const val GEOMETRY_SIZE = 4096
    private const val GEOMETRY_MAGIC = 0x616C4467
    private const val GEOMETRY_STRUCT = 52

    fun readGeometry(dev: RandomAccessFile): LpGeometry {
        var last: LpException? = null
        for (copy in 0..1) {
            try { return geometry(read(dev, RESERVED + copy.toLong() * GEOMETRY_SIZE, GEOMETRY_SIZE)) } catch (e: LpException) { last = e }
        }
        throw last!!
    }

    private fun geometry(block: ByteArray): LpGeometry {
        val b = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt() != GEOMETRY_MAGIC) throw LpException("no geometry here (magic)")
        val size = b.getInt()
        if (size != GEOMETRY_STRUCT) throw LpException("bad geometry size")
        val sum = ByteArray(32); b.get(sum)
        val body = block.copyOfRange(0, size)
        java.util.Arrays.fill(body, 8, 40, 0)
        if (!Bytes.sha256(body).contentEquals(sum)) throw LpException("geometry checksum does not match")
        val g = LpGeometry(b.getInt(), b.getInt(), b.getInt())
        if (g.metadataMaxSize <= 0 || g.metadataMaxSize % 512 != 0 || g.slotCount <= 0 || g.logicalBlockSize <= 0 || g.logicalBlockSize % 512 != 0) throw LpException("geometry values out of range")
        return g
    }

    /** The slot's whole region as stored (metadataMaxSize bytes): primary, or backup. */
    fun readSlotRaw(dev: RandomAccessFile, g: LpGeometry, slot: Int, backup: Boolean = false): ByteArray {
        checkSlot(g, slot)
        return read(dev, if (backup) g.backupOffset(slot) else g.primaryOffset(slot), g.metadataMaxSize)
    }

    /** The table in force for a slot: the primary copy if it is sound, else the backup. */
    fun readSlot(dev: RandomAccessFile, g: LpGeometry, slot: Int): LpTable {
        try { return LpTable.parse(readSlotRaw(dev, g, slot)) } catch (_: LpException) {}
        return LpTable.parse(readSlotRaw(dev, g, slot, backup = true))
    }

    /** Which copy is in force: its raw bytes (the bytes an undo must put back). */
    fun readSlotRawInForce(dev: RandomAccessFile, g: LpGeometry, slot: Int): ByteArray {
        val primary = readSlotRaw(dev, g, slot)
        try { LpTable.parse(primary); return primary } catch (_: LpException) {}
        val backup = readSlotRaw(dev, g, slot, backup = true)
        LpTable.parse(backup)
        return backup
    }

    fun writeSlot(dev: RandomAccessFile, g: LpGeometry, slot: Int, table: LpTable) {
        val used = table.toBytes()
        if (used.size > g.metadataMaxSize) throw LpException("the table (${used.size} bytes) does not fit a slot (${g.metadataMaxSize})")
        writeSlotRaw(dev, g, slot, used.copyOf(g.metadataMaxSize))
    }

    /** Writes a slot's whole region, primary then backup, each flushed. [raw] must hold a sound table. */
    fun writeSlotRaw(dev: RandomAccessFile, g: LpGeometry, slot: Int, raw: ByteArray) {
        checkSlot(g, slot)
        if (raw.size != g.metadataMaxSize) throw LpException("a slot is ${g.metadataMaxSize} bytes, got ${raw.size}")
        LpTable.parse(raw)
        dev.seek(g.primaryOffset(slot)); dev.write(raw); dev.channel.force(true)
        dev.seek(g.backupOffset(slot)); dev.write(raw); dev.channel.force(true)
    }

    /**
     * Saves what the early-boot guard needs to put the current table back with nothing but dd:
     * rollback-lp.bin (the slot's region as it is now) and rollback-lp.env (where it goes).
     */
    fun saveRollback(dev: RandomAccessFile, g: LpGeometry, slot: Int, dir: File, superPath: String) {
        val raw = readSlotRawInForce(dev, g, slot)
        dir.mkdirs()
        val bin = File(dir, ROLLBACK_BIN)
        File(dir, "$ROLLBACK_BIN.tmp").let { t -> t.outputStream().use { it.write(raw); it.fd.sync() }; if (!t.renameTo(bin)) throw LpException("could not save $bin") }
        val env = "SUPER=$superPath\nSIZE=${raw.size}\nPRIMARY=${g.primaryOffset(slot)}\nBACKUP=${g.backupOffset(slot)}\nSHA256=${Bytes.sha256Hex(raw)}\n"
        val envFile = File(dir, ROLLBACK_ENV)
        File(dir, "$ROLLBACK_ENV.tmp").let { t -> t.outputStream().use { it.write(env.toByteArray()); it.fd.sync() }; if (!t.renameTo(envFile)) throw LpException("could not save $envFile") }
    }

    const val ROLLBACK_BIN = "rollback-lp.bin"
    const val ROLLBACK_ENV = "rollback-lp.env"

    private fun checkSlot(g: LpGeometry, slot: Int) { if (slot !in 0 until g.slotCount) throw LpException("no slot $slot") }

    private fun read(dev: RandomAccessFile, at: Long, n: Int): ByteArray {
        val b = ByteArray(n)
        dev.seek(at)
        dev.readFully(b)
        return b
    }
}
