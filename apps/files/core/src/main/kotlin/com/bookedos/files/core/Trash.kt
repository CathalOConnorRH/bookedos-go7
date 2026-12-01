// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/** One thing in Trash. [originalPath] is relative to the volume root; null when its manifest entry was lost. */
data class TrashEntry(
    val id: String,
    val originalPath: String?,
    val name: String,
    val size: Long,
    val time: Long,
    val operation: String,
    val isDir: Boolean,
)

/** The manifest entry, one small text file per item, written whole and renamed into place. */
object TrashManifest {
    fun format(e: TrashEntry): String = buildString {
        append("v=1\n")
        append("path=").append(enc(e.originalPath ?: "")).append('\n')
        append("name=").append(enc(e.name)).append('\n')
        append("size=").append(e.size).append('\n')
        append("time=").append(e.time).append('\n')
        append("op=").append(enc(e.operation)).append('\n')
        append("dir=").append(if (e.isDir) 1 else 0).append('\n')
    }

    fun parse(id: String, text: String): TrashEntry? {
        val m = text.lineSequence().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        if (m["v"] != "1") return null
        val path = m["path"]?.let { dec(it) } ?: return null
        val name = m["name"]?.let { dec(it) } ?: return null
        return TrashEntry(id, path.ifEmpty { null }, name, m["size"]?.toLongOrNull() ?: 0, m["time"]?.toLongOrNull() ?: 0,
            m["op"]?.let { dec(it) } ?: "", m["dir"] == "1")
    }

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
    private fun dec(s: String) = URLDecoder.decode(s, Charsets.UTF_8)
}

/**
 * Trash on one volume: `<root>/.bookedos-trash/files/<id>` holds the item and `info/<id>.info` its manifest entry.
 * Putting something in Trash is a rename on the same volume, so nothing is copied and nothing can be half-moved.
 * The manifest entry is written first; an entry with no item (the move never happened) is dropped by [reconcile],
 * an item with no entry is listed under its id with no original place. Restore never overwrites: a taken name gets
 * "name (2)". Nothing is ever purged by time; only Delete forever and Empty trash remove anything.
 */
class LocalTrash(val volumeRoot: Path, private val fault: FaultHook = FaultHook.NONE, private val clock: () -> Long = System::currentTimeMillis) {

    val dir: Path = volumeRoot.resolve(DIR)
    val files: Path = dir.resolve("files")
    val info: Path = dir.resolve("info")

    private fun ensure() {
        Files.createDirectories(files); Files.createDirectories(info)
        val nomedia = dir.resolve(".nomedia")
        if (!Files.exists(nomedia)) try { Files.createFile(nomedia) } catch (_: IOException) {}
    }

    fun newId(): String {
        val r = ByteArray(4).also { RANDOM.nextBytes(it) }
        return "${clock()}-${Hash.hex(r)}"
    }

    private fun infoFile(id: String) = info.resolve("$id.info")

    /** Moves [p] (on this volume) into Trash under [id]. */
    fun put(p: Path, operation: String, id: String = newId()): TrashEntry {
        val n = p.toAbsolutePath().normalize()
        require(n.startsWith(volumeRoot) && n != volumeRoot) { "not on this volume" }
        val s = Stat.of(n) ?: throw FilesException("Not found")
        ensure()
        val e = TrashEntry(id, volumeRoot.relativize(n).toString(), n.fileName.toString(),
            if (s.isDir && !s.isLink) Tree.size(n) else s.size, clock(), operation, s.isDir && !s.isLink)
        fault.at(Point.BEFORE, Stage.TRASH_INFO, n)
        writeInfo(e)
        fault.at(Point.AFTER, Stage.TRASH_INFO, n)
        try {
            fault.at(Point.BEFORE, Stage.TRASH_MOVE, n)
            Files.move(n, files.resolve(id), LinkOption.NOFOLLOW_LINKS)
            fault.at(Point.AFTER, Stage.TRASH_MOVE, n)
        } catch (x: IOException) {
            if (Files.exists(n, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(infoFile(id))
            throw x
        }
        return e
    }

    private fun writeInfo(e: TrashEntry) {
        val tmp = info.resolve("${e.id}.info.tmp")
        Files.write(tmp, TrashManifest.format(e).toByteArray(Charsets.UTF_8))
        Files.move(tmp, infoFile(e.id), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun has(id: String): Boolean = Files.exists(files.resolve(id), LinkOption.NOFOLLOW_LINKS)

    fun entry(id: String): TrashEntry? {
        val obj = files.resolve(id)
        val s = Stat.of(obj) ?: return null
        val f = infoFile(id)
        val parsed = if (Files.exists(f)) try { TrashManifest.parse(id, String(Files.readAllBytes(f), Charsets.UTF_8)) } catch (_: IOException) { null } else null
        return parsed ?: TrashEntry(id, null, id, if (s.isDir) Tree.size(obj) else s.size, s.modified, "", s.isDir && !s.isLink)
    }

    /** Newest first. */
    fun list(): List<TrashEntry> {
        if (!Files.isDirectory(files)) return emptyList()
        val out = ArrayList<TrashEntry>()
        Files.newDirectoryStream(files).use { ds -> for (c in ds) entry(c.fileName.toString())?.let { out += it } }
        return out.sortedByDescending { it.time }
    }

    fun totalSize(): Long = list().sumOf { it.size }

    /** Puts an item back where it came from, never over anything: a taken name gets "name (2)". Returns where it went. */
    fun restore(id: String): Path {
        val e = entry(id) ?: throw FilesException("Not in Trash")
        val wanted = (e.originalPath?.let { volumeRoot.resolve(it).normalize() } ?: volumeRoot.resolve(e.name)).let {
            if (!it.startsWith(volumeRoot) || it == volumeRoot || volumeRoot.relativize(it).getName(0).toString() == DIR) volumeRoot.resolve(e.name) else it
        }
        val parent = wanted.parent
        Files.createDirectories(parent)
        val realRoot = volumeRoot.toRealPath()
        if (!parent.toRealPath().startsWith(realRoot)) throw PolicyException("Link leaves storage")
        val name = ConflictPolicy.keepBothName(wanted.fileName.toString(), e.isDir) { Files.exists(parent.resolve(it), LinkOption.NOFOLLOW_LINKS) }
        val target = parent.resolve(name)
        fault.at(Point.BEFORE, Stage.RESTORE, target)
        Files.move(files.resolve(id), target, LinkOption.NOFOLLOW_LINKS)
        fault.at(Point.AFTER, Stage.RESTORE, target)
        Files.deleteIfExists(infoFile(id))
        return target
    }

    fun deleteForever(id: String, cancel: CancelToken? = null) {
        val obj = files.resolve(id)
        fault.at(Point.BEFORE, Stage.DELETE_FOREVER, obj)
        Tree.delete(obj, cancel)
        fault.at(Point.AFTER, Stage.DELETE_FOREVER, obj)
        Files.deleteIfExists(infoFile(id))
    }

    /** Drops manifest entries whose item is gone and half-written entries. */
    fun reconcile() {
        if (!Files.isDirectory(info)) return
        Files.newDirectoryStream(info).use { ds ->
            for (f in ds) {
                val n = f.fileName.toString()
                when {
                    n.endsWith(".info.tmp") -> Files.deleteIfExists(f)
                    n.endsWith(".info") && !has(n.removeSuffix(".info")) -> Files.deleteIfExists(f)
                }
            }
        }
    }

    companion object {
        const val DIR = ".bookedos-trash"
        private val RANDOM = SecureRandom()
    }
}
