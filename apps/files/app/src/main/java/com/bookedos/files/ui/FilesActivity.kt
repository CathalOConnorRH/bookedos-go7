// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.bookedos.files.App
import com.bookedos.files.core.FilesException
import com.bookedos.files.data.Entry
import com.bookedos.files.data.LocalRepository
import com.bookedos.files.data.SafRepository
import com.bookedos.files.data.Volumes
import com.bookedos.files.engine.Jobs
import java.util.concurrent.Executors

/**
 * The app: one window, a stack of pages (Home, folders, Trash, Jobs) under a 56 dp header, with the page's main
 * actions in a fixed row at the foot, and sheets laid over it in the same window for every decision. Nothing opens a
 * window of its own except what the person asked for: the system's grant and folder picker screens, and other apps
 * opening or receiving a file.
 */
class FilesActivity : Activity() {

    lateinit var app: App; private set
    lateinit var header: HeaderView; private set
    lateinit var actionRow: ActionRow; private set
    lateinit var sheets: SheetHost; private set
    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var column: LinearLayout
    private val stack = ArrayList<Page>()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var resumed = false
    private var destroyed = false

    /** Copy or Move waiting for a destination ("Paste here"). */
    var pending: Pending? = null
        set(v) { field = v; chrome() }

    val saf by lazy { SafRepository(this) }
    fun local(): LocalRepository = LocalRepository(Volumes.policy(this))

    private val onJobs: () -> Unit = { if (resumed) page().onJobsChanged() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = App.of(this)
        root = FrameLayout(this).apply { setBackgroundColor(Design.PAPER) }
        column = Design.vertical(this).apply { layoutParams = Design.fill() }
        header = HeaderView(this).apply { onBack = { back() } }
        column.addView(header)
        column.addView(Design.hairline(this))
        content = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        column.addView(content)
        actionRow = ActionRow(this)
        column.addView(actionRow)
        root.addView(column)
        sheets = SheetHost(root, column).apply { onChange = { hideKeyboard() } }
        Design.insetForSystemBars(root)
        setContentView(root)
        Design.holdKeyFocus(root)
        push(HomePage(this))
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handle(intent) }

    private fun handle(i: Intent) {
        if (i.getBooleanExtra(EXTRA_JOBS, false)) { i.removeExtra(EXTRA_JOBS); sheets.closeAll(); if (page() !is JobPage) push(JobPage(this)) }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Jobs.listen(onJobs)
        page().onResume()
        chrome()
    }

    override fun onPause() { resumed = false; Jobs.forget(onJobs); super.onPause() }

    override fun onDestroy() { destroyed = true; io.shutdownNow(); stack.forEach { it.onLeave() }; super.onDestroy() }

    // ------------------------------------------------------------------ pages

    fun page(): Page = stack.last()

    fun push(p: Page) {
        if (stack.isNotEmpty()) page().onLeave()
        stack += p
        show()
    }

    /** Back to an earlier page of the stack (a breadcrumb), or a new one. */
    fun popTo(p: Page) {
        while (stack.size > 1 && page() !== p) { page().onLeave(); stack.removeAt(stack.size - 1) }
        show()
    }

    fun pages(): List<Page> = stack.toList()

    fun replace(p: Page) { page().onLeave(); stack[stack.size - 1] = p; show() }

    fun pop(): Boolean {
        if (stack.size <= 1) return false
        page().onLeave(); stack.removeAt(stack.size - 1); show(); return true
    }

    private fun show() {
        sheets.closeAll()
        content.removeAllViews()
        content.addView(page().view, Design.fill())
        if (resumed) page().onResume()      // else onResume loads it, once
        chrome()
    }

    /** Header and action row from the page (and from destination mode). */
    fun chrome() {
        if (stack.isEmpty()) return
        val p = page()
        header.set(p.title, stack.size > 1, p.headerButtons())
        actionRow.set(p.actions())
    }

    fun back() {
        when {
            sheets.isOpen -> sheets.close()
            page().onBack() -> Unit
            pop() -> Unit
            pending != null -> pending = null
            else -> finish()
        }
    }

    @Deprecated("the platform's back path; the manifest keeps it in force (enableOnBackInvokedCallback=false)")
    override fun onBackPressed() = back()

    /** Page keys turn list pages. The volume keys are left to the system. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val dir = when (keyCode) { KeyEvent.KEYCODE_PAGE_DOWN -> 1; KeyEvent.KEYCODE_PAGE_UP -> -1; else -> 0 }
        if (dir != 0) {
            val top = sheets.top
            if (top == null) { page().pageKey(dir); return true }
            if (top is Pageable) { top.pageKey(dir); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ------------------------------------------------------------------ sheets and notices

    fun openSheet(v: View) { sheets.open(v) }
    fun closeSheet() { sheets.close() }

    /** A result or a refusal, in words, until the person closes it. Never a toast. */
    fun notice(title: String, text: String) {
        val s = Sheet(this, title, bottom = true) { closeSheet() }
        s.body.addView(Design.para(this, text, 17f))
        s.footer(Design.pill(this, "OK", true) { closeSheet() })
        openSheet(s)
    }

    fun hideKeyboard() {
        currentFocus?.let { getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0); it.clearFocus() }
    }

    // ------------------------------------------------------------------ work off the main thread

    /** Runs [work] on the app's I/O thread and hands the result to [done] on the main thread, unless the screen went away. */
    fun <T> load(work: () -> T, done: (Result<T>) -> Unit) {
        if (destroyed) return
        try {
            io.execute {
                val r = try { Result.success(work()) } catch (x: Throwable) { if (x is Error && x !is OutOfMemoryError) throw x; Result.failure(x) }
                main.post { if (!destroyed) done(r) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    /** The words for a failure. */
    fun words(x: Throwable): String = when (x) {
        is FilesException -> x.message ?: "Could not finish"
        is SecurityException -> "Access lost"
        is OutOfMemoryError -> "Too large to show"
        else -> "Could not finish"
    }

    // ------------------------------------------------------------------ the system folder picker (Selected folders only)

    fun pickFolder() {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), REQ_TREE)
        } catch (_: Exception) { notice("Can't add a folder", "The system folder picker is not available.") }
    }

    @Deprecated("plain Activity result path; no AndroidX here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri: Uri = data?.data ?: return
        if (requestCode == REQ_TREE && resultCode == RESULT_OK) {
            try { saf.add(uri) } catch (x: Exception) { notice("Can't add this folder", words(x)); return }
            page().onResume()
        }
    }

    /** One of the stacked pages. */
    abstract class Page(val host: FilesActivity) {
        abstract val title: String
        abstract val view: View
        open fun headerButtons(): List<View> = emptyList()
        open fun actions(): List<View> = emptyList()
        /** On screen again: reload what may have changed. */
        open fun onResume() {}
        open fun onLeave() {}
        /** Back handled inside the page (leaving select mode). */
        open fun onBack(): Boolean = false
        open fun pageKey(dir: Int) {}
        open fun onJobsChanged() {}
    }

    /** Copy or move these, once a folder is picked. */
    data class Pending(val move: Boolean, val items: List<Entry>, val from: Loc)

    companion object {
        const val EXTRA_JOBS = "jobs"
        private const val REQ_TREE = 11
    }
}
