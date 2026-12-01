// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.layout

/** What a key does when it is used. */
enum class KeyKind { CHAR, SHIFT, BACKSPACE, ENTER, SPACE, TO_SYMBOLS, TO_LETTERS, TO_MORE_SYMBOLS, GAP }

/**
 * One key. [label] is what it shows and, for a CHAR key, also what it types unless [text] differs (".com").
 * [width] is in key units: every row is ten units wide. [alternates] is what a long press offers, in order.
 */
data class Key(
    val kind: KeyKind,
    val label: String = "",
    val text: String = label,
    val width: Float = 1f,
    val alternates: List<String> = emptyList(),
) {
    /** A letter, whose label and text follow the shift state. */
    val isLetter: Boolean get() = kind == KeyKind.CHAR && text.length == 1 && text[0].isLetter()
}

/** A row of keys; [height] is a share of a letter row's pitch (the number row is a little lower). */
class Row(val keys: List<Key>, val height: Float = 1f)

enum class Board { LETTERS, SYMBOLS, MORE_SYMBOLS, NUMBER, PHONE }

class Layout(val board: Board, val rows: List<Row>)
