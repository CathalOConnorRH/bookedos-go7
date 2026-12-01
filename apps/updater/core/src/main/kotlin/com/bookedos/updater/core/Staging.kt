// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import io.airlift.compress.zstd.ZstdInputStream
import java.io.IOException
import java.io.InputStream

/**
 * The USB handoff's staging folder (docs/specs/UPDATES.md, "Updating over USB"). A computer with adb (the web updater
 * page) puts the payload there as numbered 16 MiB chunk files, plus the key list and the feed it got them from:
 *
 *     /data/local/tmp/bookedos-staging/<id>/keys.json, feed.json, chunk-0000, chunk-0001, ...
 *
 * A chunk is pushed under a temporary name (chunk-0001.part) and renamed when complete, so a cable pulled mid-chunk
 * costs at most that chunk. The folder is the shell user's (adb push can write there; nothing new in the security
 * policy); the root engine reads it and trusts none of it: the envelopes are checked as for any update, and the
 * chunks, joined, must have exactly the size and SHA-256 the signed feed names. [id] is the release's build and the
 * start of its hash, so the same offer always has the same folder and a transfer can go on after a reconnect.
 */
object Staging {
    const val CHUNK = 16L shl 20
    const val ROOT = "/data/local/tmp/bookedos-staging"
    const val KEYS = "keys.json"
    const val FEED = "feed.json"
    val ID = Regex("[0-9]{1,12}-[0-9a-f]{12}")

    fun id(r: Release): String = "${r.build}-${r.sha256.take(12)}"

    fun chunkName(n: Int): String = String.format(java.util.Locale.US, "chunk-%04d", n)

    /** The size of each chunk of a payload of [total] bytes: all [chunk] but the last. */
    fun sizes(total: Long, chunk: Long = CHUNK): List<Long> {
        require(total > 0)
        val n = ((total + chunk - 1) / chunk).toInt()
        return (0 until n).map { i -> if (i < n - 1) chunk else total - chunk * (n - 1) }
    }

    /**
     * The staged payload for [r]: chunk-0000 ... opened through [open] (a missing or unusable file gives size -1),
     * each of the planned size, none beyond the plan. A chunk still being pushed (chunk-0003.part) is not looked at.
     */
    fun payload(r: Release, open: (String) -> Engine.Source, chunk: Long = CHUNK): Engine.Source {
        val n = sizes(r.size, chunk).size
        val chunks = (0 until n).map { open(chunkName(it)) }
        if (open(chunkName(n)).size >= 0) throw Refused("The staged update has more parts than the update list allows")
        return join(chunks, r.size, chunk)
    }

    /**
     * The chunks as one payload of [total] bytes. Refused when one is missing or has another size than the plan says;
     * the joined bytes are then hashed as they are copied (Engine), like a download.
     */
    fun join(chunks: List<Engine.Source>, total: Long, chunk: Long = CHUNK): Engine.Source {
        val plan = sizes(total, chunk)
        if (chunks.size < plan.size || chunks.take(plan.size).any { it.size < 0 }) throw Refused("Part of the update has not arrived yet")
        if (chunks.size > plan.size) throw Refused("The staged update has more parts than the update list allows")
        for ((i, c) in chunks.withIndex()) if (c.size != plan[i]) throw Refused("Part ${i + 1} of the update has the wrong size")
        return Engine.Source(total) { Joined(chunks) }
    }

    /** The chunks one after the other, each opened only when the one before it has ended. */
    private class Joined(private val parts: List<Engine.Source>) : InputStream() {
        private var next = 0
        private var current: InputStream? = null

        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (true) {
                val c = current ?: (if (next < parts.size) parts[next++].open().also { current = it } else return -1)
                val n = c.read(b, off, len)
                if (n >= 0) return n
                c.close(); current = null
            }
        }

        override fun close() { current?.close(); current = null; next = parts.size }
    }
}

/**
 * A whole-system payload is a zstd frame of the raw ext4 image. The engine unpacks it as it streams it into the spare:
 * memory is bounded by the decoder's window (at most 8 MiB, refused above that) and the output by the signed
 * unpacked_size: a byte more is a refusal, never written. Anything the decoder cannot read is a refusal too.
 */
object Unpack {
    fun zstd(input: InputStream, unpackedSize: Long): InputStream = Bounded(ZstdInputStream(input), unpackedSize)

    private class Bounded(private val inner: InputStream, private val limit: Long) : InputStream() {
        private var count = 0L

        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (count >= limit) {
                // at the limit: anything more is a system larger than the update list says
                if (decode { inner.read() } >= 0) throw Refused("The new system unpacks larger than the update list says")
                return -1
            }
            val n = decode { inner.read(b, off, minOf(len.toLong(), limit - count).toInt()) }
            if (n > 0) count += n
            return n
        }

        private fun decode(f: () -> Int): Int = try { f() } catch (e: IOException) { throw e } catch (e: RuntimeException) {
            throw Refused("The new system cannot be unpacked (${e.message ?: e.javaClass.simpleName})")
        }

        override fun close() = inner.close()
    }
}
