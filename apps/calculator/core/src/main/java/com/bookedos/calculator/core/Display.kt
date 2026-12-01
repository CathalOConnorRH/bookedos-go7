// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** The locale's decimal separator and digit grouping separator (null: no grouping). */
data class Separators(val decimal: Char = '.', val group: Char? = ',') {
    companion object {
        val US = Separators('.', ',')
        fun of(locale: java.util.Locale): Separators {
            val s = java.text.DecimalFormatSymbols.getInstance(locale)
            return Separators(s.decimalSeparator, s.groupingSeparator.takeIf { it != s.decimalSeparator })
        }
    }
}

/**
 * How a value is shown. The display string is never the stored value: the tape keeps [Num.v] whole. An exact value
 * that fits is shown in full; anything else is rounded for the screen and marked "≈" (approximate value, or a display
 * shorter than the value).
 */
object Display {
    /** Exact values up to this many significant digits are shown whole. */
    const val PLAIN_DIGITS = 20
    /** Rounded values are shown to this many. */
    const val SHOWN_DIGITS = 15
    const val APPROX = "≈ "

    data class Shown(val text: String, val rounded: Boolean)

    fun show(n: Num, sep: Separators = Separators.US): Shown {
        val v = n.v.stripTrailingZeros()
        if (v.signum() == 0) return Shown(if (n.exact) "0" else APPROX + "0", !n.exact)
        val e = DecimalMath.exponent(v)
        if (n.exact && v.precision() <= PLAIN_DIGITS && e >= -9 && e < PLAIN_DIGITS) return Shown(plain(v, sep), false)
        val r = v.round(MathContext(SHOWN_DIGITS, RoundingMode.HALF_EVEN)).stripTrailingZeros()
        val rounded = !n.exact || r.compareTo(v) != 0
        val re = DecimalMath.exponent(r)
        val body = if (re >= -9 && re < SHOWN_DIGITS) plain(r, sep) else scientific(r, sep)
        return Shown((if (rounded) APPROX else "") + body, rounded)
    }

    fun text(n: Num, sep: Separators = Separators.US): String = show(n, sep).text

    /** Plain digits with the locale's separators: 1,234,567.25 or 1.234.567,25. */
    fun plain(v: BigDecimal, sep: Separators): String {
        val s = v.abs().toPlainString()
        val dot = s.indexOf('.')
        val ip = if (dot < 0) s else s.substring(0, dot)
        val fp = if (dot < 0) "" else s.substring(dot + 1)
        val sb = StringBuilder()
        if (v.signum() < 0) sb.append('-')
        val g = sep.group
        for ((k, ch) in ip.withIndex()) {
            if (g != null && k > 0 && (ip.length - k) % 3 == 0) sb.append(g)
            sb.append(ch)
        }
        if (fp.isNotEmpty()) sb.append(sep.decimal).append(fp)
        return sb.toString()
    }

    /** 1.22013682599111E+1134 (mantissa with the locale's decimal separator, no grouping). */
    fun scientific(v: BigDecimal, sep: Separators): String {
        val e = DecimalMath.exponent(v)
        val m = v.movePointLeft(e).stripTrailingZeros()
        return plain(m, Separators(sep.decimal, null)) + "E" + (if (e >= 0) "+" else "-") + kotlin.math.abs(e)
    }

    /** An expression in canonical form shown with the locale's decimal separator. */
    fun expression(src: String, sep: Separators): String =
        if (sep.decimal == '.') src else src.replace('.', sep.decimal)
}

/**
 * Typed and pasted numbers in the locale's form. The keys only ever insert the canonical '.'; a paste is read with the
 * locale's separators and rejected with an explanation when its grouping is ambiguous ("1,23" in English: a comma there
 * is not a thousands separator, and not this locale's decimal point either).
 */
object NumberInput {
    class Rejected(message: String) : Exception(message)

    private fun isSep(c: Char, sep: Separators) = c == '.' || c == ',' || c == sep.decimal || c == sep.group ||
        c == ' ' || c == ' ' || c == '\''

    /** Pasted text to the canonical expression form. Throws [Rejected] with the reason in words. */
    fun normalizePaste(text: String, sep: Separators): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isDigit() || ((c == sep.decimal || c == '.' || c == ',') && i + 1 < text.length && text[i + 1].isDigit())) {
                val start = i
                while (i < text.length && (text[i].isDigit() || (isSep(text[i], sep) && i + 1 < text.length && text[i + 1].isDigit()))) i++
                out.append(number(text.substring(start, i), sep))
                continue
            }
            when (c) {
                ' ', '\t', '\n', '\r', ' ', ' ' -> {}
                '*', 'x', 'X' -> out.append('×')
                '/' -> out.append('÷')
                '-', '–' -> out.append('−')
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    /** One run of digits and separators to canonical digits with '.'. */
    fun number(run: String, sep: Separators): String {
        val d = sep.decimal
        val g = sep.group
        val stray = run.firstOrNull { !it.isDigit() && it != d && it != g }
        if (stray != null) throw Rejected("Unclear number $run: use $d for decimals")
        val dot = run.indexOf(d)
        if (dot >= 0 && run.indexOf(d, dot + 1) >= 0) throw Rejected("Unclear number $run: more than one $d")
        val ip = if (dot < 0) run else run.substring(0, dot)
        val fp = if (dot < 0) "" else run.substring(dot + 1)
        if (g != null && fp.indexOf(g) >= 0) throw Rejected("Unclear number $run: use $d for decimals")
        if (g != null && ip.indexOf(g) >= 0) {
            val groups = ip.split(g)
            val ok = groups.first().length in 1..3 && groups.drop(1).all { it.length == 3 }
            if (!ok) throw Rejected("Unclear number $run: use $d for decimals")
        }
        val digits = if (g != null) ip.replace(g.toString(), "") else ip
        return if (dot < 0) digits else (if (digits.isEmpty()) "0" else digits) + "." + fp
    }

    /** An amount typed in a field (Currency, Units): the locale's separators, one leading minus allowed. */
    fun amount(text: String, sep: Separators): BigDecimal? {
        val t = text.trim().replace('−', '-')
        if (t.isEmpty() || t == "-") return null
        val neg = t.startsWith("-")
        val body = if (neg) t.substring(1) else t
        if (body.isEmpty() || body.any { !it.isDigit() && !isSep(it, sep) }) throw Rejected("Not a number")
        val canonical = number(body, sep)
        if (canonical.isEmpty() || canonical == ".") throw Rejected("Not a number")
        val v = BigDecimal(canonical)
        return if (neg) v.negate() else v
    }
}
