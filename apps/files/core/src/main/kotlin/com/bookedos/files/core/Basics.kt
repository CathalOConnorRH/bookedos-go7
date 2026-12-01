// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The points where the engine can be stopped by a test: before and after every stage that changes something on disk.
 * A test hook throws there (an IOException for a failure the engine must handle, or an Error that stands for the
 * process dying, which the engine does not catch), and the journal plus the files are then checked.
 */
enum class Stage { MKDIR, COPY_OPEN, COPY_CHUNK, COPY_FLUSH, COPY_VERIFY, PUBLISH, RENAME, DELETE_SOURCE, RMDIR_SOURCE,
    TRASH_INFO, TRASH_MOVE, RESTORE, DELETE_FOREVER, EXTRACT_ENTRY, ZIP_WRITE }

enum class Point { BEFORE, AFTER }

fun interface FaultHook {
    fun at(point: Point, stage: Stage, path: Path?)

    companion object { val NONE = FaultHook { _, _, _ -> } }
}

/** Cancel asks the job to stop at the next safe place: mid-copy of a file, or before the next step that removes anything. */
class CancelToken {
    private val flag = AtomicBoolean(false)
    fun cancel() = flag.set(true)
    val cancelled: Boolean get() = flag.get()
}

/** Free space on the volume holding a path. Tests replace it to simulate a nearly full card. */
fun interface SpaceProbe {
    fun usable(path: Path): Long

    companion object {
        val REAL = SpaceProbe { p ->
            var q: Path? = p
            while (q != null && !Files.exists(q, LinkOption.NOFOLLOW_LINKS)) q = q.parent
            // File.usableSpace (statvfs) rather than FileStore, which Android's java.nio does not fully carry
            if (q == null) 0L else q.toFile().usableSpace
        }
    }
}

/** A refusal or failure the user is shown in a few words. [message] is that text. */
open class FilesException(message: String, cause: Throwable? = null) : IOException(message, cause)
class PolicyException(message: String) : FilesException(message)
class NoSpaceException(message: String = "Not enough space") : FilesException(message)
class SourceChangedException(message: String = "Source changed while copying") : FilesException(message)
class VerifyException(message: String = "Copy did not match") : FilesException(message)
class CancelledException : FilesException("Cancelled")
class ZipRejectedException(message: String) : FilesException(message)

object Hash {
    fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")
    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    /** Reads to the end, returning the SHA-256 hex and the byte count. */
    fun of(input: InputStream, cancel: CancelToken? = null): Pair<String, Long> {
        val md = sha256(); val buf = ByteArray(BUFFER); var n = 0L
        while (true) {
            if (cancel?.cancelled == true) throw CancelledException()
            val r = input.read(buf); if (r < 0) break
            md.update(buf, 0, r); n += r
        }
        return hex(md.digest()) to n
    }

    fun of(p: Path, cancel: CancelToken? = null): Pair<String, Long> = Files.newInputStream(p).use { of(it, cancel) }

    const val BUFFER = 256 * 1024
}

/** What the engine knows of a file without following a link. */
data class Stat(val size: Long, val modified: Long, val isDir: Boolean, val isFile: Boolean, val isLink: Boolean, val key: Any?) {
    /** The same file, unchanged, as far as size, time and identity can tell. */
    fun same(o: Stat): Boolean = size == o.size && modified == o.modified && isFile == o.isFile && (key == null || o.key == null || key == o.key)

    companion object {
        fun of(p: Path): Stat? = try {
            val a = Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            Stat(a.size(), a.lastModifiedTime().toMillis(), a.isDirectory, a.isRegularFile, a.isSymbolicLink, a.fileKey())
        } catch (_: IOException) { null }
    }
}

/** Sizes as the system's storage page writes them: decimal, KB, MB, GB. */
object Sizes {
    fun format(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes / 1000.0; var i = 0
        while (v >= 1000 && i < units.size - 1) { v /= 1000; i++ }
        val s = if (v < 10) "%.1f".format(java.util.Locale.US, v) else "%.0f".format(java.util.Locale.US, v)
        return "${s.removeSuffix(".0")} ${units[i]}"
    }

    fun items(n: Int): String = if (n == 1) "1 item" else "$n items"
}

/** Removes a tree without following links: a link is removed, never what it points to. */
object Tree {
    fun delete(p: Path, cancel: CancelToken? = null) {
        val s = Stat.of(p) ?: return
        if (s.isDir && !s.isLink) {
            Files.newDirectoryStream(p).use { ds -> for (c in ds) { if (cancel?.cancelled == true) throw CancelledException(); delete(c, cancel) } }
        }
        Files.deleteIfExists(p)
    }

    /** Total bytes of regular files, not following links, stopping at [cap] entries. */
    fun size(p: Path, cap: Int = 200_000): Long {
        var total = 0L; var seen = 0
        fun walk(q: Path) {
            if (seen++ > cap) return
            val s = Stat.of(q) ?: return
            if (s.isLink) return
            if (s.isFile) total += s.size
            else if (s.isDir) try { Files.newDirectoryStream(q).use { ds -> for (c in ds) walk(c) } } catch (_: IOException) {}
        }
        walk(p); return total
    }
}
