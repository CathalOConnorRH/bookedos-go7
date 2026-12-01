// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Index records written here byte by byte: a leading INDX record with a one-tag TAGX table, one data record, and
 * the CNCX string records after it. An entry names its label as the CNCX record number times 0x10000 plus the
 * offset inside that record, so a record that is not exactly 64 KiB long must not shift the ones after it.
 */
class IndexTest {

    private fun ByteArrayOutputStream.u32(v: Int) { write(v ushr 24); write(v ushr 16); write(v ushr 8); write(v) }
    private fun ByteArrayOutputStream.u16(v: Int) { write(v ushr 8); write(v) }

    /** A Palm database around [records]: the 78-byte header, the 8-byte record entries, two bytes of gap, the records. */
    private fun palmDb(records: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        val name = "index test".toByteArray()
        out.write(name); out.write(ByteArray(60 - name.size))
        out.write("BOOK".toByteArray()); out.write("MOBI".toByteArray())
        out.write(ByteArray(8)); out.u16(records.size)
        var at = 78 + 8 * records.size + 2
        for ((i, r) in records.withIndex()) { out.u32(at); out.u32(i); at += r.size }
        out.write(ByteArray(2))
        for (r in records) out.write(r)
        return out.toByteArray()
    }

    /** The leading INDX record: [dataRecords] and [cncxRecords] follow it, and the TAGX table has tag 3 (one value, mask 1). */
    private fun head(dataRecords: Int, cncxRecords: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val headerLength = 56
        out.write("INDX".toByteArray()); out.u32(headerLength)
        out.write(ByteArray(16)); out.u32(dataRecords); out.u32(65001)
        out.write(ByteArray(20)); out.u32(cncxRecords)
        out.write("TAGX".toByteArray()); out.u32(20); out.u32(1)
        out.write(byteArrayOf(3, 1, 1, 0)); out.write(byteArrayOf(0, 0, 0, 1))
        return out.toByteArray()
    }

    /** A data INDX record: each entry is its label, one control byte announcing tag 3, and the tag's value; then the IDXT table. */
    private fun data(entries: List<Pair<String, Int>>): ByteArray {
        val headerLength = 28
        val body = ByteArrayOutputStream()
        val starts = ArrayList<Int>()
        for ((label, value) in entries) {
            starts.add(headerLength + body.size())
            body.write(label.length); body.write(label.toByteArray()); body.write(1); body.write(forward(value))
        }
        val out = ByteArrayOutputStream()
        out.write("INDX".toByteArray()); out.write(ByteArray(16))
        out.u32(headerLength + body.size()); out.u32(entries.size)
        out.write(body.toByteArray())
        out.write("IDXT".toByteArray()); for (s in starts) out.u16(s)
        return out.toByteArray()
    }

    /** The forward variable-width form: seven bits a byte, most significant first, the high bit on the last byte. */
    private fun forward(value: Int): ByteArray {
        val groups = ArrayList<Int>()
        var v = value
        do { groups.add(0, v and 0x7F); v = v ushr 7 } while (v != 0)
        groups[groups.size - 1] = groups.last() or 0x80
        return ByteArray(groups.size) { groups[it].toByte() }
    }

    /** One CNCX record holding [strings], each a forward length and its UTF-8 bytes. */
    private fun cncx(vararg strings: String): ByteArray {
        val out = ByteArrayOutputStream()
        for (s in strings) { val b = s.toByteArray(); out.write(forward(b.size)); out.write(b) }
        return out.toByteArray()
    }

    @Test fun labelsInALaterCncxRecordAreFoundByRecordAndOffset() {
        // record 0 holds "First" at 0 and "Other" at 6; record 1 holds "Second" at 0 and "Third" at 7
        val entries = listOf("0" to 0, "1" to 6, "2" to 0x10000, "3" to 0x10000 + 7)
        val db = PalmDb(palmDb(listOf(ByteArray(16), head(1, 2), data(entries), cncx("First", "Other"), cncx("Second", "Third"))))
        val index = MobiIndex.read(db, 1)
        assertEquals(listOf("0", "1", "2", "3"), index.entries.map { it.label })
        assertEquals(listOf("First", "Other", "Second", "Third"), index.entries.map { index.string(it.value(3)) })
    }

    @Test fun anOffsetPastItsRecordOrIntoAMissingRecordIsEmpty() {
        val entries = listOf("0" to 40, "1" to 0x20000)
        val db = PalmDb(palmDb(listOf(ByteArray(16), head(1, 1), data(entries), cncx("Only"))))
        val index = MobiIndex.read(db, 1)
        assertEquals(listOf("", ""), index.entries.map { index.string(it.value(3)) })
    }
}
