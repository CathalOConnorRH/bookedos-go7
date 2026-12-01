// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.reader.dict.Dictionary
import com.bookedos.reader.dict.Format

/**
 * Sets a dictionary entry the way a printed dictionary does: the headword in bold with its syllable
 * dots, the part of speech in italic beside it, numbered senses with a hanging indent so the numbers
 * stand in their own column, sub-senses a step further in, quotations in italic with their source
 * in small capitals, phrases in bold. All of it in ink: no grey, no dictionary name over the top.
 */
object DefinitionView {

    fun build(ctx: Context, entries: List<Dictionary.Entry>): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val pad = Design.dp(ctx, 20f)
        setPadding(pad, Design.dp(ctx, 4f), pad, Design.dp(ctx, 18f))
        var first = true
        for (e in entries) for (group in split(Format.parse(e.definition, e.word))) {
            if (!first) addView(rule(ctx))
            first = false
            addView(entryText(ctx, group))
        }
    }

    private fun rule(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(Design.HAIRLINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = Design.dp(ctx, 16f); bottomMargin = Design.dp(ctx, 12f) }
    }

    /** One run of blocks per headword, so each homograph is its own paragraph set with a rule between. */
    private fun split(blocks: List<Format.Block>): List<List<Format.Block>> {
        val out = ArrayList<List<Format.Block>>(); var cur = ArrayList<Format.Block>()
        for (b in blocks) { if (b is Format.Block.Head && cur.isNotEmpty()) { out.add(cur); cur = ArrayList() }; cur.add(b) }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    /** Draws a sense label ("1.", "(a)") in a column of fixed width, so the text after it always starts at the same place. */
    private class Label(private val width: Int) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = width
        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            canvas.drawText(text, start, end, x, y.toFloat(), paint)
        }
    }

    private fun entryText(ctx: Context, blocks: List<Format.Block>): TextView {
        val sb = SpannableStringBuilder()
        val w1 = Design.dp(ctx, 26f); val w2 = Design.dp(ctx, 30f); val q = Design.dp(ctx, 10f)
        fun span(what: Any, s: Int, e: Int) = sb.setSpan(what, s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        /** an empty line of [sp] points: the space between paragraphs */
        fun gap(sp: Float) { val s = sb.length; sb.append("\n"); span(AbsoluteSizeSpan(sp.toInt(), true), s, s + 1) }
        fun para(first: Int, rest: Int, build: () -> Unit) {
            if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') sb.append("\n")
            val s = sb.length; build(); sb.append("\n")
            if (first > 0 || rest > 0) span(LeadingMarginSpan.Standard(first, rest), s, sb.length)
        }
        /** who is quoted, set small and in capitals the way dictionaries do */
        fun cite(src: String) { sb.append("  "); val s = sb.length; sb.append(src.trim().trimEnd('.').uppercase()); span(RelativeSizeSpan(0.78f), s, sb.length) }
        /** running text: cross references in braces go italic, a trailing "--Author" becomes a citation */
        fun body(text: String) {
            val m = Regex("\\s+--\\s*([A-Z][^{}]{0,48})$").find(text)
            val main = if (m != null) text.substring(0, m.range.first) else text
            var i = 0
            for (r in Regex("\\{([^}]*)\\}").findAll(main)) {
                sb.append(main, i, r.range.first)
                val s = sb.length; sb.append(r.groupValues[1]); span(StyleSpan(Typeface.ITALIC), s, sb.length)
                i = r.range.last + 1
            }
            sb.append(main, i, main.length)
            if (m != null) cite(m.groupValues[1])
        }
        var prev: Format.Block? = null
        for (b in blocks) {
            when (b) {
                is Format.Block.Head -> {
                    para(0, 0) {
                        val s = sb.length; sb.append(b.words); span(StyleSpan(Typeface.BOLD), s, sb.length); span(RelativeSizeSpan(1.3f), s, sb.length)
                        if (b.grammar.isNotEmpty()) { sb.append("  "); val g = sb.length; sb.append(b.grammar); span(StyleSpan(Typeface.ITALIC), g, sb.length) }
                    }
                    gap(6f)
                }
                is Format.Block.Sense -> {
                    if (prev != null && prev !is Format.Block.Head) gap(if (b.level == 1) 5f else 3f)
                    val first = if (b.level == 1) 0 else w1
                    val rest = if (b.level == 1) (if (b.label.isEmpty()) 0 else w1) else w1 + w2
                    para(first, rest) {
                        if (b.label.isNotEmpty()) {
                            val s = sb.length; sb.append(b.label); span(Label(if (b.level == 1) w1 else w2), s, sb.length)
                            if (b.level == 1) span(StyleSpan(Typeface.BOLD), s, sb.length)
                        }
                        body(b.text)
                    }
                }
                is Format.Block.Quote -> {
                    gap(3f)
                    val ind = (if (b.level == 1) w1 else w1 + w2) + q
                    para(ind, ind) { val s = sb.length; sb.append(b.text); span(StyleSpan(Typeface.ITALIC), s, sb.length); if (b.source.isNotEmpty()) cite(b.source) }
                }
                is Format.Block.Note -> {
                    gap(6f)
                    para(w1, w1) { val s = sb.length; sb.append(b.label).append(": "); span(StyleSpan(Typeface.BOLD), s, sb.length); body(b.text) }
                }
                is Format.Block.Phrase -> {
                    gap(if (prev is Format.Block.Phrase) 4f else 8f)
                    para(0, w1) { val s = sb.length; sb.append(b.name); span(StyleSpan(Typeface.BOLD), s, sb.length); sb.append("  "); body(b.text) }
                }
            }
            prev = b
        }
        while (sb.isNotEmpty() && sb[sb.length - 1] == '\n') sb.delete(sb.length - 1, sb.length)
        return Design.text(ctx, "", 15.5f).apply { text = sb; setLineSpacing(0f, 1.28f); gravity = Gravity.START }
    }
}
