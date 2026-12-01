// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PalmDocTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun decode(vararg v: Int) = String(PalmDoc.decode(bytes(*v)), Charsets.ISO_8859_1)

    @Test fun literalsRunsBackReferencesAndSpacePairs() {
        // 0x03: three literals; 0x80 0x18: distance 3 length 3; 0xC1: space + 'A'; 0x00: a NUL literal; 'z'.
        assertEquals("abcabc A\u0000z", decode(0x03, 'a'.code, 'b'.code, 'c'.code, 0x80, 0x18, 0xC1, 0x00, 'z'.code))
    }

    @Test fun aShortDistanceRepeatsWhatIsBeingWritten() {
        // Distance 1, length 3 + 2 = 5: "a" then five more copies of the byte just written.
        assertEquals("aaaaaa", decode('a'.code, 0x80, 0x08 or 2))
    }

    @Test fun theLongestBackReferenceIsLength10AtDistance2047() {
        val out = ArrayList<Int>()
        repeat(2047) { out.add(if (it == 0) 'x'.code else 'y'.code) }
        // 0x80 | (2047 << 3 | 7) = 0xBFFF: the highest pair there is.
        out.add(0xBF); out.add(0xFF)
        val text = decode(*out.toIntArray())
        assertEquals(2047 + 10, text.length)
        assertEquals("x" + "y".repeat(9), text.substring(2047))
    }

    @Test fun aBackReferenceBeforeTheStartIsReported() {
        try {
            PalmDoc.decode(bytes('a'.code, 0x80, 0x10))
            fail()
        } catch (e: MobiException) {
            assertTrue(e.message!!.contains("damaged"))
        }
    }

    @Test fun aRunCutShortIsReported() {
        try {
            PalmDoc.decode(bytes(0x05, 'a'.code))
            fail()
        } catch (e: MobiException) {
            assertTrue(e.message!!.contains("damaged"))
        }
    }

    @Test fun uncompressedBytesPassThrough() {
        assertEquals("Hello, world.", decode(*"Hello, world.".map { it.code }.toIntArray()))
    }
}
