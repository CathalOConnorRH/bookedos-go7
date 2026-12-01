// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.bookedos.inknotes.epd.EpdBridgeBackend
import com.bookedos.inknotes.epd.UpdateQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * The update ring, checked at the byte level against what the daemon's C struct expects.
 *
 * This test exists because of a bug that cost a whole first run on the device. The head pointer
 * was written with a VarHandle setRelease, which is the textbook way to do it. VarHandle's
 * accessors are signature polymorphic and Kotlin cannot emit a signature polymorphic call site,
 * so every call threw at runtime. It was caught and logged rather than crashing, so the app looked
 * perfectly healthy, claimed its writing surface, drew, saved, and posted precisely nothing.
 *
 * Nothing in the app's behaviour revealed it. Only reading the file's bytes did.
 */
@RunWith(RobolectricTestRunner::class)
class RingTest {

    private fun ringFile(): File =
        File(ApplicationProvider.getApplicationContext<android.content.Context>()
            .createDeviceProtectedStorageContext().filesDir, "epd_ring")

    private fun readHeader(): IntArray {
        RandomAccessFile(ringFile(), "r").use { f ->
            val buf = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, 16)
            buf.order(ByteOrder.LITTLE_ENDIAN)
            return intArrayOf(buf.getInt(0), buf.getInt(4), buf.getInt(8), buf.getInt(12))
        }
    }

    private fun readSlot(i: Int): IntArray {
        RandomAccessFile(ringFile(), "r").use { f ->
            val buf = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, EpdBridgeBackend.RING_BYTES.toLong())
            buf.order(ByteOrder.LITTLE_ENDIAN)
            val o = 16 + i * 12
            return intArrayOf(
                buf.getShort(o).toInt() and 0xFFFF,      // x
                buf.getShort(o + 2).toInt() and 0xFFFF,  // y
                buf.getShort(o + 4).toInt() and 0xFFFF,  // w
                buf.getShort(o + 6).toInt() and 0xFFFF,  // h
                buf.get(o + 8).toInt() and 0xFF,         // wave
            )
        }
    }

    private fun backend() =
        EpdBridgeBackend(ApplicationProvider.getApplicationContext())

    @Test fun `the ring is the size and shape the daemon's struct expects`() {
        backend()
        assertEquals("sizeof(struct ering) on aarch64", 3088, EpdBridgeBackend.RING_BYTES)
        assertEquals(3088L, ringFile().length())
        val h = readHeader()
        // 'E','P','D','R' little endian, exactly ERING_MAGIC in the daemon
        assertEquals(0x52445045, h[0])
        assertEquals(1, h[1])
    }

    /** The one that matters: posting has to actually move head. */
    @Test fun `an update request advances head and lands in the slot head pointed at`() {
        val b = backend()
        val before = readHeader()[2]
        b.requestUpdate(Rect(100, 200, 400, 260), UpdateQuality.TEXT)
        val after = readHeader()[2]
        assertEquals("head must advance by exactly one", before + 1, after)

        val slot = readSlot(before and 255)
        assertEquals(100, slot[0])
        assertEquals(200, slot[1])
        assertEquals("width is right minus left", 300, slot[2])
        assertEquals("height is bottom minus top", 60, slot[3])
        assertEquals("TEXT is the daemon's GC16", 2, slot[4])
    }

    @Test fun `each quality maps to the waveform the daemon understands`() {
        val b = backend()
        for ((q, wave) in listOf(
            UpdateQuality.FAST to 4, UpdateQuality.TEXT to 2, UpdateQuality.CLEAN to 2)) {
            val head = readHeader()[2]
            b.requestUpdate(Rect(0, 0, 10, 10), q)
            assertEquals("$q", wave, readSlot(head and 255)[4])
        }
    }

    @Test fun `an empty rectangle posts nothing`() {
        val b = backend()
        val before = readHeader()[2]
        b.requestUpdate(Rect(50, 50, 50, 50), UpdateQuality.TEXT)
        assertEquals(before, readHeader()[2])
    }

    /**
     * Reopening must NOT reset head. A daemon still attached from the last run holds a tail far
     * ahead of a zeroed head, sees a gap of nearly 2^32, and replays 256 slots of stale rectangles
     * as real update requests.
     */
    @Test fun `reopening the ring keeps head where it was`() {
        backend().requestUpdate(Rect(0, 0, 10, 10), UpdateQuality.TEXT)
        val head = readHeader()[2]
        assertTrue(head > 0)
        backend()                       // a second instance, as a restart of the app would make
        assertEquals("head must survive a reopen", head, readHeader()[2])
    }
}
