// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Shared helpers for the tests: temp folders, bundle zips, tree pictures, a filesystem that loses power. */
object T {
    const val LABEL = "u:object_r:system_file:s0"

    fun tempDir(name: String): File = Files.createTempDirectory("updater-$name-").toFile()

    data class Entry(
        val path: String, val op: String, val content: ByteArray? = null, val mode: String = "0644", val uid: Int = 0, val gid: Int = 0,
        val label: String = LABEL, val sha: String? = null,
    )

    fun quote(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    fun listJson(build: Long, base: String, entries: List<Entry>, compile: List<String> = emptyList()): String {
        val files = entries.joinToString(",") { e ->
            if (e.op == "delete") "{\"path\":${quote(e.path)},\"op\":\"delete\"}"
            else "{\"path\":${quote(e.path)},\"op\":${quote(e.op)},\"mode\":${quote(e.mode)},\"uid\":${e.uid},\"gid\":${e.gid},\"label\":${quote(e.label)}," +
                "\"sha256\":${quote(e.sha ?: Bytes.sha256Hex(e.content!!))},\"size\":${e.content!!.size}}"
        }
        val c = if (compile.isEmpty()) "" else ",\"compile\":[" + compile.joinToString(",") { quote(it) } + "]"
        return "{\"schema\":1,\"kind\":\"patch\",\"build\":$build,\"base\":${quote(base)},\"files\":[$files]$c}"
    }

    /** A bundle zip. [json] replaces the generated file list (for malformed-list tests). */
    fun bundle(file: File, build: Long, base: String, entries: List<Entry>, compile: List<String> = emptyList(), json: String? = null): File {
        ZipOutputStream(file.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("bundle.json")); z.write((json ?: listJson(build, base, entries, compile)).toByteArray()); z.closeEntry()
            for ((n, e) in entries.withIndex()) if (e.content != null) { z.putNextEntry(ZipEntry("files/$n")); z.write(e.content); z.closeEntry() }
        }
        return file
    }

    /** Every file and folder under [root]: relative path to the file's SHA-256, or "dir". */
    fun tree(root: File): Map<String, String> {
        val out = sortedMapOf<String, String>()
        root.walkTopDown().forEach { f ->
            if (f == root) return@forEach
            val rel = f.relativeTo(root).path
            out[rel] = when {
                Files.isSymbolicLink(f.toPath()) -> "link"
                Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS) -> "dir"
                else -> Bytes.sha256Hex(f)
            }
        }
        return out
    }

    fun write(root: File, path: String, text: String) {
        val f = File(root, path.removePrefix("/"))
        f.parentFile.mkdirs()
        f.writeText(text)
    }

    fun read(root: File, path: String): String = File(root, path.removePrefix("/")).readText()
}

class PowerCut : RuntimeException("power cut")

/**
 * A filesystem that loses power at its [cutAt]-th change. BEFORE: the change never happens (a write leaves half a
 * file). AFTER: the change lands and then the power goes. After the cut every call fails, as it would.
 */
class CrashingFs(private val inner: FsOps, private val cutAt: Int, private val after: Boolean) : FsOps {
    var changes = 0
        private set
    private var dead = false

    private fun <R> change(partial: (() -> Unit)? = null, op: () -> R): R {
        if (dead) throw PowerCut()
        changes++
        if (changes == cutAt) {
            dead = true
            if (after) op() else partial?.invoke()
            throw PowerCut()
        }
        return op()
    }

    private fun <R> look(op: () -> R): R { if (dead) throw PowerCut(); return op() }

    override fun isFile(path: String) = look { inner.isFile(path) }
    override fun isDir(path: String) = look { inner.isDir(path) }
    override fun exists(path: String) = look { inner.exists(path) }
    override fun size(path: String) = look { inner.size(path) }
    override fun readLines(path: String) = look { inner.readLines(path) }
    override fun sync() = look { inner.sync() }

    override fun write(path: String, data: InputStream): String {
        val bytes = data.readBytes()
        return change({ inner.write(path, ByteArrayInputStream(bytes.copyOf(bytes.size / 2))) }) { inner.write(path, ByteArrayInputStream(bytes)) }
    }

    override fun rename(from: String, to: String) = change { inner.rename(from, to) }
    override fun link(existing: String, newName: String) = change { inner.link(existing, newName) }
    override fun delete(path: String) = change { inner.delete(path) }
    override fun mkdir(path: String) = change { inner.mkdir(path) }
    override fun rmdir(path: String) = change { inner.rmdir(path) }
    override fun setMeta(path: String, mode: Int, uid: Int, gid: Int, label: String) = change { inner.setMeta(path, mode, uid, gid, label) }
    override fun writeText(path: String, text: String) = change { inner.writeText(path, text) }
    override fun appendLine(path: String, line: String) = change { inner.appendLine(path, line) }
}
