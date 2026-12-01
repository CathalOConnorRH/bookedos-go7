// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.bookedos.keyboard.layout.Board
import com.bookedos.keyboard.layout.Variant

/** What the Enter key does in this field, and so how it is drawn. */
enum class EnterKind { NEWLINE, GO, SEARCH, SEND, NEXT, PREVIOUS, DONE }

/**
 * Everything the keyboard takes from the field's EditorInfo: which board it opens on, what the bottom row holds, what
 * Enter does, and what the field allows (suggestions, autocorrection, capitalization). A password never gets
 * suggestions, learning or composing text; nothing the keyboard learns is kept anywhere in any field.
 */
data class FieldInfo(
    val board: Board = Board.LETTERS,
    val variant: Variant = Variant.TEXT,
    val signed: Boolean = false,
    val decimal: Boolean = false,
    val password: Boolean = false,
    val suggestions: Boolean = true,
    val autoCorrect: Boolean = true,
    val autoCaps: Boolean = false,
    /** EditorInfo.inputType, for the cursor's capitalization mode. */
    val inputType: Int = InputType.TYPE_CLASS_TEXT,
    val multiLine: Boolean = false,
    val enter: EnterKind = EnterKind.NEWLINE,
    /** For Enter's action: EditorInfo.actionId when the field gives a custom one, else the IME_ACTION_*. */
    val actionId: Int = EditorInfo.IME_ACTION_NONE,
    /** The field wants raw key events (EditorInfo.TYPE_NULL: a terminal, some games). */
    val raw: Boolean = false,
) {
    companion object {
        fun from(info: EditorInfo?): FieldInfo {
            if (info == null) return FieldInfo()
            val type = info.inputType
            val cls = type and InputType.TYPE_MASK_CLASS
            val variation = type and InputType.TYPE_MASK_VARIATION
            val flags = type and InputType.TYPE_MASK_FLAGS
            val enter = enterOf(info, cls == InputType.TYPE_CLASS_TEXT && flags and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0)
            val actionId = if (info.actionLabel != null && info.actionId != 0) info.actionId else info.imeOptions and EditorInfo.IME_MASK_ACTION
            return when (cls) {
                InputType.TYPE_CLASS_NUMBER -> FieldInfo(
                    board = Board.NUMBER, signed = flags and InputType.TYPE_NUMBER_FLAG_SIGNED != 0,
                    decimal = flags and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0,
                    password = variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                    suggestions = false, autoCorrect = false, inputType = type, enter = enter.first, actionId = actionId)
                InputType.TYPE_CLASS_PHONE -> FieldInfo(board = Board.PHONE, suggestions = false, autoCorrect = false,
                    inputType = type, enter = enter.first, actionId = actionId)
                // a date or a time: digits and its separators (: / -), all on the first symbols board
                InputType.TYPE_CLASS_DATETIME -> FieldInfo(board = Board.SYMBOLS, suggestions = false, autoCorrect = false,
                    inputType = type, enter = enter.first, actionId = actionId)
                InputType.TYPE_CLASS_TEXT -> {
                    val password = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    val variant = when {
                        password -> Variant.PASSWORD
                        variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> Variant.EMAIL
                        variation == InputType.TYPE_TEXT_VARIATION_URI -> Variant.URL
                        else -> Variant.TEXT
                    }
                    val plain = variant == Variant.TEXT
                    val suggestions = plain && flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0
                    // names and addresses are not in any dictionary: suggest, never replace
                    val names = variation == InputType.TYPE_TEXT_VARIATION_PERSON_NAME || variation == InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
                    FieldInfo(board = Board.LETTERS, variant = variant, password = password, suggestions = suggestions,
                        autoCorrect = suggestions && !names,
                        autoCaps = plain && flags and (InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0,
                        inputType = type, multiLine = enter.second, enter = enter.first, actionId = actionId)
                }
                // TYPE_NULL: no editor behind it, the app reads key events
                else -> FieldInfo(suggestions = false, autoCorrect = false, raw = true, inputType = type, enter = EnterKind.NEWLINE)
            }
        }

        /** Enter's kind, and whether it makes a new line. */
        private fun enterOf(info: EditorInfo, multiLine: Boolean): Pair<EnterKind, Boolean> {
            val noAction = info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
            val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
            if (noAction || (multiLine && (action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED)))
                return EnterKind.NEWLINE to multiLine
            return when (action) {
                EditorInfo.IME_ACTION_GO -> EnterKind.GO
                EditorInfo.IME_ACTION_SEARCH -> EnterKind.SEARCH
                EditorInfo.IME_ACTION_SEND -> EnterKind.SEND
                EditorInfo.IME_ACTION_NEXT -> EnterKind.NEXT
                EditorInfo.IME_ACTION_PREVIOUS -> EnterKind.PREVIOUS
                EditorInfo.IME_ACTION_DONE -> EnterKind.DONE
                else -> EnterKind.NEWLINE
            } to multiLine
        }
    }
}
