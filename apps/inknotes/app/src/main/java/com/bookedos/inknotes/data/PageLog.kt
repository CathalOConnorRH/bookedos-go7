// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.data

import android.graphics.Matrix
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.TextBox
import com.bookedos.inknotes.ink.Tool
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * A page is stored as the list of things that were done to it, appended in order, never rewritten
 * in place.
 *
 * Autosave is then not a job that runs on a timer and races the next stroke: finishing a stroke
 * IS the save, it costs one append of a few hundred bytes, and a process killed at any instant
 * loses at most the stroke still under the pen. There is no window in which the file on disk is a
 * half-written version of the page, which is the usual way a notes app eats someone's work.
 *
 * Undo appends the inverse operation rather than truncating, so the file only ever grows forwards
 * and two writers can never disagree about where the end is. [compact] collapses the history when
 * it has grown out of proportion to what is actually on the page.
 *
 * Everything is little endian, because both ends of this are the same machine and DataOutputStream
 * being big endian is not worth a byte swap per float.
 */
class PageLog(private val file: File) {

    private var out: DataOutputStream? = null
    /** The file under [out], for [sync]. */
    private var outFile: FileOutputStream? = null
    /**
     * Where the last whole record ended when the file was last walked ([readAll]), and how long the file was then.
     * What lies past that end is a record that was being written when the process died or the power went, and it is
     * cut off before anything is written after it ([ensureOpen]).
     */
    private var wholeEnd = -1L
    private var lengthWhenRead = -1L

    // ------------------------------------------------------------------ operations

    sealed class Op {
        data class Add(val stroke: Stroke) : Op()
        data class Remove(val ids: LongArray) : Op() {
            override fun equals(other: Any?) = this === other
            override fun hashCode() = System.identityHashCode(this)
        }
        data class Transform(val ids: LongArray, val matrix: FloatArray) : Op() {
            override fun equals(other: Any?) = this === other
            override fun hashCode() = System.identityHashCode(this)
        }
        /** A typed text box. Shares the id space with strokes, so Remove and Transform cover it. */
        data class AddText(val box: TextBox) : Op()
        /** An edit. The previous text stays in the log, which is what makes undoing it exact. */
        data class SetText(val id: Long, val text: String) : Op()
        /** A change of size, family or weight. The previous style stays in the log, like the words. */
        data class SetStyle(val id: Long, val size: Float, val font: Int, val bold: Boolean) : Op()
    }

    // ------------------------------------------------------------------ reading

    /** Replay the file. Returns the operations in order; a truncated tail is dropped, not fatal. */
    fun readAll(): List<Op> {
        wholeEnd = -1L; lengthWhenRead = -1L
        if (!file.exists() || file.length() < HEADER_BYTES) return emptyList()
        val ops = ArrayList<Op>()
        val length = file.length()
        var end = HEADER_BYTES.toLong()
        DataInputStream(file.inputStream().buffered()).use { inp ->
            val magic = ByteArray(4); inp.readFully(magic)
            if (String(magic) != MAGIC) return emptyList()
            readLE16(inp)          // version, only 1 exists
            readLE16(inp)          // reserved
            while (true) {
                try {
                    val type = inp.read()
                    if (type < 0) break
                    inp.read()                       // flags
                    readLE16(inp)                    // reserved
                    val len = readLE32(inp)
                    if (len < 0 || len > MAX_RECORD) break
                    val body = ByteArray(len)
                    inp.readFully(body)
                    end += RECORD_HEADER_BYTES + len
                    // a record that cannot be read (damaged, or from a newer version) is passed over: its length is
                    // known, so the records after it are still found, and one bad record must not close the page
                    val op = try { decode(type, body) } catch (_: Exception) { null }
                    op?.let { ops.add(it) }
                } catch (_: EOFException) {
                    // the last record was being written when the process died: everything before
                    // it is intact and that is the whole point of the format
                    break
                }
            }
        }
        wholeEnd = end; lengthWhenRead = length
        return ops
    }

    /** Where the last whole record ends, or -1 when this is not a page file. Walks the record headers only. */
    private fun scanWholeEnd(): Long {
        val length = file.length()
        if (length < HEADER_BYTES) return -1L
        RandomAccessFile(file, "r").use { f ->
            val magic = ByteArray(4); f.readFully(magic)
            if (String(magic) != MAGIC) return -1L
            var end = HEADER_BYTES.toLong()
            val head = ByteArray(RECORD_HEADER_BYTES)
            while (end + RECORD_HEADER_BYTES <= length) {
                f.seek(end); f.readFully(head)
                val len = (head[4].toInt() and 0xFF) or ((head[5].toInt() and 0xFF) shl 8) or
                    ((head[6].toInt() and 0xFF) shl 16) or ((head[7].toInt() and 0xFF) shl 24)
                if (len < 0 || len > MAX_RECORD || end + RECORD_HEADER_BYTES + len > length) break
                end += RECORD_HEADER_BYTES + len
            }
            return end
        }
    }

    private fun decode(type: Int, b: ByteArray): Op? {
        val r = LeReader(b)
        return when (type) {
            T_ADD -> {
                val id = r.long(); val tool = r.int(); val width = r.float(); val n = r.int()
                // in long arithmetic: a damaged count of 0x20000001 points wrapped to 4 here and passed
                if (n < 0 || n.toLong() * Stroke.STRIDE * 4 > r.remaining()) return null
                val pts = FloatArray(n * Stroke.STRIDE)
                for (i in pts.indices) pts[i] = r.float()
                Op.Add(Stroke.of(id, Tool.entries.getOrElse(tool) { Tool.PEN }, width, pts))
            }
            T_REMOVE -> {
                val n = r.int(); if (n < 0 || n.toLong() * 8 > r.remaining()) return null
                Op.Remove(LongArray(n) { r.long() })
            }
            T_TRANSFORM -> {
                val n = r.int(); if (n < 0 || n.toLong() * 8 + 36 > r.remaining()) return null
                val ids = LongArray(n) { r.long() }
                Op.Transform(ids, FloatArray(9) { r.float() })
            }
            T_TEXT_ADD -> {
                val id = r.long(); val x = r.float(); val y = r.float(); val w = r.float(); val size = r.float()
                val text = r.string() ?: return null
                // font and weight came later; a record without them is sans, regular
                val font = if (r.remaining() >= 8) r.int() else 0
                val bold = if (r.remaining() >= 4) r.int() != 0 else false
                Op.AddText(TextBox(id, x, y, w, text, size, font, bold))
            }
            T_TEXT_SET -> { val id = r.long(); val text = r.string() ?: return null; Op.SetText(id, text) }
            T_TEXT_STYLE -> {
                val id = r.long(); val size = r.float(); val font = r.int(); val bold = r.int() != 0
                Op.SetStyle(id, size, font, bold)
            }
            else -> null   // a record type from a newer version: skip it, keep the rest
        }
    }

    // ------------------------------------------------------------------ writing

    private fun ensureOpen(): DataOutputStream {
        out?.let { return it }
        val fresh = !file.exists() || file.length() < HEADER_BYTES
        if (fresh) file.parentFile?.mkdirs() else dropCutTail()
        val fos = FileOutputStream(file, !fresh)
        val o = DataOutputStream(BufferedOutputStream(fos, 8192))
        if (fresh) {
            o.write(MAGIC.toByteArray()); writeLE16(o, 1); writeLE16(o, 0); o.flush()
        }
        out = o; outFile = fos
        return o
    }

    /**
     * Before the first write of a session: whatever lies past the last whole record is taken off the file. It is a
     * record that was being written when the process died, or blank bytes a power cut left where one should be. The
     * reader stops there, so a record written after it could never be read again: every stroke of every later
     * session, in the file and lost (2026-10-01, found in the sweep; a long stroke is written in two pieces, and the
     * storage running full mid-record does the same). The end is the one [readAll] found when the file is still the
     * length it was then, else the headers are walked again.
     */
    private fun dropCutTail() {
        try {
            val length = file.length()
            val end = if (wholeEnd >= 0 && lengthWhenRead == length) wholeEnd else scanWholeEnd()
            if (end >= HEADER_BYTES && end < length) RandomAccessFile(file, "rw").use { it.setLength(end) }
        } catch (_: Exception) {}
    }

    /**
     * What has been written, onto the storage itself. An append reaches the system's memory, which outlives the app;
     * this is for what outlives the system: called when the page is left, so a power cut or a forced restart after
     * that cannot take the page's last strokes.
     */
    fun sync() { try { out?.flush(); outFile?.fd?.sync() } catch (_: Exception) {} }

    fun append(op: Op) {
        val body = encode(op) ?: return
        val o = ensureOpen()
        o.write(body.first); o.write(0); writeLE16(o, 0); writeLE32(o, body.second.size)
        o.write(body.second)
        o.flush()      // reaches the page cache, which is what survives the process dying
    }

    private fun encode(op: Op): Pair<Int, ByteArray>? = when (op) {
        is Op.Add -> {
            val s = op.stroke; val pts = s.packed()
            val w = LeWriter(8 + 4 + 4 + 4 + pts.size * 4)
            w.long(s.id); w.int(s.tool.ordinal); w.float(s.width); w.int(s.pointCount)
            for (f in pts) w.float(f)
            T_ADD to w.bytes()
        }
        is Op.Remove -> {
            val w = LeWriter(4 + op.ids.size * 8)
            w.int(op.ids.size); for (i in op.ids) w.long(i)
            T_REMOVE to w.bytes()
        }
        is Op.Transform -> {
            val w = LeWriter(4 + op.ids.size * 8 + 36)
            w.int(op.ids.size); for (i in op.ids) w.long(i); for (f in op.matrix) w.float(f)
            T_TRANSFORM to w.bytes()
        }
        is Op.AddText -> {
            val b = op.box; val t = b.text.toByteArray(Charsets.UTF_8)
            val w = LeWriter(8 + 16 + 4 + t.size + 8)
            w.long(b.id); w.float(b.x); w.float(b.y); w.float(b.width); w.float(b.size); w.bytes(t)
            w.int(b.font); w.int(if (b.bold) 1 else 0)
            T_TEXT_ADD to w.bytes()
        }
        is Op.SetStyle -> {
            val w = LeWriter(8 + 4 + 4 + 4)
            w.long(op.id); w.float(op.size); w.int(op.font); w.int(if (op.bold) 1 else 0)
            T_TEXT_STYLE to w.bytes()
        }
        is Op.SetText -> {
            val t = op.text.toByteArray(Charsets.UTF_8)
            val w = LeWriter(8 + 4 + t.size)
            w.long(op.id); w.bytes(t)
            T_TEXT_SET to w.bytes()
        }
    }

    fun close() { try { out?.flush(); out?.close() } catch (_: Exception) {}; out = null; outFile = null }

    /**
     * Rewrite the file as one Add per surviving stroke. Called when the history has grown well past
     * the page itself, which is what erasing and undoing a lot does.
     *
     * Writes a sibling and renames, so an interruption leaves the original untouched.
     */
    fun compact(live: Collection<Stroke>, texts: Collection<TextBox> = emptyList()) {
        close()
        val tmp = File(file.parentFile, file.name + ".compact")
        try {
            // A sibling left by a compaction that never finished is not this one's start: written after it, the page
            // came out as the leftover (strokes since erased) with the real page behind its cut end, unreadable
            // (2026-10-01, found in the sweep).
            tmp.delete()
            PageLog(tmp).use { fresh ->
                live.forEach { fresh.append(Op.Add(it)) }
                texts.forEach { fresh.append(Op.AddText(it)) }
                // on the storage before it takes the page's name: a rename can outlive a power cut that the
                // sibling's bytes did not, and the page would then be an empty file
                fresh.sync()
            }
            if (!tmp.renameTo(file)) { tmp.delete(); return }
            wholeEnd = -1L; lengthWhenRead = -1L
        } catch (_: Exception) { tmp.delete() }
    }

    inline fun <R> use(block: (PageLog) -> R): R = try { block(this) } finally { close() }

    /** True when the history has grown enough that [compact] is worth its write. */
    fun shouldCompact(liveStrokes: Int): Boolean =
        file.length() > 512 * 1024 && file.length() > (liveStrokes.toLong() + 1) * 3_000

    companion object {
        const val MAGIC = "INKP"
        const val HEADER_BYTES = 8
        /** Type, flags, two reserved bytes and the length, before every record's body. */
        private const val RECORD_HEADER_BYTES = 8
        private const val MAX_RECORD = 8 * 1024 * 1024
        private const val T_ADD = 1
        private const val T_REMOVE = 2
        private const val T_TRANSFORM = 3
        private const val T_TEXT_ADD = 4
        private const val T_TEXT_SET = 5
        private const val T_TEXT_STYLE = 6

        fun matrixOf(m: Matrix): FloatArray = FloatArray(9).also { m.getValues(it) }

        private fun writeLE16(o: DataOutputStream, v: Int) { o.write(v and 0xFF); o.write((v ushr 8) and 0xFF) }
        private fun writeLE32(o: DataOutputStream, v: Int) {
            o.write(v and 0xFF); o.write((v ushr 8) and 0xFF); o.write((v ushr 16) and 0xFF); o.write((v ushr 24) and 0xFF)
        }
        private fun readLE16(i: DataInputStream) = i.read() or (i.read() shl 8)
        private fun readLE32(i: DataInputStream) = i.read() or (i.read() shl 8) or (i.read() shl 16) or (i.read() shl 24)
    }
}

/** Little endian readers and writers over a byte array, so records can be sized before writing. */
private class LeWriter(size: Int) {
    private val b = ByteArray(size); private var p = 0
    fun int(v: Int) { b[p++] = v.toByte(); b[p++] = (v ushr 8).toByte(); b[p++] = (v ushr 16).toByte(); b[p++] = (v ushr 24).toByte() }
    fun long(v: Long) { int(v.toInt()); int((v ushr 32).toInt()) }
    fun float(v: Float) = int(java.lang.Float.floatToRawIntBits(v))
    /** Length-prefixed, so a reader can skip it without knowing the encoding. */
    fun bytes(v: ByteArray) { int(v.size); System.arraycopy(v, 0, b, p, v.size); p += v.size }
    fun bytes(): ByteArray = if (p == b.size) b else b.copyOf(p)
}

private class LeReader(private val b: ByteArray) {
    private var p = 0
    fun int(): Int {
        if (p + 4 > b.size) return 0
        val v = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or
                ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 3].toInt() and 0xFF) shl 24)
        p += 4; return v
    }
    fun long(): Long { val lo = int().toLong() and 0xFFFFFFFFL; val hi = int().toLong() and 0xFFFFFFFFL; return lo or (hi shl 32) }
    fun remaining(): Int = b.size - p
    fun float(): Float = java.lang.Float.intBitsToFloat(int())
    /** A length-prefixed UTF-8 string, or null if the record claims more bytes than it has. */
    fun string(): String? {
        val n = int()
        if (n < 0 || p + n > b.size) return null
        val s = String(b, p, n, Charsets.UTF_8); p += n; return s
    }
}
