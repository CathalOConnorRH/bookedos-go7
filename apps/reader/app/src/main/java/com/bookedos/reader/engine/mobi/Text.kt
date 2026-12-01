// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import java.io.ByteArrayOutputStream

/**
 * The text records: each carries trailing entries selected by the header's extra-data flags (removed first),
 * then the payload is expanded with the scheme the PalmDOC header names: 1 none, 2 PalmDOC LZ77, 17480 Huffman
 * with dictionaries (HUFF and CDIC records). Written from the PalmDOC page and the "Trailing entries" and
 * "Variable-width integers" sections of the MOBI page on the MobileRead wiki, and the public description of the
 * HUFF/CDIC records (a 256-entry lookup table keyed by the next 8 bits, a 32-pair base table of code ranges per
 * code length, and dictionaries of slices indexed by the decoded value).
 */
internal object Trailers {

    /** How many leading bytes of [record] are payload once the trailing entries the [flags] announce are removed. */
    fun payloadLength(record: ByteArray, flags: Int): Int {
        var end = record.size
        // Entries are appended in bit order, so they come off from the highest flag down; bit 0 (multibyte
        // overlap) is the very last thing in the record and has its own one-byte size form.
        for (bit in 15 downTo 1) {
            if (flags and (1 shl bit) == 0) continue
            if (end <= 0) break
            val size = Varint.backward(record, end)
            end = if (size > end) 0 else end - size.toInt()
        }
        if (flags and 1 != 0 && end > 0) {
            val extra = (record[end - 1].toInt() and 3) + 1
            end = if (extra > end) 0 else end - extra
        }
        return end
    }

    fun strip(record: ByteArray, flags: Int): ByteArray = record.copyOfRange(0, payloadLength(record, flags))
}

internal object PalmDoc {

    /** LZ77 as PalmDOC defines it; [limit] caps the output so a damaged record cannot balloon. */
    fun decode(data: ByteArray, limit: Int = 1 shl 16): ByteArray {
        val out = ByteArray(minOf(limit, maxOf(4096, data.size * 8)))
        var n = 0
        var i = 0
        fun put(b: Int) {
            if (n >= out.size) throw MobiException("the file is damaged (a text record expands past $limit bytes)")
            out[n++] = b.toByte()
        }
        while (i < data.size) {
            val c = data[i++].toInt() and 0xFF
            when {
                c == 0 || c in 0x09..0x7F -> put(c)
                c <= 0x08 -> {
                    // 1..8 literal bytes follow as they are (the way bytes that would look like codes are stored).
                    if (i + c > data.size) throw MobiException("the file is damaged (a text record ends inside a literal run)")
                    repeat(c) { put(data[i++].toInt() and 0xFF) }
                }
                c <= 0xBF -> {
                    // Two bytes: the low 14 bits are an 11-bit distance back and a 3-bit length minus 3.
                    if (i >= data.size) throw MobiException("the file is damaged (a text record ends inside a back reference)")
                    val v = (c shl 8) or (data[i++].toInt() and 0xFF)
                    val distance = (v shr 3) and 0x7FF
                    val length = (v and 7) + 3
                    if (distance == 0 || distance > n) throw MobiException("the file is damaged (a back reference points before the text)")
                    // Byte by byte, because a distance shorter than the length repeats what is being written.
                    repeat(length) { put(out[n - distance].toInt() and 0xFF) }
                }
                else -> { put(0x20); put(c xor 0x80) }
            }
        }
        return out.copyOf(n)
    }
}

/**
 * Huffman decoding with the HUFF record's tables and the CDIC dictionaries. Each decoded value picks one
 * dictionary slice; a slice flagged 0x8000 is final text, otherwise it is itself Huffman-coded and is expanded
 * again (depth-limited, since a damaged file could point a slice at itself).
 */
internal class HuffCdic(huff: ByteArray, dictionaries: List<ByteArray>) {
    private val lookup = IntArray(256)
    private val minCode = LongArray(33)
    private val maxCode = LongArray(33)
    private val cdics: List<ByteArray>
    private val slotBits: Int

    init {
        if (!Bytes.startsWith(huff, "HUFF")) throw MobiException("the file is damaged (the Huffman record is missing)")
        val cacheAt = Bytes.index(huff, 8)
        val baseAt = Bytes.index(huff, 12)
        if (cacheAt < 0 || baseAt < 0 || cacheAt + 1024 > huff.size || baseAt + 256 > huff.size)
            throw MobiException("the file is damaged (the Huffman tables are out of range)")
        for (i in 0 until 256) lookup[i] = Bytes.u32(huff, cacheAt + 4 * i).toInt()
        for (len in 1..32) {
            // The base table gives the smallest and largest code of each length; the smallest is kept left-aligned
            // in 32 bits so it compares directly with the bit window, the largest as is for the value arithmetic.
            minCode[len] = (Bytes.u32(huff, baseAt + 8 * (len - 1)) shl (32 - len)) and 0xFFFFFFFFL
            maxCode[len] = Bytes.u32(huff, baseAt + 8 * (len - 1) + 4)
        }
        if (dictionaries.isEmpty() || !Bytes.startsWith(dictionaries[0], "CDIC"))
            throw MobiException("the file is damaged (the Huffman dictionaries are missing)")
        cdics = dictionaries
        slotBits = Bytes.index(dictionaries[0], 12)
        if (slotBits !in 1..30) throw MobiException("the file is damaged (dictionary code length $slotBits)")
    }

    fun decode(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(maxOf(4096, data.size * 4))
        expand(data, out, 0)
        return out.toByteArray()
    }

    private fun expand(data: ByteArray, out: ByteArrayOutputStream, depth: Int) {
        if (depth > 32) throw MobiException("the file is damaged (a dictionary entry refers to itself)")
        var bitsLeft = data.size.toLong() * 8
        var pos = 0L
        while (bitsLeft > 0) {
            val x = window(data, pos)
            val entry = lookup[(x ushr 24).toInt()]
            var len = entry and 0x1F
            val terminal = entry and 0x80 != 0
            var max = (entry ushr 8).toLong()
            if (!terminal) {
                // Longer than 8 bits: walk the lengths until the window reaches that length's smallest code.
                if (len < 1) len = 1
                while (len <= 32 && x < minCode[len]) len++
                if (len > 32) throw MobiException("the file is damaged (a Huffman code has no length)")
                max = maxCode[len]
            }
            if (len == 0) throw MobiException("the file is damaged (a Huffman code has no length)")
            if (len > bitsLeft) break
            pos += len
            bitsLeft -= len
            val value = max - (x ushr (32 - len))
            if (value < 0) throw MobiException("the file is damaged (a Huffman code is out of its range)")
            slice(value, out, depth)
            if (out.size() > MAX_OUT) throw MobiException("the file is damaged (a text record expands past $MAX_OUT bytes)")
        }
    }

    private fun slice(value: Long, out: ByteArrayOutputStream, depth: Int) {
        val which = (value ushr slotBits).toInt()
        val slot = (value and ((1L shl slotBits) - 1)).toInt()
        if (which >= cdics.size) throw MobiException("the file is damaged (dictionary $which does not exist)")
        val cd = cdics[which]
        val count = Bytes.index(cd, 8)
        if (slot >= count) throw MobiException("the file is damaged (dictionary entry $slot of $count)")
        val at = 16 + Bytes.u16(cd, 16 + 2 * slot)
        val head = Bytes.u16(cd, at)
        val len = head and 0x7FFF
        val bytes = Bytes.slice(cd, at + 2, at + 2 + len)
        if (head and 0x8000 != 0) out.write(bytes) else expand(bytes, out, depth + 1)
    }

    /** The next 32 bits from bit [pos], zero-padded past the end of the data. */
    private fun window(data: ByteArray, pos: Long): Long {
        val byteAt = (pos ushr 3).toInt()
        val shift = (pos and 7).toInt()
        var w = 0L
        for (k in 0 until 5) {
            val b = if (byteAt + k < data.size) data[byteAt + k].toLong() and 0xFF else 0L
            w = (w shl 8) or b
        }
        return (w ushr (8 - shift)) and 0xFFFFFFFFL
    }

    companion object { const val MAX_OUT = 1 shl 20 }
}

internal object Text {

    /** The whole text of the database whose record 0 is at [base] (0, or the KF8 boundary of a hybrid file). */
    fun unpack(db: PalmDb, header: MobiHeader, base: Int): ByteArray {
        if (header.encryption != 0) throw MobiException("this book is encrypted (DRM)")
        val huff = when (header.compression) {
            MobiHeader.COMPRESSION_NONE, MobiHeader.COMPRESSION_PALMDOC -> null
            MobiHeader.COMPRESSION_HUFFCDIC -> {
                if (header.huffRecord == Bytes.NONE || header.huffCount < 2) throw MobiException("the file is damaged (no Huffman records)")
                val first = base + header.huffRecord
                HuffCdic(db.record(first), (1 until header.huffCount).map { db.record(first + it) })
            }
            else -> throw MobiException("unknown text compression ${header.compression}")
        }
        val out = ByteArrayOutputStream(maxOf(header.textLength, 0) + 16)
        for (i in 1..header.textRecords) {
            if (!db.has(base + i)) throw MobiException("the file is truncated (text record $i is missing)")
            val payload = Trailers.strip(db.record(base + i), header.trailerFlags)
            out.write(when (header.compression) {
                MobiHeader.COMPRESSION_NONE -> payload
                MobiHeader.COMPRESSION_PALMDOC -> PalmDoc.decode(payload)
                else -> huff!!.decode(payload)
            })
        }
        val bytes = out.toByteArray()
        // The declared length wins over a last record padded past it; a short declaration is not trusted.
        return if (header.textLength in 1 until bytes.size) bytes.copyOf(header.textLength) else bytes
    }
}
