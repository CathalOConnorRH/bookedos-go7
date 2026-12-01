// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.bookedos.inknotes.data.Library
import com.bookedos.inknotes.data.Template
import com.bookedos.inknotes.data.label

/**
 * Every page of a notebook as a borderless thumbnail, the current one ringed, with the paper
 * templates docked at the foot beside Add page. Tapping a page opens the editor on it. This is
 * where page navigation went when the editor lost its third bar.
 *
 * Thumbnails are written by the editor when a page is left, so a page that was never opened has
 * no picture yet and is drawn as its paper. That is accurate: nothing has been written on it.
 */
class PagesActivity : Activity() {

    private lateinit var library: Library
    private lateinit var notebook: Library.Notebook
    private var current = 1
    private lateinit var grid: LinearLayout
    private lateinit var templates: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        library = Library(this)
        val nb = intent.getStringExtra(NoteActivity.EXTRA_NOTEBOOK)?.let { library.byId(it) }
        if (nb == null) { finish(); return }
        notebook = nb
        current = intent.getIntExtra(NoteActivity.EXTRA_PAGE, nb.pages.firstOrNull() ?: 1)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Design.PAPER) }
        Eink.insetForStatusBar(root)

        val head = Design.bar(this, Design.HEADER_DP, Design.CHROME, 2f, 12f)
        head.addView(Design.IconButton(this, Design.Icon.BACK, 22f, Design.TAP_DP, Design.TAP_DP).apply { setOnClickListener { finish() } })
        head.addView(Design.text(this, "Pages", 17f, 500).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(Design.text(this, "Convert all", 13.5f, 500).apply {
            setPadding(Design.dp(context, 8f), Design.dp(context, 12f), Design.dp(context, 14f), Design.dp(context, 12f))
            setOnClickListener {
                startActivity(Intent(this@PagesActivity, NoteActivity::class.java)
                    .putExtra(NoteActivity.EXTRA_NOTEBOOK, notebook.id)
                    .putExtra(NoteActivity.EXTRA_PAGE, current)
                    .putExtra(NoteActivity.EXTRA_CONVERT_ALL, true)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            }
        })
        // Multi-select of pages is in the design and not in this build: drawn, greyed, inert.
        head.addView(Design.text(this, "Select", 13.5f, 500, Design.DISABLED).apply {
            setPadding(Design.dp(context, 8f), Design.dp(context, 12f), 0, Design.dp(context, 12f))
        })
        root.addView(head)
        root.addView(Design.hairline(this))

        grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Design.dp(context, 20f), Design.dp(context, 18f), Design.dp(context, 20f), Design.dp(context, 18f))
        }
        root.addView(ScrollView(this).apply {
            addView(grid)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        })

        root.addView(Design.hairline(this))
        val foot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Design.CHROME)
            setPadding(Design.dp(context, 20f), Design.dp(context, 16f), Design.dp(context, 20f), Design.dp(context, 20f))
        }
        templates = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        foot.addView(templates)
        foot.addView(Design.text(this, "Add page", 14.5f, 500, Design.PAPER).apply {
            gravity = Gravity.CENTER
            setPadding(Design.dp(context, 24f), 0, Design.dp(context, 24f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Design.dp(context, 52f)).apply {
                leftMargin = Design.dp(context, 18f)
            }
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE; cornerRadius = Design.dpf(context, 26f); setColor(Design.INK)
            }
            setOnClickListener {
                val n = library.addPage(notebook)
                openPage(n)
            }
        })
        root.addView(foot)
        setContentView(root)
        build()
        fillMissingThumbnails()
    }

    /**
     * A thumbnail is normally written when a page is left in the editor, so a page that was only
     * ever read (by search, by convert) has none. Make the missing ones in the background and
     * rebuild once, rather than drawing paper for a page that has words on it.
     */
    private fun fillMissingThumbnails() {
        val stale = { n: Int -> com.bookedos.inknotes.data.thumbnailIsStale(notebook.pageFile(n), notebook.thumbFile(n)) }
        Thread {
            /** Pictures made again for the pages [which] picks among the stale ones; true if any picture changed. */
            fun renew(which: (Int) -> Boolean): Boolean {
                var changed = false
                for (n in notebook.pages) {
                    if (!stale(n) || !which(n)) continue
                    val p = com.bookedos.inknotes.data.Page(notebook.pageFile(n), template = notebook.template)
                    try {
                        p.load()
                        val thumb = notebook.thumbFile(n)
                        if (p.strokeCount > 0 || p.texts.isNotEmpty()) { if (com.bookedos.inknotes.data.PageExport.writeThumbnail(p, thumb)) changed = true }
                        else if (thumb.exists() && thumb.delete()) changed = true   // everything on it was erased: its picture is paper again
                    }
                    catch (_: Exception) {} finally { p.close() }
                }
                return changed
            }
            // a page with no picture at all, at once, as before
            var changed = renew { !notebook.thumbFile(it).exists() }
            // A picture older than its page (2026-10-01): the page was changed after it was pictured. The editor writes
            // the picture of the page it has just left on a thread of its own, so that one is given a moment to land;
            // what is still old after that is made again here (a page changed by Convert all, or left before every
            // page had a picture kept).
            if (notebook.pages.any(stale)) {
                try { Thread.sleep(400) } catch (_: InterruptedException) {}
                if (renew { true }) changed = true
            }
            // a picture written since the grid was drawn (the editor's): the grid shows the one before it
            if (!changed) changed = notebook.pages.any { (shownAt[it] ?: 0L) != notebook.thumbFile(it).lastModified() }
            // only when a picture changed: a page with nothing on it never gets one, and rebuilding for it drew the grid a second time for nothing
            runOnUiThread { if (changed && !isFinishing) build() }
        }.start()
    }
    /** When each page's picture, as drawn in the grid, was written (0: no picture). */
    private val shownAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    private fun openPage(n: Int) {
        startActivity(Intent(this, NoteActivity::class.java)
            .putExtra(NoteActivity.EXTRA_NOTEBOOK, notebook.id)
            .putExtra(NoteActivity.EXTRA_PAGE, n)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun build() {
        grid.removeAllViews()
        val cellH = Design.dp(this, 186f)
        notebook.pages.chunked(3).forEach { trio ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cellH).apply { bottomMargin = Design.dp(context, 16f) }
            }
            for (i in 0 until 3) {
                val n = trio.getOrNull(i)
                val cell: View = if (n == null) View(this) else pageCell(n, notebook.pages.indexOf(n))
                cell.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i > 0) leftMargin = Design.dp(this@PagesActivity, 16f)
                }
                row.addView(cell)
            }
            grid.addView(row)
        }

        templates.removeAllViews()
        for (t in Template.entries) {
            val on = t == notebook.template
            templates.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = Design.dp(context, 12f) }
                isClickable = true
                setOnClickListener { notebook.template = t; library.write(notebook); build() }
                addView(Design.PaperView(this@PagesActivity).apply {
                    template = t; ringDp = if (on) 2f else 0f
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 52f))
                })
                addView(Design.text(this@PagesActivity, t.label(), 12.5f, if (on) 500 else 400, Design.INK).apply {
                    gravity = Gravity.CENTER          // the name belongs under its paper, not against the left edge
                    setPadding(0, Design.dp(context, 8f), 0, 0)
                })
            })
        }
    }

    private fun pageCell(n: Int, ordinal: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        setOnClickListener { openPage(n) }
        addView(Design.PaperView(this@PagesActivity).apply {
            template = notebook.template; pitchDp = 11f
            ringDp = if (n == current) 2f else 0f
            val thumb = notebook.thumbFile(n)
            shownAt[n] = thumb.lastModified()
            if (thumb.exists()) bitmap = BitmapFactory.decodeFile(thumb.absolutePath)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        })
        val label = LinearLayout(this@PagesActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 28f))
        }
        label.addView(Design.text(this@PagesActivity, String.format("%02d", ordinal + 1), 12f, 500, Design.INK))
        if (n == current) label.addView(Design.text(this@PagesActivity, "current", 11.5f, 400, Design.INK).apply { setPadding(Design.dp(context, 6f), 0, 0, 0) })
        addView(label)
    }

    companion object {
        fun open(ctx: Context, notebookId: String, currentPage: Int) =
            ctx.startActivity(Intent(ctx, PagesActivity::class.java)
                .putExtra(NoteActivity.EXTRA_NOTEBOOK, notebookId)
                .putExtra(NoteActivity.EXTRA_PAGE, currentPage))
    }
}
