// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

enum class Op(val word: String) {
    ADD("add"), REPLACE("replace"), DELETE("delete");

    companion object {
        fun of(word: String): Op = entries.firstOrNull { it.word == word } ?: throw JsonException("unknown op \"$word\"")
    }
}

/** One line of a patch's file list. ADD and REPLACE both mean "this file, with this content"; DELETE has no content. */
data class PatchFile(
    val path: String,
    val op: Op,
    val mode: Int = 0,
    val uid: Int = 0,
    val gid: Int = 0,
    val label: String = "",
    val sha256: String = "",
    val size: Long = 0,
)

/**
 * A patch bundle: a zip holding bundle.json (the file list) and files/<n> (the content of entry n).
 * The whole zip's SHA-256 is in the signed manifest; each file's own SHA-256 is checked again as it is written.
 * Nothing is ever extracted by a name from the zip: paths come from the checked list only.
 */
class PatchBundle private constructor(private val zip: ZipFile, val build: Long, val base: String, val files: List<PatchFile>, val compile: List<String>) : Closeable {

    /** The content of entry [n] (not a DELETE). */
    fun open(n: Int): InputStream {
        val e = zip.getEntry("files/$n") ?: throw JsonException("bundle: files/$n is missing")
        return zip.getInputStream(e)
    }

    override fun close() = zip.close()

    companion object {
        const val SCHEMA = 1L
        /** The engine's own folder: rollback files and the journal live here, and no patch may write into it. */
        const val OWN_DIR = "/system/.bookedos"
        private const val LIST = "bundle.json"
        private const val LIST_MAX = 4L shl 20
        private val SEGMENT = Regex("[A-Za-z0-9._+@=,-]+")
        private val LABEL = Regex("u:object_r:[a-z0-9_]+:s0")
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val ID = Regex("[0-9A-Za-z][0-9A-Za-z._-]{0,39}")

        fun open(file: File): PatchBundle {
            val zip = ZipFile(file)
            try {
                val e = zip.getEntry(LIST) ?: throw JsonException("bundle: $LIST is missing")
                if (e.size > LIST_MAX) throw JsonException("bundle: $LIST is too large")
                val text = zip.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
                val top = Fields.of(Json.parse(text), "bundle")
                top.only("schema", "kind", "build", "base", "files", "compile")
                if (top.long("schema") != SCHEMA) throw JsonException("bundle: schema ${top.long("schema")} is not understood")
                if (top.string("kind") != Kind.PATCH.word) throw JsonException("bundle: kind must be patch")
                val build = top.long("build")
                if (build < 1) throw JsonException("bundle: build must be 1 or more")
                val base = top.string("base")
                if (!ID.matches(base)) throw JsonException("bundle: bad base")
                val files = top.list("files").mapIndexed { n, v -> entry(Fields.of(v, "file $n"), "file $n") }
                if (files.isEmpty()) throw JsonException("bundle: no files")
                checkSet(files)
                for ((n, f) in files.withIndex()) if (f.op != Op.DELETE && zip.getEntry("files/$n") == null) throw JsonException("bundle: files/$n is missing")
                // plan 8.2: a module file is identified from inside; a tethering module must be the project's
                for ((n, f) in files.withIndex()) if (f.op != Op.DELETE && ModuleGuard.isModule(f.path))
                    zip.getInputStream(zip.getEntry("files/$n")).use { ModuleGuard.check(f.path, it) }
                val compile = top.listOr("compile").map { p -> (p as? String)?.takeIf { PACKAGE.matches(it) } ?: throw JsonException("bundle: bad package in compile") }
                return PatchBundle(zip, build, base, files, compile)
            } catch (t: Throwable) {
                zip.close(); throw t
            }
        }

        private fun entry(f: Fields, where: String): PatchFile {
            val path = f.string("path")
            checkPath(path, where)
            val op = Op.of(f.string("op"))
            if (op == Op.DELETE) { f.only("path", "op"); return PatchFile(path, op) }
            f.only("path", "op", "mode", "uid", "gid", "label", "sha256", "size")
            val modeText = f.string("mode")
            if (!Regex("0[0-7]{3}").matches(modeText)) throw JsonException("$where: mode must be four octal digits starting with 0, such as 0644")
            val uid = f.long("uid"); val gid = f.long("gid")
            if (uid !in 0..99999 || gid !in 0..99999) throw JsonException("$where: uid or gid out of range")
            val label = f.string("label")
            if (!LABEL.matches(label)) throw JsonException("$where: bad SELinux label")
            val sha = f.string("sha256")
            if (!Bytes.isSha256Hex(sha)) throw JsonException("$where: sha256 must be 64 lowercase hex digits")
            val size = f.long("size")
            if (size < 0) throw JsonException("$where: size is negative")
            return PatchFile(path, op, modeText.toInt(8), uid.toInt(), gid.toInt(), label, sha, size)
        }

        /** Every path is a plain file path under /system: no "..", no empty parts, nothing in the engine's own folder. */
        fun checkPath(path: String, where: String) {
            if (path.length > 512) throw JsonException("$where: path too long")
            if (!path.startsWith("/system/")) throw JsonException("$where: \"$path\" is not under /system")
            for (part in path.substring(1).split('/')) {
                if (part == "." || part == ".." || !SEGMENT.matches(part)) throw JsonException("$where: \"$path\" has a part that is not allowed")
            }
            if (path == OWN_DIR || path.startsWith("$OWN_DIR/")) throw JsonException("$where: \"$path\" is inside the update engine's own folder")
            if (path.endsWith(PatchApplier.STAGED)) throw JsonException("$where: \"$path\" uses the name kept for staged files")
        }

        /** No path twice, and no path that is also a folder of another path. */
        private fun checkSet(files: List<PatchFile>) {
            val seen = HashSet<String>()
            for (f in files) if (!seen.add(f.path)) throw JsonException("bundle: \"${f.path}\" is listed twice")
            for (f in files) {
                var dir = f.path.substringBeforeLast('/')
                while (dir.length > "/system".length) {
                    if (dir in seen) throw JsonException("bundle: \"$dir\" is listed as a file and is also a folder of \"${f.path}\"")
                    dir = dir.substringBeforeLast('/')
                }
            }
        }
    }
}
