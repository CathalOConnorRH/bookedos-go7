// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.recognize

import android.graphics.RectF
import com.bookedos.inknotes.ink.Stroke
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Groups strokes into lines of writing.
 *
 * This exists because the recogniser does not do it: it reads one line at a time (PP-OCRv6, since 2026-11-14, reads a
 * picture of a single line). Before it, ML Kit's Digital Ink API returned a flat list
 * of candidate strings and nothing else: no bounding boxes, no words, no line structure, and its
 * own documentation says it "assumes that the writing area only contains a single line of text".
 * Hand it a whole page and it returns one run-on guess. So reading order, line breaks and
 * paragraphs are entirely this file's problem, and every one of them has to be recovered from
 * geometry alone.
 *
 * The method is deliberately plain, because handwriting is not: sort by vertical position, walk
 * down the page, and start a new line when a stroke no longer shares a band with the one being
 * built. The band adapts to the size of the writing rather than using a fixed pixel threshold, so
 * it survives someone writing large on one page and small on the next.
 *
 * Deliberately NOT handled, and worth knowing rather than discovering: multiple columns, text
 * wrapped around a diagram, and margin notes will all be read as if they were one column.
 */
object LineSegmenter {

    /** Below this fraction of the typical height a mark is punctuation, not a letter. */
    private const val BODY_FRACTION = 0.45f
    /** How far from a line a small mark may sit and still belong to it, in typical heights. */
    private const val ATTACH_REACH = 1.0f

    /** One line of writing, in reading order. */
    class Line(val strokes: List<Stroke>, val bounds: RectF)

    /**
     * @param strokes any set of strokes, in any order
     * @return lines top to bottom, each with its strokes left to right
     */
    fun segment(strokes: Collection<Stroke>): List<Line> {
        val items = strokes.filter { it.pointCount > 0 }.map { it to it.bounds }
        if (items.isEmpty()) return emptyList()

        // The typical stroke height sets the scale. Median, not mean: one long underline or a
        // stray descender would drag a mean far enough to merge two lines into one.
        val heights = items.map { it.second.height() }.filter { it > 0.5f }.sorted()
        val typical = if (heights.isEmpty()) 24f else heights[heights.size / 2]
        val tolerance = max(typical * 0.6f, 8f)

        // Two passes, because the marks that decide where a line IS and the marks that need
        // placing are not the same marks. The dot of an i, the cross of a t, a comma and a full
        // stop all sit well outside the band of the letters they belong to, and letting them help
        // define a line puts each of them on a line of its own. So the letters form the lines
        // first, and the small marks are then attached to the nearest one.
        val big = items.filter { it.second.height() >= typical * BODY_FRACTION }
        val small = items.filter { it.second.height() < typical * BODY_FRACTION }
        val seeds = big.ifEmpty { items }        // a page of nothing but dots still has to segment

        val bands = ArrayList<RectF>()
        val groups = ArrayList<MutableList<Pair<Stroke, RectF>>>()
        for (item in seeds.sortedBy { it.second.centerY() }) {
            val b = item.second
            // Two tests, because either alone is wrong. Close centers catch ordinary writing; a
            // real vertical overlap catches tall letters and descenders whose centers sit well off
            // the line they belong to.
            val idx = bands.indexOfFirst { band ->
                val overlap = min(b.bottom, band.bottom) - max(b.top, band.top)
                abs(b.centerY() - band.centerY()) <= tolerance ||
                    (overlap > 0 && overlap >= 0.35f * min(b.height(), band.height()))
            }
            if (idx >= 0) { groups[idx].add(item); bands[idx].union(b) }
            else { groups.add(arrayListOf(item)); bands.add(RectF(b)) }
        }

        if (seeds !== items) {
            for (item in small) {
                val b = item.second
                // nearest line by vertical distance, counting zero when it already sits inside one
                var best = -1; var bestDist = Float.MAX_VALUE
                for (i in bands.indices) {
                    val band = bands[i]
                    val d = when {
                        b.centerY() in band.top..band.bottom -> 0f
                        b.centerY() < band.top -> band.top - b.centerY()
                        else -> b.centerY() - band.bottom
                    }
                    if (d < bestDist) { bestDist = d; best = i }
                }
                if (best >= 0 && bestDist <= typical * ATTACH_REACH) {
                    groups[best].add(item); bands[best].union(b)
                } else {
                    groups.add(arrayListOf(item)); bands.add(RectF(b))
                }
            }
        }

        return groups.map { group ->
            val sortedLine = group.sortedBy { it.second.left }
            val r = RectF(sortedLine.first().second)
            sortedLine.forEach { r.union(it.second) }
            Line(sortedLine.map { it.first }, r)
        }.sortedBy { it.bounds.top }
    }

    /**
     * How far apart two lines are relative to the line height, used to decide where a paragraph
     * break goes. A gap noticeably bigger than the normal spacing reads as a new paragraph.
     */
    fun isParagraphBreak(previous: Line, next: Line, typicalGap: Float): Boolean =
        next.bounds.top - previous.bounds.bottom > typicalGap * 1.6f

    /** The usual vertical gap between consecutive lines, for [isParagraphBreak]. */
    fun typicalGap(lines: List<Line>): Float {
        if (lines.size < 2) return 0f
        val gaps = (1 until lines.size)
            .map { lines[it].bounds.top - lines[it - 1].bounds.bottom }
            .filter { it > 0f }.sorted()
        // Lower median. With an even number of gaps the upper one would pick the LARGER of the
        // two middles, and on a page with a single paragraph break that is the break itself, which
        // then measures as normal spacing and no break is ever found.
        return if (gaps.isEmpty()) 0f else gaps[(gaps.size - 1) / 2]
    }
}
