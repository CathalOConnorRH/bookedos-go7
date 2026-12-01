// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [text] as the whole of this file: written beside it, put onto the storage itself, then renamed into place. An
 * interruption leaves the file as it was, and a power cut after the rename cannot leave a file of blank bytes where
 * the text should be (the rename could reach the storage before the bytes did). False if it could not be written.
 */
internal fun File.writeWhole(text: String): Boolean {
    val tmp = File(parentFile, "$name.tmp")
    return try {
        FileOutputStream(tmp).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        if (tmp.renameTo(this)) true else { tmp.delete(); false }
    } catch (_: Exception) { tmp.delete(); false }
}

/**
 * Notebooks and the pages in them.
 *
 * Plain directories and small JSON files rather than a database. A page's strokes are already an
 * append-only log that survives being interrupted, and putting an index in front of that would add
 * a second thing that can disagree with the first. Anything that needs querying, which so far is
 * only the search index, is built FROM the files and can be thrown away and rebuilt.
 *
 *     notebooks/<id>/meta.json        name, template, page order, folder
 *     notebooks/folders.json          folders that exist even while empty
 *     notebooks/<id>/page-<n>.ink     the stroke log for one page
 *     notebooks/<id>/text-<n>.txt     recognised text, if it has been run
 */
class Library(context: Context) {

    private val appContext = context.applicationContext
    private val root = File(context.filesDir, "notebooks").also { it.mkdirs() }

    class Notebook(
        val dir: File,
        var name: String,
        var template: Template,
        var pages: MutableList<Int>,
        var createdAt: Long,
        var openedAt: Long,
        /** Pinned notebooks sort to the top of Recent. A flag in meta.json, nothing more. */
        var pinned: Boolean = false,
        /** The folder this notebook sits in, by name. Empty means the top level. */
        var folder: String = "",
    ) {
        val id: String get() = dir.name
        fun pageFile(page: Int) = File(dir, "page-$page.ink")
        /** The recognised text and where each line sits. Derived, deletable, rebuildable. */
        fun indexFile(page: Int) = File(dir, "index-$page.json")
        /** Plain text, for reading the note outside this app. Written on export only. */
        fun textFile(page: Int) = File(dir, "text-$page.txt")
        fun thumbFile(page: Int) = File(dir, "thumb2-$page.png")   /* thumb2: the darkest-pixel render of 2026-09-21; the old thumb-N.png files are simply unused */
    }

    fun all(): List<Notebook> =
        (root.listFiles { f -> f.isDirectory && !f.name.startsWith(DELETED) } ?: emptyArray())
            .mapNotNull { read(it) ?: recover(it) }
            .sortedWith(compareByDescending<Notebook> { it.pinned }.thenByDescending { it.openedAt })

    fun create(name: String, template: Template = Template.RULED): Notebook {
        val unique = uniqueName(name)
        val now = System.currentTimeMillis()
        // two notebooks made in the same millisecond would otherwise be handed the same directory,
        // and the second would write its meta.json over the first one's pages
        var dir = File(root, "nb-$now")
        var dup = 0
        while (dir.exists()) dir = File(root, "nb-$now-${++dup}")
        dir.mkdirs()
        val nb = Notebook(dir, unique, template, mutableListOf(1), now, now)
        write(nb)
        return nb
    }

    // ------------------------------------------------------------------ names
    //
    // No two notebooks share a name (2026-09-22). The name is the only thing that tells
    // one from another in Recent, in Search, in the delete confirmation and in an exported file
    // name, and the New note card fills in today's date, so a second note made the same day always
    // collided. A name that is taken is not refused: it gets " (1)", " (2)" and so on until it is
    // free, which is what the writer meant anyway. Case is ignored, as it already is for folders.

    /** A free name for this notebook, leaving [exceptId]'s own name out of the way (a no-op rename). */
    fun uniqueName(wanted: String, exceptId: String? = null, books: List<Notebook> = all()): String =
        uniqueName(wanted, books.filter { it.id != exceptId }.mapTo(HashSet()) { it.name.lowercase() })

    /**
     * Gives every notebook a name no other notebook has, oldest first so the one that was there
     * first keeps the plain name. Only the notebooks whose name changes are written. Returns true
     * if any did, and updates the objects passed in so the caller need not read them again.
     */
    fun dedupeNames(books: List<Notebook>): Boolean {
        val taken = HashSet<String>()
        var changed = false
        for (nb in books.sortedWith(compareBy({ it.createdAt }, { it.id }))) {
            val n = uniqueName(nb.name, taken)
            if (n != nb.name) { nb.name = n; write(nb); changed = true }
            taken.add(n.lowercase())
        }
        return changed
    }

    companion object {
        /** A notebook's page files, and the prefix of a folder on its way out ([delete]). */
        private val PAGE_FILE = Regex("page-(\\d+)\\.ink")
        private const val DELETED = "deleted-"

        /**
         * The order the shelf lists notes in: 0 by when it was last open, 1 by name, 2 by when it
         * was made, and [ascending] says which way it runs (A first and oldest first when true).
         * Pinned notes come first whichever it is, which is what pinning is for.
         */
        fun sorted(books: List<Notebook>, order: Int, ascending: Boolean = order == 1): List<Notebook> {
            val pinned = compareByDescending<Notebook> { it.pinned }
            val key: Comparator<Notebook> = when (order) {
                1 -> compareBy { it.name.lowercase() }
                2 -> compareBy { it.createdAt }
                else -> compareBy { it.openedAt }
            }
            return books.sortedWith(pinned.then(if (ascending) key else key.reversed()))
        }

        /** [wanted], or the first of "[wanted] (1)", "(2)" ... that is not in [taken] (lowercased names). */
        fun uniqueName(wanted: String, taken: Set<String>): String {
            val base = wanted.trim().ifBlank { "Untitled" }
            if (base.lowercase() !in taken) return base
            // a name that already ends in a number counts on from there: "Notes (2)" -> "Notes (3)", not "Notes (2) (1)"
            val m = Regex("^(.*\\S)\\s+\\((\\d+)\\)$").find(base)
            val stem = m?.groupValues?.get(1) ?: base
            var n = (m?.groupValues?.get(2)?.toIntOrNull() ?: 0) + 1
            while ("$stem ($n)".lowercase() in taken) n++
            return "$stem ($n)"
        }
    }

    fun read(dir: File): Notebook? = parse(dir, File(dir, "meta.json"))

    /**
     * A notebook whose meta.json is missing or cannot be read, put back from what its folder holds (sweep of
     * 2026-10-01). Such a notebook used to vanish from the shelf with every page of it still on the storage: a power
     * cut can leave the file as blank bytes, and a description that failed to write left a new notebook without one.
     * The description written beside it and never renamed into place is used when it is whole; otherwise the pages
     * are the page files, in number order, and the name is the day the notebook was made, which is what New note
     * calls a note. Null for a folder with no page in it: nothing was ever written there.
     */
    private fun recover(dir: File): Notebook? {
        if (!dir.name.startsWith("nb-")) return null
        val pages = (dir.listFiles() ?: emptyArray())
            .mapNotNull { PAGE_FILE.matchEntire(it.name)?.groupValues?.get(1)?.toIntOrNull() }.sorted()
        if (pages.isEmpty()) return null
        val nb = parse(dir, File(dir, "meta.json.tmp")) ?: run {
            val made = dir.name.removePrefix("nb-").substringBefore('-').toLongOrNull()?.takeIf { it > 0 }
            val newest = pages.maxOf { File(dir, "page-$it.ink").lastModified() }
            Notebook(dir, made?.let { SimpleDateFormat("MM/dd/yyyy", Locale.US).format(Date(it)) } ?: "Recovered note",
                Prefs(appContext).defaultTemplate, pages.toMutableList(), made ?: newest, newest)
        }
        write(nb)
        return nb
    }

    private fun parse(dir: File, meta: File): Notebook? {
        if (!meta.exists()) return null
        return try {
            val o = JSONObject(meta.readText())
            val pages = o.optJSONArray("pages") ?: JSONArray().put(1)
            Notebook(
                dir = dir,
                name = o.optString("name", dir.name),
                template = runCatching { Template.valueOf(o.optString("template", "RULED")) }
                    .getOrDefault(Template.RULED),
                pages = MutableList(pages.length()) { pages.getInt(it) },
                createdAt = o.optLong("createdAt", 0),
                openedAt = o.optLong("openedAt", 0),
                pinned = o.optBoolean("pinned", false),
                folder = o.optString("folder", ""),
            )
        } catch (_: Exception) { null }
    }

    fun write(nb: Notebook) {
        val o = JSONObject()
            .put("name", nb.name)
            .put("template", nb.template.name)
            .put("pages", JSONArray().also { a -> nb.pages.forEach { a.put(it) } })
            .put("createdAt", nb.createdAt)
            .put("openedAt", nb.openedAt)
            .put("pinned", nb.pinned)
            .put("folder", nb.folder)
        // written beside then renamed, so an interruption cannot leave a half-written index over
        // pages whose own files are perfectly intact
        File(nb.dir, "meta.json").writeWhole(o.toString())
    }

    fun addPage(nb: Notebook): Int {
        val next = (nb.pages.maxOrNull() ?: 0) + 1
        nb.pages.add(next)
        write(nb)
        return next
    }

    fun touch(nb: Notebook) { nb.openedAt = System.currentTimeMillis(); write(nb) }

    /**
     * The folder is renamed out of the shelf's sight first, then removed: the notebook is gone in one step, and a
     * removal cut short leaves no half of it for [recover] to bring back.
     */
    fun delete(nb: Notebook) {
        val gone = File(root, DELETED + nb.dir.name)
        if (nb.dir.renameTo(gone)) gone.deleteRecursively() else nb.dir.deleteRecursively()
        // a removal an earlier run did not finish
        root.listFiles { f -> f.isDirectory && f.name.startsWith(DELETED) }?.forEach { it.deleteRecursively() }
    }

    fun byId(id: String): Notebook? = File(root, id).let { read(it) ?: recover(it) }

    // ------------------------------------------------------------------ folders
    //
    // A folder is a name. Notebooks carry it in their own meta.json, so moving one is a one-file
    // write and nothing can point at a notebook that is not there. folders.json only exists so a
    // folder you just made survives until the first notebook lands in it.

    private val foldersFile = File(root, "folders.json")

    private fun namedFolders(): MutableList<String> = try {
        val a = JSONArray(foldersFile.readText()); MutableList(a.length()) { a.getString(it) }
    } catch (_: Exception) { mutableListOf() }

    private fun writeFolders(names: List<String>) {
        foldersFile.writeWhole(JSONArray().also { a -> names.forEach { a.put(it) } }.toString())
    }

    /** Every folder, named or merely used, in name order. */
    fun folders(books: List<Notebook> = all()): List<String> =
        (namedFolders() + books.map { it.folder }.filter { it.isNotEmpty() }).distinct().sortedBy { it.lowercase() }

    fun createFolder(name: String): Boolean {
        val n = name.trim(); if (n.isEmpty()) return false
        val names = namedFolders(); if (names.any { it.equals(n, true) }) return false
        names.add(n); writeFolders(names); return true
    }

    fun renameFolder(from: String, to: String) {
        val n = to.trim(); if (n.isEmpty() || n == from) return
        writeFolders(namedFolders().map { if (it == from) n else it }.distinct())
        all().filter { it.folder == from }.forEach { it.folder = n; write(it) }
    }

    /** Removes the folder; the notebooks in it return to the top level, none are deleted. */
    fun deleteFolder(name: String) {
        writeFolders(namedFolders().filter { it != name })
        all().filter { it.folder == name }.forEach { it.folder = ""; write(it) }
    }

    fun move(nb: Notebook, folder: String) { nb.folder = folder.trim(); write(nb) }
}
