// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import com.bookedos.files.core.Sizes
import com.bookedos.files.core.Tree
import com.bookedos.files.data.Entry
import com.bookedos.files.data.Mime
import com.bookedos.files.data.Ref
import com.bookedos.files.data.Volumes
import java.nio.file.Files
import java.nio.file.Paths

/** A name typed on the keyboard: rename, new folder, compress, search. The error, if any, stays under the field. */
class NameSheet(
    private val host: FilesActivity, title: String, initial: String, confirm: String,
    selectBase: Boolean = true, search: Boolean = false, private val onDone: (String, NameSheet) -> Unit,
) : Sheet(host, title, bottom = true, onClose = { host.closeSheet() }) {

    val field = EditText(host).apply {
        setText(initial)
        setTextColor(Design.INK); setHintTextColor(Design.HINT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        background = Design.rounded(host, Design.PAPER, Design.INK, 10f, 1.5f)
        setPadding(Design.dp(host, 14f), Design.dp(host, 12f), Design.dp(host, 14f), Design.dp(host, 12f))
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or (if (search) 0 else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        imeOptions = (if (search) EditorInfo.IME_ACTION_SEARCH else EditorInfo.IME_ACTION_DONE) or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setOnEditorActionListener { _, _, _ -> submit(); true }
        val dot = initial.lastIndexOf('.')
        if (selectBase && dot > 0) setSelection(0, dot) else setSelection(initial.length)
    }
    private val error = Design.para(host, "", 15f, 700).apply { visibility = View.GONE }

    init {
        body.addView(Design.vertical(host).apply {
            setPadding(Design.dp(host, Design.MARGIN_DP), Design.dp(host, 14f), Design.dp(host, Design.MARGIN_DP), 0)
            addView(field, Design.matchWrap())
        })
        body.addView(error)
        footer(Design.pill(host, "Cancel", false) { host.closeSheet() }, Design.pill(host, confirm, true) { submit() })
        field.post {
            field.requestFocus()
            host.getSystemService(InputMethodManager::class.java)?.showSoftInput(field, 0)
        }
    }

    private fun submit() { onDone(field.text.toString().trim(), this) }

    fun fail(text: String) { error.text = text; error.visibility = View.VISIBLE }
}

/** A decision with fixed Confirm and Cancel, in the same window. */
fun confirmSheet(host: FilesActivity, title: String, text: String, confirm: String, onConfirm: () -> Unit) {
    val s = Sheet(host, title, bottom = true) { host.closeSheet() }
    s.body.addView(Design.para(host, text, 17f))
    s.footer(Design.pill(host, "Cancel", false) { host.closeSheet() }, Design.pill(host, confirm, true) { host.closeSheet(); onConfirm() })
    host.openSheet(s)
}

/** A grid of actions for an item or a selection: two per row, every one a 48 dp target, unusable ones in DISABLED. */
class ActionGrid(private val host: FilesActivity) : LinearLayout(host) {
    private var row: LinearLayout? = null
    init { orientation = VERTICAL; setPadding(Design.dp(host, 12f), Design.dp(host, 8f), Design.dp(host, 12f), Design.dp(host, 8f)) }

    fun add(label: String, icon: Design.Icon, enabled: Boolean = true, onClick: () -> Unit) {
        val r = row?.takeIf { it.childCount < 2 } ?: Design.horizontal(host).also { row = it; addView(it, Design.matchWrap()) }
        r.addView(Design.horizontal(host).apply {
            layoutParams = LinearLayout.LayoutParams(0, Design.rowPx(host, 52f), 1f)
            setPadding(Design.dp(host, 8f), 0, Design.dp(host, 8f), 0)
            val fg = if (enabled) Design.INK else Design.DISABLED
            addView(Design.icon(host, icon, 24f, fg).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = Design.dp(host, 14f) })
            addView(Design.line(host, label, 16f, 400, fg).apply { layoutParams = Design.weighted() })
            isClickable = enabled; isEnabled = enabled
            contentDescription = if (enabled) label else "$label, not available here"
            if (enabled) setOnClickListener { host.closeSheet(); onClick() }
        })
    }
}

/** Name, place, size, items, date, type; a folder's size is counted off the main thread. */
class PropertiesSheet(private val host: FilesActivity, private val e: Entry, noApp: Boolean = false) :
    Sheet(host, if (noApp) "No app opens this" else e.name, bottom = true, onClose = { host.closeSheet() }) {

    private fun line(label: String, value: String): LinearLayout = Design.horizontal(host).apply {
        setPadding(Design.dp(host, Design.MARGIN_DP), Design.dp(host, 8f), Design.dp(host, Design.MARGIN_DP), Design.dp(host, 8f))
        addView(Design.text(host, label, 15f, 700).apply { layoutParams = LinearLayout.LayoutParams(Design.dp(host, 110f), LinearLayout.LayoutParams.WRAP_CONTENT) })
        addView(Design.text(host, value, 15f).apply { layoutParams = Design.weighted(); gravity = Gravity.START or Gravity.CENTER_VERTICAL; maxLines = 3 })
    }

    init {
        if (noApp) body.addView(line("Name", e.name))
        val where = when (val r = e.ref) {
            is Ref.Local -> Paths.get(r.path).parent?.let { p -> Volumes.of(host, p)?.let { v -> v.label + "/" + v.root.toPath().relativize(p) } ?: p.toString() } ?: ""
            is Ref.Saf -> "Selected folder (the provider's)"
            is Ref.InZip -> java.io.File(r.zip).name + "/" + r.inner.substringBeforeLast('/', "")
        }
        body.addView(line("Where", where.trimEnd('/')))
        val size = line("Size", if (e.isDir) "Counting" else "${Sizes.format(e.size)} (${"%,d".format(e.size)} bytes)")
        body.addView(size)
        if (e.isDir && e.items >= 0) body.addView(line("Items", e.items.toString()))
        if (e.modified > 0) body.addView(line("Modified", java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(e.modified)))
        body.addView(line("Type", if (e.isDir) "Folder" else Mime.of(e.name, e.mime)))
        val r = e.ref
        if (e.isLink && r is Ref.Local) body.addView(line("Link to", try { Files.readSymbolicLink(Paths.get(r.path)).toString() } catch (_: Exception) { "" }))
        if (e.isDir && r is Ref.Local) host.load({ Tree.size(Paths.get(r.path)) }) { res ->
            res.onSuccess { b -> ((size.getChildAt(1)) as android.widget.TextView).text = Sizes.format(b) }
        } else if (e.isDir) ((size.getChildAt(1)) as android.widget.TextView).text = "Not counted"
        if (noApp) footer(Design.pill(host, "Open with", false) { host.closeSheet(); Opener.view(host, e, chooser = true) },
            Design.pill(host, "Share", true) { host.closeSheet(); Opener.share(host, listOf(e)) })
        else footer(Design.pill(host, "Close", true) { host.closeSheet() })
    }
}

/** Show hidden files; thumbnails in picture folders; About. */
fun settingsSheet(host: FilesActivity, onChange: () -> Unit) {
    val s = Sheet(host, "Settings", bottom = true) { host.closeSheet() }
    val st = host.app.settings
    fun toggleRow(title: String, get: () -> Boolean, set: (Boolean) -> Unit): View {
        val t = Design.Toggle(host, get())
        return Design.row(host, title, right = t) { set(!get()); t.on = get(); onChange() }.apply {
            contentDescription = title; isSelected = get()
        }
    }
    s.body.addView(toggleRow("Show hidden files", { st.showHidden }, { st.showHidden = it }))
    s.body.addView(Design.hairline(host))
    s.body.addView(toggleRow("Thumbnails", { st.thumbnails }, { st.thumbnails = it }))
    s.body.addView(Design.hairline(host))
    s.body.addView(Design.sectionLabel(host, "About").apply { isAccessibilityHeading = true })
    s.body.addView(Design.vertical(host).apply {
        setPadding(Design.dp(host, Design.MARGIN_DP), 0, Design.dp(host, Design.MARGIN_DP), Design.dp(host, 12f))
        val version = try { host.packageManager.getPackageInfo(host.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        addView(Design.line(host, host.getString(com.bookedos.files.R.string.app_name), 17f))
        for (line in listOf("Version $version", "A BookedOS Development app, made in 2026"))
            addView(Design.line(host, line, 14f).apply { setPadding(0, Design.dp(host, 5f), 0, 0) })
    })
    s.footer(Design.pill(host, "Done", true) { host.closeSheet() })
    host.openSheet(s)
}
