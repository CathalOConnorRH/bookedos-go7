// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import java.nio.charset.Charset

/**
 * Record 0 of a MOBI database: the 16-byte PalmDOC header (compression, text length, text record count,
 * encryption), then the MOBI header ("MOBI", its length, file type, text encoding, first image record, the
 * Huffman records, the EXTH flag, the trailing-entry flags, the index records; version 8 adds the FDST, fragment,
 * skeleton and guide index records), then the EXTH block when flagged. Field offsets follow the MOBI header table
 * on the MobileRead wiki (MOBI page, "MOBI header" and "EXTH header"). A hybrid file has a second record 0 at the
 * KF8 boundary (EXTH 121) whose record numbers count from that boundary.
 */
internal class MobiHeader(record: ByteArray) {
    val compression: Int = Bytes.u16(record, 0)
    val textLength: Int = Bytes.index(record, 4)
    val textRecords: Int = Bytes.u16(record, 8)
    val encryption: Int = Bytes.u16(record, 12)

    val headerLength: Int
    val mobiType: Int
    val encoding: Int
    val version: Int
    val fullName: String
    val firstImage: Int
    val huffRecord: Int
    val huffCount: Int
    val trailerFlags: Int
    val ncxIndex: Int
    val fdstIndex: Int
    val fdstCount: Int
    val fragIndex: Int
    val skelIndex: Int
    val guideIndex: Int
    val exth: Exth

    init {
        if (!Bytes.startsWith(record, "MOBI", 16)) throw MobiException("not a MOBI file (record 0 has no MOBI header)")
        headerLength = Bytes.index(record, 20)
        if (headerLength < 24 || 16 + headerLength > record.size) throw MobiException("the file is damaged (MOBI header length $headerLength)")
        mobiType = Bytes.index(record, 24)
        encoding = Bytes.index(record, 28)
        version = Bytes.index(record, 36)
        // Fields past the header's own length do not exist in older files: read them as "none" rather than as
        // whatever bytes happen to follow.
        fun field(at: Int): Int = if (16 + headerLength >= at + 4) Bytes.index(record, at) else Bytes.NONE
        val nameAt = field(84)
        val nameLen = field(88)
        fullName = if (nameAt > 0 && nameLen > 0 && nameAt + nameLen <= record.size)
            String(record, nameAt, nameLen, charset(encoding)).trim() else ""
        firstImage = field(108)
        huffRecord = field(112)
        huffCount = field(116)
        val exthFlags = field(128)
        trailerFlags = if (version >= 5) field(240).let { if (it == Bytes.NONE) 0 else it } else 0
        ncxIndex = field(244)
        // Version 8 reuses the first/last content record slot for the FDST record and its flow count.
        val kf8 = version >= 8 && 16 + headerLength >= 264
        fdstIndex = if (kf8) field(192) else Bytes.NONE
        fdstCount = if (kf8) field(196) else Bytes.NONE
        fragIndex = if (kf8) field(248) else Bytes.NONE
        skelIndex = if (kf8) field(252) else Bytes.NONE
        guideIndex = if (kf8) field(260) else Bytes.NONE
        exth = if (exthFlags != Bytes.NONE && (exthFlags and 0x40) != 0) Exth.parse(record, 16 + headerLength) else Exth.EMPTY
    }

    val isKf8: Boolean get() = version >= 8 && skelIndex != Bytes.NONE

    val charset: Charset get() = charset(encoding)

    companion object {
        const val COMPRESSION_NONE = 1
        const val COMPRESSION_PALMDOC = 2
        const val COMPRESSION_HUFFCDIC = 17480

        /** 1252 is Windows code page 1252 and 65001 is UTF-8; anything else is treated as UTF-8, the modern default. */
        fun charset(code: Int): Charset = if (code == 1252) Charset.forName("windows-1252") else Charsets.UTF_8
    }
}

/**
 * The EXTH block: "EXTH", its length, a record count, then records of (type, length including these 8 bytes,
 * data). Types this reader uses: 100 author, 503 updated title, 201 cover offset and 202 thumbnail offset (added to
 * the first image record), 121 KF8 boundary record, 129 the KF8 cover resource. A record is kept as raw bytes so a
 * numeric one and a text one read the same way.
 */
internal class Exth private constructor(private val records: List<Pair<Int, ByteArray>>) {

    fun all(type: Int): List<ByteArray> = records.filter { it.first == type }.map { it.second }

    fun first(type: Int): ByteArray? = records.firstOrNull { it.first == type }?.second

    fun text(type: Int, charset: Charset): String? = first(type)?.let { String(it, charset).trim() }?.takeIf { it.isNotEmpty() }

    fun texts(type: Int, charset: Charset): List<String> =
        all(type).map { String(it, charset).trim() }.filter { it.isNotEmpty() }.distinct()

    /** A 4-byte big-endian number, or null when the record is absent or not 4 bytes long. */
    fun int(type: Int): Int? = first(type)?.takeIf { it.size == 4 }?.let { Bytes.index(it, 0) }?.takeIf { it != Bytes.NONE }

    companion object {
        val EMPTY = Exth(emptyList())

        const val AUTHOR = 100
        const val KF8_BOUNDARY = 121
        const val COVER_OFFSET = 201
        const val THUMB_OFFSET = 202
        const val TITLE = 503

        /** Tolerant: a block that stops making sense part way through keeps the records read before that point. */
        fun parse(record: ByteArray, at: Int): Exth {
            if (!Bytes.startsWith(record, "EXTH", at)) return EMPTY
            val out = ArrayList<Pair<Int, ByteArray>>()
            val count = Bytes.index(record, at + 8)
            var p = at + 12
            for (i in 0 until count) {
                if (p + 8 > record.size) break
                val type = Bytes.index(record, p)
                val len = Bytes.index(record, p + 4)
                if (len < 8 || p + len > record.size) break
                out.add(type to record.copyOfRange(p + 8, p + len))
                p += len
            }
            return Exth(out)
        }
    }
}
