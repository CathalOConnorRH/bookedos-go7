// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal

/**
 * The Tape page's entry line: the expression being typed (canonical form), the last answer, memory and the angle unit.
 * Pure state, so the key rules are tested on the Mac; the app runs the evaluation off the UI thread.
 *
 * Equals evaluates once. Pressed again with nothing changed it does nothing (R3: no hidden repeat of the last
 * operation). After an answer, an operator carries on from it and a digit starts afresh.
 */
class CalcSession {
    var expression: String = ""; private set
    var result: Num? = null; private set
    var error: String? = null; private set
    var ans: Num? = null; private set
    var memory: Num = Num.ZERO; private set
    var angle: Angle = Angle.DEG
    /** The expression the shown result or error belongs to; null while editing. */
    var evaluated: String? = null; private set

    private fun edited() { evaluated = null; result = null; error = null }

    /** Insert the text of a key ("7", "+", "sin(", "Ans", ...). */
    fun insert(key: String) {
        if (evaluated != null) {
            val carry = key.firstOrNull()?.let { it in CARRY_ON } == true || key in CARRY_KEYS
            expression = if (carry && result != null) answerText(result!!) else ""
        }
        if (expression.length + key.length > MAX_CHARS) { error = "Too long"; return }
        expression += key
        edited()
    }

    /** Replace the whole expression (Use expression, a paste). */
    fun set(expr: String) { expression = expr.take(MAX_CHARS); edited() }

    /** The answer as text to carry on from: its digits when short and exact, else Ans. */
    fun answerText(n: Num): String {
        val s = n.v.stripTrailingZeros()
        return if (n.exact && s.precision() <= Display.PLAIN_DIGITS && DecimalMath.exponent(s) in -9 until Display.PLAIN_DIGITS)
            s.toPlainString() else "Ans"
    }

    /** Remove the last key's text: a function name, Ans, mod and the two-character signs go whole. */
    fun backspace() {
        if (expression.isEmpty()) return
        val whole = WHOLE.firstOrNull { expression.endsWith(it) }
        expression = expression.dropLast(whole?.length ?: 1)
        edited()
    }

    fun clear() { expression = ""; edited() }

    /** Equals: the expression to evaluate, or null when there is nothing new (empty, or already evaluated). */
    fun toEvaluate(): String? = expression.takeIf { it.isNotBlank() && it != evaluated }

    fun accept(expr: String, n: Num) {
        if (expr != expression) return          // edited while it was being worked out: the old answer is not this one's
        evaluated = expr; result = n; ans = n; error = null
    }

    fun reject(expr: String, message: String) {
        if (expr != expression) return
        evaluated = expr; result = null; error = message
    }

    /** The value M+ and M- use: the shown answer, else the last one. */
    private fun current(): Num? = result ?: ans

    fun memoryAdd(sign: Int): Boolean {
        val c = current() ?: return false
        memory = if (sign >= 0) DecimalMath.add(memory, c) else DecimalMath.sub(memory, c)
        return true
    }

    fun memoryClear() { memory = Num.ZERO }

    fun context(budget: Budget) = EvalContext(angle, ans, memory, budget)

    /** One line per field, for the app to keep across process death. */
    fun save(): String = listOf(
        expression, ans?.let { "${it.v}|${it.exact}" } ?: "", "${memory.v}|${memory.exact}", angle.name,
    ).joinToString("\n")

    fun restore(s: String) {
        val p = s.split("\n")
        if (p.size < 4) return
        expression = p[0].take(MAX_CHARS)
        ans = num(p[1])
        memory = num(p[2]) ?: Num.ZERO
        angle = runCatching { Angle.valueOf(p[3]) }.getOrDefault(Angle.DEG)
        edited()
    }

    private fun num(s: String): Num? = runCatching {
        val (v, e) = s.split("|"); Num(BigDecimal(v), e.toBooleanStrict())
    }.getOrNull()

    companion object {
        const val MAX_CHARS = 2000
        private const val CARRY_ON = "+-−×÷^*/"
        private val CARRY_KEYS = setOf("%", "²", "⁻¹", "!", "mod", "ʸ√")
        private val WHOLE = listOf("asin(", "acos(", "atan(", "log2(", "sin(", "cos(", "tan(", "log(", "ln(", "abs(", "Ans", "mod", "⁻¹", "ʸ√")
    }
}
