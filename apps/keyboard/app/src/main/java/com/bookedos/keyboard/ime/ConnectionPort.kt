// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.ime

import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.view.KeyEvent
import com.bookedos.keyboard.input.EditorPort

/** The app's field, through the service's current InputConnection (it changes as fields come and go). */
class ConnectionPort(private val service: InputMethodService) : EditorPort {
    private val ic get() = service.currentInputConnection

    override fun textBeforeCursor(n: Int): CharSequence? = ic?.getTextBeforeCursor(n, 0)
    override fun selectedText(): CharSequence? = ic?.getSelectedText(0)
    override fun commitText(text: CharSequence) { ic?.commitText(text, 1) }
    override fun setComposingText(text: CharSequence) { ic?.setComposingText(text, 1) }
    override fun finishComposingText() { ic?.finishComposingText() }
    override fun deleteBefore(n: Int) { if (n > 0) ic?.deleteSurroundingText(n, 0) }
    override fun performEditorAction(actionId: Int) { ic?.performEditorAction(actionId) }
    override fun capsMode(reqModes: Int): Int = ic?.getCursorCapsMode(reqModes) ?: 0
    override fun beginBatch() { ic?.beginBatchEdit() }
    override fun endBatch() { ic?.endBatchEdit() }

    override fun sendKey(keyCode: Int) {
        val c = ic ?: return
        val t = SystemClock.uptimeMillis()
        val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
        c.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, flags))
        c.sendKeyEvent(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, flags))
    }
}
