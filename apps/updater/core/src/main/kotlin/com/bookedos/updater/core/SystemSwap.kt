// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * A whole new system on the M3 layout (docs/specs/UPDATES.md): super holds the running system as system_a and a spare
 * as system_x. The new image is written into the spare's sectors while the device is in use, read back from the device
 * against its SHA-256, the table in force is saved for the boot guard, and then the table is rewritten with the two
 * names traded. The old system's sectors are never written; the saved table is all an undo needs.
 *
 * Only the table of metadata slot 0 (the slot of suffix _a, the one this device starts from) is changed, primary copy
 * first, then the backup (LpIo). [dropCaches] makes the read-back come from the medium, not the page cache.
 */
class SystemSwap(
    private val superPath: String,
    private val metaDir: File,
    private val dropCaches: () -> Unit = {},
) {
    private fun <T> dev(mode: String, f: (RandomAccessFile) -> T): T = RandomAccessFile(superPath, mode).use(f)

    fun table(): LpTable = dev("r") { LpIo.readSlot(it, LpIo.readGeometry(it), SLOT) }

    /** True when super has the running system and a spare. */
    fun hasSpare(): Boolean = try {
        val t = table(); t.partition(RUNNING) != null && t.partition(SPARE) != null
    } catch (_: Exception) { false }

    private fun spare(t: LpTable = table()): LpPartition {
        val p = t.partition(SPARE) ?: throw Refused("This device has no spare system partition")
        if (t.partition(RUNNING) == null) throw Refused("This device's table has no $RUNNING")
        if (p.extents.any { it.type != LpTable.LINEAR || it.source != 0 }) throw Refused("The spare system partition is not plain sectors of super")
        return p
    }

    fun spareBytes(): Long = spare().bytes

    /** Writes [size] bytes from [input] into the spare's sectors, flushed. Returns the SHA-256 of what was written. */
    fun write(input: InputStream, size: Long): String {
        val p = spare()
        if (size <= 0 || size % LpTable.SECTOR != 0L) throw Refused("The new system is not whole sectors")
        if (size > p.bytes) throw Refused("The new system is larger than the spare partition")
        val md = MessageDigest.getInstance("SHA-256")
        dev("rw") { d ->
            val buf = ByteArray(1 shl 20)
            var left = size
            for (e in p.extents) {
                var at = e.start * LpTable.SECTOR
                var room = e.sectors * LpTable.SECTOR
                while (room > 0 && left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), room, left).toInt())
                    if (n < 0) throw Refused("The new system ended early")
                    d.seek(at); d.write(buf, 0, n); md.update(buf, 0, n)
                    at += n; room -= n; left -= n
                }
                if (left == 0L) break
            }
            if (left != 0L) throw Refused("The new system did not fit the spare")
            if (input.read() >= 0) throw Refused("The new system is longer than described")
            d.channel.force(true)
        }
        return Bytes.hex(md.digest())
    }

    /** The SHA-256 of the first [size] bytes of the spare as the device holds them. */
    fun readBack(size: Long): String {
        val p = spare()
        dropCaches()
        val md = MessageDigest.getInstance("SHA-256")
        dev("r") { d ->
            val buf = ByteArray(1 shl 20)
            var left = size
            for (e in p.extents) {
                var at = e.start * LpTable.SECTOR
                var room = e.sectors * LpTable.SECTOR
                while (room > 0 && left > 0) {
                    val n = minOf(buf.size.toLong(), room, left).toInt()
                    d.seek(at); d.readFully(buf, 0, n); md.update(buf, 0, n)
                    at += n; room -= n; left -= n
                }
                if (left == 0L) break
            }
            if (left != 0L) throw Refused("The spare is smaller than the new system")
        }
        return Bytes.hex(md.digest())
    }

    /** Saves the table in force where the boot guard finds it (rollback-lp.bin + rollback-lp.env). */
    fun saveTable() = dev("r") { d -> LpIo.saveRollback(d, LpIo.readGeometry(d), SLOT, metaDir, superPath) }

    /** The saved table's bytes, put back (primary, then backup). */
    fun restoreSavedTable() = dev("rw") { d ->
        val raw = File(metaDir, LpIo.ROLLBACK_BIN).readBytes()
        LpIo.writeSlotRaw(d, LpIo.readGeometry(d), SLOT, raw)
    }

    /** Writes the table with system_a and system_x traded, then reads it back. */
    fun swap() = dev("rw") { d ->
        val g = LpIo.readGeometry(d)
        val now = LpIo.readSlot(d, g, SLOT)
        spare(now)
        val next = now.swapNames(RUNNING, SPARE)
        next.validate()
        LpIo.writeSlot(d, g, SLOT, next)
        dropCaches()
        val back = LpIo.readSlot(d, g, SLOT)
        if (back != next) throw IllegalStateException("the new table did not read back")
    }

    companion object {
        const val RUNNING = "system_a"
        const val SPARE = "system_x"
        const val SLOT = 0
        const val SUPER = "/dev/block/by-name/super"
    }
}
