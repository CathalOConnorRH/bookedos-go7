// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.data

import android.graphics.RectF
import com.bookedos.inknotes.recognize.KnownLines
import com.bookedos.inknotes.recognize.RecognizedLine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What a page says, as opposed to what it looks like.
 *
 * Written beside the page, never inside it. The strokes stay the authoritative content: this is a
 * derived view that can be deleted and rebuilt at any time, which is what makes it safe to have
 * a background job write it.
 *
 * [edited] is the reason this is not just a text file. Once someone has corrected a line, a later
 * pass of the recogniser must not quietly put its own guess back. Recognition may only fill in
 * lines that nobody has touched.
 */
class PageIndex(private val file: File) {

    class Line(
        val text: String,
        val strokeIds: LongArray,
        val bounds: RectF,
        /** True once a person has changed this line. Recognition then leaves it alone. */
        val edited: Boolean = false,
        /**
         * What the recogniser itself read here. The same as [text] until a person corrects the
         * line; kept apart from the correction because the next line's pre-context is built from
         * what the recogniser read, not from what the person typed.
         */
        val seen: String = text,
        /** The pre-context the line was read with, and its ink's fingerprint (Recognizer.signature). */
        val preContext: String = "",
        val signature: String = "",
    )

    /** What the page says: the lines search looks through and an export writes. */
    var lines: List<Line> = emptyList(); private set
    /**
     * Lines the recogniser read whose ink a person's words now stand for (a convert's corrected text for a selection or
     * a page). Never shown, searched or exported; kept so the next pass need not read that ink again ([known]).
     */
    private var under: List<Line> = emptyList()
    /** The page revision this was built from, so a stale index can be spotted without reading it. */
    var builtFromRevision: Int = -1; private set
    var strokeCountWhenBuilt: Int = -1; private set
    /** The language and the writing area the lines were read with; any change means read again. */
    var languageTag: String = ""; private set
    var writingWidth: Float = 0f; private set
    var writingHeight: Float = 0f; private set

    val text: String get() = lines.joinToString("\n") { it.text }.trim()

    fun load(): PageIndex {
        if (!file.exists()) return this
        try {
            val o = JSONObject(file.readText())
            builtFromRevision = o.optInt("revision", -1)
            strokeCountWhenBuilt = o.optInt("strokes", -1)
            // absent from indexes written before 2026-09-26: those lines are simply read again once
            languageTag = o.optString("lang", "")
            writingWidth = o.optDouble("w", 0.0).toFloat()
            writingHeight = o.optDouble("h", 0.0).toFloat()
            fun read(arr: JSONArray) = (0 until arr.length()).map { i ->
                val l = arr.getJSONObject(i)
                val ids = l.optJSONArray("ids") ?: JSONArray()
                val text = l.optString("text", "")
                Line(
                    text = text,
                    strokeIds = LongArray(ids.length()) { ids.getLong(it) },
                    bounds = RectF(
                        l.optDouble("l", 0.0).toFloat(), l.optDouble("t", 0.0).toFloat(),
                        l.optDouble("r", 0.0).toFloat(), l.optDouble("b", 0.0).toFloat(),
                    ),
                    edited = l.optBoolean("edited", false),
                    seen = l.optString("seen", text),
                    preContext = l.optString("pre", ""),
                    signature = l.optString("sig", ""),
                )
            }
            lines = read(o.optJSONArray("lines") ?: JSONArray())
            // absent from indexes written before 2026-10-01
            under = read(o.optJSONArray("under") ?: JSONArray())
        } catch (_: Exception) { lines = emptyList(); under = emptyList() }
        return this
    }

    fun save() {
        fun write(all: List<Line>): JSONArray {
            val arr = JSONArray()
            for (l in all) {
                val o = JSONObject()
                    .put("text", l.text)
                    .put("ids", JSONArray().also { a -> l.strokeIds.forEach { a.put(it) } })
                    .put("l", l.bounds.left.toDouble()).put("t", l.bounds.top.toDouble())
                    .put("r", l.bounds.right.toDouble()).put("b", l.bounds.bottom.toDouble())
                    .put("edited", l.edited)
                if (l.seen != l.text) o.put("seen", l.seen)
                if (l.signature.isNotEmpty()) o.put("pre", l.preContext).put("sig", l.signature)
                arr.put(o)
            }
            return arr
        }
        val o = JSONObject()
            .put("revision", builtFromRevision)
            .put("strokes", strokeCountWhenBuilt)
            .put("lines", write(lines))
        if (under.isNotEmpty()) o.put("under", write(under))
        if (languageTag.isNotEmpty()) o.put("lang", languageTag).put("w", writingWidth.toDouble()).put("h", writingHeight.toDouble())
        file.writeWhole(o.toString())
    }

    /**
     * Replace the recognised lines, keeping any a person has corrected.
     *
     * A corrected line is matched back by the strokes it came from, not by its position, so
     * writing a new line above an old one does not shift someone's correction onto a different
     * piece of handwriting.
     *
     * A person's words can also stand for more ink than one line, or for part of one: the text a convert was given
     * for a selection or a page ([setUserText]). Those are kept for as long as all their ink is on the page, at the
     * place of the first line that shares ink with them; a fresh line whose ink lies wholly under them is not listed
     * (they are what it says) but its reading is kept for the next pass. They used to be dropped by the very next
     * pass, which put the recogniser's own reading back (2026-10-01, found in the sweep).
     */
    fun merge(
        fresh: List<RecognizedLine>, boundsOf: (List<Long>) -> RectF, revision: Int, strokes: Int,
        languageTag: String = "", writingWidth: Float = 0f, writingHeight: Float = 0f,
    ) {
        val edited = lines.filter { it.edited && it.strokeIds.isNotEmpty() }
        val freshSets = fresh.mapTo(HashSet()) { it.strokeIds.toSet() }
        val onPage = HashSet<Long>().also { all -> fresh.forEach { all.addAll(it.strokeIds) } }
        // a correction of one whole line, as [correct] makes: one line of words per line of ink
        val keptByStrokes = edited.filter { it.strokeIds.toSet() in freshSets }.groupBy { it.strokeIds.toSet() }
        // words for other ink than exactly one line, in the order they were given
        val wide = LinkedHashMap<Set<Long>, MutableList<Line>>()
        for (l in edited) {
            val set = l.strokeIds.toSet()
            if (set !in freshSets && onPage.containsAll(set)) wide.getOrPut(set) { ArrayList() }.add(l)
        }
        val shown = ArrayList<Line>(fresh.size); val hidden = ArrayList<Line>()
        val placed = HashSet<Set<Long>>()
        for (rl in fresh) {
            val ids = rl.strokeIds.toLongArray()
            val set = rl.strokeIds.toSet()
            // the person's words that share ink with this line go in before it, once
            for ((cover, words) in wide) if (cover.any { it in set } && placed.add(cover)) shown.addAll(words)
            val kept = keptByStrokes[set]
            when {
                // a correction keeps its words and place; what the recogniser read there is refreshed
                kept != null -> kept.forEachIndexed { i, k ->
                    shown.add(Line(k.text, k.strokeIds, k.bounds, edited = true,
                        seen = if (i == 0) rl.text else "", preContext = rl.preContext, signature = if (i == 0) rl.signature else ""))
                }
                wide.keys.any { it.containsAll(set) } ->
                    hidden.add(Line(rl.text, ids, boundsOf(rl.strokeIds), edited = false, preContext = rl.preContext, signature = rl.signature))
                else -> shown.add(Line(rl.text, ids, boundsOf(rl.strokeIds), edited = false,
                    preContext = rl.preContext, signature = rl.signature))
            }
        }
        lines = shown; under = hidden
        builtFromRevision = revision
        strokeCountWhenBuilt = strokes
        this.languageTag = languageTag
        this.writingWidth = writingWidth
        this.writingHeight = writingHeight
        save()
    }

    /**
     * The lines this index already read, for the next pass to reuse (2026-09-26). A line is only
     * offered back when the same ink was read with the same pre-context, language and writing
     * area, which is every input the recogniser takes, so reusing it gives the answer a fresh read
     * would. A line read as nothing is always read again: that is also what a failed read looks like.
     */
    fun known(languageTag: String, writingWidth: Float, writingHeight: Float): KnownLines? {
        if (this.languageTag.isEmpty() || this.languageTag != languageTag ||
            this.writingWidth != writingWidth || this.writingHeight != writingHeight) return null
        val bySignature = (lines + under).filter { it.signature.isNotEmpty() && it.seen.isNotBlank() }.associateBy { it.signature }
        if (bySignature.isEmpty()) return null
        return KnownLines { signature, preContext ->
            bySignature[signature]?.takeIf { it.preContext == preContext }?.seen
        }
    }

    /** Record a correction. From here on recognition will not touch this line. */
    fun correct(lineIndex: Int, newText: String) {
        val l = lines.getOrNull(lineIndex) ?: return
        lines = lines.toMutableList().also {
            it[lineIndex] = Line(newText, l.strokeIds, l.bounds, edited = true, seen = l.seen, preContext = l.preContext, signature = l.signature)
        }
        save()
    }

    /**
     * Words a person typed for the ink [strokeIds] (the text a convert was given), marked as theirs. They take the
     * place of the lines whose ink lies wholly in [strokeIds], where the first of those stood; every other line of the
     * page stays. The readings they replace are kept for the next pass ([under]), and [merge] keeps the words for as
     * long as that ink is on the page.
     *
     * With no [strokeIds] the words stand for the whole page and replace everything, as this always did. It did that
     * for a selection too, which dropped the rest of the page from search until the page was next changed
     * (2026-10-01, found in the sweep).
     */
    fun setUserText(full: String, boundsFallback: RectF, strokeIds: Collection<Long> = emptyList()) {
        val ids = strokeIds.toLongArray()
        val words = full.split("\n").map { Line(it, ids, RectF(boundsFallback), edited = true) }
        if (ids.isEmpty()) { lines = words; under = emptyList(); save(); return }
        val mine = strokeIds.toHashSet()
        val out = ArrayList<Line>(lines.size + words.size); val hidden = ArrayList<Line>()
        var placed = false
        for (l in lines) {
            val inside = l.strokeIds.isNotEmpty() && l.strokeIds.all { it in mine }
            if (!inside) { out.add(l); continue }
            if (!placed) { out.addAll(words); placed = true }
            // what the recogniser read there, for the next pass; an earlier correction of the same ink is simply replaced
            if (l.signature.isNotEmpty()) hidden.add(Line(l.seen, l.strokeIds, l.bounds, edited = false, preContext = l.preContext, signature = l.signature))
        }
        if (!placed) out.addAll(words)
        // readings already under an earlier correction stay, unless this one's words now stand for their ink too
        lines = out; under = under.filter { u -> hidden.none { it.signature == u.signature } } + hidden
        save()
    }

    fun needsRebuild(revision: Int, strokes: Int) =
        builtFromRevision != revision || strokeCountWhenBuilt != strokes

    fun delete() { file.delete(); lines = emptyList(); under = emptyList(); builtFromRevision = -1 }
}
