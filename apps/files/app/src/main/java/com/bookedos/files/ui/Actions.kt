// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.net.Uri
import com.bookedos.files.core.Action
import com.bookedos.files.core.CancelToken
import com.bookedos.files.core.CancelledException
import com.bookedos.files.core.Clash
import com.bookedos.files.core.ConflictPolicy
import com.bookedos.files.core.FilesException
import com.bookedos.files.core.Journal
import com.bookedos.files.core.LocalFileOps
import com.bookedos.files.core.LocalTreeBackend
import com.bookedos.files.core.OperationPlanner
import com.bookedos.files.core.Plan
import com.bookedos.files.core.Sizes
import com.bookedos.files.core.SpaceProbe
import com.bookedos.files.core.TreeBackend
import com.bookedos.files.core.TreeCopy
import com.bookedos.files.data.Entry
import com.bookedos.files.data.Mime
import com.bookedos.files.data.Ref
import com.bookedos.files.data.Volumes
import com.bookedos.files.engine.Jobs
import com.bookedos.files.engine.Work
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

/** What the pages' buttons and sheets do. Every change of more than one name goes through a job. */
object Actions {

    private fun planner(host: FilesActivity) = OperationPlanner(Volumes.policy(host), SpaceProbe.REAL)
    private fun paths(items: List<Entry>): List<Path> = items.map { Paths.get((it.ref as Ref.Local).path) }

    /** Plans off the main thread (a folder may be large), writes the journal, queues the job and shows the job page. */
    private fun runPlan(host: FilesActivity, make: () -> Plan) {
        host.load({
            val plan = make()
            val ops = LocalFileOps(Volumes.policy(host), host.app.journal)
            ops.start(plan) to plan
        }) { r ->
            r.onFailure { host.notice("Can't start", host.words(it)) }
            r.onSuccess { (id, plan) ->
                Jobs.submit(host, Work.Journaled(plan.job.title, id))
                host.push(JobPage(host))
                if (plan.skipped.isNotEmpty()) host.notice("Some items left out",
                    "${Sizes.items(plan.skipped.size)} not included: links are not followed, and names already here were skipped if you chose Skip.")
            }
        }
    }

    // ------------------------------------------------------------------ paste (destination mode)

    fun paste(host: FilesActivity, page: FolderPage) {
        val p = host.pending ?: return
        if (!page.canPaste()) return
        when (val dest = page.loc) {
            is Loc.Local -> {
                val destDir = Paths.get(dest.path)
                if (p.items.all { it.ref is Ref.Local }) {
                    val sources = paths(p.items)
                    host.load({ planner(host).clashes(sources, destDir) }) { r ->
                        r.onFailure { host.notice("Can't paste here", host.words(it)) }
                        r.onSuccess { names ->
                            if (names.isEmpty()) { host.pending = null; runPlan(host) { planner(host).copy(sources, destDir, Clash.KEEP_BOTH, p.move) } }
                            else clashSheet(host, p, sources, destDir, names)
                        }
                    }
                } else {
                    host.pending = null
                    copyTask(host, p.items, "Copy ${what(p.items)} to ${page.name()}", LocalTreeBackend(Volumes.policy(host)), destDir.toString())
                }
            }
            is Loc.Saf -> {
                host.pending = null
                val tree = Uri.parse(dest.tree)
                if (p.move) {
                    val from = (p.from as? Loc.Saf)?.doc ?: return
                    submitTask(host, "Move ${what(p.items)} to ${page.name()}") { cancel, _ ->
                        var n = 0
                        for (e in p.items) { if (cancel.cancelled) throw CancelledException(); host.saf.move(tree, (e.ref as Ref.Saf).doc, from, dest.doc); n++ }
                        "Moved ${Sizes.items(n)}"
                    }
                } else copyTask(host, p.items, "Copy ${what(p.items)} to ${page.name()}", host.saf.backend(tree, page.folderFlags), dest.doc)
            }
            else -> Unit
        }
    }

    private fun what(items: List<Entry>) = if (items.size == 1) items[0].name else Sizes.items(items.size)

    /** Names already here: Keep both (the default), Replace (one file over one file, old one to Trash), Skip. */
    private fun clashSheet(host: FilesActivity, p: FilesActivity.Pending, sources: List<Path>, destDir: Path, names: List<String>) {
        val s = Sheet(host, "Already here", bottom = true) { host.closeSheet() }
        val shown = names.take(4).joinToString("\n") + if (names.size > 4) "\nand ${names.size - 4} more" else ""
        s.body.addView(Design.para(host, (if (names.size == 1) "This name is already in this folder:" else "${names.size} names are already in this folder:") + "\n" + shown, 17f))
        val single = sources.size == 1 && !Files.isDirectory(sources[0], LinkOption.NOFOLLOW_LINKS) &&
            !Files.isDirectory(destDir.resolve(names[0]), LinkOption.NOFOLLOW_LINKS) && ConflictPolicy.canReplace(1, false, false)
        val go = { c: Clash -> host.closeSheet(); host.pending = null; runPlan(host) { planner(host).copy(sources, destDir, c, p.move) } }
        s.footer(
            Design.pill(host, "Skip", false, labelSp = 15f) { go(Clash.SKIP) },
            Design.pill(host, "Replace", false, enabled = single, labelSp = 15f) {
                host.closeSheet()
                confirmSheet(host, "Replace ${names[0]}?", "The old file goes to Trash first, so you can restore it.", "Replace") {
                    host.pending = null; runPlan(host) { planner(host).copy(sources, destDir, Clash.REPLACE, p.move) }
                }
            },
            Design.pill(host, "Keep both", true, labelSp = 15f) { go(Clash.KEEP_BOTH) })
        host.openSheet(s)
    }

    private fun submitTask(host: FilesActivity, title: String, body: (CancelToken, (String) -> Unit) -> String) {
        Jobs.submit(host, Work.Task(title, body))
        host.push(JobPage(host))
    }

    /**
     * A copy into or out of selected folders (SAF): each file staged and, where the provider can be read back,
     * checked by hash before it takes its name; on failure the partial copy is removed where the provider allows.
     */
    private fun copyTask(host: FilesActivity, items: List<Entry>, title: String, backend: TreeBackend, parent: String) {
        submitTask(host, title) { cancel, line ->
            var files = 0; var unchecked = 0
            fun open(e: Entry): InputStream = when (val r = e.ref) {
                is Ref.Local -> Files.newInputStream(Volumes.policy(host).check(Paths.get(r.path)), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
                is Ref.Saf -> host.saf.open(Uri.parse(r.tree), r.doc)
                is Ref.InZip -> throw FilesException("Extract first")
            }
            fun children(e: Entry): List<Entry> = when (val r = e.ref) {
                is Ref.Local -> host.local().list(Paths.get(r.path), hidden = true, countItems = false)
                is Ref.Saf -> host.saf.list(Uri.parse(r.tree), r.doc, true)
                is Ref.InZip -> emptyList()
            }
            fun copy(e: Entry, into: String) {
                if (cancel.cancelled) throw CancelledException()
                if (e.isLink) return
                if (e.isDir) {
                    val name = ConflictPolicy.keepBothName(e.name, true) { backend.exists(into, it) }
                    val sub = backend.createFolder(into, name)
                    for (c in children(e)) copy(c, sub)
                } else {
                    line("${Sizes.items(files)} copied, now ${e.name}")
                    val r = TreeCopy.copyIn({ open(e) }, backend, into, e.name, Mime.of(e.name, e.mime), cancel)
                    files++; if (!r.verified) unchecked++
                }
            }
            for (e in items) copy(e, parent)
            "Copied ${Sizes.items(files)}" + if (unchecked > 0) "; $unchecked not checked (this place can't be read back)" else ""
        }
    }

    // ------------------------------------------------------------------ trash and delete

    fun trash(host: FilesActivity, page: FolderPage, items: List<Entry>) {
        if (items.isEmpty() || items.any { it.ref !is Ref.Local }) return
        page.endSelect()
        runPlan(host) { planner(host).trash(paths(items)) }
    }

    /** Selected folders have no Trash: a delete there is permanent, and said so before it happens. */
    fun deletePermanently(host: FilesActivity, page: FolderPage, items: List<Entry>) {
        if (items.isEmpty()) return
        confirmSheet(host, "Delete ${what(items)} permanently?", "This place has no Trash. It can't be undone.", "Delete") {
            page.endSelect()
            submitTask(host, "Delete ${what(items)}") { cancel, _ ->
                var n = 0
                for (e in items) { if (cancel.cancelled) throw CancelledException(); val r = e.ref as Ref.Saf; host.saf.delete(Uri.parse(r.tree), r.doc); n++ }
                "Deleted ${Sizes.items(n)}"
            }
        }
    }

    // ------------------------------------------------------------------ single names

    fun newFolder(host: FilesActivity, page: FolderPage) {
        host.openSheet(NameSheet(host, "New folder", "New folder", "Create", selectBase = false) { name, sheet ->
            host.load({
                when (val l = page.loc) {
                    is Loc.Local -> host.local().newFolder(Paths.get(l.path), name).toString()
                    is Loc.Saf -> host.saf.newFolder(Uri.parse(l.tree), l.doc, name).toString()
                    else -> throw FilesException("Not here")
                }
            }) { r -> r.onFailure { sheet.fail(host.words(it)) }; r.onSuccess { host.closeSheet(); page.reload() } }
        })
    }

    fun rename(host: FilesActivity, page: FolderPage, e: Entry) {
        host.openSheet(NameSheet(host, "Rename", e.name, "Rename", selectBase = !e.isDir) { name, sheet ->
            if (name == e.name) { host.closeSheet(); return@NameSheet }
            host.load({
                when (val r = e.ref) {
                    is Ref.Local -> host.local().rename(Paths.get(r.path), name).toString()
                    is Ref.Saf -> host.saf.rename(Uri.parse(r.tree), r.doc, name).toString()
                    else -> throw FilesException("Not here")
                }
            }) { r -> r.onFailure { sheet.fail(host.words(it)) }; r.onSuccess { host.closeSheet(); page.reload() } }
        })
    }

    fun compress(host: FilesActivity, page: FolderPage, items: List<Entry>) {
        if (items.isEmpty() || items.any { it.ref !is Ref.Local }) return
        val base = if (items.size == 1) ConflictPolicy.split(items[0].name, items[0].isDir).first else "Archive"
        host.openSheet(NameSheet(host, "Compress", "$base.zip", "Compress") { name, sheet ->
            if (name.isEmpty()) { sheet.fail("Name is empty"); return@NameSheet }
            host.closeSheet(); page.endSelect()
            val dir = Paths.get((items[0].ref as Ref.Local).path).parent
            runPlan(host) { planner(host).compress(paths(items), dir, name) }
        })
    }

    fun extract(host: FilesActivity, page: FolderPage, zip: Path) {
        runPlan(host) { planner(host).extract(zip, zip.parent) }
    }

    // ------------------------------------------------------------------ sheets

    /** A long press on an item: everything that can be done with it here, the rest shown as unavailable. */
    fun itemSheet(host: FilesActivity, page: FolderPage, e: Entry) {
        val acts = page.allowed(listOf(e))
        val s = Sheet(host, e.name, bottom = true) { host.closeSheet() }
        val g = ActionGrid(host)
        val local = e.ref is Ref.Local
        if (e.isDir) g.add("Open", Design.Icon.FOLDER) { host.push(FolderPage(host, page.childLoc(e))) }
        else g.add("Open", Design.Icon.OPEN, Action.OPEN in acts) { Opener.open(host, e) }
        if (!e.isDir) g.add("Open with", Design.Icon.OPEN, Action.OPEN_WITH in acts && e.ref !is Ref.InZip) { Opener.view(host, e, chooser = true) }
        if (!e.isDir) g.add("Share", Design.Icon.SHARE, Action.SHARE in acts && e.ref !is Ref.InZip) { Opener.share(host, listOf(e)) }
        g.add("Rename", Design.Icon.RENAME, Action.RENAME in acts) { rename(host, page, e) }
        g.add("Copy", Design.Icon.COPY, Action.COPY in acts) { host.pending = FilesActivity.Pending(false, listOf(e), page.loc) }
        g.add("Move", Design.Icon.MOVE, Action.MOVE in acts) { host.pending = FilesActivity.Pending(true, listOf(e), page.loc) }
        if (local && Mime.isZip(e.name)) g.add("Extract here", Design.Icon.ARCHIVE) { extract(host, page, Paths.get((e.ref as Ref.Local).path)) }
        else g.add("Compress", Design.Icon.ARCHIVE, local && Action.COMPRESS in acts) { compress(host, page, listOf(e)) }
        if (e.isDir && e.ref !is Ref.InZip) {
            val marked = host.app.db.isBookmarked(e.ref.key)
            g.add(if (marked) "Remove bookmark" else "Bookmark", Design.Icon.BOOKMARK) { host.app.db.setBookmark(e.ref.key, e.name, !marked); page.reload() }
        }
        if (page.loc == Loc.Recent) g.add("Remove from Recent", Design.Icon.CLOSE) { host.app.db.removeRecent(e.ref.key); page.reload() }
        g.add("Properties", Design.Icon.INFO) { host.openSheet(PropertiesSheet(host, e)) }
        when {
            e.ref is Ref.Saf -> g.add("Delete permanently", Design.Icon.TRASH, Action.DELETE_PERMANENT in acts) { deletePermanently(host, page, listOf(e)) }
            local -> g.add("Move to Trash", Design.Icon.TRASH, Action.TRASH in acts) { trash(host, page, listOf(e)) }
        }
        s.body.addView(g)
        host.openSheet(s)
    }

    /** More, for a selection. */
    fun selectionSheet(host: FilesActivity, page: FolderPage, items: List<Entry>) {
        val acts = page.allowed(items)
        val one = items.singleOrNull()
        val s = Sheet(host, if (one != null) one.name else Sizes.items(items.size), bottom = true) { host.closeSheet() }
        val g = ActionGrid(host)
        g.add("Share", Design.Icon.SHARE, Action.SHARE in acts && items.none { it.isDir }) { page.endSelect(); Opener.share(host, items) }
        g.add("Compress", Design.Icon.ARCHIVE, Action.COMPRESS in acts && items.all { it.ref is Ref.Local }) { compress(host, page, items) }
        g.add("Rename", Design.Icon.RENAME, one != null && Action.RENAME in acts) { page.endSelect(); rename(host, page, one!!) }
        g.add("Open with", Design.Icon.OPEN, one != null && !one.isDir && Action.OPEN_WITH in acts) { Opener.view(host, one!!, chooser = true) }
        g.add("Properties", Design.Icon.INFO, one != null) { host.openSheet(PropertiesSheet(host, one!!)) }
        if (items.any { it.ref is Ref.Saf }) g.add("Delete permanently", Design.Icon.TRASH, Action.DELETE_PERMANENT in acts) { deletePermanently(host, page, items) }
        s.body.addView(g)
        host.openSheet(s)
    }

    /** More, for the folder itself. */
    fun folderSheet(host: FilesActivity, page: FolderPage) {
        val s = Sheet(host, page.name(), bottom = true) { host.closeSheet() }
        val g = ActionGrid(host)
        g.add("New folder", Design.Icon.NEW_FOLDER, page.canCreate()) { newFolder(host, page) }
        val key = when (val l = page.loc) {
            is Loc.Local -> Ref.Local(l.path).key
            is Loc.Saf -> Ref.Saf(l.tree, l.doc).key
            else -> null
        }
        if (key != null) {
            val marked = host.app.db.isBookmarked(key)
            g.add(if (marked) "Remove bookmark" else "Bookmark", Design.Icon.BOOKMARK) { host.app.db.setBookmark(key, page.name(), !marked) }
        }
        g.add("Settings", Design.Icon.SETTINGS) { settingsSheet(host) { page.reload() } }
        s.body.addView(g)
        host.openSheet(s)
    }

    fun searchSheet(host: FilesActivity, page: FolderPage) {
        host.openSheet(NameSheet(host, "Search ${page.name()}", "", "Search", selectBase = false, search = true) { q, sheet ->
            if (q.isBlank()) { sheet.fail("Type part of a name"); return@NameSheet }
            host.closeSheet()
            host.push(FolderPage(host, Loc.Search(page.loc, q)))
        })
    }

    @Suppress("unused") private fun journal(host: FilesActivity): Journal = host.app.journal
}
