// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.data

import android.graphics.Matrix
import android.graphics.RectF
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.TextBox
import java.io.File

/** What is printed under the ink. Drawn, never stored as pixels, so it stays crisp at any zoom. */
enum class Template { BLANK, RULED, GRID, DOTTED }

/** What to call the paper on screen. The enum name is for the file, not for a person. */
fun Template.label(): String = when (this) {
    Template.BLANK -> "Blank"
    Template.RULED -> "Ruled"
    Template.GRID -> "Grid"
    Template.DOTTED -> "Dotted"
}

/**
 * A page held in memory, plus the log it was replayed from.
 *
 * Every change goes through here so that exactly one thing appends to the log and exactly one
 * thing knows what is currently on the page. Undo and redo are ordinary operations appended like
 * any other, which is why closing the app in the middle of an undo cannot corrupt anything.
 */
class Page(
    val file: File,
    val width: Float = DEFAULT_W,
    val height: Float = DEFAULT_H,
    template: Template = Template.RULED,
) {
    /** Changing the paper changes every pixel, so it counts as a revision like any edit. */
    var template: Template = template
        set(v) { if (field != v) { field = v; revision++ } }

    private val log = PageLog(file)
    /** Insertion ordered, so drawing order is writing order and lookup by id stays cheap. */
    private val live = LinkedHashMap<Long, Stroke>()
    /** Typed text, same id space as the strokes. Drawn after them, since it is usually a label. */
    private val liveText = LinkedHashMap<Long, TextBox>()
    /**
     * Each entry is one thing the person did. Usually that is one log operation, but a convert
     * that removes strokes and adds a text box is two operations and one gesture, and undoing
     * half of it (the box gone, the ink still gone) is worse than undoing none of it.
     */
    private val undoStack = ArrayList<List<PageLog.Op>>()
    /** The inverse of each undo group, captured as the group was applied. Parallel to [undoStack]. */
    private val undoInverses = ArrayList<List<PageLog.Op>>()
    private val redoStack = ArrayList<List<PageLog.Op>>()
    private var nextId = 1L

    val strokes: Collection<Stroke> get() = live.values
    val texts: Collection<TextBox> get() = liveText.values
    fun text(id: Long): TextBox? = liveText[id]
    val strokeCount: Int get() = live.size
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /** Bumped on every change, so a renderer can tell whether its cached bitmap is still good. */
    var revision: Int = 0; private set

    fun load() {
        live.clear(); liveText.clear(); undoStack.clear(); undoInverses.clear(); redoStack.clear()
        for (op in log.readAll()) applyInternal(op, record = true)
        nextId = maxOf(live.keys.maxOrNull() ?: 0L, liveText.keys.maxOrNull() ?: 0L) + 1
        revision++
    }

    fun newStrokeId(): Long = nextId++

    // ------------------------------------------------------------------ edits

    fun add(stroke: Stroke) = perform(PageLog.Op.Add(stroke))

    fun addText(box: TextBox) = perform(PageLog.Op.AddText(box))

    /** An edit to a box that is on the page. Empty text removes the box: an empty box is litter. */
    fun setText(id: Long, text: String) {
        if (!liveText.containsKey(id)) return
        if (text.isEmpty()) { remove(listOf(id)); return }
        if (liveText[id]?.text == text) return
        perform(PageLog.Op.SetText(id, text))
    }

    /** A change of type on a box that is on the page. */
    fun setStyle(id: Long, size: Float, font: Int, bold: Boolean) {
        val old = liveText[id] ?: return
        if (old.size == size && old.font == font && old.bold == bold) return
        perform(PageLog.Op.SetStyle(id, size, font, bold))
    }

    /**
     * New words and new type in one undo step. The editor commits both at once, and undoing the
     * size but not the words would be two surprises for one tap.
     */
    fun updateText(id: Long, text: String, size: Float, font: Int, bold: Boolean) {
        val old = liveText[id] ?: return
        if (text.isEmpty()) { remove(listOf(id)); return }
        val ops = ArrayList<PageLog.Op>(2)
        if (old.text != text) ops.add(PageLog.Op.SetText(id, text))
        if (old.size != size || old.font != font || old.bold != bold) ops.add(PageLog.Op.SetStyle(id, size, font, bold))
        performGroup(ops)
    }

    fun remove(ids: Collection<Long>) {
        val present = ids.filter { live.containsKey(it) || liveText.containsKey(it) }
        if (present.isEmpty()) return
        perform(PageLog.Op.Remove(present.toLongArray()))
    }

    fun transform(ids: Collection<Long>, m: Matrix) {
        val present = ids.filter { live.containsKey(it) || liveText.containsKey(it) }
        if (present.isEmpty()) return
        perform(PageLog.Op.Transform(present.toLongArray(), PageLog.matrixOf(m)))
    }

    private fun perform(op: PageLog.Op) {
        applyInternal(op, record = true)
        redoStack.clear()
        log.append(op)
    }

    /** Several operations as one undo step. Each is still its own record in the log. */
    private fun performGroup(ops: List<PageLog.Op>) {
        if (ops.isEmpty()) return
        val inv = ArrayList<PageLog.Op>()
        // inverses are taken right after each op lands, while previousText/previousStyle still hold
        // the state that op replaced; taken later they would describe a newer edit
        for (op in ops) { applyInternal(op, record = false); inv.addAll(0, inverseOf(op)); log.append(op) }
        undoStack.add(ops); undoInverses.add(inv)
        redoStack.clear()
    }

    /**
     * Take strokes off the page and put words where they were, as ONE undo step.
     * This is what "Replace" in the convert sheet means, and its promise that undo brings the
     * handwriting back is only true if the two halves cannot be separated.
     */
    fun replaceWithText(ids: Collection<Long>, box: TextBox) {
        val present = ids.filter { live.containsKey(it) }
        val ops = ArrayList<PageLog.Op>()
        if (present.isNotEmpty()) ops.add(PageLog.Op.Remove(present.toLongArray()))
        ops.add(PageLog.Op.AddText(box))
        performGroup(ops)
    }

    private fun applyInternal(op: PageLog.Op, record: Boolean) {
        when (op) {
            is PageLog.Op.Add -> live[op.stroke.id] = op.stroke
            is PageLog.Op.Remove -> op.ids.forEach { id ->
                // keep what left, or undoing a delete has nothing to put back
                live.remove(id)?.let { removed[id] = it }
                liveText.remove(id)?.let { removedText[id] = it }
            }
            is PageLog.Op.Transform -> {
                val m = Matrix().apply { setValues(op.matrix) }
                op.ids.forEach { id ->
                    live[id]?.let { live[id] = it.transformed(m) }
                    liveText[id]?.let { liveText[id] = it.transformed(m) }
                }
            }
            is PageLog.Op.AddText -> liveText[op.box.id] = op.box
            is PageLog.Op.SetText -> liveText[op.id]?.let { old ->
                previousText[op.id] = old.text
                liveText[op.id] = old.withText(op.text)
            }
            is PageLog.Op.SetStyle -> liveText[op.id]?.let { old ->
                previousStyle[op.id] = old
                liveText[op.id] = old.withStyle(op.size, op.font, op.bold)
            }
        }
        if (record) { undoStack.add(listOf(op)); undoInverses.add(inverseOf(op)) }
        revision++
    }

    // ------------------------------------------------------------------ undo and redo

    /** Every stroke that has left the page this session, so a delete can be undone exactly. */
    private val removed = HashMap<Long, Stroke>()
    private val removedText = HashMap<Long, TextBox>()
    /**
     * What a box said before its most recent SetText, read by [inverseOf] the moment that op is
     * applied. Two edits to one box used to share this slot and the second undo restored the wrong
     * words; the inverse is now captured per op, so the slot only ever has to be right for an instant.
     */
    private val previousText = HashMap<Long, String>()
    /** The box before its most recent SetStyle, for the same reason. */
    private val previousStyle = HashMap<Long, TextBox>()

    /**
     * Undo appends the inverse rather than rewinding the file, so the log only ever grows forwards
     * and there is no instant at which the page on disk is inconsistent. Being interrupted midway
     * through an undo therefore costs nothing.
     *
     * Returns the part of the page that changed, for a targeted panel update, or null if nothing did.
     */
    fun undo(): RectF? {
        val group = undoStack.removeLastOrNull() ?: return null
        val inverses = undoInverses.removeLastOrNull() ?: emptyList()
        if (inverses.isEmpty()) return null   // nothing we can put back: leave it undone
        var area: RectF? = null
        for (op in group) area = union(area, areaOf(op))
        for (inv in inverses) { applyInternal(inv, record = false); log.append(inv) }
        redoStack.add(group)
        for (op in group) area = union(area, areaOf(op))
        return area
    }

    fun redo(): RectF? {
        val group = redoStack.removeLastOrNull() ?: return null
        var area: RectF? = null
        for (op in group) area = union(area, areaOf(op))
        val inv = ArrayList<PageLog.Op>()
        for (op in group) { applyInternal(op, record = false); inv.addAll(0, inverseOf(op)); log.append(op) }
        undoStack.add(group); undoInverses.add(inv)
        for (op in group) area = union(area, areaOf(op))
        return area
    }

    /**
     * The operations that put the page back as it was.
     *
     * A delete inverts to one Add per stroke, which is why [removed] exists: the ids alone would
     * restore nothing. A transform inverts to the inverse matrix, and a singular one (a selection
     * scaled to zero width) has no inverse, so it reports that rather than pretending.
     */
    private fun inverseOf(op: PageLog.Op): List<PageLog.Op> = when (op) {
        // called right after applyInternal(op), never later
        is PageLog.Op.Add -> listOf(PageLog.Op.Remove(longArrayOf(op.stroke.id)))
        is PageLog.Op.Remove -> op.ids.toList().mapNotNull { id ->
            removed[id]?.let { PageLog.Op.Add(it) } ?: removedText[id]?.let { PageLog.Op.AddText(it) }
        }
        is PageLog.Op.AddText -> listOf(PageLog.Op.Remove(longArrayOf(op.box.id)))
        is PageLog.Op.SetText -> previousText[op.id]?.let { listOf(PageLog.Op.SetText(op.id, it)) } ?: emptyList()
        is PageLog.Op.SetStyle -> previousStyle[op.id]?.let { listOf(PageLog.Op.SetStyle(op.id, it.size, it.font, it.bold)) } ?: emptyList()
        is PageLog.Op.Transform -> {
            val inv = Matrix()
            if (!Matrix().apply { setValues(op.matrix) }.invert(inv)) emptyList()
            else listOf(PageLog.Op.Transform(op.ids, PageLog.matrixOf(inv)))
        }
    }

    private fun areaOf(op: PageLog.Op): RectF? = when (op) {
        is PageLog.Op.Add -> op.stroke.inkedBounds()
        is PageLog.Op.Remove -> unionOf(op.ids)
        is PageLog.Op.Transform -> unionOf(op.ids)
        is PageLog.Op.AddText -> op.box.bounds()
        is PageLog.Op.SetText -> liveText[op.id]?.bounds()
        is PageLog.Op.SetStyle -> liveText[op.id]?.bounds()
    }

    private fun unionOf(ids: LongArray): RectF? {
        var r: RectF? = null
        for (id in ids) {
            val b = (live[id] ?: removed[id])?.inkedBounds()
                ?: (liveText[id] ?: removedText[id])?.bounds() ?: continue
            if (r == null) r = b else r.union(b)
        }
        return r
    }

    private fun union(a: RectF?, b: RectF?): RectF? {
        if (a == null) return b
        if (b != null) a.union(b)
        return a
    }

    fun close() = log.close()

    /** The page's log onto the storage itself ([PageLog.sync]): when the page is left. */
    fun sync() = log.sync()

    fun maybeCompact() { if (log.shouldCompact(live.size + liveText.size)) log.compact(live.values, liveText.values) }

    companion object {
        /** One document unit is one panel pixel at 100%, so nothing has to be scaled at 100%. */
        const val DEFAULT_W = 1264f
        const val DEFAULT_H = 1680f
    }
}

/** A copy of this stroke with every point run through [m]. Used by move, resize and undo. */
fun Stroke.transformed(m: Matrix): Stroke {
    val pts = packed()
    val xy = FloatArray(2)
    val out = pts.copyOf()
    for (i in 0 until pointCount) {
        xy[0] = pts[i * Stroke.STRIDE]; xy[1] = pts[i * Stroke.STRIDE + 1]
        m.mapPoints(xy)
        out[i * Stroke.STRIDE] = xy[0]; out[i * Stroke.STRIDE + 1] = xy[1]
    }
    val sx = FloatArray(9).also { m.getValues(it) }
    val scale = kotlin.math.sqrt(kotlin.math.abs(sx[0] * sx[4] - sx[1] * sx[3])).takeIf { it > 0.01f } ?: 1f
    return Stroke.of(id, tool, width * scale, out)
}
