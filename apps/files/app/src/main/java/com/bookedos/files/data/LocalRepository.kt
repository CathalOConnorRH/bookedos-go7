// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.data

import com.bookedos.files.core.CancelToken
import com.bookedos.files.core.CancelledException
import com.bookedos.files.core.FilesException
import com.bookedos.files.core.LocalFileOps
import com.bookedos.files.core.LocalTrash
import com.bookedos.files.core.PathPolicy
import com.bookedos.files.core.PolicyException
import com.bookedos.files.core.Stat
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths

/** Local volumes, through the path policy. Nothing here changes more than one name at a time; jobs go through the engine. */
class LocalRepository(val policy: PathPolicy) {

    fun entry(p: Path): Entry? {
        val s = Stat.of(p) ?: return null
        val name = p.fileName?.toString() ?: p.toString()
        // a link is shown as a folder only when it leads to a folder inside its own root
        val linkDir = s.isLink && try { policy.checkFolder(p); true } catch (_: Exception) { false }
        val isDir = (s.isDir && !s.isLink) || linkDir
        return Entry(Ref.Local(p.toString()), name, isDir, if (isDir) 0 else s.size, s.modified, if (isDir) "inode/directory" else Mime.of(name), isLink = s.isLink)
    }

    /** A folder's contents. Our own Trash and temporary files are never listed; hidden files only when asked. */
    fun list(dir: Path, hidden: Boolean, countItems: Boolean = true): List<Entry> {
        val d = policy.checkFolder(dir)
        val out = ArrayList<Entry>()
        Files.newDirectoryStream(d).use { ds ->
            for (c in ds) {
                val n = c.fileName.toString()
                if (n == LocalTrash.DIR || n.startsWith(LocalFileOps.PART_MARK)) continue
                if (!hidden && n.startsWith(".")) continue
                entry(c)?.let { out += it }
            }
        }
        if (!countItems || out.count { it.isDir } > 2000) return out
        return out.map { if (it.isDir && !it.isLink) it.copy(items = count(Paths.get((it.ref as Ref.Local).path), hidden)) else it }
    }

    fun count(dir: Path, hidden: Boolean): Int = try {
        Files.newDirectoryStream(dir).use { ds -> ds.count { val n = it.fileName.toString(); (hidden || !n.startsWith(".")) && n != LocalTrash.DIR && !n.startsWith(LocalFileOps.PART_MARK) } }
    } catch (_: Exception) { -1 }

    /** Names containing [query] under [base], links not followed, at most [limit] results. */
    fun search(base: Path, query: String, hidden: Boolean, cancel: CancelToken, limit: Int = 500): List<Entry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<Entry>()
        fun walk(d: Path, depth: Int) {
            if (cancel.cancelled) throw CancelledException()
            if (out.size >= limit || depth > 24) return
            val kids = try { Files.newDirectoryStream(d).use { it.toList() } } catch (_: IOException) { return }
            for (c in kids.sortedBy { it.fileName.toString().lowercase() }) {
                val n = c.fileName.toString()
                if (n == LocalTrash.DIR || n.startsWith(LocalFileOps.PART_MARK) || (!hidden && n.startsWith("."))) continue
                val s = Stat.of(c) ?: continue
                if (n.lowercase().contains(q)) entry(c)?.let { out += it }
                if (out.size >= limit) return
                if (s.isDir && !s.isLink && (try { policy.check(c); true } catch (_: PolicyException) { false })) walk(c, depth + 1)
            }
        }
        walk(policy.checkFolder(base), 0)
        return out
    }

    fun newFolder(dir: Path, name: String): Path {
        PathPolicy.nameProblem(name)?.let { throw PolicyException(it) }
        val target = policy.check(policy.checkFolder(dir).resolve(name))
        try { Files.createDirectory(target) } catch (_: FileAlreadyExistsException) { throw FilesException("Name taken") }
        return target
    }

    /** A rename in place: one atomic rename, never over anything. */
    fun rename(p: Path, name: String): Path {
        PathPolicy.nameProblem(name)?.let { throw PolicyException(it) }
        val src = policy.checkItem(p)
        val target = policy.check(src.resolveSibling(name))
        if (target == src) return src
        val caseOnly = target.toString().equals(src.toString(), ignoreCase = true)
        if (!caseOnly && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw FilesException("Name taken")
        try {
            if (caseOnly) {
                // a case-only change on a case-folding volume goes through a temporary name
                val tmp = src.resolveSibling("${LocalFileOps.PART_MARK}rename-${System.nanoTime()}")
                Files.move(src, tmp, LinkOption.NOFOLLOW_LINKS); Files.move(tmp, target, LinkOption.NOFOLLOW_LINKS)
            } else Files.move(src, target, LinkOption.NOFOLLOW_LINKS)
        } catch (x: IOException) { throw LocalFileOps.translate(x) }
        return target
    }
}
