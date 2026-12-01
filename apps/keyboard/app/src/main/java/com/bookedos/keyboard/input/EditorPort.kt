// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

/**
 * The text field as the typing logic sees it: the few things it reads and the edits it makes. The service wraps
 * the app's InputConnection in one (ime/ConnectionPort.kt); the tests use an in-memory field.
 */
interface EditorPort {
    fun textBeforeCursor(n: Int): CharSequence?
    fun selectedText(): CharSequence?
    fun commitText(text: CharSequence)
    fun setComposingText(text: CharSequence)
    fun finishComposingText()
    fun deleteBefore(n: Int)
    fun performEditorAction(actionId: Int)
    /** A key's press and release, for keys that are not text (Enter in a one-line field, arrows, Backspace with nothing to delete). */
    fun sendKey(keyCode: Int)
    /** EditorInfo's capitalization request applied at the cursor (InputConnection.getCursorCapsMode). */
    fun capsMode(reqModes: Int): Int
    fun beginBatch()
    fun endBatch()
}
