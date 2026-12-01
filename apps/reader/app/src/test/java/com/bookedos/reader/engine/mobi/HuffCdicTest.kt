// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Hand-made HUFF and CDIC records for a four-entry dictionary: "Hello" is code 1 (one bit), " " is 01, "world"
 * and a compressed entry spelling all three are nine bits long (001111111 and 001111110), so the lookup table
 * has both terminal and longer-than-eight-bit entries and the base table decides the long ones.
 */
class HuffCdicTest {

    private fun u32(out: ByteArrayOutputStream, v: Long) {
        out.write((v shr 24).toInt() and 0xFF); out.write((v shr 16).toInt() and 0xFF)
        out.write((v shr 8).toInt() and 0xFF); out.write(v.toInt() and 0xFF)
    }

    private fun u16(out: ByteArrayOutputStream, v: Int) { out.write((v shr 8) and 0xFF); out.write(v and 0xFF) }

    private fun huff(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("HUFF".toByteArray()); u32(out, 24); u32(out, 24); u32(out, 24 + 1024); u32(out, 0); u32(out, 0)
        for (prefix in 0 until 256) {
            val entry = when {
                prefix and 0x80 != 0 -> (1L shl 8) or 0x80 or 1      // '1': length 1, max code 1
                prefix and 0x40 != 0 -> (2L shl 8) or 0x80 or 2      // '01': length 2, max code 2
                else -> 9L                                            // '00...': at least 9 bits, not terminal
            }
            u32(out, entry)
        }
        for (len in 1..32) {
            val (min, max) = when (len) {
                1 -> 1L to 1L
                2 -> 1L to 2L
                9 -> 126L to 129L
                else -> 0L to 0L
            }
            u32(out, min); u32(out, max)
        }
        return out.toByteArray()
    }

    private fun cdic(entries: List<Pair<ByteArray, Boolean>>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("CDIC".toByteArray()); u32(out, 16); u32(out, entries.size.toLong()); u32(out, 2)
        var off = 2 * entries.size
        for ((bytes, _) in entries) { u16(out, off); off += 2 + bytes.size }
        for ((bytes, literal) in entries) { u16(out, bytes.size or (if (literal) 0x8000 else 0)); out.write(bytes) }
        return out.toByteArray()
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private val codec by lazy {
        HuffCdic(huff(), listOf(cdic(listOf(
            "Hello".toByteArray() to true,
            " ".toByteArray() to true,
            "world".toByteArray() to true,
            // Not literal: the bits 1 01 001111111 (Hello, space, world), padded with zeros.
            bytes(0xA7, 0xF0) to false,
        ))))
    }

    @Test fun codesOfOneTwoAndNineBitsDecodeThroughTheTables() {
        assertEquals("Hello world", String(codec.decode(bytes(0xA7, 0xF0))))
    }

    @Test fun aDictionaryEntryThatIsItselfCodedIsExpanded() {
        // 001111110 is value 129 - 126 = 3: the compressed entry, expanded to the same three words.
        assertEquals("Hello world", String(codec.decode(bytes(0x3F, 0x00))))
        assertEquals("Hello worldHello", String(codec.decode(bytes(0x3F, 0x40))))
    }

    @Test fun paddingShorterThanAnyCodeEndsTheRecord() {
        // '1' then seven zero bits: no nine-bit code fits in seven bits, so the record ends after "Hello".
        assertEquals("Hello", String(codec.decode(bytes(0x80))))
    }

    @Test fun aValueOutsideTheDictionaryIsReported() {
        val broken = HuffCdic(huff(), listOf(cdic(listOf("Hello".toByteArray() to true))))
        try {
            broken.decode(bytes(0x40))
            fail()
        } catch (e: MobiException) {
            assertTrue(e.message!!.contains("dictionary"))
        }
    }
}
