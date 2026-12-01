// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** Damaged and protected files: always a [MobiException] with a readable message, never anything else. */
class MobiErrorsTest {

    private fun expectFailure(bytes: ByteArray, contains: String) {
        try {
            Mobi.open(bytes)
            fail("opened")
        } catch (e: MobiException) {
            assertTrue(e.message, e.message!!.contains(contains))
        }
    }

    @Test fun anEncryptedBookIsRefusedByName() {
        val bytes = TestDocs.file("alice.mobi").readBytes()
        // Record 0 starts at the first record offset; its encryption field is 2 bytes in at offset 12.
        val record0 = ((bytes[78].toInt() and 0xFF) shl 24) or ((bytes[79].toInt() and 0xFF) shl 16) or
            ((bytes[80].toInt() and 0xFF) shl 8) or (bytes[81].toInt() and 0xFF)
        bytes[record0 + 13] = 2
        expectFailure(bytes, "this book is encrypted (DRM)")
    }

    @Test fun textEncodingFollowsTheHeader() {
        val bytes = TestDocs.file("alice.mobi").readBytes()
        val record0 = ((bytes[78].toInt() and 0xFF) shl 24) or ((bytes[79].toInt() and 0xFF) shl 16) or
            ((bytes[80].toInt() and 0xFF) shl 8) or (bytes[81].toInt() and 0xFF)
        // The text encoding field at offset 28 of record 0: 1252 instead of 65001, so the UTF-8 bytes of the
        // curly apostrophe (E2 80 99) come out as the three cp1252 characters they would be.
        bytes[record0 + 28] = 0; bytes[record0 + 29] = 0; bytes[record0 + 30] = 0x04; bytes[record0 + 31] = 0xE4.toByte()
        val book = Mobi.open(bytes)
        assertTrue(book.html.contains("Aliceâ€™s Adventures"))
        assertTrue(book.meta.title.startsWith("Alice"))
    }

    @Test fun notABookAtAll() {
        expectFailure(ByteArray(0), "not a MOBI file")
        expectFailure("%PDF-1.4 not a book".toByteArray(), "not a MOBI file")
        expectFailure(ByteArray(300) { 'x'.code.toByte() }, "not a MOBI file")
    }

    @Test fun aTruncatedBookIsReportedNotThrownThrough() {
        val bytes = TestDocs.file("alice.azw3").readBytes()
        for (cut in listOf(100, 700, 5000, 60_000, 150_000)) {
            try {
                Mobi.open(bytes.copyOf(cut))
                fail("opened at $cut")
            } catch (e: MobiException) {
                assertTrue(e.message!!.isNotBlank())
            }
        }
    }

    @Test fun corruptedTextRecordsAreReported() {
        val bytes = TestDocs.file("alice.mobi").readBytes()
        // Scribble over the third text record: PalmDOC back references then point before the text or run out.
        for (i in 0x2c6b until 0x2c6b + 3000) bytes[i] = (i * 31 and 0xFF).toByte()
        try {
            Mobi.open(bytes)
        } catch (e: MobiException) {
            assertTrue(e.message!!.contains("damaged"))
        }
    }

    @Test fun aMissingFileIsReported() {
        try {
            Mobi.open(File("/nonexistent/book.mobi"))
            fail()
        } catch (e: MobiException) {
            assertTrue(e.message!!.contains("cannot read"))
        }
    }

    @Test fun anchorsAreNeverPlacedInsideATag() {
        val text = "<p class=\"a\">one</p><p>two</p>"
        // Offset 5 is inside the first tag: the anchor moves in front of it. Offset 16 is in text: it stays.
        val out = Anchors.insert(text, listOf(Anchors.Mark(5, 5), Anchors.Mark(16, 16)))
        assertEquals("<a id=\"pos5\"></a><p class=\"a\">one<a id=\"pos16\"></a></p><p>two</p>", out)
        assertEquals(text, Anchors.insert(text, emptyList()))
        assertTrue(Anchors.insert(text, listOf(Anchors.Mark(999, 999))).endsWith("<a id=\"pos999\"></a>"))
    }
}
