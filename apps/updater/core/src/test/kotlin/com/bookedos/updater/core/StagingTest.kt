// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** The USB staging folder's chunks, and the bounded zstd unpacking of a whole-system payload. */
class StagingTest {
    private fun res(name: String): ByteArray = javaClass.getResourceAsStream(name)!!.use { it.readBytes() }

    @Test
    fun chunkPlanAndNames() {
        assertEquals(listOf(Staging.CHUNK), Staging.sizes(Staging.CHUNK))
        assertEquals(listOf(Staging.CHUNK, 1L), Staging.sizes(Staging.CHUNK + 1))
        assertEquals(listOf(5L), Staging.sizes(5))
        assertEquals(169, Staging.sizes(2_831_155_200L).size)                               // 2700 MiB, for scale
        assertEquals("chunk-0000", Staging.chunkName(0)); assertEquals("chunk-0175", Staging.chunkName(175))
        val r = Release(Kind.PATCH, "1.0.2", 2026112001, Kit.BASE, "releases/2026112001/bundle.zip", 10, "ab".repeat(32), "2026-11-20", "n")
        assertEquals("2026112001-abababababab", Staging.id(r)); assertTrue(Staging.ID.matches(Staging.id(r)))
    }

    @Test
    fun chunksJoinOnlyWhenEveryOneIsThereWhole() {
        val dir = T.tempDir("staging")
        val payload = ByteArray(25) { it.toByte() }
        val r = Release(Kind.PATCH, "1.0.2", 2026112001, Kit.BASE, "p", payload.size.toLong(), Bytes.sha256Hex(payload), "2026-11-20", "n")
        fun open(name: String): Engine.Source = Engine.Source.of(File(dir, name))
        fun put(n: Int, from: Int, to: Int) = File(dir, Staging.chunkName(n)).writeBytes(payload.copyOfRange(from, to))
        // the cable came out during the third chunk: two whole ones and a part, which is never looked at
        put(0, 0, 10); put(1, 10, 20); File(dir, Staging.chunkName(2) + ".part").writeBytes(payload.copyOfRange(20, 22))
        assertTrue(assertThrows(Refused::class.java) { Staging.payload(r, ::open, chunk = 10) }.message!!.contains("not arrived"))
        // a short chunk is not taken for a whole one
        put(2, 20, 23)
        assertTrue(assertThrows(Refused::class.java) { Staging.payload(r, ::open, chunk = 10) }.message!!.contains("wrong size"))
        put(2, 20, 25)
        val joined = Staging.payload(r, ::open, chunk = 10)
        assertEquals(25L, joined.size)
        assertArrayEquals(payload, joined.open().use { it.readBytes() })
        // nothing beyond the plan
        File(dir, Staging.chunkName(3)).writeBytes(byteArrayOf(1))
        assertTrue(assertThrows(Refused::class.java) { Staging.payload(r, ::open, chunk = 10) }.message!!.contains("more parts"))
    }

    @Test
    fun aZstdSystemUnpacksExactlyToItsSignedSize() {
        val zst = res("/zstd/sample.img.zst")
        val size = 3208704L
        val sha = "b481a9eeb95635e921b54fc938d71e40491f4337961284e5f61ebb6c75763c07"
        val out = ByteArrayOutputStream()
        Unpack.zstd(ByteArrayInputStream(zst), size).use { it.copyTo(out) }
        assertEquals(size, out.size().toLong()); assertEquals(sha, Bytes.sha256Hex(out.toByteArray()))
        // what is signed is less than what comes out: refused at the first byte too many
        val e = assertThrows(Refused::class.java) { Unpack.zstd(ByteArrayInputStream(zst), size - 512).use { it.copyTo(ByteArrayOutputStream()) } }
        assertTrue(e.message!!, e.message!!.contains("larger"))
        // a frame that asks for a window above 8 MiB is refused, not buffered
        assertTrue(assertThrows(Refused::class.java) { Unpack.zstd(ByteArrayInputStream(res("/zstd/bigwindow.img.zst")), 300000).use { it.copyTo(ByteArrayOutputStream()) } }
            .message!!.contains("cannot be unpacked"))
        // damaged bytes inside the frame: refused (the content checksum or the decoder), never a crash
        for (at in listOf(40, zst.size / 2, zst.size - 2)) {
            val bad = zst.clone().also { it[at] = (it[at].toInt() xor 0x5a).toByte() }
            assertThrows("at $at", Exception::class.java) { Unpack.zstd(ByteArrayInputStream(bad), size).use { it.copyTo(ByteArrayOutputStream()) } }
        }
        assertThrows(Refused::class.java) { Unpack.zstd(ByteArrayInputStream("not zstd at all".toByteArray()), size).use { it.copyTo(ByteArrayOutputStream()) } }
    }

    /** A frame of plain (raw) blocks of [k] bytes each: enough to move a block header to any place in the input. */
    private fun rawFrame(k: Int, blocks: Int): Pair<ByteArray, ByteArray> {
        val frame = ByteArrayOutputStream(); val plain = ByteArrayOutputStream()
        frame.write(byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte(), 0x00, 0x50))     // no checksum, window 1 MiB
        for (i in 0 until blocks) {
            val h = (k shl 3) or (if (i == blocks - 1) 1 else 0)
            frame.write(h and 0xff); frame.write((h shr 8) and 0xff); frame.write((h shr 16) and 0xff)
            for (j in 0 until k) { val b = (i * 31 + j) and 0xff; frame.write(b); plain.write(b) }
        }
        return frame.toByteArray() to plain.toByteArray()
    }

    @Test
    fun aBlockHeaderInTheLastThreeBytesOfTheInputBufferUnpacks() {
        // 2026-12-05: the first 1.1.8 could not be unpacked on the device ("length=131072; index=131069"). Its
        // block header fell on the last three bytes of the decoder's full input buffer, and the decoder read four.
        // Block sizes 29, 58, 61, 64, 125, 253, 509 and 1021 put a header there with the small starting buffer.
        for (k in 1..1100) {
            val (frame, plain) = rawFrame(k, 400)
            val out = ByteArrayOutputStream()
            try { Unpack.zstd(ByteArrayInputStream(frame), plain.size.toLong()).use { it.copyTo(out) } } catch (e: Exception) { throw AssertionError("block size $k: $e") }
            assertArrayEquals("block size $k", plain, out.toByteArray())
        }
    }
}
