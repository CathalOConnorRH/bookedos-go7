// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.data.PageLog
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.RandomAccessFile

/**
 * The storage format, tested for the one thing that actually matters: what was written comes back
 * exactly, and an interrupted write costs only the record it was in the middle of.
 */
@RunWith(RobolectricTestRunner::class)
class PageLogTest {

    private fun tmp(name: String) = File.createTempFile(name, ".ink").also { it.delete() }

    private fun stroke(id: Long, n: Int, x0: Float = 0f) = Stroke.of(
        id, Tool.PEN, 3.5f,
        FloatArray(n * Stroke.STRIDE) { i ->
            when (i % Stroke.STRIDE) {
                0 -> x0 + (i / Stroke.STRIDE) * 1.5f
                1 -> 100f + (i / Stroke.STRIDE) * 0.25f
                2 -> 0.4f + (i / Stroke.STRIDE) * 0.01f
                else -> (i / Stroke.STRIDE) * 8f
            }
        },
    )

    @Test fun `a stroke survives a round trip exactly`() {
        val f = tmp("round")
        val original = stroke(7, 40)
        PageLog(f).use { it.append(PageLog.Op.Add(original)) }

        val ops = PageLog(f).readAll()
        assertEquals(1, ops.size)
        val back = (ops[0] as PageLog.Op.Add).stroke
        assertEquals(original.id, back.id)
        assertEquals(original.tool, back.tool)
        assertEquals(original.width, back.width, 0f)
        assertEquals(original.pointCount, back.pointCount)
        for (i in 0 until original.pointCount) {
            // exact, not approximate: these are the samples the digitizer reported and storing
            // them is not allowed to be lossy
            assertEquals(original.x(i), back.x(i), 0f)
            assertEquals(original.y(i), back.y(i), 0f)
            assertEquals(original.pressure(i), back.pressure(i), 0f)
            assertEquals(original.timeMs(i), back.timeMs(i), 0f)
        }
    }

    @Test fun `order is preserved across many operations`() {
        val f = tmp("order")
        PageLog(f).use { log ->
            log.append(PageLog.Op.Add(stroke(1, 5)))
            log.append(PageLog.Op.Add(stroke(2, 5)))
            log.append(PageLog.Op.Remove(longArrayOf(1)))
            log.append(PageLog.Op.Add(stroke(3, 5)))
        }
        val ops = PageLog(f).readAll()
        assertEquals(4, ops.size)
        assertTrue(ops[0] is PageLog.Op.Add)
        assertTrue(ops[2] is PageLog.Op.Remove)
        assertEquals(1L, (ops[2] as PageLog.Op.Remove).ids.single())
        assertEquals(3L, (ops[3] as PageLog.Op.Add).stroke.id)
    }

    /**
     * The whole reason for an append-only log. Cut the file mid record, as losing power during a
     * write would, and everything appended before it must still be readable.
     */
    @Test fun `a half written record costs only that record`() {
        val f = tmp("torn")
        PageLog(f).use { log ->
            log.append(PageLog.Op.Add(stroke(1, 30)))
            log.append(PageLog.Op.Add(stroke(2, 30)))
            log.append(PageLog.Op.Add(stroke(3, 30)))
        }
        val full = f.length()
        // land in the middle of the third record
        RandomAccessFile(f, "rw").use { it.setLength(full - 200) }

        val ops = PageLog(f).readAll()
        assertEquals("the two complete strokes must survive", 2, ops.size)
        assertEquals(1L, (ops[0] as PageLog.Op.Add).stroke.id)
        assertEquals(2L, (ops[1] as PageLog.Op.Add).stroke.id)
    }

    @Test fun `an empty or absent file reads as no operations`() {
        assertEquals(0, PageLog(File("/nonexistent/nope.ink")).readAll().size)
        val empty = tmp("empty").also { it.createNewFile() }
        assertEquals(0, PageLog(empty).readAll().size)
    }

    @Test fun `reopening appends rather than truncating`() {
        val f = tmp("reopen")
        PageLog(f).use { it.append(PageLog.Op.Add(stroke(1, 4))) }
        PageLog(f).use { it.append(PageLog.Op.Add(stroke(2, 4))) }
        assertEquals(2, PageLog(f).readAll().size)
    }

    @Test fun `compaction keeps the live strokes and drops the history`() {
        val f = tmp("compact")
        val log = PageLog(f)
        log.append(PageLog.Op.Add(stroke(1, 50)))
        log.append(PageLog.Op.Add(stroke(2, 50)))
        log.append(PageLog.Op.Remove(longArrayOf(1)))
        val before = f.length()
        log.compact(listOf(stroke(2, 50)))
        assertTrue("compaction should shrink the file", f.length() < before)
        val ops = PageLog(f).readAll()
        assertEquals(1, ops.size)
        assertEquals(2L, (ops[0] as PageLog.Op.Add).stroke.id)
    }
}
