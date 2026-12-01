// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import java.io.InputStream
import java.io.OutputStream

/** Everything a place can be asked to do. */
enum class Action { OPEN, OPEN_WITH, SHARE, NEW_FOLDER, RENAME, COPY, MOVE, TRASH, DELETE_PERMANENT, REPLACE, PROPERTIES, COMPRESS, EXTRACT, BOOKMARK }

/**
 * What a storage provider says it can do (SAF document flags), and whether a written file can be read back.
 * [recoverableDelete]: a delete that can be undone. No SAF provider offers one, so Trash is never offered there.
 */
data class ProviderCaps(
    val write: Boolean,
    val createFolder: Boolean,
    val rename: Boolean,
    val delete: Boolean,
    val reread: Boolean,
    val recoverableDelete: Boolean = false,
    val nativeMove: Boolean = false,
)

/**
 * The two capability contracts (plan R1). Local, with All files access: the journal, staged copies checked by
 * SHA-256, rename moves, Replace through Trash, and Trash. Selected folders (SAF): only what the provider can do
 * safely. Move needs a native move or (re-read and delete); Replace needs rename, re-read and a recoverable delete;
 * Trash needs a recoverable delete. Where those are missing Copy is offered instead, and a delete is permanent and
 * labelled so.
 */
object ActionPolicy {

    fun local(inTrash: Boolean = false): Set<Action> = if (inTrash) setOf(Action.PROPERTIES, Action.DELETE_PERMANENT)
        else Action.values().toSet() - Action.DELETE_PERMANENT

    fun saf(c: ProviderCaps): Set<Action> {
        val s = mutableSetOf(Action.OPEN, Action.OPEN_WITH, Action.SHARE, Action.COPY, Action.PROPERTIES, Action.BOOKMARK)
        if (c.createFolder) s += Action.NEW_FOLDER
        if (c.rename) s += Action.RENAME
        if (c.nativeMove || (c.reread && c.delete)) s += Action.MOVE
        if (c.rename && c.reread && c.recoverableDelete) s += Action.REPLACE
        if (c.recoverableDelete) s += Action.TRASH
        if (c.delete && !c.recoverableDelete) s += Action.DELETE_PERMANENT
        return s
    }

    /** Copy into a provider: possible when it can be written at all. */
    fun canCopyInto(c: ProviderCaps) = c.write
}

/** A provider's folder tree, as much of it as a copy needs. The app implements it over DocumentsContract. */
interface TreeBackend {
    val caps: ProviderCaps
    fun exists(parent: String, name: String): Boolean
    fun createFile(parent: String, name: String, mime: String): String
    fun createFolder(parent: String, name: String): String
    fun openWrite(doc: String): OutputStream
    fun openRead(doc: String): InputStream
    /** Returns the document's id after the rename (a provider may change it). */
    fun rename(doc: String, name: String): String
    fun delete(doc: String)
}

/**
 * A local folder seen as a [TreeBackend] (documents are paths), so a copy from a provider into local storage gets the
 * same staged write, read-back check and rename as any other. Every path goes through the policy.
 */
class LocalTreeBackend(private val policy: PathPolicy) : TreeBackend {
    override val caps = ProviderCaps(write = true, createFolder = true, rename = true, delete = true, reread = true)
    private fun p(s: String) = java.nio.file.Paths.get(s)
    override fun exists(parent: String, name: String) = java.nio.file.Files.exists(p(parent).resolve(name), java.nio.file.LinkOption.NOFOLLOW_LINKS)
    override fun createFile(parent: String, name: String, mime: String): String {
        val t = policy.check(policy.checkFolder(p(parent)).resolve(name))
        java.nio.file.Files.createFile(t); return t.toString()
    }
    override fun createFolder(parent: String, name: String): String {
        val t = policy.check(policy.checkFolder(p(parent)).resolve(name))
        java.nio.file.Files.createDirectory(t); return t.toString()
    }
    override fun openWrite(doc: String): OutputStream {
        val ch = java.nio.channels.FileChannel.open(policy.check(p(doc)), java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        val out = java.nio.channels.Channels.newOutputStream(ch)
        return object : java.io.FilterOutputStream(out) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() { out.flush(); ch.force(true); ch.close() }
        }
    }
    override fun openRead(doc: String): InputStream = java.nio.channels.Channels.newInputStream(
        java.nio.channels.FileChannel.open(policy.check(p(doc)), java.nio.file.StandardOpenOption.READ, java.nio.file.LinkOption.NOFOLLOW_LINKS))
    override fun rename(doc: String, name: String): String {
        val src = policy.check(p(doc)); val t = policy.check(src.resolveSibling(name))
        java.nio.file.Files.move(src, t); return t.toString()
    }
    override fun delete(doc: String) { java.nio.file.Files.deleteIfExists(policy.check(p(doc))) }
}

data class TreeCopyResult(val doc: String, val name: String, val hash: String, val size: Long, val verified: Boolean)

class PartialLeftException(message: String) : FilesException(message)

/**
 * A copy into a provider. With rename, the bytes go to a hidden temporary document first and it takes its name only
 * after they are written (and read back, when the provider can be read); without rename they go straight to the
 * final name. On any failure, a lost permission included, the partial document is deleted if the provider allows;
 * if it does not, the failure says a partial copy was left.
 */
object TreeCopy {
    fun copyIn(source: () -> InputStream, backend: TreeBackend, parent: String, name: String, mime: String,
               cancel: CancelToken = CancelToken()): TreeCopyResult {
        val caps = backend.caps
        if (!caps.write) throw PolicyException("Read only")
        val finalName = ConflictPolicy.keepBothName(name, false) { backend.exists(parent, it) }
        val staged = caps.rename
        val firstName = if (staged) "${LocalFileOps.PART_MARK}${System.nanoTime()}" else finalName
        var doc: String? = null
        try {
            doc = backend.createFile(parent, firstName, if (staged) "application/octet-stream" else mime)
            val md = Hash.sha256(); var n = 0L
            source().use { input ->
                backend.openWrite(doc).use { out ->
                    val buf = ByteArray(Hash.BUFFER)
                    while (true) {
                        if (cancel.cancelled) throw CancelledException()
                        val r = input.read(buf); if (r < 0) break
                        md.update(buf, 0, r); out.write(buf, 0, r); n += r
                    }
                    out.flush()
                }
            }
            val hash = Hash.hex(md.digest())
            if (caps.reread) {
                val (h2, n2) = backend.openRead(doc).use { Hash.of(it, cancel) }
                if (h2 != hash || n2 != n) throw VerifyException()
            }
            if (staged) doc = backend.rename(doc, finalName)
            return TreeCopyResult(doc, finalName, hash, n, caps.reread)
        } catch (x: Exception) {
            // any failure (a provider may throw what it likes) removes the partial document first
            val d = doc
            if (d != null) {
                if (caps.delete) { try { backend.delete(d) } catch (_: Exception) { throw PartialLeftException("Failed; partial copy left") } }
                else throw PartialLeftException("Failed; partial copy left")
            }
            throw when (x) { is FilesException -> x; is SecurityException -> FilesException("Access lost", x); else -> LocalFileOps.translate(x) }
        }
    }
}
