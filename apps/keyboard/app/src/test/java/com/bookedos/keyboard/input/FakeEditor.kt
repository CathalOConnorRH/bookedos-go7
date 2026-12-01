// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

import android.text.InputType
import android.view.KeyEvent

/**
 * A text field in memory that behaves as Android's own editor does for an input method: committing replaces the
 * composing region (or the selection), composing text is marked until finished, and every change reports the new
 * selection and composing region afterwards, once per batch, as onUpdateSelection does.
 */
class FakeEditor(initial: String = "", var sentenceCaps: Boolean = true) : EditorPort {
    val text = StringBuilder(initial)
    var selStart = initial.length; private set
    var selEnd = initial.length; private set
    var compStart = -1; private set
    var compEnd = -1; private set
    val keys = mutableListOf<Int>()
    val actions = mutableListOf<Int>()
    /** onUpdateSelection(newStart, newEnd, candidatesStart, candidatesEnd). */
    var onSelection: ((Int, Int, Int, Int) -> Unit)? = null
    private var batch = 0
    private var dirty = false

    override fun toString() = text.toString()
    val composing: String? get() = if (compStart >= 0) text.substring(compStart, compEnd) else null

    private fun changed() { if (batch > 0) dirty = true else report() }
    private fun report() { dirty = false; onSelection?.invoke(selStart, selEnd, compStart, compEnd) }
    private fun region() = if (compStart >= 0) compStart to compEnd else selStart to selEnd

    override fun textBeforeCursor(n: Int): CharSequence = text.substring(maxOf(0, selStart - n), selStart)
    override fun selectedText(): CharSequence? = if (selStart == selEnd) null else text.substring(selStart, selEnd)

    override fun commitText(text: CharSequence) {
        val (a, b) = region()
        this.text.replace(a, b, text.toString())
        selStart = a + text.length; selEnd = selStart; compStart = -1; compEnd = -1
        changed()
    }

    override fun setComposingText(text: CharSequence) {
        val (a, b) = region()
        this.text.replace(a, b, text.toString())
        if (text.isEmpty()) { compStart = -1; compEnd = -1 } else { compStart = a; compEnd = a + text.length }
        selStart = a + text.length; selEnd = selStart
        changed()
    }

    override fun finishComposingText() { if (compStart >= 0) { compStart = -1; compEnd = -1; changed() } }

    override fun deleteBefore(n: Int) {
        val a = maxOf(0, selStart - n)
        text.delete(a, selStart)
        val d = selStart - a
        selStart -= d; selEnd -= d
        if (compStart >= 0 && compEnd > a) { compStart = -1; compEnd = -1 }
        changed()
    }

    override fun performEditorAction(actionId: Int) { actions += actionId }

    override fun sendKey(keyCode: Int) {
        keys += keyCode
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> if (selStart > 0) { text.deleteCharAt(selStart - 1); selStart--; selEnd = selStart; changed() }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (selStart > 0) { selStart--; selEnd = selStart; changed() }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (selEnd < text.length) { selStart++; selEnd = selStart; changed() }
        }
    }

    /** Sentence capitals: at the start, after a line break, or after . ! ? and a space. */
    override fun capsMode(reqModes: Int): Int {
        if (!sentenceCaps || reqModes and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES == 0) return 0
        val before = text.substring(0, selStart)
        val t = before.trimEnd(' ')
        val caps = t.isEmpty() || t.endsWith("\n") || (before.length > t.length && t.last() in ".!?")
        return if (caps) InputType.TYPE_TEXT_FLAG_CAP_SENTENCES else 0
    }

    override fun beginBatch() { batch++ }
    override fun endBatch() { batch--; if (batch == 0 && dirty) report() }

    /** The hand (or the app) puts the cursor somewhere else. */
    fun moveCursor(to: Int) { selStart = to; selEnd = to; report() }
    fun select(a: Int, b: Int) { selStart = a; selEnd = b; report() }
}
