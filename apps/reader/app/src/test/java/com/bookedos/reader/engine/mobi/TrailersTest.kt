// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import org.junit.Assert.assertEquals
import org.junit.Test

class TrailersTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun multibyteAndIndexingTrailersComeOffInBitOrder() {
        // "abc", then the multibyte entry of two bytes (one spilled byte, then the flag byte whose low bits say 1),
        // then a 3-byte indexing entry (two data bytes and its size 0x83): the multibyte entry hugs the text.
        val rec = bytes('a'.code, 'b'.code, 'c'.code, 0xE2, 0x01, 0xAA, 0xBB, 0x83)
        assertEquals("abc", String(Trailers.strip(rec, 0x3), Charsets.ISO_8859_1))
        // Flag 2 alone: only the indexing entry is removed.
        assertEquals("abcâ\u0001", String(Trailers.strip(bytes('a'.code, 'b'.code, 'c'.code, 0xE2, 0x01, 0xAA, 0x82), 0x2), Charsets.ISO_8859_1))
        // No flags: nothing is removed.
        assertEquals(8, Trailers.payloadLength(rec, 0))
    }

    @Test fun aTrailerSizeCanSpanTwoBytes() {
        // Value 200 backward-encoded: 0x81 (high 7 bits, stop bit) then 0x48 (low 7 bits).
        val payload = ByteArray(10) { 'p'.code.toByte() }
        val trailer = ByteArray(198) { 0x11 } + bytes(0x81, 0x48)
        assertEquals(10, Trailers.payloadLength(payload + trailer, 0x2))
    }

    @Test fun anUncrossableBreaksEntryIsAThirdTrailer() {
        // "xy", a lone multibyte flag byte (0 spilled bytes), a 3-byte indexing entry, a 2-byte breaks entry.
        val rec = bytes('x'.code, 'y'.code, 0x00, 0x02, 0x03, 0x83, 0x01, 0x82)
        assertEquals("xy", String(Trailers.strip(rec, 0x7), Charsets.ISO_8859_1))
    }

    @Test fun trailersLargerThanTheRecordLeaveNothing() {
        assertEquals(0, Trailers.payloadLength(bytes(0x01, 0x02, 0x8F), 0x2))
        assertEquals(0, Trailers.payloadLength(ByteArray(0), 0x3))
    }

    @Test fun variableWidthIntegersReadForwardAndBackward() {
        // The wiki's example: 0x11111 forward is 04 22 91, backward is 84 22 11.
        assertEquals(0x11111L to 3, Varint.forward(bytes(0x04, 0x22, 0x91), 0))
        assertEquals(0x11111L, Varint.backward(bytes(0x84, 0x22, 0x11), 3))
        assertEquals(5L to 2, Varint.forward(bytes(0xFF, 0x85, 0x01), 1))
        assertEquals(3L, Varint.backward(bytes(0x83), 1))
    }
}
