// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

/**
 * The Palm database container every MOBI, PRC, AZW and AZW3 file is: a 78-byte header (name, type "BOOK", creator
 * "MOBI", record count) followed by a record list of 8-byte entries (offset, attributes, id) and then the records
 * themselves, back to back, each one ending where the next begins. Written from the PalmDB description on the
 * MobileRead wiki (PDB, MOBI pages). Every read is bounds-checked and answers with [MobiException], never with an
 * index error, because a damaged file must not take the app down.
 */

/** The one exception this package throws: [message] is readable enough to show as the reason a book did not open. */
class MobiException(message: String) : Exception(message)

/** Big-endian reads on a byte array, each guarded so a truncated record reports itself instead of crashing. */
internal object Bytes {
    fun u8(b: ByteArray, at: Int): Int {
        if (at < 0 || at >= b.size) throw MobiException("the file is truncated (byte $at of ${b.size})")
        return b[at].toInt() and 0xFF
    }

    fun u16(b: ByteArray, at: Int): Int = (u8(b, at) shl 8) or u8(b, at + 1)

    /** Unsigned 32-bit as a Long, so 0xFFFFFFFF ("none") compares as a large positive and never as -1. */
    fun u32(b: ByteArray, at: Int): Long = (u16(b, at).toLong() shl 16) or u16(b, at + 2).toLong()

    /** u32 for values that are record numbers or lengths: anything past Int range is treated as "none". */
    fun index(b: ByteArray, at: Int): Int {
        val v = u32(b, at)
        return if (v > Int.MAX_VALUE) NONE else v.toInt()
    }

    fun ascii(b: ByteArray, at: Int, len: Int): String {
        if (at < 0 || len < 0 || at + len > b.size) return ""
        return String(b, at, len, Charsets.ISO_8859_1)
    }

    fun startsWith(b: ByteArray, magic: String, at: Int = 0): Boolean =
        b.size >= at + magic.length && ascii(b, at, magic.length) == magic

    fun slice(b: ByteArray, from: Int, to: Int): ByteArray {
        if (from < 0 || to > b.size || from > to) throw MobiException("the file is truncated (bytes $from to $to of ${b.size})")
        return b.copyOfRange(from, to)
    }

    const val NONE = -1
}

/** The records of one Palm database, read into memory once (books are a few megabytes at most). */
internal class PalmDb(bytes: ByteArray) {
    val name: String
    val type: String
    val creator: String
    private val offsets: IntArray
    private val data: ByteArray = bytes

    init {
        if (bytes.size < 80) throw MobiException("not a MOBI file (too short for a Palm database header)")
        // The name is NUL-padded to 32 bytes; a stray character after the NUL is padding, not part of the name.
        val raw = Bytes.ascii(bytes, 0, 32)
        name = raw.substringBefore('\u0000').trim()
        type = Bytes.ascii(bytes, 60, 4)
        creator = Bytes.ascii(bytes, 64, 4)
        val count = Bytes.u16(bytes, 76)
        if (count == 0) throw MobiException("not a MOBI file (no records)")
        if (78 + 8 * count > bytes.size) throw MobiException("not a MOBI file (a record list of $count entries does not fit in ${bytes.size} bytes)")
        offsets = IntArray(count) { Bytes.index(bytes, 78 + 8 * it) }
        for (i in 0 until count) {
            val o = offsets[i]
            if (o < 0 || o > bytes.size) throw MobiException("the file is truncated (record $i starts past the end)")
            if (i > 0 && o < offsets[i - 1]) throw MobiException("the file is damaged (record $i starts before record ${i - 1})")
        }
    }

    val size: Int get() = offsets.size

    fun has(i: Int): Boolean = i in 0 until size

    /** Record [i] as its own array (records are small; copying keeps every consumer free of offset bookkeeping). */
    fun record(i: Int): ByteArray {
        if (!has(i)) throw MobiException("the file is damaged (record $i of $size does not exist)")
        val end = if (i + 1 < size) offsets[i + 1] else data.size
        return data.copyOfRange(offsets[i], end)
    }

    fun recordLength(i: Int): Int {
        if (!has(i)) return 0
        val end = if (i + 1 < size) offsets[i + 1] else data.size
        return end - offsets[i]
    }

    /** The 4-byte tag at the start of record [i] ("INDX", "FDST", "FLIS", ...), or "" when it is shorter than that. */
    fun tag(i: Int): String = if (has(i) && recordLength(i) >= 4) Bytes.ascii(data, offsets[i], 4) else ""
}
