// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.ui

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import com.bookedos.ui.Palette
import com.bookedos.ui.Ui

/** A text field in the house style: an outlined box, ink text, 52 dp tall, Enter runs [onGo]. */
object Fields {
    fun field(ctx: Context, hint: String, uri: Boolean = false, onGo: () -> Unit): EditText = EditText(ctx).apply {
        this.hint = hint
        setHintTextColor(Palette.INK); setTextColor(Palette.INK)
        textSize = Ui.BODY_SP
        inputType = if (uri) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI else InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_GO
        isSingleLine = true
        background = Ui.rounded(ctx, Palette.PAPER, Palette.INK, 10f)
        setPadding(Ui.dp(ctx, 14f), 0, Ui.dp(ctx, 14f), 0)
        minimumHeight = Ui.dp(ctx, 52f)
        setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_GO || id == EditorInfo.IME_ACTION_DONE) { onGo(); true } else false }
        // the hint in italics (ink, as all text here: no grey), typed text upright, so an empty field never looks filled
        val upright = typeface
        val italic = android.graphics.Typeface.create(upright, android.graphics.Typeface.ITALIC)
        typeface = italic
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { val want = if (s.isNullOrEmpty()) italic else upright; if (typeface != want) typeface = want }
        })
    }
}
