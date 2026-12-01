// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal

/** A parsed expression. Grouping parentheses leave no node of their own (R3: they are ignored by the percent rule). */
sealed class Node {
    data class Number(val text: String) : Node()
    data class Const(val name: String) : Node()              // "π", "e", "Ans", "M"
    data class Unary(val op: Char, val arg: Node) : Node()   // '-' negate, '√' square root
    data class Postfix(val op: Char, val arg: Node) : Node() // '%' percent, '!' factorial, '²' square, '¹' reciprocal
    data class Binary(val op: Char, val left: Node, val right: Node) : Node() // + - × ÷ ^ m(od) r(oot: left is the index)
    data class Call(val fn: String, val arg: Node) : Node()
}

/**
 * The calculator's grammar, bounded: at most [MAX_TOKENS] tokens and [MAX_DEPTH] levels of parentheses and functions.
 *
 * Precedence, loosest first: + and -; x, ÷, mod and implied multiplication (2π, 2(3), 2√2); prefix - and √;
 * ^ and ʸ√ (right to left, so 2^3^2 = 512 and -2^2 = -4); postfix %, !, ² and ⁻¹, which bind tighter than every binary
 * operator (R3). Functions take their argument in parentheses: sin(30).
 *
 * The text is the app's own canonical form (what the keys insert): '.' for the decimal point whatever the locale,
 * × ÷ − or the ASCII * / -, E for EE (1.5E3), π, e, Ans and M.
 */
object ExpressionParser {
    const val MAX_TOKENS = 512
    const val MAX_DEPTH = 32
    const val MAX_NUMBER_CHARS = 1000

    const val MISSING_CLOSE = "Missing )"
    const val EXTRA_CLOSE = "Extra )"
    const val MISSING_NUMBER = "Missing number"
    const val MISSING_OPERATOR = "Missing operator"
    const val EMPTY = "Nothing to work out"
    const val TOO_LONG = "Too long: 512 parts at most"
    const val TOO_DEEP = "Too many levels: 32 at most"
    const val NUMBER_TOO_LONG = "Number too long"
    const val BAD_EXPONENT = "EE needs a whole number after it"

    val FUNCTIONS = listOf("asin", "acos", "atan", "sin", "cos", "tan", "log2", "log", "ln", "abs")

    private sealed class Tok {
        data class Num(val text: String) : Tok()
        data class Op(val c: Char) : Tok()
        data class Fn(val name: String) : Tok()
        data class Const(val name: String) : Tok()
        object Open : Tok()
        object Close : Tok()
    }

    private fun tokenize(src: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        fun add(t: Tok) { out += t; if (out.size > MAX_TOKENS) throw CalcError(TOO_LONG) }
        while (i < src.length) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c.isDigit() || c == '.' -> {
                    val start = i
                    var dots = 0
                    while (i < src.length && (src[i].isDigit() || src[i] == '.')) { if (src[i] == '.') dots++; i++ }
                    if (dots > 1 || (i - start == 1 && src[start] == '.')) throw CalcError(MISSING_NUMBER)
                    if (i < src.length && src[i] == 'E') {
                        i++
                        if (i < src.length && (src[i] == '-' || src[i] == '−' || src[i] == '+')) i++
                        val ds = i
                        while (i < src.length && src[i].isDigit()) i++
                        if (i == ds || i - ds > 5) throw CalcError(BAD_EXPONENT)
                    }
                    if (i - start > MAX_NUMBER_CHARS) throw CalcError(NUMBER_TOO_LONG)
                    add(Tok.Num(src.substring(start, i).replace('−', '-')))
                }
                c == '(' -> { add(Tok.Open); i++ }
                c == ')' -> { add(Tok.Close); i++ }
                c == '+' -> { add(Tok.Op('+')); i++ }
                c == '-' || c == '−' -> { add(Tok.Op('-')); i++ }
                c == '*' || c == '×' -> { add(Tok.Op('×')); i++ }
                c == '/' || c == '÷' -> { add(Tok.Op('÷')); i++ }
                c == '^' -> { add(Tok.Op('^')); i++ }
                c == '%' -> { add(Tok.Op('%')); i++ }
                c == '!' -> { add(Tok.Op('!')); i++ }
                c == '²' -> { add(Tok.Op('²')); i++ }
                src.startsWith("⁻¹", i) -> { add(Tok.Op('¹')); i += 2 }
                src.startsWith("ʸ√", i) -> { add(Tok.Op('r')); i += 2 }
                c == '√' -> { add(Tok.Op('√')); i++ }
                c == 'π' -> { add(Tok.Const("π")); i++ }
                src.startsWith("mod", i) -> { add(Tok.Op('m')); i += 3 }
                src.startsWith("Ans", i) -> { add(Tok.Const("Ans")); i += 3 }
                c == 'M' -> { add(Tok.Const("M")); i++ }
                else -> {
                    val fn = FUNCTIONS.firstOrNull { src.startsWith(it, i) }
                    when {
                        fn != null -> { add(Tok.Fn(fn)); i += fn.length }
                        c == 'e' -> { add(Tok.Const("e")); i++ }
                        else -> {
                            var j = i
                            while (j < src.length && src[j].isLetter()) j++
                            throw CalcError("Unknown: " + src.substring(i, maxOf(j, i + 1)))
                        }
                    }
                }
            }
        }
        return out
    }

    fun parse(src: String): Node {
        val toks = tokenize(src)
        if (toks.isEmpty()) throw CalcError(EMPTY)
        val p = P(toks)
        val n = p.expr(0)
        if (p.i < toks.size) {
            throw CalcError(if (toks[p.i] == Tok.Close) EXTRA_CLOSE else MISSING_OPERATOR)
        }
        return n
    }

    private class P(val t: List<Tok>) {
        var i = 0
        fun peek(): Tok? = t.getOrNull(i)

        fun expr(depth: Int): Node {
            var left = term(depth)
            while (true) {
                val op = (peek() as? Tok.Op)?.c ?: break
                if (op != '+' && op != '-') break
                i++
                left = Node.Binary(op, left, term(depth))
            }
            return left
        }

        /** Can [tok] start an operand that an implied multiplication may join (not a bare number: "2 3" is an error)? */
        private fun startsImplied(tok: Tok?): Boolean = when (tok) {
            is Tok.Const, is Tok.Fn, Tok.Open -> true
            is Tok.Op -> tok.c == '√'
            else -> false
        }

        fun term(depth: Int): Node {
            var left = unary(depth)
            while (true) {
                val tok = peek()
                val op = (tok as? Tok.Op)?.c
                left = when {
                    op == '×' || op == '÷' || op == 'm' -> { i++; Node.Binary(op, left, unary(depth)) }
                    startsImplied(tok) -> Node.Binary('×', left, unary(depth))
                    tok is Tok.Num -> throw CalcError(MISSING_OPERATOR)
                    else -> return left
                }
            }
        }

        fun unary(depth: Int): Node {
            val op = (peek() as? Tok.Op)?.c
            return when (op) {
                '-' -> { i++; Node.Unary('-', unary(depth)) }
                '+' -> { i++; unary(depth) }
                '√' -> { i++; Node.Unary('√', unary(depth)) }
                else -> power(depth)
            }
        }

        fun power(depth: Int): Node {
            val base = postfix(depth)
            val op = (peek() as? Tok.Op)?.c
            if (op == '^' || op == 'r') { i++; return Node.Binary(op, base, unary(depth)) }
            return base
        }

        fun postfix(depth: Int): Node {
            var n = primary(depth)
            while (true) {
                val op = (peek() as? Tok.Op)?.c ?: return n
                if (op != '%' && op != '!' && op != '²' && op != '¹') return n
                i++
                n = Node.Postfix(op, n)
            }
        }

        fun primary(depth: Int): Node {
            val tok = peek() ?: throw CalcError(MISSING_NUMBER)
            i++
            return when (tok) {
                is Tok.Num -> Node.Number(tok.text)
                is Tok.Const -> Node.Const(tok.name)
                Tok.Open -> group(depth)
                is Tok.Fn -> {
                    if (peek() != Tok.Open) throw CalcError("${tok.name} needs (")
                    i++
                    Node.Call(tok.name, group(depth))
                }
                Tok.Close -> throw CalcError(MISSING_NUMBER)
                is Tok.Op -> throw CalcError(MISSING_NUMBER)
            }
        }

        private fun group(depth: Int): Node {
            if (depth + 1 > MAX_DEPTH) throw CalcError(TOO_DEEP)
            if (peek() == Tok.Close) throw CalcError(MISSING_NUMBER)
            val inner = expr(depth + 1)
            if (peek() != Tok.Close) throw CalcError(MISSING_CLOSE)
            i++
            return inner
        }
    }

    /** Is [n] a number literal the user typed (for the tape)? */
    fun isLiteral(n: Node) = n is Node.Number

    internal fun literal(text: String): BigDecimal = BigDecimal(text)
}
