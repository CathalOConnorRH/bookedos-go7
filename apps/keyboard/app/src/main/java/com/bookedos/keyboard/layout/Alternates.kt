// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.layout

/**
 * What a long press offers. A top-row letter offers its digit first (the board shows no small digit labels, so the
 * digit is there for the hand that knows it), then the letter's accented forms.
 */
object Alternates {

    private val TOP_ROW_DIGITS = mapOf('q' to "1", 'w' to "2", 'e' to "3", 'r' to "4", 't' to "5",
        'y' to "6", 'u' to "7", 'i' to "8", 'o' to "9", 'p' to "0")

    private val ACCENTS = mapOf(
        'a' to "à á â ä æ ã å ā",
        'c' to "ç ć č",
        'd' to "ð",
        'e' to "è é ê ë ē ė ę",
        'g' to "ğ",
        'i' to "ì í î ï ī į",
        'l' to "ł",
        'n' to "ñ ń",
        'o' to "ò ó ô ö õ ø ō œ",
        's' to "ß ś š",
        't' to "þ",
        'u' to "ù ú û ü ū",
        'y' to "ý ÿ",
        'z' to "ž ź ż",
    ).mapValues { it.value.split(' ') }

    fun letter(c: Char): List<String> = listOfNotNull(TOP_ROW_DIGITS[c]) + (ACCENTS[c] ?: emptyList())

    private val DIGITS = mapOf('1' to "¹ ½ ⅓ ¼", '2' to "² ⅔", '3' to "³ ¾", '0' to "⁰ ∅")
        .mapValues { it.value.split(' ') }

    fun digit(c: Char): List<String> = DIGITS[c] ?: emptyList()

    private val SYMBOLS = mapOf(
        '$' to "€ £ ¥ ¢ ₹",
        '-' to "_ ·",
        '+' to "±",
        '(' to "[ { <",
        ')' to "] } >",
        '/' to "\\ |",
        '*' to "† ‡ ★",
        '"' to "“ ” „ « »",
        '\'' to "‘ ’ ‚ ‹ ›",
        '!' to "¡",
        '?' to "¿",
        '%' to "‰",
        '=' to "≠ ≈",
        '{' to "[ (",
        '}' to "] )",
        '[' to "{ (",
        ']' to "} )",
    ).mapValues { it.value.split(' ') }

    fun symbol(c: Char): List<String> = SYMBOLS[c] ?: emptyList()

    val COMMA = listOf("'", "\"", ";", ":", "!", "?")
    val PERIOD = listOf("!", "?", ",", "'", "\"", ":", ";", "…")
    val DOMAINS = listOf(".com", ".org", ".net", ".edu", ".io")
}
