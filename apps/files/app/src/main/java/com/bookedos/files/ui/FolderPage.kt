// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateUtils
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import com.bookedos.files.core.Action
import com.bookedos.files.core.ActionPolicy
import com.bookedos.files.core.CancelToken
import com.bookedos.files.core.SafeZipReader
import com.bookedos.files.core.Sizes
import com.bookedos.files.core.ZipTree
import com.bookedos.files.data.Access
import com.bookedos.files.data.Entry
import com.bookedos.files.data.Kind
import com.bookedos.files.data.Ref
import com.bookedos.files.data.Volumes
import java.io.File
import java.nio.file.Paths

/** What a folder page shows. */
sealed class Loc {
    data class Local(val path: String) : Loc()
    /** [trail]: the folders from the picked folder down to this one, (document id, name). */
    data class Saf(val tree: String, val trail: List<Pair<String, String>>, val provider: String) : Loc() {
        val doc: String get() = trail.last().first
    }
    data class Zip(val zip: String, val inner: String) : Loc()
    object Recent : Loc()
    object Bookmarks : Loc()
    data class Search(val base: Loc, val query: String) : Loc()
}

/**
 * A folder: its breadcrumb path, then a paged list (icon, name, size or items, date), folders first. Sort and type
 * filter in a sheet, hidden files only by setting. Select mode turns taps into a selection with Copy, Move, Trash
 * and More at the foot; destination mode (after Copy or Move) offers Paste here.
 */
class FolderPage(host: FilesActivity, val loc: Loc) : FilesActivity.Page(host) {

    private val ctx = host
    private val root = Design.vertical(ctx)
    private val crumbs = Design.horizontal(ctx)
    private val status = Design.para(ctx, "", 15f)
    private val list: PagedListView<Entry> = PagedListView(ctx, Design.rowPx(ctx)) { bind(it) }
    private var all: List<Entry> = emptyList()
    private var shown: List<Entry> = emptyList()
    private var loaded = false
    private var error: String? = null
    private var accessOff = false
    var folderFlags: Int = 0; private set
    private val selected = LinkedHashSet<String>()
    private var selecting = false
    private var filter = 0
    private var search: CancelToken? = null
    private val thumbs = HashMap<String, Bitmap>()
    private var thumbsLoading = false

    override val title: String get() = when {
        selecting -> if (selected.isEmpty()) "Select" else "${selected.size} selected"
        host.pending != null -> if (host.pending!!.move) "Move to" else "Copy to"
        else -> name()
    }

    fun name(): String = when (loc) {
        is Loc.Local -> Paths.get(loc.path).let { p -> Volumes.list(ctx).firstOrNull { it.root.toPath() == p }?.label ?: p.fileName?.toString() ?: "Storage" }
        is Loc.Saf -> loc.trail.last().second
        is Loc.Zip -> if (loc.inner.isEmpty()) File(loc.zip).name else loc.inner.substringAfterLast('/')
        Loc.Recent -> "Recent"
        Loc.Bookmarks -> "Bookmarks"
        is Loc.Search -> "Search: ${loc.query}"
    }

    override val view: View = root

    init {
        crumbs.setPadding(Design.dp(ctx, 12f), 0, Design.dp(ctx, 12f), 0)
        root.addView(crumbs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(ctx, 48f)))
        root.addView(Design.hairline(ctx))
        status.visibility = View.GONE
        root.addView(status, Design.matchWrap())
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        list.onPage = { loadThumbs() }
        buildCrumbs()
        if (loc is Loc.Recent || loc is Loc.Bookmarks || loc is Loc.Search) crumbs.visibility = View.GONE
    }

    // ------------------------------------------------------------------ loading

    override fun onResume() { reload(keepPage = loaded) }

    override fun onLeave() { search?.cancel() }

    fun reload(keepPage: Boolean = true) {
        if (!loaded) { status.text = if (loc is Loc.Search) "Searching" else "Opening"; status.visibility = View.VISIBLE }
        val hidden = host.app.settings.showHidden
        val token = CancelToken().also { search?.cancel(); search = it }
        host.load({ load(hidden, token) }) { r ->
            loaded = true
            r.onSuccess { (entries, flags) -> all = entries; folderFlags = flags; error = null; accessOff = false }
            r.onFailure { all = emptyList(); error = host.words(it); accessOff = loc is Loc.Local && !Access.allFiles() }
            selected.retainAll(all.map { it.ref.key }.toSet())
            apply(keepPage)
        }
    }

    private fun load(hidden: Boolean, token: CancelToken): Pair<List<Entry>, Int> = when (loc) {
        is Loc.Local -> {
            if (!Access.allFiles()) throw com.bookedos.files.core.FilesException("All files access is off")
            host.local().list(Paths.get(loc.path), hidden) to 0
        }
        is Loc.Saf -> {
            val tree = Uri.parse(loc.tree)
            host.saf.list(tree, loc.doc, hidden) to (host.saf.stat(tree, loc.doc)?.flags ?: 0)
        }
        is Loc.Zip -> SafeZipReader(Paths.get(loc.zip)).use { r ->
            ZipTree(r.entries).list(loc.inner).map { n ->
                Entry(Ref.InZip(loc.zip, n.path), n.name, n.isDir, n.size, n.modified, if (n.isDir) "inode/directory" else com.bookedos.files.data.Mime.of(n.name))
            } to 0
        }
        Loc.Recent -> host.app.db.recents().mapNotNull { resolve(it.ref) } to 0
        Loc.Bookmarks -> host.app.db.bookmarks().mapNotNull { resolve(it.ref) } to 0
        is Loc.Search -> when (val b = loc.base) {
            is Loc.Local -> host.local().search(Paths.get(b.path), loc.query, hidden, token) to 0
            is Loc.Saf -> safSearch(b, loc.query, hidden, token) to 0
            else -> emptyList<Entry>() to 0
        }
    }

    private fun resolve(key: String): Entry? = when (val r = Ref.parse(key)) {
        is Ref.Local -> if (Access.allFiles()) try { host.local().entry(Paths.get(r.path)) } catch (_: Exception) { null } else null
        is Ref.Saf -> try { if (host.saf.granted(Uri.parse(r.tree))) host.saf.stat(Uri.parse(r.tree), r.doc) else null } catch (_: Exception) { null }
        else -> null
    }

    private fun safSearch(b: Loc.Saf, query: String, hidden: Boolean, token: CancelToken): List<Entry> {
        val q = query.trim().lowercase(); val out = ArrayList<Entry>(); var visited = 0
        val tree = Uri.parse(b.tree)
        fun walk(doc: String, depth: Int) {
            if (token.cancelled || out.size >= 500 || visited > 5000 || depth > 12) return
            for (e in host.saf.list(tree, doc, hidden)) {
                visited++
                if (e.name.lowercase().contains(q)) out += e
                if (e.isDir) walk((e.ref as Ref.Saf).doc, depth + 1)
            }
        }
        walk(b.doc, 0)
        return out
    }

    // ------------------------------------------------------------------ sorting and filtering

    private fun apply(keepPage: Boolean) {
        val s = host.app.settings
        val filtered = all.filter { e ->
            when (filter) {
                1 -> e.isDir
                2 -> e.kind == Kind.BOOK
                3 -> e.kind == Kind.IMAGE
                4 -> e.kind == Kind.TEXT || e.kind == Kind.DOCUMENT
                5 -> !e.isDir && e.kind in setOf(Kind.AUDIO, Kind.ARCHIVE, Kind.OTHER)
                else -> true
            }
        }
        val byName = Comparator<Entry> { a, b -> Natural.compare(a.name, b.name) }
        val key: Comparator<Entry> = when (s.sortBy) {
            1 -> compareBy<Entry> { it.modified }.then(byName)
            2 -> compareBy<Entry> { if (it.isDir) it.items.toLong() else it.size }.then(byName)
            3 -> compareBy<Entry> { com.bookedos.files.data.Mime.ext(it.name) }.then(byName)
            else -> byName
        }
        val ordered = if (s.sortDescending) key.reversed() else key
        // folders first, whatever the order; Recent keeps its own (newest first)
        shown = if (loc is Loc.Recent) filtered else filtered.sortedWith(compareBy<Entry> { !it.isDir }.then(ordered))
        status.visibility = if (error != null || (!loaded)) View.VISIBLE else View.GONE
        if (error != null) status.text = error
        list.empty = emptyView()
        list.setItems(shown, keepPage)
        host.chrome()
        loadThumbs()
    }

    private fun emptyView(): View = Design.vertical(ctx).apply {
        gravity = Gravity.CENTER
        val text = when {
            accessOff -> "All files access is off"
            error != null -> error!!
            filter != 0 && all.isNotEmpty() -> "Nothing of this type here"
            loc is Loc.Recent -> "Nothing opened yet"
            loc is Loc.Bookmarks -> "No bookmarks"
            loc is Loc.Search -> "Nothing found"
            else -> "This folder is empty"
        }
        addView(Design.text(ctx, text, 18f, 500).apply { gravity = Gravity.CENTER })
        val buttons = ArrayList<View>()
        if (accessOff) {
            buttons += Design.pill(ctx, "Allow", true) { host.startActivity(Access.grantIntent(ctx)) }
            buttons += Design.pill(ctx, "Add folder", false) { host.pickFolder() }
        } else if (error == null && filter == 0 && (loc is Loc.Local || loc is Loc.Saf)) {
            if (canCreate()) buttons += Design.pill(ctx, "New folder", false, Design.Icon.NEW_FOLDER) { Actions.newFolder(host, this@FolderPage) }
            if (host.pending != null && canPaste()) buttons += Design.pill(ctx, "Paste", true) { Actions.paste(host, this@FolderPage) }
        }
        if (buttons.isNotEmpty()) addView(Design.horizontal(ctx).apply {
            setPadding(Design.dp(ctx, 40f), Design.dp(ctx, 20f), Design.dp(ctx, 40f), 0)
            buttons.forEachIndexed { i, b -> if (i > 0) (b.layoutParams as LinearLayout.LayoutParams).leftMargin = Design.dp(ctx, 12f); addView(b) }
        }, Design.matchWrap())
    }

    // ------------------------------------------------------------------ rows

    private val dateFormat = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)

    fun when_(t: Long): String = when {
        t <= 0 -> ""
        DateUtils.isToday(t) -> java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(t)
        else -> dateFormat.format(t)
    }

    private fun meta(e: Entry): String {
        val first = when {
            e.isLink && !e.isDir -> "Link"
            e.isDir -> if (e.items >= 0) Sizes.items(e.items) else "Folder"
            else -> Sizes.format(e.size)
        }
        val date = when_(e.modified)
        val where = if (loc is Loc.Search || loc is Loc.Recent || loc is Loc.Bookmarks) whereOf(e) else ""
        return listOf(first, date, where).filter { it.isNotEmpty() }.joinToString(", ")
    }

    private fun whereOf(e: Entry): String = when (val r = e.ref) {
        is Ref.Local -> Paths.get(r.path).parent?.let { p -> Volumes.of(ctx, p)?.let { v -> (v.label + "/" + v.root.toPath().relativize(p)).trimEnd('/') } } ?: ""
        is Ref.Saf -> "Selected folder"
        else -> ""
    }

    private fun iconFor(e: Entry): Design.Icon = when {
        e.isLink && !e.isDir -> Design.Icon.LINK
        else -> when (e.kind) {
            Kind.FOLDER -> Design.Icon.FOLDER; Kind.TEXT -> Design.Icon.TEXT; Kind.IMAGE -> Design.Icon.IMAGE
            Kind.BOOK -> Design.Icon.BOOK; Kind.ARCHIVE -> Design.Icon.ARCHIVE; Kind.AUDIO -> Design.Icon.AUDIO
            Kind.DOCUMENT -> Design.Icon.DOCUMENT; Kind.OTHER -> Design.Icon.FILE
        }
    }

    private fun bind(e: Entry): View {
        val on = e.ref.key in selected
        val fg = if (on) Design.PAPER else Design.INK
        return Design.horizontal(ctx).apply {
            setPadding(Design.dp(ctx, Design.MARGIN_DP), 0, Design.dp(ctx, 12f), 0)
            if (on) setBackgroundColor(Design.INK)
            isClickable = true
            isSelected = on
            contentDescription = (if (on) "Selected, " else "") + e.name + ", " + meta(e)
            setOnClickListener { tap(e) }
            setOnLongClickListener { if (!selecting) Actions.itemSheet(host, this@FolderPage, e) else tap(e); true }
            if (selecting) addView(Design.icon(ctx, if (on) Design.Icon.CHECK else Design.Icon.SELECT, 24f, fg).apply {
                (layoutParams as LinearLayout.LayoutParams).rightMargin = Design.dp(ctx, 14f)
            })
            val thumb = thumbs[e.ref.key]
            if (thumb != null) addView(ImageView(ctx).apply {
                setImageBitmap(thumb); scaleType = ImageView.ScaleType.CENTER_CROP
                colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) })
                layoutParams = LinearLayout.LayoutParams(Design.dp(ctx, 44f), Design.dp(ctx, 44f)).apply { rightMargin = Design.dp(ctx, 14f) }
            }) else addView(Design.icon(ctx, iconFor(e), 28f, fg).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = Design.dp(ctx, 16f) })
            addView(Design.vertical(ctx).apply {
                layoutParams = Design.weighted()
                addView(Design.line(ctx, e.name, 17f, if (e.isDir) 500 else 400, fg))
                addView(Design.line(ctx, meta(e), 14f, 400, fg).apply { setPadding(0, Design.dp(ctx, 5f), 0, 0) })
            })
            if (e.isDir && !selecting) addView(Design.icon(ctx, Design.Icon.CHEVRON_RIGHT, 20f, fg))
        }
    }

    private fun tap(e: Entry) {
        if (selecting) {
            if (!selected.remove(e.ref.key)) selected += e.ref.key
            list.render(); host.chrome(); return
        }
        when {
            e.isDir -> host.push(FolderPage(host, childLoc(e)))
            e.ref is Ref.Local && com.bookedos.files.data.Mime.isZip(e.name) -> host.push(FolderPage(host, Loc.Zip((e.ref as Ref.Local).path, "")))
            else -> Opener.open(host, e)
        }
    }

    fun childLoc(e: Entry): Loc = when (val r = e.ref) {
        is Ref.Local -> Loc.Local(r.path)
        is Ref.Saf -> when (loc) {
            is Loc.Saf -> loc.copy(trail = loc.trail + (r.doc to e.name))
            else -> Loc.Saf(r.tree, listOf(r.doc to e.name), "")
        }
        is Ref.InZip -> Loc.Zip(r.zip, r.inner)
    }

    // ------------------------------------------------------------------ breadcrumbs

    private fun buildCrumbs() {
        crumbs.removeAllViews()
        val parts: List<Pair<String, () -> Unit>> = when (loc) {
            is Loc.Local -> {
                val p = Paths.get(loc.path)
                val v = Volumes.of(ctx, p)
                if (v == null) listOf(name() to {}) else {
                    val out = ArrayList<Pair<String, () -> Unit>>()
                    var cur = v.root.toPath()
                    out += v.label to goLocal(cur.toString())
                    for (seg in v.root.toPath().relativize(p)) { cur = cur.resolve(seg); val here = cur.toString(); out += seg.toString() to goLocal(here) }
                    out
                }
            }
            is Loc.Saf -> loc.trail.mapIndexed { i, (_, n) -> n to { go(Loc.Saf(loc.tree, loc.trail.take(i + 1), loc.provider)) } }
            is Loc.Zip -> {
                val out = ArrayList<Pair<String, () -> Unit>>()
                out += File(loc.zip).name to { go(Loc.Zip(loc.zip, "")) }
                var cur = ""
                if (loc.inner.isNotEmpty()) for (seg in loc.inner.split('/')) { cur = if (cur.isEmpty()) seg else "$cur/$seg"; val here = cur; out += seg to { go(Loc.Zip(loc.zip, here)) } }
                out
            }
            else -> emptyList()
        }
        val visible = if (parts.size > 3) listOf(parts.first(), "..." to { crumbSheet(parts) }) + parts.takeLast(2) else parts
        visible.forEachIndexed { i, (label, act) ->
            if (i > 0) crumbs.addView(Design.icon(ctx, Design.Icon.CHEVRON_RIGHT, 16f))
            val last = i == visible.size - 1
            crumbs.addView(Design.line(ctx, label, 15f, if (last) 700 else 500).apply {
                setPadding(Design.dp(ctx, 6f), 0, Design.dp(ctx, 6f), 0)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, if (last) 1f else 0f)
                maxWidth = Design.dp(ctx, if (last) 400f else 150f)
                if (!last) { isClickable = true; setOnClickListener { act() } }
                contentDescription = if (last) "Here: $label" else "Go to $label"
            })
        }
    }

    private fun goLocal(path: String): () -> Unit = { go(Loc.Local(path)) }

    /** To another folder of this path: back to its page if it is in the stack, else in place of this one. */
    private fun go(target: Loc) {
        if (target == loc) return
        val existing = host.pages().lastOrNull { (it as? FolderPage)?.loc == target }
        if (existing != null) host.popTo(existing) else host.replace(FolderPage(host, target))
    }

    private fun crumbSheet(parts: List<Pair<String, () -> Unit>>) {
        val s = Sheet(ctx, "Path", bottom = true) { host.closeSheet() }
        parts.dropLast(1).takeLast(8).forEach { (label, act) -> s.body.addView(Design.row(ctx, label, icon = Design.Icon.FOLDER) { host.closeSheet(); act() }) }
        host.openSheet(s)
    }

    // ------------------------------------------------------------------ header and foot

    override fun headerButtons(): List<View> = when {
        selecting -> listOf(
            Design.iconButton(ctx, Design.Icon.SELECT, "Select all") { selected.clear(); shown.forEach { selected += it.ref.key }; list.render(); host.chrome() },
            Design.iconButton(ctx, Design.Icon.CLOSE, "Done selecting") { endSelect() })
        else -> buildList {
            if (loc is Loc.Local || loc is Loc.Saf) add(Design.iconButton(ctx, Design.Icon.SEARCH, "Search") { Actions.searchSheet(host, this@FolderPage) })
            if (host.pending == null && (loc is Loc.Local || loc is Loc.Saf || loc is Loc.Search || loc is Loc.Recent))
                add(Design.iconButton(ctx, Design.Icon.SELECT, "Select") { selecting = true; list.render(); host.chrome() })
            add(Design.iconButton(ctx, Design.Icon.SORT, "Sort and filter") { sortSheet() })
            if (loc is Loc.Local || loc is Loc.Saf) add(Design.iconButton(ctx, Design.Icon.MORE, "More") { Actions.folderSheet(host, this@FolderPage) })
        }
    }

    override fun actions(): List<View> {
        val p = host.pending
        return when {
            p != null -> listOf(
                Design.pill(ctx, "Cancel", false) { host.pending = null; reload() },
                Design.pill(ctx, "Paste here", true, enabled = canPaste()) { Actions.paste(host, this) })
            selecting -> {
                val items = selection()
                val acts = allowed(items)
                val n = items.isNotEmpty()
                listOf(
                    Design.pill(ctx, "Copy", false, Design.Icon.COPY, enabled = n && Action.COPY in acts, labelSp = 15f) { startPending(false) },
                    Design.pill(ctx, "Move", false, Design.Icon.MOVE, enabled = n && Action.MOVE in acts, labelSp = 15f) { startPending(true) },
                    if (Action.TRASH in acts || loc !is Loc.Saf)
                        Design.pill(ctx, "Trash", false, Design.Icon.TRASH, enabled = n && Action.TRASH in acts, labelSp = 15f) { Actions.trash(host, this, items) }
                    else Design.pill(ctx, "Delete", false, Design.Icon.TRASH, enabled = n && Action.DELETE_PERMANENT in acts, labelSp = 15f) { Actions.deletePermanently(host, this, items) },
                    Design.pill(ctx, "More", false, enabled = n, labelSp = 15f) { Actions.selectionSheet(host, this, items) })
            }
            loc is Loc.Zip && error == null -> listOf(Design.pill(ctx, "Extract here", true) { Actions.extract(host, this, Paths.get(loc.zip)) })
            else -> emptyList()
        }
    }

    fun selection(): List<Entry> = shown.filter { it.ref.key in selected }

    /** What may be done with [items] where they are. */
    fun allowed(items: List<Entry>): Set<Action> {
        if (items.isEmpty()) return emptySet()
        val sets = items.map { e ->
            when (e.ref) {
                is Ref.Local -> if (Access.allFiles()) ActionPolicy.local() else emptySet()
                is Ref.Saf -> ActionPolicy.saf(host.saf.caps(folderFlags, e.flags))
                is Ref.InZip -> setOf(Action.OPEN, Action.PROPERTIES)
            }
        }
        return sets.reduce { a, b -> a intersect b }
    }

    private fun startPending(move: Boolean) {
        val items = selection()
        if (items.isEmpty()) return
        endSelect()
        host.pending = FilesActivity.Pending(move, items, loc)
    }

    fun endSelect() { selecting = false; selected.clear(); list.render(); host.chrome() }

    fun canCreate(): Boolean = when (loc) {
        is Loc.Local -> Access.allFiles()
        is Loc.Saf -> folderFlags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0
        else -> false
    }

    /** Paste here: where the pending items may go (plan R1: across a provider only Copy; a provider Move only inside its tree). */
    fun canPaste(): Boolean {
        val p = host.pending ?: return false
        if (error != null || !loaded) return false
        return when (loc) {
            is Loc.Local -> {
                if (!Access.allFiles()) false
                else if (p.move) p.items.all { it.ref is Ref.Local && Paths.get((it.ref as Ref.Local).path).parent.toString() != loc.path }
                else p.items.all { it.ref is Ref.Local || it.ref is Ref.Saf }
            }
            is Loc.Saf -> {
                if (!canCreate()) false
                else if (p.move) p.items.all { it.ref is Ref.Saf && (it.ref as Ref.Saf).tree == loc.tree && it.flags and DocumentsContract.Document.FLAG_SUPPORTS_MOVE != 0 }
                else true
            }
            else -> false
        }
    }

    override fun onBack(): Boolean { if (selecting) { endSelect(); return true }; return false }

    override fun pageKey(dir: Int) { if (dir > 0) list.next() else list.prev() }

    // ------------------------------------------------------------------ sort and filter

    private fun sortSheet() {
        val s = Sheet(ctx, "Sort and filter", bottom = true) { host.closeSheet() }
        val st = host.app.settings
        fun refresh() { host.closeSheet(); apply(true); sortSheet() }
        s.body.addView(Design.sectionLabel(ctx, "Sort by"))
        s.body.addView(pad(Design.segmented(ctx, listOf("Name", "Date", "Size", "Type"), st.sortBy) { st.sortBy = it; refresh() }))
        s.body.addView(Design.sectionLabel(ctx, "Order"))
        s.body.addView(pad(Design.segmented(ctx, listOf("Up", "Down"), if (st.sortDescending) 1 else 0) { st.sortDescending = it == 1; refresh() }))
        s.body.addView(Design.sectionLabel(ctx, "Show"))
        s.body.addView(pad(Design.segmented(ctx, listOf("All", "Folders", "Books"), if (filter < 3) filter else -1) { filter = it; refresh() }))
        s.body.addView(Design.gap(ctx, 8f))
        s.body.addView(pad(Design.segmented(ctx, listOf("Pictures", "Documents", "Other"), if (filter >= 3) filter - 3 else -1) { filter = it + 3; refresh() }))
        s.body.addView(Design.gap(ctx, 12f))
        s.footer(Design.pill(ctx, "Done", true) { host.closeSheet() })
        host.openSheet(s)
    }

    private fun pad(v: View): View = Design.vertical(ctx).apply {
        setPadding(Design.dp(ctx, Design.MARGIN_DP), 0, Design.dp(ctx, Design.MARGIN_DP), 0)
        addView(v)
    }

    // ------------------------------------------------------------------ thumbnails (off unless the setting is on)

    private fun loadThumbs() {
        if (!host.app.settings.thumbnails || thumbsLoading) return
        val want = shown.filter { it.kind == Kind.IMAGE && it.ref is Ref.Local && it.ref.key !in thumbs }.take(60)
        if (want.isEmpty()) return
        thumbsLoading = true
        val px = Design.dp(ctx, 44f)
        host.load({
            want.mapNotNull { e ->
                try { e.ref.key to ThumbnailUtils.createImageThumbnail(File((e.ref as Ref.Local).path), Size(px * 2, px * 2), null) } catch (_: Exception) { null }
            }
        }) { r ->
            thumbsLoading = false
            r.onSuccess { got -> got.forEach { (k, b) -> thumbs[k] = b }; if (got.isNotEmpty()) list.render() }
        }
    }
}

/** Names compared the way people count: "File 2" before "File 10", ignoring case. */
object Natural : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]; val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i; while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j; while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0'); val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb); if (c != 0) return c
                i = ei; j = ej
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar()); if (c != 0) return c
                i++; j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}
