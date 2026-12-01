// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.layout

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import com.bookedos.reader.data.Typography
import com.bookedos.reader.engine.epub.ZipPaths
import com.bookedos.reader.engine.model.Align
import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.Contents
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Target
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lays a Doc out into pages of one viewport on Android's own text layout, our way: every paragraph becomes a
 * StaticLayout in the reader's face, size, line height, alignment and hyphenation; its lines are cut into pages;
 * pictures scale to the page and move to the next when they do not fit; headings keep their first lines with them.
 * A page breaks where the book asks (a page break, a new file) and where a chapter of its contents starts ([opens]).
 *
 * Everything is in device pixels at [ppp] pixels per point (the panel's density), so a page is exactly the screen and
 * the boxes handed back for words and links are converted to points once, at the edge (ReflowBook).
 */
class Paginator(private val doc: Doc, private val t: Typography, private val widthPx: Int, private val heightPx: Int, private val ppp: Float, private val faces: Faces,
                /** one chapter only (ReflowBook.preview): its pages are exactly the full layout's for it, since every chapter starts a page and its own offset */
                private val only: Int = -1) {

    /** One placed piece of a page: lines [firstLine]..[lastLine] of [layout] drawn with their top at [y], or a picture. */
    class Item(val chapter: Int, val block: Int, val layout: StaticLayout?, val firstLine: Int, val lastLine: Int, val y: Float,
               val x: Float, val text: CharSequence?, val charStart: Int, val charEnd: Int,
               val image: String? = null, val imageRect: RectF? = null) {
        val top: Float get() = y
        val bottom: Float get() = if (layout != null) y + (layout.getLineBottom(lastLine) - layout.getLineTop(firstLine)) else imageRect!!.bottom
    }

    class Page(val chapter: Int, val items: List<Item>) {
        /** the chapter character offset the page starts at: its first item's first character (a picture takes one) */
        val startOffset: Int get() = items.firstOrNull()?.charStart ?: 0
    }

    /** A link's reach in a paragraph's text. */
    class LinkSpan(val target: Target) : CharacterStyle() { override fun updateDrawState(tp: TextPaint) { tp.isUnderlineText = true } }

    /** Where an element id sits: chapter, and the character offset in that chapter's running text. */
    class Anchor(val chapter: Int, val offset: Int)

    val pages = ArrayList<Page>()
    val anchors = HashMap<String, Anchor>()          // "chapter#id" -> place
    /** the places the contents point at that carry no id of their own (Doc.marks), by chapter and block */
    private val marks = doc.marks.groupBy { it.chapter to it.block }
    private val pageWidth = widthPx - 2 * (t.marginH * ppp).roundToInt()
    private val pageHeight = heightPx - 2 * (t.marginV * ppp).roundToInt()
    private val marginX = (t.marginH * ppp)
    private val marginY = (t.marginV * ppp)
    private val em = t.fontSize * ppp
    /** running character offset per chapter, so tokens and anchors survive a relayout */
    private var offset = 0
    /** the blocks a chapter of the contents opens a page at, keyed chapter shl 32 or block ([chapterOpenings]) */
    private val opens: Set<Long> = chapterOpenings()

    fun run(): Paginator {
        for ((ci, ch) in doc.chapters.withIndex()) {
            if (only >= 0 && ci != only) continue
            offset = 0
            var cur = ArrayList<Item>()
            var y = 0f
            var lastWasHeading = false
            /** the space added under the paragraph above, which the next one's top margin overlaps (CSS margin collapsing) */
            var below = 0f
            fun flush() { if (cur.isNotEmpty()) { pages.add(Page(ci, cur)); cur = ArrayList() }; y = 0f; below = 0f }
            for ((bi, block) in ch.blocks.withIndex()) {
                // a chapter of the contents starts here: a page of its own, unless nothing shows on this one yet (the
                // blank lines a page opened with, a part's title page already broken to by the book)
                if (y > 0f && opens.isNotEmpty() && ((ci.toLong() shl 32) or bi.toLong()) in opens && cur.any { shows(it) }) flush()
                block.id?.let { anchors["$ci#$it"] = Anchor(ci, offset) }
                if (marks.isNotEmpty()) marks[ci to bi]?.let { here ->
                    // a mark counts the characters of the paragraph's own text: a list item's bullet and its space come
                    // before those in the running text, and a paragraph that is not shown has none there
                    val shown = (block as? Block.Paragraph)?.takeIf { !it.style.hidden }
                    val lead = shown?.style?.bullet?.let { it.length + 1 } ?: 0
                    for (m in here) anchors["$ci#${m.id}"] = Anchor(ci, offset + if (shown != null) lead + m.char else 0)
                }
                when (block) {
                    is Block.PageBreak -> { flush(); lastWasHeading = false }
                    is Block.Rule -> { y += em; below = 0f; lastWasHeading = false }
                    is Block.Image -> {
                        if (block.style.hidden) continue
                        val rect = imageRect(block) ?: continue
                        if (y > 0f && y + rect.height() > pageHeight) flush()
                        val r = RectF(marginX + (pageWidth - rect.width()) / 2f, marginY + y, 0f, 0f).apply { right = left + rect.width(); bottom = top + rect.height() }
                        // a picture takes one character of the running text, as a paragraph's break does, so a page it opens
                        // has a start of its own: sharing the next paragraph's, it lost its token and links to the page after
                        cur.add(Item(ci, bi, null, 0, 0, marginY + y, r.left, null, offset, offset + 1, block.href, r))
                        offset += 1
                        y += rect.height() + em * 0.5f
                        below = 0f
                        lastWasHeading = false
                    }
                    is Block.Paragraph -> {
                        if (block.style.hidden) { registerIds(ci, block); continue }
                        if (block.style.pageBreakBefore && y > 0f) flush()
                        val spanned = spanned(ci, block)
                        // blank lines at the head of a page that shows nothing yet stop at a third of it (2026-10-17: "a
                        // full blank page before a new chapter begins"): a converter's page of empty paragraphs over a chapter's
                        // name, which filled the page the chapter opened and pushed the name to the one after. The line is
                        // left out of the layout only; its characters still count, so every position in the text holds.
                        if (leadIn(block) && y >= pageHeight / 3f && cur.none { shows(it) }) { offset += spanned.length + 1; continue }
                        val layout = layoutOf(spanned, block)
                        val mt = (if (block.style.heading > 0) max(block.style.marginTop, 1f) else block.style.marginTop) * em
                        val mb = (if (block.style.marginBottom > 0f || block.style.heading > 0) block.style.marginBottom else t.paragraphSpacing) * em
                        // the margins between two paragraphs overlap, as on the web and in every reading system: the larger of
                        // the one under the paragraph above and the one over this paragraph (2026-10-16: his Life of
                        // Pi's paragraphs have 1 em above and below, and were drawn 2 em apart)
                        if (y > 0f) y += max(0f, mt - below)
                        var first = 0
                        val n = layout.lineCount
                        while (first < n) {
                            val room = pageHeight - y
                            var last = first
                            while (last + 1 < n && layout.getLineBottom(last + 1) - layout.getLineTop(first) <= room) last++
                            val fits = layout.getLineBottom(last) - layout.getLineTop(first) <= room
                            if (!fits && y > 0f) { flush(); continue }   // nothing of it fits here: next page (an over-tall single line stays: it must go somewhere)
                            // widows and orphans: a paragraph never leaves one line alone at the foot or the head of a page. The
                            // head is seen to first, since keeping two lines together there can leave one alone at the foot, and
                            // then the paragraph moves on whole
                            if (last + 1 < n && n - (last + 1) == 1 && last > first) last--
                            if (last + 1 < n && last == first && n > 1 && y > 0f) { flush(); continue }
                            // a heading keeps its first lines of body with it
                            if (block.style.heading > 0 && last + 1 >= n && y > 0f && pageHeight - (y + layout.getLineBottom(last) - layout.getLineTop(first)) < 2 * em * t.lineHeight) { flush(); continue }
                            val start = layout.getLineStart(first); val end = layout.getLineEnd(last)
                            cur.add(Item(ci, bi, layout, first, last, marginY + y, marginX, spanned, offset + start, offset + end))
                            y += layout.getLineBottom(last) - layout.getLineTop(first)
                            first = last + 1
                            if (first < n) flush()
                        }
                        y += mb; below = mb
                        offset += spanned.length + 1   // the paragraph break counts as one character in the running text
                        lastWasHeading = block.style.heading > 0
                    }
                }
            }
            flush()
        }
        if (pages.isEmpty()) pages.add(Page(0, emptyList()))
        return this
    }

    /**
     * The blocks that open a page because a chapter of the book's contents starts there (2026-10-16: in his Life
     * of Pi every chapter began "wherever the previous text ends": the converter put a dozen chapters in each file and
     * asked for no page break between them, and the layout broke pages only where the book asks). A chapter is an entry
     * of the contents as the reader completes them ([Contents.completed]) that [Contents.opensPage] takes for one. Only
     * an entry that stands before all of its block's text counts: a name a converter left inside a paragraph cannot open
     * a page without taking the paragraph's start along. The page opens at the blank paragraphs just above it (a
     * converter's spacing over a chapter's name, where its contents mark usually stands), so they stand at the head of
     * the chapter's page as they do where a file starts, never alone at the foot of the page before. Nothing is added to
     * the running text: the places of pages, marks and highlights are what they were, only the pages are cut elsewhere.
     */
    private fun chapterOpenings(): Set<Long> {
        val entries = doc.toc.filter { it.target?.fragment != null && Contents.opensPage(it) }
        if (entries.isEmpty()) return emptySet()
        val chapters = entries.mapTo(HashSet()) { it.target!!.chapter }
        // where each id and mark of those chapters sits: its block, and whether any of the block's text comes before it
        // (the last of a repeated id wins, as for the anchors)
        val at = HashMap<String, Pair<Int, Boolean>>()
        for (ci in chapters) {
            val ch = doc.chapters.getOrNull(ci) ?: continue
            for ((bi, b) in ch.blocks.withIndex()) {
                b.id?.let { at["$ci#$it"] = bi to true }
                if (b is Block.Paragraph) {
                    var first = true
                    for (r in b.runs) { r.id?.let { at["$ci#$it"] = bi to first }; if (r.text.isNotBlank()) first = false }
                }
            }
        }
        for (m in doc.marks) {
            if (m.chapter !in chapters) continue
            val text = (doc.chapters.getOrNull(m.chapter)?.blocks?.getOrNull(m.block) as? Block.Paragraph)?.text ?: ""
            at["${m.chapter}#${m.id}"] = m.block to text.take(m.char).isBlank()
        }
        val out = HashSet<Long>()
        for (e in entries) {
            val t = e.target!!; val f = t.fragment!!
            val (block, first) = at["${t.chapter}#$f"] ?: at["${t.chapter}#${ZipPaths.percentDecode(f)}"] ?: continue
            if (!first) continue
            val blocks = doc.chapters[t.chapter].blocks
            var b = block
            while (b > 0 && leadIn(blocks[b - 1])) b--
            // a file's first block opens its page anyway; and a mark that only blank lines follow to the end of its file (a
            // converter's mark closing one file for the chapter the next one opens: Life of Pi's chapter 25) opens nothing
            // here, or it would stand alone on a blank page before the chapter's own
            if (b > 0 && (block until blocks.size).any { !leadIn(blocks[it]) }) out.add((t.chapter.toLong() shl 32) or b.toLong())
        }
        return out
    }

    /** A paragraph that shows nothing: blank, or hidden. Blank lines over a chapter's name go to its page with it. */
    private fun leadIn(b: Block): Boolean = b is Block.Paragraph && (b.style.hidden || (b.style.bullet == null && b.text.isBlank()))

    /** Whether a placed item shows anything: a picture, or a line with more than spaces. */
    private fun shows(it: Item): Boolean {
        val l = it.layout ?: return true
        return it.text!!.subSequence(l.getLineStart(it.firstLine), l.getLineEnd(it.lastLine)).isNotBlank()
    }

    private fun registerIds(ci: Int, p: Block.Paragraph) {
        var o = offset
        for (r in p.runs) { r.id?.let { anchors["$ci#$it"] = Anchor(ci, o) }; o += r.text.length }
    }

    /** The paragraph as styled text: our spans on Android's, one per run. Ids are noted as anchors on the way. */
    private fun spanned(ci: Int, p: Block.Paragraph): Spanned {
        val sb = SpannableStringBuilder()
        if (p.style.bullet != null) sb.append(p.style.bullet).append(' ')
        for (r in p.runs) {
            r.id?.let { anchors["$ci#$it"] = Anchor(ci, offset + sb.length) }
            val start = sb.length
            sb.append(if (p.style.pre) r.text else r.text)
            val end = sb.length
            if (end == start) continue
            val s = r.style
            // with the publisher's styles on, the parser gives heading runs their size and weight (the standard's, then
            // the book's own); with them off the runs are plain and the heading level alone sets them
            val own = t.publisherStyles || s.size != 1f
            val face = faces.of(s.family, s.bold || (!own && p.style.heading in 1..4), s.italic, s.mono || p.style.pre)
            sb.setSpan(TypefaceSpan(face), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val size = s.size * (if (own) 1f else headingSize(p.style.heading)) * (if (s.superscript || s.subscript) 0.75f else 1f)
            if (size != 1f) sb.setSpan(RelativeSizeSpan(size), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (s.underline) sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (s.strike) sb.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (s.superscript) sb.setSpan(SuperscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (s.subscript) sb.setSpan(SubscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (r.link != null) sb.setSpan(LinkSpan(r.link), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (sb.isEmpty()) sb.append(" ")   // an empty paragraph still takes a line, as on paper
        val indentPx = (p.style.indent * em).roundToInt()
        val quotePx = if (p.style.quote) (1.5f * em).roundToInt() else 0
        val bulletPx = if (p.style.bullet != null) (1.5f * em).roundToInt() else 0
        if (indentPx > 0 || quotePx > 0 || bulletPx > 0) {
            val first = quotePx + bulletPx + indentPx
            val rest = quotePx + bulletPx
            sb.setSpan(LeadingMarginSpan.Standard(first, rest), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    private fun headingSize(h: Int): Float = when (h) { 1 -> 1.6f; 2 -> 1.4f; 3 -> 1.2f; 4 -> 1.1f; else -> 1f }

    /** [apart]: the space added under each line in place of the pitch's, for a loose copy (see [overhang]). */
    private fun layoutOf(text: Spanned, p: Block.Paragraph, apart: Float? = null): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = em
            typeface = faces.of(null, false, false, p.style.pre)
            color = 0xFF000000.toInt()
        }
        val align = when (p.style.align ?: readerAlign()) {
            Align.CENTER -> Layout.Alignment.ALIGN_CENTER
            Align.END -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val width = max(1, pageWidth - (if (p.style.quote) (1.5f * em).roundToInt() else 0))
        // The line pitch in em, the same on every face: Android's multiplier would scale the face's own line box, which
        // differs per face (the device's serif and monospace boxes are not the same), so a setting would read
        // differently per face; the previous engine's stylesheet made it lineHeight times the em, and so does this
        // (the owner's 1.9 at 11 pt drew lines 99 px apart on this panel under both engines, measured 2026-09-27).
        val natural = naturalLineHeight(paint)
        val pitch = t.lineHeight * em
        val b = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(align)
            .setLineSpacing(apart ?: (pitch - natural), 1f)
            .setIncludePad(false)
            // one pitch for every line: by default a line with a glyph from a fallback face (a curly quote, a dash)
            // takes that face's taller box, and pages read unevenly
            .setUseLineSpacingFromFallbacks(false)
            .setHyphenationFrequency(if (t.hyphenate && !p.style.pre) Layout.HYPHENATION_FREQUENCY_NORMAL else Layout.HYPHENATION_FREQUENCY_NONE)
            .setBreakStrategy(if (p.style.pre) Layout.BREAK_STRATEGY_SIMPLE else Layout.BREAK_STRATEGY_HIGH_QUALITY)
        val justify = (p.style.align ?: readerAlign()) == Align.JUSTIFY && !p.style.pre
        b.setJustificationMode(if (justify) Layout.JUSTIFICATION_MODE_INTER_WORD else Layout.JUSTIFICATION_MODE_NONE)
        return b.build()
    }

    /** The line height Android's layout gives this paint on its own (its rule for a line's box is the layout's, not the
     *  font metrics'), measured once per face with a one-line layout, so the pitch set above lands exactly. */
    private val naturalCache = HashMap<Typeface?, Float>()
    private fun naturalLineHeight(paint: TextPaint): Float = naturalCache.getOrPut(paint.typeface) {
        val l = StaticLayout.Builder.obtain("Hg", 0, 2, paint, 10_000).setLineSpacing(0f, 1f).setIncludePad(false).setUseLineSpacingFromFallbacks(false).build()
        (l.getLineBottom(0) - l.getLineTop(0)).toFloat()
    }

    private fun readerAlign(): Align? = when (t.align) { "justify" -> Align.JUSTIFY; "center" -> Align.CENTER; "left" -> Align.START; "right" -> Align.END; else -> null }

    /** A picture's drawn size in px: the file's own size, scaled to the page width and to most of the page height. */
    private fun imageRect(img: Block.Image): RectF? {
        var w = img.width; var h = img.height
        if (w <= 0 || h <= 0) {
            val bytes = doc.resources.read(img.href) ?: return null
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            w = o.outWidth; h = o.outHeight
            if (w <= 0 || h <= 0) return null
        }
        val maxW = pageWidth.toFloat(); val maxH = pageHeight * 0.9f
        val s = min(1f * maxW / w, maxH / h).coerceAtMost(ppp)   // never larger than the picture's own pixels at the panel's density
        return RectF(0f, 0f, w * s, h * s)
    }

    // ------------------------------------------------------------------ drawing

    /**
     * Decoded pictures by href, the least recently drawn first. Every picture drawn used to stay until the next relayout
     * (a comic read straight through held gigabytes); now those over [pictureBudget] go once a page is drawn, never the
     * page's own. A decode that failed stays as null, so it is not tried again at every draw.
     */
    private val imageCache = LinkedHashMap<String, Bitmap?>(16, 0.75f, true)
    /** The bytes of decoded pictures kept between draws: [PICTURE_BUDGET], smaller in the tests. */
    internal var pictureBudget = PICTURE_BUDGET

    fun draw(page: Page, canvas: Canvas) {
        val drawn = HashSet<String>()
        for (it in page.items) {
            if (it.layout != null) drawLines(it, canvas)
            else if (it.image != null && it.imageRect != null) {
                val bm = if (imageCache.containsKey(it.image)) imageCache[it.image] else decode(it.image, it.imageRect).also { b -> imageCache[it.image] = b }
                drawn.add(it.image)
                if (bm != null) canvas.drawBitmap(bm, null, it.imageRect, Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
        trimPictures(drawn)
    }

    /**
     * Gives back the least recently drawn pictures until the rest fit [pictureBudget], never one of [keep] (the page just
     * drawn, which may be over the budget alone). Draws and this run on the one engine thread, and a page's draw has
     * copied its pictures by now, so what goes is recycled at once.
     */
    private fun trimPictures(keep: Set<String>) {
        var bytes = imageCache.values.sumOf { it?.allocationByteCount?.toLong() ?: 0L }
        val i = imageCache.entries.iterator()
        while (bytes > pictureBudget && i.hasNext()) {
            val (href, bm) = i.next()
            if (bm == null || href in keep) continue
            bytes -= bm.allocationByteCount
            bm.recycle(); i.remove()
        }
    }

    /**
     * Lines [Item.firstLine]..[Item.lastLine] of a paragraph. The clip that keeps its other lines off this page follows
     * the lines' boxes, and glyphs can reach outside them: descenders when the pitch is tighter than the face's own line
     * box (the box then ends above them: Literata's is about 1.49 em, the Compact theme sets 1.15), and accents that rise
     * over the face's ascent (Merriweather's ring on an A). Where no line of the paragraph lies beyond the item, the clip
     * leaves them room; where one does, they are drawn from the paragraph set loose ([overhang]). The pitch is unchanged.
     */
    private fun drawLines(it: Item, canvas: Canvas) {
        val l = it.layout!!
        val top = l.getLineTop(it.firstLine).toFloat(); val bottom = l.getLineBottom(it.lastLine).toFloat()
        val first = it.firstLine == 0; val last = it.lastLine == l.lineCount - 1
        canvas.save()
        canvas.translate(it.x, it.y - top)
        // as wide as the page, so a glyph leaning out of the column (an italic's overhang) is not cut either
        canvas.clipRect(-it.x, if (first) top - reach(l, it.firstLine) else top, widthPx - it.x, if (last) bottom + reach(l, it.lastLine) else bottom)
        l.draw(canvas)
        canvas.restore()
        if (!first) overhang(it, it.firstLine, canvas, above = true)
        if (!last) overhang(it, it.lastLine, canvas, above = false)
    }

    /** How far a glyph of line [k] can reach outside the line's box: less than the line's own height, with room to spare. */
    private fun reach(l: StaticLayout, k: Int) = (l.getLineBottom(k) - l.getLineTop(k)).toFloat()

    /**
     * What line [k] of [it] draws outside its box, above it or below, taken from the paragraph set loose ([loose]): the
     * same text, paint and width break into the same lines at any spacing, so the copy's line [k], placed on the line's
     * baseline, draws as the page's does, and with the copy's lines far apart no other line reaches the band.
     */
    private fun overhang(it: Item, k: Int, canvas: Canvas, above: Boolean) {
        val l = it.layout!!
        val c = loose(it) ?: return
        if (c.lineCount != l.lineCount || c.getLineStart(k) != l.getLineStart(k) || c.getLineEnd(k) != l.getLineEnd(k)) return
        val base = l.getLineBaseline(k).toFloat(); val cb = c.getLineBaseline(k).toFloat()
        // the band just outside the line's box, measured from its baseline
        val from = if (above) l.getLineTop(k) - base - reach(l, k) else l.getLineBottom(k) - base
        val to = if (above) l.getLineTop(k) - base else l.getLineBottom(k) - base + reach(l, k)
        canvas.save()
        canvas.translate(it.x, it.y - l.getLineTop(it.firstLine) + base - cb)
        canvas.clipRect(-it.x, cb + from, widthPx - it.x, cb + to)
        c.draw(canvas)
        canvas.restore()
    }

    /** Paragraphs laid out again with their lines far apart, for [overhang]: the last few, by the layout they copy. */
    private val looseCopies = object : LinkedHashMap<StaticLayout, StaticLayout>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<StaticLayout, StaticLayout>?) = size > 4
    }

    private fun loose(it: Item): StaticLayout? {
        val l = it.layout ?: return null
        looseCopies[l]?.let { c -> return c }
        val p = doc.chapters.getOrNull(it.chapter)?.blocks?.getOrNull(it.block) as? Block.Paragraph ?: return null
        val text = it.text as? Spanned ?: return null
        // three of the paragraph's tallest lines under each line: a glyph reaches less than one line outside its box, and
        // the copy stays a few times the paragraph's height (a page's height under each line would put a long
        // paragraph's last lines millions of pixels down, past where a float places them to the pixel)
        val tallest = (0 until l.lineCount).maxOf { k -> l.getLineBottom(k) - l.getLineTop(k) }
        return layoutOf(text, p, apart = 3f * tallest).also { c -> looseCopies[l] = c }
    }

    private fun decode(href: String, rect: RectF): Bitmap? {
        val bytes = doc.resources.read(href) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= rect.width() && o.outHeight / (sample * 2) >= rect.height()) sample *= 2
        return try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) } catch (_: Throwable) { null }
    }

    fun close() { for (b in imageCache.values) b?.recycle(); imageCache.clear(); looseCopies.clear() }

    // ------------------------------------------------------------------ geometry for the reader

    /** The box of characters [start]..[end] (offsets into the item's text) on one line of an item, in px on the page. */
    fun boxOf(it: Item, start: Int, end: Int): RectF {
        val l = it.layout!!
        val line = l.getLineForOffset(start)
        val left = l.getPrimaryHorizontal(start)
        val right = if (end > start && end <= l.getLineEnd(line) && end < l.text.length && l.getLineForOffset(end) == line) l.getPrimaryHorizontal(end)
                    else if (end >= l.getLineEnd(line)) l.getLineRight(line) else l.getPrimaryHorizontal(end)
        val dy = it.y - l.getLineTop(it.firstLine)
        return RectF(it.x + min(left, right), dy + l.getLineTop(line), it.x + max(left, right), dy + l.getLineBottom(line))
    }

    /** The boxes of [start]..[end] across the lines it spans, one per line. */
    fun boxesOf(it: Item, start: Int, end: Int): List<RectF> {
        val l = it.layout!!
        val out = ArrayList<RectF>()
        var s = start
        while (s < end) {
            val line = l.getLineForOffset(s)
            val e = min(end, l.getLineEnd(line))
            if (e <= s) break
            out.add(boxOf(it, s, e))
            s = e
        }
        return out
    }

    val pageWidthPx get() = pageWidth
    val pageHeightPx get() = pageHeight

    companion object {
        /** Decoded pictures kept between draws, in bytes: a page or two of a comic (a 1600 x 2400 page decodes whole here, 15 MB). */
        const val PICTURE_BUDGET = 32L shl 20
    }
}
