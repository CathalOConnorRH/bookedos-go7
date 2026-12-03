// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The answer reader used when a server is reached at another of its addresses (Addresses.get). */
class ResponseTest {
    private fun parse(s: String) = String(Response.parse(s.toByteArray(Charsets.ISO_8859_1).inputStream()), Charsets.UTF_8)

    @Test fun lengthChunkedAndToTheEnd() {
        assertEquals("{\"a\":1}", parse("HTTP/1.1 200 OK\r\nContent-Length: 7\r\n\r\n{\"a\":1}"))
        assertEquals("hello world", parse("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6;x=1\r\n world\r\n0\r\n\r\n"))
        assertEquals("tail", parse("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\ntail"))
    }

    @Test fun errorsAndBusy() {
        assertEquals(404, assertThrows(NetError::class.java) { parse("HTTP/1.1 404 Not Found\r\n\r\n") }.code)
        val busy = assertThrows(NetError::class.java) { parse("HTTP/1.1 429 Too Many\r\nRetry-After: 60\r\n\r\n") }
        assertEquals(429, busy.code)
        assertThrows(NetError::class.java) { parse("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nshort") }
    }
}
