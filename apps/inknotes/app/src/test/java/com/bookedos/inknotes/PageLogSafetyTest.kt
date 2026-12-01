// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.data.Library
import com.bookedos.inknotes.data.Page
import com.bookedos.inknotes.data.PageLog
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * What a page and a notebook survive (sweep of 2026-10-01). The log's promise is that an interrupted write costs only
 * the record it was in the middle of. That held for reading, and broke at the next write: the app appended after the
 * cut record, and everything written from then on sat behind bytes no reader gets past.
 */
@RunWith(RobolectricTestRunner::class)
class PageLogSafetyTest {

    private fun tmp(name: String) = File.createTempFile(name, ".ink").also { it.delete() }

    private fun stroke(id: Long, n: Int = 12, x0: Float = 0f) = Stroke.of(id, Tool.PEN, 3f,
        FloatArray(n * Stroke.STRIDE) { i -> when (i % Stroke.STRIDE) { 0 -> x0 + i; 1 -> 50f + i; 2 -> 0.5f; else -> i * 8f } })

    /** The header of a record ([type], length [len]) followed by only [have] bytes of its body: a write cut short. */
    private fun cutRecord(f: File, type: Int, len: Int, have: Int) {
        FileOutputStream(f, true).use { o ->
            o.write(type); o.write(0); o.write(0); o.write(0)
            o.write(len and 0xFF); o.write((len ushr 8) and 0xFF); o.write((len ushr 16) and 0xFF); o.write((len ushr 24) and 0xFF)
            o.write(ByteArray(have) { 7 })
        }
    }

    /** A whole record with this body, as the log frames it. */
    private fun record(f: File, type: Int, body: ByteArray) {
        FileOutputStream(f, true).use { o ->
            o.write(type); o.write(0); o.write(0); o.write(0)
            val len = body.size
            o.write(len and 0xFF); o.write((len ushr 8) and 0xFF); o.write((len ushr 16) and 0xFF); o.write((len ushr 24) and 0xFF)
            o.write(body)
        }
    }

    private fun le(vararg ints: Int): ByteArray { val b = ByteArray(ints.size * 4); for ((k, v) in ints.withIndex()) { b[k * 4] = v.toByte(); b[k * 4 + 1] = (v ushr 8).toByte(); b[k * 4 + 2] = (v ushr 16).toByte(); b[k * 4 + 3] = (v ushr 24).toByte() }; return b }

    @Test fun `what is written after a record cut short is still there at the next load`() {
        val f = tmp("cut")
        Page(f).apply { load(); add(stroke(newStrokeId())); add(stroke(newStrokeId())); add(stroke(newStrokeId())); close() }
        cutRecord(f, type = 1, len = 400, have = 37)          // the process died (or the power went) inside a fourth stroke
        val p = Page(f); p.load()
        assertEquals("the three whole strokes", 3, p.strokeCount)
        p.add(stroke(p.newStrokeId())); p.add(stroke(p.newStrokeId())); p.close()
        val q = Page(f); q.load()
        assertEquals("and the two written after the cut", 5, q.strokeCount)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), q.strokes.map { it.id })
    }

    @Test fun `a tail of blank bytes after a power cut does not hide what is written next`() {
        val f = tmp("zeros")
        Page(f).apply { load(); add(stroke(newStrokeId())); close() }
        FileOutputStream(f, true).use { it.write(ByteArray(13)) }   // the file's size was kept, its last blocks were not
        val p = Page(f); p.load(); assertEquals(1, p.strokeCount)
        p.add(stroke(p.newStrokeId())); p.close()
        val q = Page(f); q.load()
        assertEquals(2, q.strokeCount)
    }

    @Test fun `a record that cannot be read is passed over and the page still opens`() {
        val f = tmp("bad")
        Page(f).apply { load(); add(stroke(newStrokeId())); close() }
        // a stroke record claiming 0x20000001 points (the size check used to overflow and ask for a negative array),
        // a delete claiming two thousand million ids, a transform with no matrix: each framed as a whole record
        record(f, 1, le(9, 0, 0, 0x40400000, 0x20000001))
        record(f, 2, le(0x7FFFFFFF))
        record(f, 3, le(1, 5, 0))
        PageLog(f).use { it.append(PageLog.Op.Add(stroke(77))) }
        val q = Page(f); q.load()
        assertEquals("both whole strokes, before and after the damage", listOf(1L, 77L), q.strokes.map { it.id })
    }

    @Test fun `a leftover from an interrupted compaction is not carried into the next one`() {
        val f = tmp("compact")
        val live = listOf(stroke(1), stroke(2), stroke(3))
        PageLog(f).use { log -> live.forEach { log.append(PageLog.Op.Add(it)) } }
        // an earlier compaction died part way: its file holds a stroke since erased, then a record cut short
        val left = File(f.parentFile, f.name + ".compact")
        PageLog(left).use { it.append(PageLog.Op.Add(stroke(999))) }
        cutRecord(left, type = 1, len = 300, have = 20)
        PageLog(f).compact(live)
        val ops = PageLog(f).readAll()
        assertEquals("exactly the page's strokes, all of them", listOf(1L, 2L, 3L), ops.map { (it as PageLog.Op.Add).stroke.id })
        assertTrue("and no leftover", !left.exists())
    }

    @Test fun `a notebook whose description cannot be read is still on the shelf with its pages`() {
        val ctx = RuntimeEnvironment.getApplication()
        val lib = Library(ctx)
        val nb = lib.create("Trip plans")
        lib.addPage(nb)
        for (n in nb.pages) Page(nb.pageFile(n)).apply { load(); add(stroke(newStrokeId())); close() }
        // a power cut left the description as blank bytes (its size kept, its blocks never written)
        val meta = File(nb.dir, "meta.json")
        RandomAccessFile(meta, "rw").use { it.setLength(0); it.write(ByteArray(120)) }
        val back = Library(ctx).all().firstOrNull { it.id == nb.id }
        assertNotNull("the notebook is listed", back)
        assertEquals("with the pages its files show", listOf(1, 2), back!!.pages)
        assertTrue("under a name", back.name.isNotBlank())
        // and it is a notebook again from then on: the description was written back
        assertNotNull(Library(ctx).read(nb.dir))
        assertTrue(meta.readText().trim().startsWith("{"))
    }

    @Test fun `a folder with no pages and no description is not a notebook`() {
        val ctx = RuntimeEnvironment.getApplication()
        val lib = Library(ctx)
        val nb = lib.create("Kept")
        File(nb.dir.parentFile, "nb-empty").mkdirs()
        assertEquals(listOf(nb.id), Library(ctx).all().map { it.id })
    }
}
