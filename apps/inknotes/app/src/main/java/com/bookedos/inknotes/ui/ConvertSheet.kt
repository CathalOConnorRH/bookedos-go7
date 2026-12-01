// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.content.Context
import android.graphics.RectF
import android.os.Build
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.bookedos.inknotes.data.Library
import com.bookedos.inknotes.data.Page
import com.bookedos.inknotes.data.PageIndex
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.TextBox
import com.bookedos.inknotes.ink.TextRenderer
import com.bookedos.inknotes.recognize.RecognizedLine
import com.bookedos.inknotes.recognize.Recognizer
import com.bookedos.inknotes.recognize.asText
import kotlinx.coroutines.launch

/**
 * Convert to text, as one modal card (2026-09-22): the words the reader found, editable,
 * what to do with them, and Convert.
 *
 * There is no scope picker any more. What is converted is what the writer acted on: the lasso
 * selection if one is up, this page if it was asked for from the page menu, the notebook if it was
 * asked for from the library. A row of chips naming it again asked the same question twice, and on
 * a one-page notebook "This page" and "All 1 page" were the same button printed twice.
 *
 * Recognition is a guess and the writer is the only one who can say whether the guess is right, so
 * the result is always shown editable before anything is kept. The field holds no focus until it is
 * tapped: a focused field here brought up the stylus handwriting toolbar, floating over the card
 * with the title behind it, and the keyboard should belong to whoever asks for it. Tapping the text
 * takes focus and raises the keyboard; automatic stylus handwriting is off on these fields, because
 * writing with the pen is what the page behind is for.
 *
 * The three apply modes are the design's, and each rewrites the line beneath it:
 *   Replace       the strokes are removed and a text box takes their place; undo brings them back
 *   Insert below  the handwriting stays and a text box is added underneath it
 *   Copy          the page is untouched; the text goes to the clipboard and into the search index
 *
 * The card is built once and its parts are filled in as the reader finishes, rather than rebuilt:
 * on this panel every rebuild is a flash.
 */
class ConvertSheet(private val ctx: Context, private val host: Host) {

    interface Host {
        val notebook: Library.Notebook
        val pageIndex: Int
        val currentPage: Page?
        fun selectedStrokes(): List<Stroke>
        fun recognizer(): Recognizer
        /** A card is up: the daemon inks straight from the digitizer and has to be told to stop. */
        fun modalUp(up: Boolean)
        fun pageChanged()
        fun toast(s: String)
        /** The recogniser's language, for the line at the foot of the card. */
        val languageName: String
        fun openLanguagePicker()
    }

    /** What the writer acted on. Set by whoever opened the card, never asked about again. */
    enum class Scope { SELECTION, PAGE, ALL }
    enum class Mode { REPLACE, INSERT_BELOW, COPY }

    /** One page's result. [text] is what will be committed, edits included. */
    class PageResult(
        val pageNumber: Int, val ordinal: Int,
        var lines: List<RecognizedLine>, var text: String,
        var strokeCount: Int, var skipped: Boolean, var edited: Boolean = false,
    )

    private var scope = Scope.PAGE
    private var mode = Mode.REPLACE
    /** 0 is Match, 1..4 index [TextBox.SIZES]. See [paintSize]. */
    private var sizeChoice = 0
    private val results = LinkedHashMap<Int, PageResult>()   // by page number
    private var running = false

    private val act get() = ctx as android.app.Activity
    private fun dp(v: Float) = Design.dp(ctx, v)

    // the card's parts, kept so they can be filled in place
    private var card: Design.Card? = null
    private var status: TextView? = null
    private var editField: EditText? = null
    private var countLine: TextView? = null
    private var listBox: LinearLayout? = null
    private var listScroll: View? = null
    private var modeHost: FrameLayout? = null
    private var modeNote: TextView? = null
    private var sizeHost: FrameLayout? = null
    private var sizeNote: TextView? = null
    private var cta: TextView? = null

    fun open(initial: Scope) {
        scope = if (initial == Scope.SELECTION && host.selectedStrokes().isEmpty()) Scope.PAGE else initial
        results.clear()
        build()
        recognise()
    }

    // ------------------------------------------------------------------ the card

    private fun build() {
        host.modalUp(true)
        val c = Design.Card(act, "Convert to text") { host.modalUp(false) }
        card = c

        status = Design.text(ctx, "Reading the handwriting", 14f, 400, Design.INK).apply {
            setPadding(0, dp(12f), 0, 0); setLineSpacing(0f, 1.3f)
        }
        c.content(status!!)

        if (scope == Scope.ALL) {
            val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            listBox = list
            // a long notebook scrolls inside the card rather than growing it off the panel; a short one
            // takes only the room it needs
            listScroll = object : ScrollView(ctx) {
                override fun onMeasure(w: Int, h: Int) =
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(dp(320f), MeasureSpec.AT_MOST))
            }.apply {
                isVerticalScrollBarEnabled = false
                addView(list)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(10f) }
                visibility = View.GONE
            }
            c.content(listScroll!!)
        } else {
            editField = textField(minLines = 2, maxLines = 6).apply { visibility = View.GONE }
            c.content(editField!!.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(12f) }
            })
            countLine = Design.text(ctx, "", 12.5f, 400, Design.INK).apply {
                setPadding(0, dp(8f), 0, 0); visibility = View.GONE
            }
            c.content(countLine!!)
        }

        sizeHost = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        c.content(sizeHost!!)
        sizeNote = Design.text(ctx, "", 12.5f, 400, Design.INK).apply {
            setPadding(0, dp(8f), 0, 0); setLineSpacing(0f, 1.35f)
        }
        c.content(sizeNote!!)

        modeHost = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        c.content(modeHost!!)
        modeNote = Design.text(ctx, "", 12.5f, 400, Design.INK).apply {
            setPadding(0, dp(8f), 0, 0); setLineSpacing(0f, 1.35f)
        }
        c.content(modeNote!!)
        paintMode()
        paintSize()

        c.content(Design.text(ctx, "Language · ${host.languageName}", 12.5f, 400, Design.INK).apply {
            setPadding(0, dp(14f), 0, 0)
            isClickable = true
            setOnClickListener { host.openLanguagePicker() }
        })

        c.buttons(Triple("Cancel", false) { false }, Triple("Convert", true) { commit(); false })
        cta = c.buttonViews.lastOrNull()
        setCtaReady(false)
        c.show(560f)
    }

    /** The filled button only answers once there is something to convert; until then it says what it is doing. */
    private fun setCtaReady(ready: Boolean) {
        val b = cta ?: return
        b.isClickable = ready
        b.alpha = if (ready) 1f else 0.45f
        val touch = results.values.count { !it.skipped && it.text.isNotBlank() }
        b.text = when {
            !ready && running -> "Reading"
            scope == Scope.ALL -> "Convert $touch page" + (if (touch == 1) "" else "s")
            else -> "Convert"
        }
    }

    private fun paintMode() {
        val host0 = modeHost ?: return
        val modes = listOf(Mode.REPLACE to "Replace", Mode.INSERT_BELOW to "Insert below", Mode.COPY to "Copy")
        host0.removeAllViews()
        host0.addView(Design.segmented(ctx, modes.map { it.second }, modes.indexOfFirst { it.first == mode }) { i ->
            mode = modes[i].first; paintMode()
        }.apply {
            // the segmented control is built for a full-width sheet; inside a card the card's own padding is the margin
            (layoutParams as? LinearLayout.LayoutParams)?.let { it.leftMargin = 0; it.rightMargin = 0; it.topMargin = dp(18f) }
        })
        modeNote?.text = when (mode) {
            Mode.REPLACE -> "The strokes are removed and a text box takes their place. Undo brings the handwriting back."
            Mode.INSERT_BELOW -> "The handwriting stays where it is and a text box is added underneath."
            Mode.COPY -> "The page is left untouched. The text goes to the clipboard and into search."
        }
        paintSize()
    }

    /**
     * How big the typed words come out (2026-09-23).
     *
     * Match is the first choice and the one it opens on, because the point of replacing a piece of
     * handwriting is to get the same thing typed: a heading stays a heading, a note in the margin
     * stays small. A fixed 30 made every conversion the same size as every other, so a lassoed
     * title came back as body text.
     *
     * Match makes the typed words as wide as the handwriting's bounding box: see [sizeToFit].
     *
     * Copy has no text box at all, only the clipboard and the search index, so there is nothing
     * for a size to apply to and the row is not shown.
     */
    private fun paintSize() {
        val host0 = sizeHost ?: return
        val copying = mode == Mode.COPY
        host0.visibility = if (copying) View.GONE else View.VISIBLE
        sizeNote?.visibility = if (copying) View.GONE else View.VISIBLE
        if (copying) { host0.removeAllViews(); return }
        val labels = listOf("Match") + TextBox.SIZE_LABELS
        host0.removeAllViews()
        host0.addView(Design.segmented(ctx, labels, sizeChoice) { i ->
            sizeChoice = i; paintSize()
        }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.let { it.leftMargin = 0; it.rightMargin = 0; it.topMargin = dp(18f) }
        })
        sizeNote?.text =
            if (sizeChoice == 0) "As wide as the handwriting it came from."
            else "One size, whatever the handwriting was."
    }

    /**
     * A field that types only when it is asked to. It takes no focus while the card opens, so nothing
     * floats over the card uninvited; a tap gives it focus and brings the keyboard up. The caret is
     * steady on purpose: a blinking one makes the daemon repaint the whole panel every 1.5 s.
     */
    private fun textField(minLines: Int, maxLines: Int): EditText = EditText(ctx).apply {
        setTextColor(Design.INK); setHintTextColor(Design.INK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        this.minLines = minLines; this.maxLines = maxLines
        gravity = Gravity.TOP or Gravity.START
        isCursorVisible = false
        setLineSpacing(0f, 1.25f)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = Design.dpf(ctx, 10f); setColor(Design.PAPER); setStroke(Design.dp(ctx, 1.5f), Design.OUTLINE)
        }
        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        if (Build.VERSION.SDK_INT >= 33) isAutoHandwritingEnabled = false
        isFocusable = false; isFocusableInTouchMode = false; isClickable = true
        setOnClickListener {
            isFocusable = true; isFocusableInTouchMode = true
            if (requestFocus()) setSelection(text.length)
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    // ------------------------------------------------------------------ recognition

    private fun recognise() {
        val r = host.recognizer()
        running = true
        setCtaReady(false)
        kotlinx.coroutines.MainScope().let { ms ->
            ms.launch {
                val st = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { r.refreshState() }
                when (st) {
                    is com.bookedos.inknotes.recognize.ModelState.Ready -> {
                        try { readScope(r) } catch (e: Exception) { host.toast("Recognition failed: ${e.message}") }
                        running = false; fill()
                    }
                    is com.bookedos.inknotes.recognize.ModelState.Unavailable -> {
                        running = false; card?.dismiss(); host.toast(st.reason)
                    }
                    else -> { running = false; card?.dismiss(); host.toast("Handwriting recognition is not ready yet.") }
                }
            }
        }
    }

    private suspend fun readScope(r: Recognizer) {
        val nb = host.notebook
        when (scope) {
            Scope.SELECTION, Scope.PAGE -> {
                val p = host.currentPage ?: return
                val strokes = if (scope == Scope.SELECTION) host.selectedStrokes() else p.strokes.toList()
                val n = nb.pages[host.pageIndex]
                results[n] = readOne(r, n, host.pageIndex, strokes, p.width, p.height)
            }
            Scope.ALL -> for ((i, n) in nb.pages.withIndex()) {
                if (results.containsKey(n)) continue
                if (i == host.pageIndex && host.currentPage != null) {
                    val p = host.currentPage!!
                    results[n] = readOne(r, n, i, p.strokes.toList(), p.width, p.height)
                } else {
                    val p = Page(nb.pageFile(n), template = nb.template)
                    try { p.load(); results[n] = readOne(r, n, i, p.strokes.toList(), p.width, p.height) }
                    finally { p.close() }
                }
                fill()   // the list fills in as pages are read, so a long notebook is not a blank wait
            }
        }
    }

    private suspend fun readOne(r: Recognizer, n: Int, ordinal: Int, strokes: List<Stroke>, w: Float, h: Float): PageResult {
        if (strokes.isEmpty()) return PageResult(n, ordinal, emptyList(), "", 0, skipped = true)
        val lines = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { r.recognize(strokes, w, h) }
        val text = lines.asText()
        return PageResult(n, ordinal, lines, text, strokes.size, skipped = text.isBlank())
    }

    // ------------------------------------------------------------------ filling the card in

    private fun fill() {
        if (scope == Scope.ALL) fillList() else fillOne()
        setCtaReady(!running && results.values.any { !it.skipped && it.text.isNotBlank() })
    }

    private fun current(): PageResult? = results[host.notebook.pages[host.pageIndex]]

    private fun fillOne() {
        val res = current()
        val edit = editField ?: return
        if (running && res == null) return                      // "Reading the handwriting" is already up
        if (res == null || res.skipped) {
            status?.text = if (res == null) "Nothing to read." else "Nothing here could be read as writing."
            return
        }
        status?.visibility = View.GONE
        edit.setText(res.text)
        edit.visibility = View.VISIBLE
        countLine?.text = "${res.strokeCount} stroke" + (if (res.strokeCount == 1) "" else "s") +
            " · ${res.lines.size} line" + (if (res.lines.size == 1) "" else "s") + " · tap the text to fix anything the reader got wrong"
        countLine?.visibility = View.VISIBLE
    }

    private fun fillList() {
        val list = listBox ?: return
        val read = results.values
        val withInk = read.count { it.strokeCount > 0 }
        val strokes = read.sumOf { it.strokeCount }
        status?.text =
            if (running) "Reading ${read.size} of ${host.notebook.pages.size} pages"
            else inkSummary(withInk, strokes)
        list.removeAllViews()
        for (r in read) {
            if (list.childCount > 0) list.addView(Design.rowRule(ctx))
            val state = when {
                r.strokeCount == 0 -> "Empty"
                r.skipped -> "Skipped"
                r.edited -> "Edited"
                else -> "Ready"
            }
            val first = r.text.lineSequence().firstOrNull { it.isNotBlank() } ?: (if (r.strokeCount == 0) "" else "No text found")
            val row = Design.choiceRow(ctx, first, "", state, false) { if (!r.skipped) editPage(r) }
            row.setPadding(0, 0, 0, 0)       // the card's own padding is the margin here
            (row.getChildAt(0) as? android.widget.ImageView)?.let {
                val num = Design.text(ctx, String.format("%02d", r.ordinal + 1), 12.5f, 500,
                    if (r.skipped) Design.TERTIARY else Design.INK)
                row.removeViewAt(0)
                row.addView(num.apply {
                    layoutParams = LinearLayout.LayoutParams(dp(26f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(12f) }
                }, 0)
            }
            list.addView(row)
        }
        listScroll?.visibility = if (read.isEmpty()) View.GONE else View.VISIBLE
    }

    /** One page's words on a card of their own. Done and Skip both come back to the list. */
    private fun editPage(r: PageResult) {
        card?.dismiss(chained = true)
        // Back here goes back to the list, as the page sheet used to: this card is a step inside the card, not a new errand
        val c = Design.Card(act, "Page ${r.ordinal + 1}") { build(); fill() }
        val edit = textField(minLines = 3, maxLines = 10)
        edit.setText(r.text)
        c.content(edit.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14f) }
        })
        c.buttons(
            Triple("Skip this page", false) { r.skipped = true; build(); fill(); true },
            Triple("Done", true) {
                val t = edit.text.toString().trimEnd()
                if (t != r.text) { r.text = t; r.edited = true }
                r.skipped = t.isBlank()
                build(); fill(); true
            },
        )
        c.show(560f)
    }

    // ------------------------------------------------------------------ commit

    private fun commit() {
        editField?.let { f -> current()?.let { if (f.visibility == View.VISIBLE) { it.text = f.text.toString().trimEnd(); it.edited = true } } }
        val todo = results.values.filter { !it.skipped && it.text.isNotBlank() }
        if (todo.isEmpty()) { host.toast("Nothing to convert."); return }
        val nb = host.notebook
        var touched = 0
        for (r in todo) {
            val open = if (r.ordinal == host.pageIndex) host.currentPage else null
            val p = open ?: Page(nb.pageFile(r.pageNumber), template = nb.template).also { it.load() }
            try {
                val ids = if (scope == Scope.SELECTION) host.selectedStrokes().map { it.id }
                          else r.lines.flatMap { it.strokeIds }.ifEmpty { p.strokes.map { it.id } }
                val bounds = boundsOf(p, ids) ?: RectF(60f, 60f, p.width - 60f, 160f)
                // what a reader sees of the handwriting, which is what the typed words are matched to
                val written = writtenBounds(p, ids) ?: bounds
                val idx = PageIndex(nb.indexFile(r.pageNumber)).load()
                when (mode) {
                    Mode.COPY -> {
                        idx.setUserText(r.text, bounds, ids)
                        if (r.ordinal == host.pageIndex) {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("note", r.text))
                        }
                    }
                    Mode.INSERT_BELOW -> {
                        val y = (bounds.bottom + 12f).coerceAtMost(p.height - 80f)
                        val size = chosenSize(r, written.width())
                        val x = (written.left - inkLead(r.text, size)).coerceAtLeast(0f)
                        p.addText(TextBox(p.newStrokeId(), x, y, (p.width - x - 40f).coerceAtLeast(TextBox.MIN_WIDTH), r.text, size))
                        idx.setUserText(r.text, bounds, ids)
                    }
                    Mode.REPLACE -> {
                        val size = chosenSize(r, written.width())
                        // the box starts a bearing to the left, so the typed ink begins where the writing did
                        val x = (written.left - inkLead(r.text, size)).coerceAtLeast(0f)
                        val typed = TextRenderer.widestLine(r.text, size, MATCH_FONT, MATCH_BOLD)
                        p.replaceWithText(ids, TextBox(p.newStrokeId(), x, bounds.top,
                            boxWidth(written.width(), typed, p.width - x - 20f), r.text, size))
                        // the words live in the box now; a stale index would keep pointing search at ink that is gone
                        idx.setUserText(r.text, bounds, ids)
                    }
                }
                touched++
            } finally { if (open == null) p.close() }
        }
        host.pageChanged()
        host.toast(when (mode) {
            Mode.COPY -> if (touched == 1) "Copied, and searchable. The handwriting is untouched." else "Saved for search on $touched pages."
            Mode.INSERT_BELOW -> "Text added below the handwriting on $touched page" + (if (touched == 1) "." else "s.")
            Mode.REPLACE -> "Converted $touched page" + (if (touched == 1) "." else "s.") + " Undo brings the handwriting back."
        })
    }

    // ------------------------------------------------------------------ how big the words come out

    /**
     * The size the writer picked, or the one that makes the typed words as wide as the handwriting
     * they came from ([handwritingWidth], the width of its bounding box).
     */
    private fun chosenSize(r: PageResult, handwritingWidth: Float): Float =
        if (sizeChoice == 0) sizeToFit(r.text, handwritingWidth) ?: TextBox.DEFAULT_SIZE
        else TextBox.SIZES.getOrElse(sizeChoice - 1) { TextBox.DEFAULT_SIZE }

    /**
     * The handwriting as it is drawn: every point grown by half the width the renderer gives it
     * there, for its brush and its pressure.
     *
     * Two cheaper boxes were tried on the panel and both missed. [Stroke.inkedBounds] is grown to
     * the widest a fully pressed nib could reach, which is right for a repaint that must never
     * clip ink and generous for a measurement: "no" typed 153 wide over writing that inks 150. The
     * path grown by half the nominal nib is too tight whenever the writer presses: 144 for the
     * same 150. The renderer's own width at each point is what put the ink there.
     */
    private fun writtenBounds(p: Page, ids: List<Long>): RectF? {
        val want = ids.toHashSet()
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (s in p.strokes) if (s.id in want) for (i in 0 until s.pointCount) {
            val h = com.bookedos.inknotes.ink.StrokeRenderer.widthAt(s, i) / 2f
            val x = s.x(i); val y = s.y(i)
            if (x - h < l) l = x - h; if (x + h > r) r = x + h
            if (y - h < t) t = y - h; if (y + h > b) b = y + h
        }
        return if (r < l) null else RectF(l, t, r, b)
    }

    private fun boundsOf(p: Page, ids: List<Long>): RectF? {
        var r: RectF? = null
        for (s in p.strokes) if (s.id in ids) { val b = s.inkedBounds(); if (r == null) r = b else r.union(b) }
        return r
    }

    companion object {
        /**
         * The size the type is measured at before being scaled. Glyph bounds come back in whole
         * pixels, so the probe is large: at 400 a pixel of rounding is a quarter of a percent.
         */
        const val SIZE_PROBE = 400f
        /** Convert makes plain sans boxes; if it ever offers a family, measure in that one. */
        const val MATCH_FONT = 0
        const val MATCH_BOLD = false
        /**
         * A backstop, not a correctness mechanism. A two-letter word scrawled across the page would
         * otherwise ask for type taller than the page; 600 still allows a hand-lettered title.
         */
        const val MIN_MATCHED = 10f
        const val MAX_MATCHED = 600f

        /**
         * Match: the size at which the widest line of [text] spans [handwritingWidth], the width of
         * the handwriting's bounding box (2026-09-23). Null when there is nothing to measure.
         *
         * Width, not height. Height was the first try, per recognised line, and it came out larger
         * than the writing it replaced. The recogniser does not always keep a writer's lines: on
         * the panel "This is a test", written over two lines in a block 647 wide and 333 tall, came
         * back as the one line "This is atest", and one typed line as tall as two written ones is
         * nearly twice the size. The width of the block does not depend on how the words were
         * broken, so the typed text now lands in the same span the handwriting took, wherever the
         * recogniser put the line breaks.
         *
         * The widest line, because that is the line that sets a block's width, in handwriting and in
         * type alike.
         */
        fun sizeToFit(text: String, handwritingWidth: Float): Float? {
            val (l, r) = TextRenderer.inkSpan(text, SIZE_PROBE, MATCH_FONT, MATCH_BOLD) ?: return null
            var size = sizeForWidth(handwritingWidth, r - l) ?: return null
            // Type does not scale in exact proportion. Every glyph's advance is rounded to a whole
            // pixel at the size it is drawn, and hinting snaps stems the same way, so a size read
            // off the probe lands out by up to a couple of percent: "no" inked 148 for 150, a
            // 37-letter line 885 for 900. The drawing paint rounds identically, so this is what
            // would be on the page. Measure at the size found and correct, until within a pixel.
            repeat(4) {
                val (a, b) = TextRenderer.inkSpan(text, size, MATCH_FONT, MATCH_BOLD) ?: return size
                val inked = b - a
                if (inked <= 0f || kotlin.math.abs(inked - handwritingWidth) <= 1f) return size
                size = (size * handwritingWidth / inked).coerceIn(MIN_MATCHED, MAX_MATCHED)
            }
            return size
        }

        /**
         * How far right of the box's left edge the typed ink begins at [size]: the first letter's
         * side bearing. The box is placed that much left of the handwriting, so the two start at
         * the same place and, under Match, end at the same place too.
         */
        fun inkLead(text: String, size: Float): Float =
            TextRenderer.inkSpan(text, size, MATCH_FONT, MATCH_BOLD)?.first?.coerceAtLeast(0f) ?: 0f

        /** The size at which type whose ink is [typedAtProbe] wide at [SIZE_PROBE] would be [handwritingWidth] wide. */
        fun sizeForWidth(handwritingWidth: Float, typedAtProbe: Float): Float? {
            if (handwritingWidth <= 0f || typedAtProbe <= 0f) return null
            return (SIZE_PROBE * handwritingWidth / typedAtProbe).coerceIn(MIN_MATCHED, MAX_MATCHED)
        }

        /**
         * How wide a replacing box is: as wide as the handwriting was, or as wide as the words
         * need at their size if that is wider, and never past the page's right margin ([room]).
         *
         * Under Match the words are already the handwriting's width, so this is the handwriting's
         * width plus the usual margin. The typed width still counts for a fixed size: XL over a
         * narrow word would otherwise wrap mid-word, which is what cutting the box to the
         * handwriting alone did to "no" on the panel.
         */
        fun boxWidth(handwritingWidth: Float, typedWidth: Float, room: Float): Float =
            maxOf(handwritingWidth + 40f, typedWidth + 4f).coerceAtLeast(TextBox.MIN_WIDTH).coerceAtMost(room)

        /**
         * "1 page holds handwriting", "3 pages hold handwriting".
         *
         * The verb has to agree with the count as well as the noun; pluralising only the noun
         * printed "1 page hold handwriting" on every single-page note, which is every new one.
         */
        fun inkSummary(withInk: Int, strokes: Int): String =
            "$withInk page" + (if (withInk == 1) " holds" else "s hold") + " handwriting · $strokes strokes"
    }
}
