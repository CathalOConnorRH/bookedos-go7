// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * The few file operations the patch applier needs, on device paths such as /system/bin/x.
 * On the device they act on the real root as root; in tests on a folder, with a stand-in for the owner and label.
 */
interface FsOps {
    /** A regular file (a symlink is not one). */
    fun isFile(path: String): Boolean
    fun isDir(path: String): Boolean
    /** Anything at all at this path, a symlink included. */
    fun exists(path: String): Boolean
    /** Creates or overwrites the file, flushed to storage. Returns the SHA-256 (hex) of what was written. */
    fun write(path: String, data: InputStream): String
    fun size(path: String): Long
    /** Atomic; replaces [to] when it exists. */
    fun rename(from: String, to: String)
    /** A second name for the same file (same filesystem). */
    fun link(existing: String, newName: String)
    /** Removes a file; a missing file is not an error. */
    fun delete(path: String)
    fun mkdir(path: String)
    /** Removes a folder only when it is empty; never an error. */
    fun rmdir(path: String)
    fun setMeta(path: String, mode: Int, uid: Int, gid: Int, label: String)
    fun readLines(path: String): List<String>?
    /** Replaces the file's text in one step (written beside it, then renamed), flushed. */
    fun writeText(path: String, text: String)
    /** Adds one line and flushes it: the journal. */
    fun appendLine(path: String, line: String)
    fun sync()
}

/** Sets owner, mode and SELinux label. The device's version runs chown, chmod and chcon; tests record the calls. */
fun interface MetaSetter {
    fun set(file: File, mode: Int, uid: Int, gid: Int, label: String)
}

/**
 * FsOps on a folder that stands for "/" (on the device it is "/" itself). Refuses any path that leaves the folder, also
 * through a symlinked parent. [confine] narrows that to one folder of it, such as /system: on the device /system/vendor
 * is a link to another partition, and a patch must never follow it there. [syncer] flushes everything to storage.
 */
class DirFsOps(
    root: File,
    confine: String = "",
    private val syncer: () -> Unit = {},
    private val meta: MetaSetter = MetaSetter { _, _, _, _, _ -> },
) : FsOps {
    private val root: File = root.canonicalFile
    private val fence: File = if (confine.isEmpty()) this.root else File(this.root, confine.removePrefix("/")).canonicalFile
    private val inside: String = if (fence.path.endsWith(File.separator)) fence.path else fence.path + File.separator

    private fun at(path: String): File {
        require(path.startsWith("/") && !path.contains('\u0000')) { "not an absolute path: $path" }
        val f = File(root, path.substring(1))
        val parent = f.parentFile.canonicalFile
        if (parent != fence && !parent.path.startsWith(inside)) throw SecurityException("$path leaves ${if (fence == root) "the root" else fence.path} through a link")
        return File(parent, f.name)
    }

    override fun isFile(path: String) = Files.isRegularFile(at(path).toPath(), LinkOption.NOFOLLOW_LINKS)
    override fun isDir(path: String) = Files.isDirectory(at(path).toPath(), LinkOption.NOFOLLOW_LINKS)
    override fun exists(path: String) = Files.exists(at(path).toPath(), LinkOption.NOFOLLOW_LINKS)
    override fun size(path: String) = at(path).length()

    override fun write(path: String, data: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileOutputStream(at(path)).use { out ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = data.read(buf); if (n < 0) break; out.write(buf, 0, n); md.update(buf, 0, n) }
            out.fd.sync()
        }
        return Bytes.hex(md.digest())
    }

    override fun rename(from: String, to: String) {
        Files.move(at(from).toPath(), at(to).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    override fun link(existing: String, newName: String) { Files.createLink(at(newName).toPath(), at(existing).toPath()) }
    override fun delete(path: String) { Files.deleteIfExists(at(path).toPath()) }
    override fun mkdir(path: String) { Files.createDirectory(at(path).toPath()) }
    override fun rmdir(path: String) { val f = at(path); if (f.isDirectory && f.list()?.isEmpty() == true) f.delete() }
    override fun setMeta(path: String, mode: Int, uid: Int, gid: Int, label: String) = meta.set(at(path), mode, uid, gid, label)
    override fun readLines(path: String): List<String>? = at(path).let { if (it.isFile) it.readLines() else null }

    override fun writeText(path: String, text: String) {
        val tmp = "$path.tmp"
        FileOutputStream(at(tmp)).use { it.write(text.toByteArray()); it.fd.sync() }
        rename(tmp, path)
    }

    override fun appendLine(path: String, line: String) {
        FileOutputStream(at(path), true).use { it.write((line + "\n").toByteArray()); it.fd.sync() }
    }

    override fun sync() = syncer()
}
