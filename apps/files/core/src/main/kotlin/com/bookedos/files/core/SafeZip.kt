// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The default bounds on an archive: 10,000 entries and 1 GiB unpacked. */
data class ArchiveLimits(
    val maxEntries: Int = 10_000,
    val maxTotalBytes: Long = 1L shl 30,
    val maxNameBytes: Int = 1024,
    val maxDepth: Int = 64,
    /** Kept free while extracting, checked as it goes. */
    val reserveBytes: Long = LocalFileOps.RESERVE,
)

data class ZipItem(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val compressedSize: Long,
    val method: Int,
    val crc: Long,
    val localOffset: Long,
    val modified: Long,
)

/**
 * A ZIP reader that trusts nothing in the archive. It reads the central directory itself (so it sees the Unix mode
 * bits that mark a link, which java.util.zip hides) and refuses, before anything is written: more entries or more
 * declared bytes than [ArchiveLimits], absolute names, drive letters, backslashes, ".." or "." segments, empty
 * segments, duplicate names (ignoring case, as the card or shared storage would), a file and a folder of one name,
 * links, encryption, split archives and methods other than stored and deflate. While reading it counts what really
 * comes out: an entry that inflates past its declared size, or does not match its CRC, is refused (a zip bomb lies
 * about its sizes, and this is where the lie shows).
 */
class SafeZipReader(private val file: Path, private val limits: ArchiveLimits = ArchiveLimits()) : Closeable {

    private val ch: FileChannel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
    private val fileSize = ch.size()
    private var cdOffset = 0L
    val entries: List<ZipItem>
    val totalBytes: Long

    init {
        try {
            entries = readCentral()
            totalBytes = entries.sumOf { it.size }
        } catch (x: Exception) { ch.close(); throw x }
    }

    override fun close() = ch.close()

    private fun buf(at: Long, len: Int): ByteBuffer {
        if (at < 0 || len < 0 || at + len > fileSize) throw ZipRejectedException("Damaged zip")
        val b = ByteBuffer.allocate(len).order(ByteOrder.LITTLE_ENDIAN)
        var pos = at
        while (b.hasRemaining()) { val r = ch.read(b, pos); if (r < 0) throw ZipRejectedException("Damaged zip"); pos += r }
        b.flip(); return b
    }

    private fun u16(b: ByteBuffer) = b.short.toInt() and 0xFFFF
    private fun u32(b: ByteBuffer) = b.int.toLong() and 0xFFFFFFFFL

    private fun readCentral(): List<ZipItem> {
        if (fileSize < 22) throw ZipRejectedException("Not a zip")
        val tailLen = minOf(fileSize, 22L + 65535).toInt()
        val tail = buf(fileSize - tailLen, tailLen)
        var eocd = -1
        for (i in tailLen - 22 downTo 0) if (tail.getInt(i) == 0x06054b50) { eocd = i; break }
        if (eocd < 0) throw ZipRejectedException("Not a zip")
        tail.position(eocd + 4)
        val disk = u16(tail); val cdDisk = u16(tail)
        u16(tail)
        var count = u16(tail).toLong()
        var cdSize = u32(tail)
        cdOffset = u32(tail)
        if (disk != 0 || cdDisk != 0) throw ZipRejectedException("Split zip not supported")
        if (count == 0xFFFFL || cdOffset == 0xFFFFFFFFL || cdSize == 0xFFFFFFFFL) {
            // ZIP64: the locator sits just before the end record
            val locAt = fileSize - tailLen + eocd - 20
            val loc = buf(locAt, 20)
            if (loc.int != 0x07064b50) throw ZipRejectedException("Damaged zip")
            loc.int
            val z64At = loc.long
            val z = buf(z64At, 56)
            if (z.int != 0x06064b50) throw ZipRejectedException("Damaged zip")
            z.long; z.short; z.short; z.int; z.int
            z.long
            count = z.long; cdSize = z.long; cdOffset = z.long
        }
        if (count < 0 || count > limits.maxEntries) throw ZipRejectedException("Too many files in zip")
        if (cdSize < 0 || cdSize > 64L * 1024 * 1024 || cdOffset < 0 || cdOffset + cdSize > fileSize) throw ZipRejectedException("Damaged zip")
        val cd = buf(cdOffset, cdSize.toInt())
        val out = ArrayList<ZipItem>(count.toInt())
        val seen = HashMap<String, Boolean>()      // lowercased name -> is folder
        var total = 0L
        for (k in 0 until count) {
            if (cd.remaining() < 46 || cd.int != 0x02014b50) throw ZipRejectedException("Damaged zip")
            val madeBy = u16(cd); u16(cd)
            val flags = u16(cd); val method = u16(cd)
            val time = u16(cd); val date = u16(cd)
            val crc = u32(cd)
            var csize = u32(cd); var usize = u32(cd)
            val nameLen = u16(cd); val extraLen = u16(cd); val commentLen = u16(cd)
            u16(cd); u16(cd)
            val ext = u32(cd)
            var local = u32(cd)
            if (cd.remaining() < nameLen + extraLen + commentLen) throw ZipRejectedException("Damaged zip")
            if (nameLen > limits.maxNameBytes) throw ZipRejectedException("Name too long in zip")
            val nameBytes = ByteArray(nameLen).also { cd.get(it) }
            val extra = ByteArray(extraLen).also { cd.get(it) }
            cd.position(cd.position() + commentLen)
            // ZIP64 extra field: the values that did not fit, in order
            if (usize == 0xFFFFFFFFL || csize == 0xFFFFFFFFL || local == 0xFFFFFFFFL) {
                val e = ByteBuffer.wrap(extra).order(ByteOrder.LITTLE_ENDIAN)
                var found = false
                while (e.remaining() >= 4) {
                    val id = u16(e); val len = u16(e)
                    if (len > e.remaining()) break
                    if (id == 1) {
                        val f = e.slice().order(ByteOrder.LITTLE_ENDIAN); f.limit(len)
                        if (usize == 0xFFFFFFFFL) { if (f.remaining() < 8) break; usize = f.long }
                        if (csize == 0xFFFFFFFFL) { if (f.remaining() < 8) break; csize = f.long }
                        if (local == 0xFFFFFFFFL) { if (f.remaining() < 8) break; local = f.long }
                        found = true; break
                    }
                    e.position(e.position() + len)
                }
                if (!found) throw ZipRejectedException("Damaged zip")
            }
            if (flags and 1 != 0) throw ZipRejectedException("Encrypted zip not supported")
            if (method != 0 && method != 8) throw ZipRejectedException("Zip method not supported")
            val unix = (madeBy ushr 8) == 3
            if (unix && ((ext ushr 16) and 0xF000L) == 0xA000L) throw ZipRejectedException("Zip has links")
            val name = decodeName(nameBytes, flags and 0x800 != 0)
            val isDir = name.endsWith("/")
            checkName(name, isDir)
            val key = name.trimEnd('/').lowercase()
            if (seen.containsKey(key)) throw ZipRejectedException("Zip has the same name twice")
            seen[key] = isDir
            if (usize < 0 || csize < 0 || local < 0) throw ZipRejectedException("Damaged zip")
            if (isDir && usize != 0L) throw ZipRejectedException("Damaged zip")
            total += usize
            if (total < 0 || total > limits.maxTotalBytes) throw ZipRejectedException("Zip too large when unpacked")
            if (local + 30 + csize > cdOffset) throw ZipRejectedException("Damaged zip")
            out += ZipItem(name, isDir, usize, csize, method, crc, local, dosTime(date, time))
        }
        // a file and a folder of one name ("a" and "a/b") cannot both be made
        for (it in out) {
            val parts = it.name.trimEnd('/').split('/')
            for (d in 1 until parts.size) {
                val prefix = parts.subList(0, d).joinToString("/").lowercase()
                if (seen[prefix] == false) throw ZipRejectedException("Zip has a file and folder of one name")
            }
        }
        return out
    }

    private fun decodeName(b: ByteArray, utf8Flag: Boolean): String {
        val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        return try { dec.decode(ByteBuffer.wrap(b)).toString() } catch (x: CharacterCodingException) {
            if (utf8Flag) throw ZipRejectedException("Bad name in zip")
            String(b, Charsets.ISO_8859_1)
        }
    }

    private fun checkName(name: String, isDir: Boolean) {
        if (name.isEmpty() || name == "/") throw ZipRejectedException("Bad name in zip")
        if (name.startsWith("/") || name.contains('\\') || name.any { it.code == 0 }) throw ZipRejectedException("Unsafe name in zip")
        if (name.length >= 2 && name[1] == ':' && name[0].isLetter()) throw ZipRejectedException("Unsafe name in zip")
        val parts = (if (isDir) name.dropLast(1) else name).split('/')
        if (parts.size > limits.maxDepth) throw ZipRejectedException("Zip too deep")
        for (s in parts) {
            if (s.isEmpty() || s == "." || s == "..") throw ZipRejectedException("Unsafe name in zip")
            if (s.toByteArray(Charsets.UTF_8).size > 255) throw ZipRejectedException("Name too long in zip")
            if (s.startsWith(LocalFileOps.PART_MARK) || s == LocalTrash.DIR) throw ZipRejectedException("Unsafe name in zip")
        }
    }

    private fun dosTime(date: Int, time: Int): Long = try {
        java.time.LocalDateTime.of(((date shr 9) and 0x7F) + 1980, ((date shr 5) and 0x0F).coerceIn(1, 12), (date and 0x1F).coerceIn(1, 28),
            ((time shr 11) and 0x1F).coerceIn(0, 23), ((time shr 5) and 0x3F).coerceIn(0, 59), ((time shl 1) and 0x3E).coerceIn(0, 59))
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    } catch (_: Exception) { 0L }

    /** The entry's bytes. Throws as soon as more come out than declared, and at the end if the count or CRC is wrong. */
    fun open(e: ZipItem): InputStream {
        if (e.isDir) throw IOException("folder")
        val lh = buf(e.localOffset, 30)
        if (lh.int != 0x04034b50) throw ZipRejectedException("Damaged zip")
        lh.position(26)
        val n = u16(lh); val x = u16(lh)
        val localName = buf(e.localOffset + 30, n).let { b -> ByteArray(n).also { b.get(it) } }
        if (decodeName(localName, false) != e.name && String(localName, Charsets.UTF_8) != e.name) throw ZipRejectedException("Damaged zip")
        val start = e.localOffset + 30 + n + x
        if (start + e.compressedSize > cdOffset) throw ZipRejectedException("Damaged zip")
        val raw = ChannelSlice(ch, start, e.compressedSize)
        val body: InputStream = if (e.method == 0) raw else InflaterInputStream(raw, Inflater(true), 64 * 1024)
        return Checked(body, e)
    }

    /** Inflates every entry to the end (CRC and size checked), writing nothing. */
    fun verifyAll(cancel: CancelToken? = null) {
        val buf = ByteArray(64 * 1024)
        for (e in entries) if (!e.isDir) open(e).use { s -> while (s.read(buf) >= 0) { if (cancel?.cancelled == true) throw CancelledException() } }
    }

    private class ChannelSlice(private val ch: FileChannel, private var pos: Long, private var left: Long) : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = minOf(len.toLong(), left).toInt()
            val r = ch.read(ByteBuffer.wrap(b, off, n), pos)
            if (r <= 0) throw ZipRejectedException("Damaged zip")
            pos += r; left -= r; return r
        }
    }

    private class Checked(private val inner: InputStream, private val e: ZipItem) : InputStream() {
        private val crc = CRC32(); private var count = 0L; private var ended = false
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (ended) return -1
            val r = try { inner.read(b, off, len) } catch (x: java.util.zip.ZipException) { throw ZipRejectedException("Damaged zip") }
            if (r < 0) {
                ended = true
                if (count != e.size || crc.value != e.crc) throw ZipRejectedException("Damaged zip")
                return -1
            }
            count += r
            if (count > e.size) throw ZipRejectedException("Zip entry larger than it says")
            crc.update(b, off, r)
            return r
        }
        override fun close() = inner.close()
    }
}

/** A zip seen as folders: the children of a folder path ("" for the top), with folders the archive only implies. */
class ZipTree(entries: List<ZipItem>) {
    data class Node(val name: String, val path: String, val isDir: Boolean, val size: Long, val modified: Long, val item: ZipItem?)

    private val children = HashMap<String, LinkedHashMap<String, Node>>()

    init {
        for (e in entries) {
            val parts = e.name.trimEnd('/').split('/')
            var parent = ""
            for ((i, part) in parts.withIndex()) {
                val path = if (parent.isEmpty()) part else "$parent/$part"
                val last = i == parts.size - 1
                val map = children.getOrPut(parent) { LinkedHashMap() }
                if (last) map[part.lowercase()] = Node(part, path, e.isDir, e.size, e.modified, e)
                else map.getOrPut(part.lowercase()) { Node(part, path, true, 0, 0, null) }
                parent = path
            }
        }
    }

    fun list(folder: String): List<Node> = children[folder.trimEnd('/')]?.values?.sortedWith(compareBy<Node>({ !it.isDir }, { it.name.lowercase() })) ?: emptyList()
}

/**
 * Unpacks a checked archive into a staging folder of its own (the engine gives it its real name afterwards). Every
 * target is checked once more to sit inside the staging folder, bytes are counted against the limit as they are
 * written, and free space is checked as it goes. On any failure the caller removes the staging folder.
 */
class ZipExtractor(private val limits: ArchiveLimits = ArchiveLimits(), private val space: SpaceProbe = SpaceProbe.REAL, private val fault: FaultHook = FaultHook.NONE) {

    fun extractInto(zip: Path, staging: Path, cancel: CancelToken = CancelToken()) {
        SafeZipReader(zip, limits).use { r ->
            val parent = staging.parent
            if (space.usable(parent) - limits.reserveBytes < r.totalBytes) throw NoSpaceException()
            Files.createDirectory(staging)
            val root = staging.toAbsolutePath().normalize()
            var written = 0L; var sinceCheck = 0L
            val buf = ByteArray(64 * 1024)
            for (e in r.entries) {
                if (cancel.cancelled) throw CancelledException()
                val target = root.resolve(e.name.trimEnd('/')).normalize()
                if (!target.startsWith(root) || target == root) throw ZipRejectedException("Unsafe name in zip")
                fault.at(Point.BEFORE, Stage.EXTRACT_ENTRY, target)
                if (e.isDir) { Files.createDirectories(target); continue }
                Files.createDirectories(target.parent)
                r.open(e).use { input ->
                    Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            written += n; sinceCheck += n
                            if (written > limits.maxTotalBytes) throw ZipRejectedException("Zip too large when unpacked")
                            out.write(buf, 0, n)
                            if (sinceCheck >= 4L * 1024 * 1024) {
                                sinceCheck = 0
                                if (cancel.cancelled) throw CancelledException()
                                if (space.usable(parent) < limits.reserveBytes) throw NoSpaceException()
                            }
                        }
                    }
                }
                if (e.modified > 0) Files.setLastModifiedTime(target, java.nio.file.attribute.FileTime.fromMillis(e.modified))
                fault.at(Point.AFTER, Stage.EXTRACT_ENTRY, target)
            }
        }
    }
}

/** Writes a zip of files and folders. Links are left out, never followed. */
class ZipCompressor(private val fault: FaultHook = FaultHook.NONE, private val space: SpaceProbe = SpaceProbe.REAL) {

    fun write(sources: List<Path>, out: Path, cancel: CancelToken = CancelToken()) {
        val names = HashSet<String>()
        FileChannel.open(out, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { fc ->
            val os = java.nio.channels.Channels.newOutputStream(fc)
            ZipOutputStream(os).use { zip ->
                for (s in sources) add(zip, s, s.fileName.toString(), names, cancel, out)
                zip.finish(); zip.flush()
                fc.force(true)
            }
        }
    }

    private fun add(zip: ZipOutputStream, p: Path, name: String, names: MutableSet<String>, cancel: CancelToken, out: Path) {
        if (cancel.cancelled) throw CancelledException()
        val s = Stat.of(p) ?: return
        if (s.isLink) return
        if (!names.add(name.lowercase())) return
        if (s.isDir) {
            zip.putNextEntry(ZipEntry("$name/").apply { time = s.modified }); zip.closeEntry()
            val kids = Files.newDirectoryStream(p).use { it.toList() }.sortedBy { it.fileName.toString() }
            for (k in kids) add(zip, k, "$name/${k.fileName}", names, cancel, out)
        } else if (s.isFile) {
            if (space.usable(out.parent) - LocalFileOps.RESERVE < s.size) throw NoSpaceException()
            fault.at(Point.BEFORE, Stage.ZIP_WRITE, p)
            zip.putNextEntry(ZipEntry(name).apply { time = s.modified })
            FileChannel.open(p, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { fc ->
                java.nio.channels.Channels.newInputStream(fc).use { copy(it, zip, cancel) }
            }
            zip.closeEntry()
        }
    }

    private fun copy(i: InputStream, o: OutputStream, cancel: CancelToken) {
        val b = ByteArray(64 * 1024)
        while (true) { if (cancel.cancelled) throw CancelledException(); val n = i.read(b); if (n < 0) break; o.write(b, 0, n) }
    }
}
