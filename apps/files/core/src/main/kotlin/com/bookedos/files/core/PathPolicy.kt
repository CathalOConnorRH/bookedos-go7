// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Where BookedFiles may act. Only inside the storage roots it was given (internal storage and mounted volumes), never
 * in app-private folders (Android/data, Android/obb), never on a root itself, and never through a link that leads out
 * of its root: every path is checked twice, once by its name (normalised, so ".." cannot climb) and once by where its
 * folder really is on disk (links resolved). A link itself can be moved, trashed or deleted; it is never followed out.
 */
class PathPolicy(roots: List<Path>, private val denied: List<String> = DEFAULT_DENIED) {

    val roots: List<Path> = roots.map { it.toAbsolutePath().normalize() }

    private fun real(p: Path): Path? = try { p.toRealPath() } catch (_: IOException) { null }

    /** The root a path sits under by name, the longest if roots nest. */
    fun rootOf(p: Path): Path? {
        val n = p.toAbsolutePath().normalize()
        return roots.filter { n.startsWith(it) }.maxByOrNull { it.nameCount }
    }

    fun sameVolume(a: Path, b: Path): Boolean { val ra = rootOf(a); return ra != null && ra == rootOf(b) }

    /** The path under its root, "" for the root. */
    fun relative(p: Path): String {
        val n = p.toAbsolutePath().normalize(); val r = rootOf(n) ?: throw PolicyException("Outside storage")
        return r.relativize(n).toString()
    }

    /**
     * The normalised path, if it is inside a root by name and its folder is inside the same root on disk.
     * [allowRoot] lets the root itself through (browsing); [allowTrash] lets the trash folder through (the Trash page).
     */
    fun check(p: Path, allowRoot: Boolean = false, allowTrash: Boolean = false): Path {
        val n = p.toAbsolutePath().normalize()
        val root = rootOf(n) ?: throw PolicyException("Outside storage")
        if (n == root) { if (allowRoot) return n; throw PolicyException("Not allowed here") }
        val rel = root.relativize(n)
        val relLower = rel.toString().lowercase()
        for (d in denied) { val dl = d.lowercase(); if (relLower == dl || relLower.startsWith("$dl/")) throw PolicyException("Not allowed here") }
        if (!allowTrash && rel.getName(0).toString() == LocalTrash.DIR) throw PolicyException("Not allowed here")
        val realRoot = real(root) ?: throw PolicyException("Storage not available")
        val parentReal = real(n.parent) ?: throw PolicyException("Folder not found")
        if (!parentReal.startsWith(realRoot)) throw PolicyException("Link leaves storage")
        return n
    }

    /** A folder to list or to paste into: itself, followed, must stay inside its root. */
    fun checkFolder(dir: Path, allowTrash: Boolean = false): Path {
        val n = check(dir, allowRoot = true, allowTrash = allowTrash)
        val realRoot = real(rootOf(n)!!) ?: throw PolicyException("Storage not available")
        val r = real(n) ?: throw PolicyException("Folder not found")
        if (!r.startsWith(realRoot)) throw PolicyException("Link leaves storage")
        if (!Files.isDirectory(r)) throw PolicyException("Not a folder")
        return n
    }

    /** Something to copy, move, rename or trash: it exists (as itself, not followed) and is not a root. */
    fun checkItem(p: Path): Path {
        val n = check(p)
        if (!Files.exists(n, LinkOption.NOFOLLOW_LINKS)) throw PolicyException("Not found")
        return n
    }

    /** A folder cannot go into itself or anything under it, by name or on disk. */
    fun checkNotInto(source: Path, destDir: Path) {
        val s = source.toAbsolutePath().normalize(); val d = destDir.toAbsolutePath().normalize()
        if (d == s || d.startsWith(s)) throw PolicyException("Can't put a folder into itself")
        if (Files.isSymbolicLink(s)) return           // a link is moved as itself; its target is never entered
        val rs = real(s) ?: return; val rd = real(d) ?: return
        if (rd == rs || rd.startsWith(rs)) throw PolicyException("Can't put a folder into itself")
    }

    companion object {
        val DEFAULT_DENIED = listOf("Android/data", "Android/obb")

        /** Characters FAT cards refuse, refused everywhere so a name always fits on a card too. */
        private const val BAD = "/\\:*?\"<>|"

        /** null if [name] is a usable new name, else why not. */
        fun nameProblem(name: String): String? = when {
            name.isBlank() -> "Name is empty"
            name == "." || name == ".." -> "Name not allowed"
            name.any { it in BAD || it.code < 32 } -> "Name can't have / \\ : * ? \" < > |"
            name != name.trim() -> "Name can't start or end with a space"
            name.toByteArray(Charsets.UTF_8).size > 255 -> "Name too long"
            name.startsWith(LocalTrash.DIR) -> "Name not allowed"
            name.contains(LocalFileOps.PART_MARK) -> "Name not allowed"
            else -> null
        }
    }
}
