// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.dict

import java.io.Closeable
import java.io.IOException
import java.util.zip.Inflater

/**
 * Bytes read at a position: a dictionary file on the app's own storage, or one in the user's folder that the storage
 * framework hands over as a file descriptor. Nothing is read that is not asked for.
 */
interface Positional : Closeable {
    /** Reads up to [len] bytes at [pos] into [buf] at [off]; how many were read, -1 at the end. */
    fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int

    /** Exactly [len] bytes at [pos], or an IOException when the file ends first. */
    fun readFully(pos: Long, len: Int): ByteArray {
        val out = ByteArray(len)
        var n = 0
        while (n < len) {
            val r = read(pos + n, out, n, len - n)
            if (r < 0) throw IOException("the file ends at ${pos + n}, before ${pos + len}")
            n += r
        }
        return out
    }
}

class FilePositional(file: java.io.File) : Positional {
    private val f = java.io.RandomAccessFile(file, "r")
    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int { f.seek(pos); return f.read(buf, off, len) }
    override fun close() = f.close()
}

class ChannelPositional(private val ch: java.nio.channels.FileChannel, private val owner: Closeable) : Positional {
    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int = ch.read(java.nio.ByteBuffer.wrap(buf, off, len), pos)
    override fun close() { ch.close(); owner.close() }
}

/**
 * A StarDict .dict.dz read in place. The format is dictzip: gzip whose header carries a random-access field ("RA": a
 * version, the chunk length, the chunk count, then each chunk's compressed size), with the text compressed in chunks of
 * that length, each flushed so it inflates on its own. A definition lies in one chunk, sometimes two, so a lookup
 * inflates about 60 KB instead of the whole file.
 *
 * The whole file used to be inflated into the heap on the first Define and kept for the life of the process: GCIDE's
 * 34 MB inflate to 160 MB (the dictzip header of the owner's copy: 2,747 chunks of 58,315 bytes), with a peak near 460 MB
 * while the buffer doubled, and a second big dictionary ran the heap out and the app with it.
 */
class DictZip private constructor(
    /** Uncompressed bytes per chunk. */
    val chunkLength: Int,
    /** Where each chunk starts in the file, and after the last, where the last one ends. */
    private val starts: LongArray,
) {
    val chunks: Int get() = starts.size - 1

    /** The [length] uncompressed bytes at [offset], inflated from only the chunks they lie in. */
    fun read(src: Positional, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val first = (offset / chunkLength).toInt()
        val last = ((offset + length - 1) / chunkLength).toInt()
        if (offset < 0 || last >= chunks) throw IOException("bytes $offset..${offset + length} are past the dictionary's end")
        val text = ByteArray((last - first + 1) * chunkLength)
        var filled = 0
        val inflater = Inflater(true)
        try {
            for (c in first..last) {
                val packed = src.readFully(starts[c], (starts[c + 1] - starts[c]).toInt())
                inflater.reset(); inflater.setInput(packed)
                val start = filled
                // each chunk ends in a flush (or the stream's end): inflating stops when its input is used up
                while (!inflater.finished() && !inflater.needsInput() && filled < text.size) {
                    val n = inflater.inflate(text, filled, text.size - filled)
                    if (n == 0 && inflater.needsDictionary()) throw IOException("chunk $c needs a preset dictionary")
                    filled += n
                    if (n == 0 && !inflater.needsInput() && !inflater.finished()) break
                }
                // every chunk but the last is exactly chunkLength long; one that is not means the offsets are wrong
                if (c < last && filled - start != chunkLength) throw IOException("chunk $c inflated to ${filled - start} bytes, not $chunkLength")
            }
        } finally { inflater.end() }
        val from = (offset - first.toLong() * chunkLength).toInt()
        if (from + length > filled) throw IOException("bytes $offset..${offset + length} are past the dictionary's end")
        return text.copyOfRange(from, from + length)
    }

    companion object {
        private const val FHCRC = 2; private const val FEXTRA = 4; private const val FNAME = 8; private const val FCOMMENT = 16

        /**
         * The chunk table from a dictzip's header, or null when [src] is gzip without one (plain gzip still inflates, but
         * only from the start: the caller then streams to the definition and keeps nothing).
         */
        fun open(src: Positional): DictZip? {
            val head = ByteArray(12)
            if (src.read(0, head, 0, 10) < 10) return null
            if (u8(head, 0) != 0x1f || u8(head, 1) != 0x8b || u8(head, 2) != 8) throw IOException("not a gzip file")
            val flags = u8(head, 3)
            if (flags and FEXTRA == 0) return null
            val xlen = u16(src.readFully(10, 2), 0)
            val extra = src.readFully(12, xlen)
            var p = 0
            var chLen = 0; var sizes: IntArray? = null
            while (p + 4 <= xlen) {
                val si1 = u8(extra, p); val si2 = u8(extra, p + 1); val len = u16(extra, p + 2)
                if (p + 4 + len > xlen) break
                if (si1 == 'R'.code && si2 == 'A'.code && len >= 6) {
                    // VER, CHLEN, CHCNT, then CHCNT compressed sizes, all 16-bit little-endian
                    chLen = u16(extra, p + 6)
                    val count = u16(extra, p + 8)
                    if (6 + count * 2 <= len) sizes = IntArray(count) { u16(extra, p + 10 + it * 2) }
                }
                p += 4 + len
            }
            if (sizes == null || chLen <= 0) return null
            // after the extra field: a file name and a comment, each ended by a zero byte, then a header CRC
            var pos = 12L + xlen
            if (flags and FNAME != 0) pos = afterZero(src, pos)
            if (flags and FCOMMENT != 0) pos = afterZero(src, pos)
            if (flags and FHCRC != 0) pos += 2
            val starts = LongArray(sizes.size + 1)
            starts[0] = pos
            for (i in sizes.indices) starts[i + 1] = starts[i] + sizes[i]
            return DictZip(chLen, starts)
        }

        private fun afterZero(src: Positional, from: Long): Long {
            val b = ByteArray(256)
            var pos = from
            while (true) {
                val n = src.read(pos, b, 0, b.size)
                if (n <= 0) throw IOException("the gzip header does not end")
                for (i in 0 until n) if (b[i].toInt() == 0) return pos + i + 1
                pos += n
            }
        }

        private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
        private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    }
}
