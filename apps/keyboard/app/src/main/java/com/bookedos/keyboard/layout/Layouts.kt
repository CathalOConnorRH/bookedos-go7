// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.layout

/** Which letters board a field gets: the comma's place holds what the field needs most. */
enum class Variant { TEXT, EMAIL, URL, PASSWORD }

data class LayoutOptions(
    val numberRow: Boolean = false,
    val variant: Variant = Variant.TEXT,
    val signed: Boolean = false,     // number pad: a minus key
    val decimal: Boolean = false,    // number pad: a decimal point
)

/**
 * The boards. Every row is ten units wide; letters keep a full unit each, and the controls around them take what is
 * left (1.5 for Shift, Backspace and the board switch, 2 for Enter, the rest for space), so nothing low priority
 * shrinks a letter.
 */
object Layouts {

    fun of(board: Board, o: LayoutOptions): Layout = when (board) {
        Board.LETTERS -> letters(o)
        Board.SYMBOLS -> symbols(o)
        Board.MORE_SYMBOLS -> moreSymbols(o)
        Board.NUMBER -> number(o)
        Board.PHONE -> phone()
    }

    private fun chars(s: String, alt: (Char) -> List<String> = { emptyList() }) =
        s.map { Key(KeyKind.CHAR, it.toString(), alternates = alt(it)) }

    private val digitsRow = Row(chars("1234567890", Alternates::digit), NUMBER_ROW_SHARE)

    /** The bottom row of the letters board: the comma's key changes with the field. */
    private fun bottomRow(variant: Variant, switchLabel: String, switchKind: KeyKind): Row {
        val second = when (variant) {
            Variant.EMAIL -> Key(KeyKind.CHAR, "@")
            Variant.URL -> Key(KeyKind.CHAR, "/")
            else -> Key(KeyKind.CHAR, ",", alternates = Alternates.COMMA)
        }
        val period = when (variant) {
            Variant.EMAIL, Variant.URL -> Key(KeyKind.CHAR, ".", alternates = Alternates.DOMAINS)
            else -> Key(KeyKind.CHAR, ".", alternates = Alternates.PERIOD)
        }
        return Row(listOf(
            Key(switchKind, switchLabel, width = 1.5f),
            second,
            Key(KeyKind.SPACE, width = 4.5f),
            period,
            Key(KeyKind.ENTER, width = 2f),
        ))
    }

    fun letters(o: LayoutOptions): Layout {
        val rows = mutableListOf<Row>()
        // a password usually has digits: its board always has the number row
        if (o.numberRow || o.variant == Variant.PASSWORD) rows += digitsRow
        rows += Row(chars("qwertyuiop", Alternates::letter))
        rows += Row(listOf(Key(KeyKind.GAP, width = 0.5f)) + chars("asdfghjkl", Alternates::letter) + Key(KeyKind.GAP, width = 0.5f))
        rows += Row(listOf(Key(KeyKind.SHIFT, width = 1.5f)) + chars("zxcvbnm", Alternates::letter) + Key(KeyKind.BACKSPACE, width = 1.5f))
        rows += bottomRow(o.variant, "?123", KeyKind.TO_SYMBOLS)
        return Layout(Board.LETTERS, rows)
    }

    fun symbols(o: LayoutOptions): Layout = Layout(Board.SYMBOLS, listOf(
        Row(chars("1234567890", Alternates::digit)),
        Row(chars("@#\$_&-+()/", Alternates::symbol)),
        Row(listOf(Key(KeyKind.TO_MORE_SYMBOLS, "=\\<", width = 1.5f)) + chars("*\"':;!?", Alternates::symbol) + Key(KeyKind.BACKSPACE, width = 1.5f)),
        bottomRow(if (o.variant == Variant.PASSWORD) Variant.TEXT else o.variant, "ABC", KeyKind.TO_LETTERS),
    ))

    fun moreSymbols(o: LayoutOptions): Layout = Layout(Board.MORE_SYMBOLS, listOf(
        Row(chars("~`|•√π÷×¶∆")),
        Row(chars("£¥€¢^°={}\\", Alternates::symbol)),
        Row(listOf(Key(KeyKind.TO_SYMBOLS, "?123", width = 1.5f)) + chars("%©®™✓[]", Alternates::symbol) + Key(KeyKind.BACKSPACE, width = 1.5f)),
        bottomRow(if (o.variant == Variant.PASSWORD) Variant.TEXT else o.variant, "ABC", KeyKind.TO_LETTERS),
    ))

    /**
     * Three digits across like a phone's pad, Backspace left of 0 and Enter right of it (2026-11-13). No space
     * key and no empty keys. A field that takes a minus sign or a decimal point gets a 1.6 unit column on the right
     * holding just those keys; the digits then take 2.8 units each, otherwise a third of the row.
     */
    fun number(o: LayoutOptions): Layout {
        val extras = buildList {
            if (o.signed) add("-")
            if (o.decimal) { add("."); add(",") }
        }
        val w = if (extras.isEmpty()) 10f / 3f else 2.8f
        fun d(s: String) = Key(KeyKind.CHAR, s, width = w)
        fun row(keys: List<Key>, i: Int): Row = Row(
            if (extras.isEmpty()) keys
            else keys + (extras.getOrNull(i)?.let { Key(KeyKind.CHAR, it, width = 1.6f) } ?: Key(KeyKind.GAP, width = 1.6f))
        )
        return Layout(Board.NUMBER, listOf(
            row(listOf(d("1"), d("2"), d("3")), 0),
            row(listOf(d("4"), d("5"), d("6")), 1),
            row(listOf(d("7"), d("8"), d("9")), 2),
            row(listOf(Key(KeyKind.BACKSPACE, width = w), d("0"), Key(KeyKind.ENTER, width = w)), 3),
        ))
    }

    fun phone(): Layout {
        fun d(s: String, alt: List<String> = emptyList()) = Key(KeyKind.CHAR, s, width = 2.8f, alternates = alt)
        return Layout(Board.PHONE, listOf(
            Row(listOf(d("1"), d("2"), d("3"), Key(KeyKind.CHAR, "-", width = 1.6f, alternates = listOf("(", ")", "/", ".")))),
            Row(listOf(d("4"), d("5"), d("6"), Key(KeyKind.SPACE, width = 1.6f))),
            Row(listOf(d("7"), d("8"), d("9"), Key(KeyKind.BACKSPACE, width = 1.6f))),
            Row(listOf(d("*", listOf(",")), d("0", listOf("+")), d("#", listOf(";")), Key(KeyKind.ENTER, width = 1.6f))),
        ))
    }

    private const val NUMBER_ROW_SHARE = 0.84f
}
