// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import java.nio.charset.Charset

/**
 * The index records the format uses for its contents (NCX), and in KF8 for skeletons, fragments and the guide.
 * One leading INDX record carries the TAGX tag table (which tags an entry may have, how many values each takes,
 * which control-byte bits announce it); the data INDX records that follow hold the entries, located through their
 * IDXT offset table: a length-prefixed label, the control bytes, then the announced values as forward-encoded
 * variable-width integers. CNCX records after those hold the strings the entries refer to by record and offset.
 * From the INDX and TAGX tables and the variable-width integer note on the MobileRead wiki's MOBI page.
 */
internal object Varint {

    /** Forward form: 7 bits per byte, most significant first, the last byte marked by its high bit. */
    fun forward(b: ByteArray, at: Int): Pair<Long, Int> {
        var v = 0L
        var p = at
        for (i in 0 until 8) {
            if (p >= b.size) throw MobiException("the file is damaged (an index number runs past its record)")
            val c = b[p++].toInt() and 0xFF
            v = (v shl 7) or (c and 0x7F).toLong()
            if (c and 0x80 != 0) return v to p
        }
        throw MobiException("the file is damaged (an index number is too long)")
    }

    /** Backward form, read from [end] toward the front: the first byte of the number carries the high bit. */
    fun backward(b: ByteArray, end: Int): Long {
        var v = 0L
        var shift = 0
        var p = end
        for (i in 0 until 4) {
            if (p <= 0) break
            val c = b[--p].toInt() and 0xFF
            v = v or ((c and 0x7F).toLong() shl shift)
            shift += 7
            if (c and 0x80 != 0) break
        }
        return v
    }
}

internal class IndexEntry(val label: String, val tags: Map<Int, List<Long>>) {
    fun value(tag: Int, i: Int = 0): Long? = tags[tag]?.getOrNull(i)
}

internal class MobiIndex(val entries: List<IndexEntry>, private val cncx: List<ByteArray>, private val charset: Charset) {

    /**
     * The string at [offset] in the CNCX records: a forward varint length, then the bytes. The offset counts records
     * in its high part, 0x10000 to a record whatever its real length, and bytes inside that record in its low 16 bits.
     */
    fun string(offset: Long?): String {
        if (offset == null || offset < 0) return ""
        val index = offset ushr 16
        if (index >= cncx.size) return ""
        val record = cncx[index.toInt()]
        val start = (offset and 0xFFFF).toInt()
        if (start >= record.size) return ""
        return try {
            val (len, at) = Varint.forward(record, start)
            val end = minOf(record.size.toLong(), at + len).toInt()
            String(record, at, end - at, charset)
        } catch (e: MobiException) { "" }
    }

    private class Tag(val id: Int, val values: Int, val mask: Int, val controlByte: Int)

    companion object {
        val EMPTY = MobiIndex(emptyList(), emptyList(), Charsets.UTF_8)

        /** Reads the index whose leading record is [at]; a missing or unreadable index is an empty one, not a failure. */
        fun read(db: PalmDb, at: Int): MobiIndex {
            if (at == Bytes.NONE || !db.has(at) || db.tag(at) != "INDX") return EMPTY
            return try { parse(db, at) } catch (e: MobiException) { EMPTY }
        }

        private fun parse(db: PalmDb, at: Int): MobiIndex {
            val head = db.record(at)
            val headerLength = Bytes.index(head, 4)
            val dataRecords = Bytes.index(head, 24)
            val encoding = Bytes.index(head, 28)
            val cncxRecords = if (head.size >= 56) Bytes.index(head, 52) else 0
            val charset = MobiHeader.charset(encoding)
            if (!Bytes.startsWith(head, "TAGX", headerLength)) return EMPTY
            val tags = tagTable(head, headerLength)
            val controlBytes = Bytes.index(head, headerLength + 8)
            val entries = ArrayList<IndexEntry>()
            for (r in 1..dataRecords) {
                val rec = db.record(at + r)
                if (!Bytes.startsWith(rec, "INDX")) break
                readEntries(rec, tags, controlBytes, charset, entries)
            }
            // kept one per record, since an offset names its record; the file ending early ends the list
            val cncx = ArrayList<ByteArray>()
            for (c in 0 until maxOf(0, cncxRecords)) {
                val i = at + 1 + dataRecords + c
                if (!db.has(i)) break
                cncx.add(db.record(i))
            }
            return MobiIndex(entries, cncx, charset)
        }

        private fun tagTable(head: ByteArray, at: Int): List<Tag> {
            val length = Bytes.index(head, at + 4)
            val out = ArrayList<Tag>()
            var controlByte = 0
            var p = at + 12
            while (p + 4 <= at + length && p + 4 <= head.size) {
                val id = Bytes.u8(head, p)
                val values = Bytes.u8(head, p + 1)
                val mask = Bytes.u8(head, p + 2)
                val end = Bytes.u8(head, p + 3)
                // An end marker closes one control byte; the tags after it read the next one.
                if (end != 0) controlByte++ else out.add(Tag(id, values, mask, controlByte))
                p += 4
            }
            return out
        }

        private fun readEntries(rec: ByteArray, tags: List<Tag>, controlBytes: Int, charset: Charset, out: MutableList<IndexEntry>) {
            val idxt = Bytes.index(rec, 20)
            val count = Bytes.index(rec, 24)
            if (!Bytes.startsWith(rec, "IDXT", idxt)) return
            for (i in 0 until count) {
                val at = Bytes.u16(rec, idxt + 4 + 2 * i)
                try { out.add(entry(rec, at, tags, controlBytes, charset)) } catch (e: MobiException) { return }
            }
        }

        private fun entry(rec: ByteArray, start: Int, tags: List<Tag>, controlBytes: Int, charset: Charset): IndexEntry {
            var p = start
            val labelLength = Bytes.u8(rec, p++)
            val label = String(Bytes.slice(rec, p, p + labelLength), charset)
            p += labelLength
            val control = IntArray(controlBytes) { Bytes.u8(rec, p + it) }
            p += controlBytes
            val values = LinkedHashMap<Int, List<Long>>()
            for (tag in tags) {
                if (tag.controlByte >= control.size) break
                val bits = control[tag.controlByte] and tag.mask
                if (bits == 0) continue
                val list = ArrayList<Long>()
                val shift = Integer.numberOfTrailingZeros(tag.mask)
                val single = Integer.bitCount(tag.mask) == 1
                if (!single && bits == tag.mask) {
                    // Every mask bit set: a varint gives the byte length of the values that follow instead of a count.
                    val (len, next) = Varint.forward(rec, p)
                    p = next
                    val end = p + len.toInt()
                    while (p < end) { val (v, n) = Varint.forward(rec, p); list.add(v); p = n }
                } else {
                    val groups = if (single) 1 else bits shr shift
                    repeat(groups * tag.values) { val (v, n) = Varint.forward(rec, p); list.add(v); p = n }
                }
                values[tag.id] = list
            }
            return IndexEntry(label, values)
        }
    }
}
