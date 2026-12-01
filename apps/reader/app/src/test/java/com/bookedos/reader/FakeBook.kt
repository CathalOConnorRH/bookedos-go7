// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Looper
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.Book
import com.bookedos.reader.epd.DeviceBackend
import com.bookedos.reader.epd.UpdateQuality
import com.bookedos.reader.ui.ReaderActivity
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/**
 * A stand-in for the engine, with pages a test can count on. Reflowable: [words] numbered words
 * ("a0000", "a0001", ...: every word five letters, so a search can only match whole runs of them), ten to a line and
 * [perPage] to a screen, the number set by the typography as a real layout's would be (smaller type, more words). Fixed:
 * [fixedPages] pages of 600 x 800 points, each with its own ink box. Every call that costs engine time is counted, and
 * [gate] / [searchGate] / [textGate] hold a render, a search or a page's text on the engine thread until a test lets it go.
 * A screen's token is its number, unless [tokensByWord]: then it is where the screen starts (its first word), as the
 * engine's is (a chapter and an offset), so the same screen number in another layout has another token.
 */
class FakeBook(val words: Int = 3000, override val isReflowable: Boolean = true, val fixedPages: Int = 10, val drawText: Boolean = false, val tokensByWord: Boolean = false) : Book {
    override val path = "fake"
    override val format = if (isReflowable) "epub" else "pdf"
    override val title = "A Book"
    override val author = "Someone"
    @Volatile override var pixelsPerPoint = 2f

    @Volatile var perPage = 109
    @Volatile private var key: String? = null
    @Volatile private var viewW = 600f; @Volatile private var viewH = 800f

    val layouts = AtomicInteger()
    val searches = AtomicInteger()
    val renders = ConcurrentHashMap<Int, AtomicInteger>()
    /** text extractions per page (an anchor is one: Book.pageAnchor) */
    val texts = ConcurrentHashMap<Int, AtomicInteger>()
    val located = CopyOnWriteArrayList<String>()
    @Volatile var gate: CountDownLatch? = null
    @Volatile var searchGate: CountDownLatch? = null
    @Volatile var textGate: CountDownLatch? = null
    /** internal links: word index on a page -> the word index (fixed: the page) it goes to */
    @Volatile var linkMap: Map<Int, Int> = emptyMap()
    /** the contents: a title and the word (fixed: the page) it starts at */
    @Volatile var contents: List<Pair<String, Int>> = emptyList()

    fun rendered(page: Int) = renders[page]?.get() ?: 0
    fun texted(page: Int) = texts[page]?.get() ?: 0

    override val pageCount: Int get() = if (isReflowable) (words + perPage - 1) / perPage else fixedPages

    override fun layout(widthPx: Int, heightPx: Int, t: Typography): Boolean {
        if (!isReflowable) return false
        val k = "$widthPx x $heightPx ${t.fontSize} ${Book.Layouts.style(t)}"
        if (k == key) return false
        key = k; perPage = perPageFor(t); viewW = widthPx / pixelsPerPoint; viewH = heightPx / pixelsPerPoint
        layouts.incrementAndGet()
        return true
    }

    fun first(page: Int) = page * perPage
    fun wordsOn(page: Int): IntRange = if (!isReflowable) IntRange.EMPTY else first(page) until min(words, first(page) + perPage)
    fun pageOfWord(i: Int) = i / perPage
    /** a column's width: ten words to a line across the laid-out page, 20 points in from either side */
    private val colW get() = if (isReflowable) (viewW - 40f) / 10f else 50f
    /** where word [i] sits on its page, in points */
    fun boxOf(i: Int): RectF {
        val k = i - first(pageOfWord(i)); val line = k / 10; val col = k % 10
        return RectF(20f + col * colW, 20f + line * 20f, 20f + col * colW + colW * 0.9f, 35f + line * 20f)
    }
    /** the ink on fixed page [page]: a different box on odd and even pages, as a cropped PDF's would be */
    fun inkOf(page: Int): RectF { val m = if (page % 2 == 0) 50f else 100f; return RectF(m, m, 600f - m, 800f - m) }

    override fun tokenFor(page: Int): Long = if (tokensByWord && isReflowable) first(page).toLong() else page.toLong()
    override fun pageFor(token: Long): Int = if (tokensByWord && isReflowable) pageOfWord(token.toInt()) else token.toInt()
    override fun pageSize(page: Int): RectF = if (isReflowable) RectF(0f, 0f, viewW, viewH) else RectF(0f, 0f, 600f, 800f)

    override fun render(page: Int, scale: Float, clip: RectF?, abort: Book.Abort?): Bitmap {
        renders.getOrPut(page) { AtomicInteger() }.incrementAndGet()
        gate?.await(10, TimeUnit.SECONDS)
        val r = clip ?: pageSize(page)
        val bm = Bitmap.createBitmap(((r.width()) * scale).toInt().coerceAtLeast(1), ((r.height()) * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bm.eraseColor(Color.WHITE)
        if (drawText && isReflowable) {
            val c = Canvas(bm); val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = minOf(13f, colW * 0.3f) * scale }
            for (i in wordsOn(page)) { val b = boxOf(i); c.drawText(word(i), b.left * scale, b.bottom * scale - 2f * scale, p) }
        }
        return bm
    }

    override fun contentBox(page: Int): RectF? = if (isReflowable) null else inkOf(page)

    override fun words(page: Int): List<Book.Word> = wordsOn(page).map { Book.Word(word(it), boxOf(it)) }

    override fun select(page: Int, a: PointF, b: PointF): Book.Selection? {
        val ws = wordsOn(page).toList(); if (ws.isEmpty()) return null
        fun nearest(p: PointF) = ws.minByOrNull { val r = boxOf(it); maxOf(r.left - p.x, 0f, p.x - r.right) + maxOf(r.top - p.y, 0f, p.y - r.bottom) * 10 }!!
        val i = nearest(a); val j = nearest(b)
        val run = (minOf(i, j)..maxOf(i, j)).toList()
        return Book.Selection(run.joinToString(" ") { word(it) }, run.groupBy { (it - first(page)) / 10 }.values.map { l -> RectF(boxOf(l.first())).apply { union(boxOf(l.last())) } })
    }

    override fun text(page: Int): String {
        textGate?.await(10, TimeUnit.SECONDS)
        return texts.getOrPut(page) { AtomicInteger() }.incrementAndGet().let { wordsOn(page) }.chunked(10).joinToString("\n") { l -> l.joinToString(" ") { word(it) } }
    }

    override fun search(page: Int, needle: String): List<RectF> {
        searches.incrementAndGet()
        searchGate?.await(10, TimeUnit.SECONDS)
        val ws = wordsOn(page).toList(); if (ws.isEmpty()) return emptyList()
        val s = ws.joinToString(" ") { word(it) }
        val n = needle.trim().replace(Regex("\\s+"), " ").lowercase()
        if (n.isEmpty()) return emptyList()
        val out = ArrayList<RectF>()
        var at = s.indexOf(n)
        while (at >= 0) {
            val w0 = at / 6; val w1 = (at + n.length - 1) / 6
            out.add(RectF(boxOf(ws[w0])).apply { for (k in w0..w1) union(boxOf(ws[k])) })
            at = s.indexOf(n, at + 1)
        }
        return out
    }

    /** While set, a locate for these words waits for its latch (a bookmark's search held, and not the reader's own place's). */
    @Volatile var locateGate: Pair<String, CountDownLatch>? = null

    override fun locate(anchor: String, guess: Int, window: Int): Int {
        located.add(anchor)
        locateGate?.let { (words, latch) -> if (anchor == words) latch.await(10, TimeUnit.SECONDS) }
        return super.locate(anchor, guess, window)
    }

    override fun toc(): List<Book.TocEntry> = contents.map { (t, w) -> Book.TocEntry(t, if (isReflowable) pageOfWord(w) else w, 0) }

    override fun links(page: Int): List<Book.LinkHit> = linkMap.filter { (from, _) -> if (isReflowable) from in wordsOn(page) else false }
        .map { (from, to) -> Book.LinkHit(boxOf(from), pageOfWord(to), null) }

    override fun close() {}

    companion object {
        fun word(i: Int) = "a%04d".format(i)
        /** words a screen for [t], as a layout's would go: fewer at larger sizes, in bold, in the wider face, with more spacing */
        fun perPageFor(t: Typography) = (1200f / t.fontSize * (if (t.bold) 0.85f else 1f) * (if (t.font == "sans-serif") 0.9f else 1f) * (1.35f / t.lineHeight)).toInt()
        fun run(from: Int, to: Int) = (from..to).joinToString(" ") { word(it) }
    }
}

/** What the reading screen asked of the panel. Whole-page TEXT is "not posted", as the daemon's ring would refuse it. */
class PanelRecorder : DeviceBackend {
    override val fastPathAvailable = true
    override val fastPathConfirmed = true
    override val describe = "recorder"
    val requests = CopyOnWriteArrayList<UpdateQuality>()
    /** each request with the box of the screen it was for */
    val boxes = CopyOnWriteArrayList<Pair<Rect, UpdateQuality>>()
    /** told of each request as it is made (to note what was on the glass with it) */
    @Volatile var seen: ((UpdateQuality) -> Unit)? = null
    override fun claimWritingSurface(screenRect: Rect) {}
    override fun releaseWritingSurface() {}
    override fun requestUpdate(rect: Rect, quality: UpdateQuality): Boolean { requests.add(quality); boxes.add(Rect(rect) to quality); seen?.invoke(quality); return quality != UpdateQuality.TEXT }
    /** how many times the screen let the channel go (DeviceBackend.close) */
    @Volatile var closed = 0
    override fun close() { closed++ }
    /** The flashes asked for: a CLEAN in the light, and a FLASH (Clean the screen, a residue clean) in either palette. */
    fun cleans() = requests.count { it == UpdateQuality.CLEAN || it == UpdateQuality.FLASH }
}

/** Opens the reading screen on a [FakeBook] and lets its two threads run until nothing is left to do. */
object Reading {
    /** A book record on a file of [ext], at [page] of [pages] with its [anchor], in [typography] (JSON; "" for the default). */
    fun addBook(ctx: Context, ext: String = "epub", page: Int = 0, pages: Int = 0, anchor: String = "", typography: String = ""): Long {
        val f = File(ctx.filesDir, "book-${System.nanoTime()}.$ext").apply { writeText("a stand-in") }
        val db = Db(ctx)
        val id = db.addBook("content://x/${f.name}", f.absolutePath, "A Book", "Someone", ext, f.length())
        val b = db.book(id)!!
        b.page = page; b.pageCount = pages; b.anchor = anchor; db.saveProgress(b)
        if (typography.isNotEmpty()) db.saveTypography(id, typography)
        return id
    }

    fun controller(ctx: Context, id: Long, fake: FakeBook, panel: PanelRecorder? = null): ActivityController<ReaderActivity> {
        ReaderActivity.openBook = { _, _ -> fake }
        ReaderActivity.panelFor = panel?.let { p -> { _ -> p } }
        return Robolectric.buildActivity(ReaderActivity::class.java, Intent(ctx, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, id))
    }

    fun open(ctx: Context, id: Long, fake: FakeBook, panel: PanelRecorder? = null): ReaderActivity =
        // in front with its window's focus, as on the device: cleans go only to the screen in front (PanelClean)
        controller(ctx, id, fake, panel).setup().windowFocusChanged(true).get().also { settle(it) }

    /** Runs the engine's queue and the main thread's, back and forth, until both are quiet. */
    fun settle(a: ReaderActivity) { repeat(12) { a.engineIdle(); shadowOf(Looper.getMainLooper()).idle() } }

    fun reset() { ReaderActivity.openBook = { f, t -> Book.open(f, t) }; ReaderActivity.panelFor = null }
}
