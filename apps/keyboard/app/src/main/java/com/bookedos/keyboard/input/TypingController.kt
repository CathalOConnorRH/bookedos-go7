// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

import android.view.KeyEvent
import com.bookedos.keyboard.layout.Board
import java.util.Locale

data class TypingSettings(
    val autoCaps: Boolean = true,
    val doubleSpacePeriod: Boolean = true,
    val autocorrect: Boolean = true,
    val suggestions: Boolean = true,
    /** The words likely to come next, offered once a word is finished. */
    val predictions: Boolean = true,
)

/** A finished lookup for [word]: the strip's words, best first, and what a space would put in its place. */
class SuggestionResult(val seq: Int, val word: String, val words: List<String>, val autocorrection: String?)

/**
 * What every key does to the text. No view and no InputConnection in here: the field is an [EditorPort] and the
 * keyboard's own state is plain fields, so all of it runs in the JVM tests.
 *
 * Text goes in the moment a key is used; suggestions are looked up afterwards, off the input path, and a result for
 * a word that has since changed is dropped. Nothing typed is kept beyond the word being composed.
 */
class TypingController(private val host: Host) {

    interface Host {
        fun now(): Long
        fun shiftChanged()
        fun boardChanged()
        /** Look [word] up away from the input path and hand the answer to [onSuggestions]. */
        fun lookUp(seq: Int, word: String)
        /** The strip's content; null empties it. */
        fun showSuggestions(result: SuggestionResult?)
        /** Look up the words likely to come next in [context] away from the input path and hand them to [onPredictions]. */
        fun predict(seq: Int, context: NextContext)
    }

    var field = FieldInfo(); private set
    var settings = TypingSettings(); private set
    val shift = ShiftState()
    var board = Board.LETTERS; private set
    private var editor: EditorPort? = null

    /** The word being composed: shown underlined by the app until a space or punctuation ends it. */
    private val word = StringBuilder()
    private var composeStart = -1
    private var seq = 0
    private var latest: SuggestionResult? = null

    /** After an autocorrection: Backspace puts back what was typed. */
    private class Undo(val typed: String, val committed: String)
    private var undo: Undo? = null
    private var lastSpaceAt = NEVER
    /** The last thing in was a picked suggestion and the space after it: punctuation takes that space's place. */
    private var pickSpace = false
    /** Where the cursor is after our own edits, to tell them from a move by the app or the hand; -1 unknown. */
    private var expected = -1
    /** The words likely to come next, as the table gave them (cased when shown); shown while no word is being typed. */
    private var predicted: List<String> = emptyList()

    val composing: String get() = word.toString()
    private val composingAllowed get() = settings.suggestions && field.suggestions && !field.raw && !field.password
    private val autocorrectOn get() = settings.autocorrect && field.autoCorrect && composingAllowed
    /** Next-word suggestions: where suggestions may be shown at all (never in a password, an address or a number). */
    private val predictionsAllowed get() = settings.predictions && field.suggestions && !field.raw && !field.password

    fun start(editor: EditorPort?, field: FieldInfo, settings: TypingSettings, cursor: Int) {
        // the keyboard rebuilt for a new configuration starts again in the same field, with no finish between: a word
        // still being composed is left as typed, or the next key would replace it
        endWord()
        this.editor = editor; this.field = field; this.settings = settings
        board = field.board
        word.setLength(0); composeStart = -1; latest = null; undo = null; pickSpace = false; lastSpaceAt = NEVER
        shift.reset()
        expected = cursor
        predicted = emptyList()
        host.showSuggestions(null)
        updateCaps()
        host.boardChanged()
        predictNext()
    }

    /** The field is going away or the keyboard is hidden: the word stays as typed. */
    fun finish() {
        endWord()
        editor = null
    }

    /** Settings changed while the keyboard is up (no restart of the field). */
    fun updateSettings(s: TypingSettings) {
        settings = s
        if (!composingAllowed) endWord()
        updateCaps()
        if (word.isEmpty()) predictNext()
    }

    // ------------------------------------------------------------------ keys

    fun onChar(text: String) {
        val e = editor ?: return
        val t = cased(text)
        undo = null
        if (composingAllowed && TextOps.isWordChar(t) && !(word.isEmpty() && (t[0] == '\'' || t[0] == '’'))) {
            if (word.isEmpty()) composeStart = expected
            word.append(t)
            e.setComposingText(word)
            expected = if (composeStart >= 0) composeStart + word.length else -1
            pickSpace = false
            lookUp()
        } else {
            e.beginBatch()
            if (word.isNotEmpty()) commitWord(correct = autocorrectOn && TextOps.isEndingPunctuation(t), trailing = "")
            if (pickSpace && TextOps.isEndingPunctuation(t)) {
                // "word ," reads "word, ": the space a picked suggestion brought goes after the punctuation
                e.deleteBefore(1); e.commitText("$t "); if (expected >= 0) expected += t.length
            } else {
                e.commitText(t); if (expected >= 0) expected += t.length
            }
            e.endBatch()
            pickSpace = false
        }
        lastSpaceAt = NEVER
        if (shift.afterChar()) host.shiftChanged()
        updateCaps()
        if (TextOps.isWordChar(t)) dropPredictions() else predictNext()
    }

    fun onSpace() {
        val e = editor ?: return
        val now = host.now()
        if (word.isNotEmpty()) {
            e.beginBatch(); commitWord(correct = autocorrectOn, trailing = " "); e.endBatch()
            lastSpaceAt = now
        } else if (settings.doubleSpacePeriod && now - lastSpaceAt < DOUBLE_SPACE_MS && TextOps.endsWithWordAndSpace(e.textBeforeCursor(3) ?: "")) {
            e.beginBatch(); e.deleteBefore(1); e.commitText(". "); e.endBatch()
            if (expected >= 0) expected += 1
            lastSpaceAt = NEVER; undo = null
        } else {
            e.commitText(" "); if (expected >= 0) expected += 1
            lastSpaceAt = now; undo = null
        }
        pickSpace = false
        // a space ends a run of symbols typed in a text field: back to the letters, as the hand expects
        if ((board == Board.SYMBOLS || board == Board.MORE_SYMBOLS) && field.board == Board.LETTERS) { board = Board.LETTERS; host.boardChanged() }
        updateCaps()
        predictNext()
    }

    fun onBackspace(repeat: Boolean) {
        val e = editor ?: return
        val u = undo
        if (u != null && !repeat) {
            // the autocorrection taken back: the word as typed, still being composed, and no space
            undo = null; predicted = emptyList()
            e.beginBatch()
            e.deleteBefore(u.committed.length)
            if (expected >= 0) expected -= u.committed.length
            composeStart = expected
            word.setLength(0); word.append(u.typed)
            e.setComposingText(word)
            expected = if (composeStart >= 0) composeStart + word.length else -1
            e.endBatch()
            pickSpace = false; lastSpaceAt = NEVER
            lookUp(); updateCaps()
            return
        }
        undo = null; pickSpace = false; lastSpaceAt = NEVER
        if (word.isNotEmpty()) {
            val rest = TextOps.dropLastCluster(word.toString())
            word.setLength(0); word.append(rest)
            if (word.isEmpty()) {
                e.commitText(""); expected = composeStart; latest = null; host.showSuggestions(null); predictNext()
            } else {
                e.setComposingText(word); expected = if (composeStart >= 0) composeStart + word.length else -1; lookUp()
            }
        } else {
            val selected = e.selectedText()
            if (!selected.isNullOrEmpty()) {
                e.commitText(""); expected = -1
            } else {
                val before = e.textBeforeCursor(TextOps.LOOK_BEHIND)
                if (before.isNullOrEmpty()) e.sendKey(KeyEvent.KEYCODE_DEL)
                else { val n = TextOps.lastClusterLength(before); e.deleteBefore(n); if (expected >= 0) expected -= n }
            }
            updateCaps()
            predictNext()
            return
        }
        updateCaps()
    }

    fun onEnter() {
        val e = editor ?: return
        e.beginBatch()
        if (word.isNotEmpty()) commitWord(correct = autocorrectOn, trailing = "")
        when {
            field.raw -> e.sendKey(KeyEvent.KEYCODE_ENTER)
            field.enter == EnterKind.NEWLINE ->
                if (field.multiLine) { e.commitText("\n"); if (expected >= 0) expected += 1 } else e.sendKey(KeyEvent.KEYCODE_ENTER)
            else -> e.performEditorAction(field.actionId)
        }
        e.endBatch()
        undo = null; pickSpace = false; lastSpaceAt = NEVER
        updateCaps()
        predictNext()
    }

    /** A word picked from the strip: it replaces the word being composed (or, a next word, goes in at the cursor), with a
     *  space after it; then the words likely to follow it are offered. */
    fun onPick(text: String) {
        val e = editor ?: return
        val start = if (word.isNotEmpty()) composeStart else expected
        e.commitText("$text ")
        expected = if (start >= 0) start + text.length + 1 else -1
        word.setLength(0); latest = null; undo = null; pickSpace = true; lastSpaceAt = NEVER
        predicted = emptyList()
        host.showSuggestions(null)
        if (shift.afterChar()) host.shiftChanged()
        updateCaps()
        predictNext()
    }

    fun onShift() { if (shift.tap(host.now())) { host.shiftChanged(); showPredicted() } }

    fun onBoard(b: Board) { if (b != board) { board = b; host.boardChanged() } }

    // ------------------------------------------------------------------ the field's side

    /** InputMethodService.onUpdateSelection. */
    fun onSelection(newStart: Int, newEnd: Int, candStart: Int, candEnd: Int) {
        val collapsed = newStart == newEnd
        val wordIntact = word.isEmpty() || (candStart >= 0 && candEnd == newStart && candEnd - candStart == word.length)
        if (collapsed && wordIntact) {
            if (newStart == expected) { updateCaps(); return }          // our own edit
            if (word.isNotEmpty()) { composeStart = candStart; expected = newStart; updateCaps(); return }   // ours, now placed
        }
        // the app or the hand moved the cursor or changed the text: what was composed stays as it is
        if (word.isNotEmpty()) { editor?.finishComposingText(); word.setLength(0); latest = null; host.showSuggestions(null) }
        undo = null; pickSpace = false; lastSpaceAt = NEVER
        expected = if (collapsed) newStart else -1
        updateCaps()
        if (collapsed) predictNext() else dropPredictions()
    }

    /** A lookup came back: shown only if it is still about the word being composed. */
    fun onSuggestions(result: SuggestionResult) {
        if (result.seq != seq || result.word != composing || word.isEmpty()) return
        latest = result
        host.showSuggestions(result)
    }

    /** The words likely to come next came back: shown if the cursor has not moved on since they were asked for. */
    fun onPredictions(seq: Int, words: List<String>) {
        if (seq != this.seq || word.isNotEmpty()) return
        predicted = words
        showPredicted()
    }

    /** The next-word table has just been read (the first field after a start): look at the cursor now. */
    fun refreshPredictions() { if (word.isEmpty()) predictNext() }

    /** A key from a hardware keyboard reached the field: the word being composed is left as typed. */
    fun onHardwareKey() {
        endWord()
        undo = null; pickSpace = false; lastSpaceAt = NEVER; expected = -1
    }

    // ------------------------------------------------------------------ internals

    private fun cased(t: String): String =
        if (shift.upper && t.length <= 2 && t.any { it.isLetter() }) t.uppercase(Locale.US) else t

    /**
     * Looks up what may come next at the cursor (the word before it, the start of a sentence, a comma), or empties the
     * strip of earlier ones when nothing does: a word being typed, a field that takes no suggestions, the cursor inside a
     * word. Reads only the few characters before the cursor; nothing is kept.
     */
    private fun predictNext() {
        val had = predicted.isNotEmpty()
        predicted = emptyList()
        val e = editor
        val ctx = if (e != null && predictionsAllowed && word.isEmpty()) e.textBeforeCursor(TextOps.CONTEXT)?.let { TextOps.nextContext(it) } else null
        seq++
        if (ctx != null) host.predict(seq, ctx) else if (had && word.isEmpty()) host.showSuggestions(null)
    }

    /** A letter went in: the next-word suggestions are no longer about where the cursor is. */
    private fun dropPredictions() {
        if (predicted.isEmpty()) return
        predicted = emptyList()
        if (word.isEmpty()) host.showSuggestions(null)
    }

    /** The strip with the next words, cased as a letter typed now would be: a capital at a sentence's start, every letter
     *  in caps lock. */
    private fun showPredicted() {
        if (predicted.isEmpty() || word.isNotEmpty()) return
        host.showSuggestions(SuggestionResult(seq, "", predicted.map(::casedWord), null))
    }

    private fun casedWord(w: String): String = when (shift.mode) {
        ShiftMode.LOCKED -> w.uppercase(Locale.US)
        ShiftMode.ONE_SHOT -> w.replaceFirstChar { it.titlecase(Locale.US) }
        else -> w
    }

    private fun lookUp() {
        seq++
        latest = null
        if (word.isEmpty()) host.showSuggestions(null) else host.lookUp(seq, word.toString())
    }

    private fun commitWord(correct: Boolean, trailing: String) {
        val e = editor ?: return
        val typed = word.toString()
        val fix = if (correct) latest?.takeIf { it.word == typed }?.autocorrection?.let { matchCase(typed, it) } else null
        val out = (fix ?: typed) + trailing
        e.commitText(out)
        expected = if (composeStart >= 0) composeStart + out.length else -1
        undo = if (fix != null && fix != typed) Undo(typed, out) else null
        word.setLength(0); latest = null; seq++
        host.showSuggestions(null)
    }

    /** The replacement in the case the word was typed in: a capital stays a capital, capitals stay capitals. */
    private fun matchCase(typed: String, fix: String): String = when {
        typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> fix.uppercase(Locale.US)
        typed.firstOrNull()?.isUpperCase() == true && fix.firstOrNull()?.isLowerCase() == true -> fix.replaceFirstChar { it.titlecase(Locale.US) }
        else -> fix
    }

    private fun endWord() {
        if (word.isEmpty()) return
        editor?.finishComposingText()
        word.setLength(0); latest = null; seq++
        host.showSuggestions(null)
    }

    private fun updateCaps() {
        val e = editor
        val want = e != null && settings.autoCaps && field.autoCaps && word.isEmpty() && e.capsMode(field.inputType) != 0
        if (shift.auto(want)) host.shiftChanged()   // the strip is cased when its next words arrive (onPredictions): no repaint here
    }

    companion object {
        const val DOUBLE_SPACE_MS = 1100L
        private const val NEVER = Long.MIN_VALUE / 2
    }
}
