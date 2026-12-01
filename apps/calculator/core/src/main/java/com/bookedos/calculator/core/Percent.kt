// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

/**
 * The percent rule (plan section 8, R3). `%` is postfix and binds tighter than every binary operator. When the whole
 * right operand of a + or - is a percent node (grouping parentheses ignored: the parser leaves none),
 * a + p% = a x (1 + p/100) and a - p% = a x (1 - p/100); everywhere else p% = p/100.
 *
 * 200+10% = 220, 200-10% = 180, 200x10% = 20, 200/10% = 2000, 200+10%+10% = 242, 200+(10%) = 220,
 * 200+10%x2 = 200.2, (200+10)% = 2.1, 10% = 0.1, 50%% = 0.005.
 *
 * Each tape record stores [RULE_VERSION] with its expression, so a stored record always means the same thing; a later
 * change to this rule gets a new version and the old one stays here for the records that carry it.
 */
object Percent {
    const val RULE_VERSION = 1

    /** The p of a right operand that is a percent node, or null when the plain rule applies. */
    fun asPercentOperand(right: Node): Node? = (right as? Node.Postfix)?.takeIf { it.op == '%' }?.arg

    fun plain(p: Num): Num = DecimalMath.percentOf(p)

    fun addOrSubtract(a: Num, p: Num, plus: Boolean): Num = DecimalMath.applyPercent(a, p, plus)
}

/** What an expression may refer to besides itself. */
class EvalContext(
    val angle: Angle = Angle.DEG,
    val ans: Num? = null,
    val memory: Num = Num.ZERO,
    val budget: Budget = Budget.NONE,
)

/** Works out a parsed expression under the precision contract and the percent rule. */
object Evaluator {
    const val NO_ANSWER = "No answer yet"

    fun evaluate(src: String, ctx: EvalContext = EvalContext()): Num = eval(ExpressionParser.parse(src), ctx)

    fun eval(n: Node, ctx: EvalContext): Num {
        ctx.budget.check()
        return when (n) {
            is Node.Number -> DecimalMath.normalize(ExpressionParser.literal(n.text), true)
            is Node.Const -> when (n.name) {
                "π" -> ScientificMath.PI
                "e" -> ScientificMath.E
                "Ans" -> ctx.ans ?: throw CalcError(NO_ANSWER)
                "M" -> ctx.memory
                else -> throw CalcError("Unknown: ${n.name}")
            }
            is Node.Unary -> when (n.op) {
                '-' -> DecimalMath.neg(eval(n.arg, ctx))
                '√' -> DecimalMath.root(eval(n.arg, ctx), 2, ctx.budget)
                else -> throw IllegalStateException()
            }
            is Node.Postfix -> {
                val a = eval(n.arg, ctx)
                when (n.op) {
                    '%' -> Percent.plain(a)
                    '!' -> DecimalMath.factorial(a, ctx.budget)
                    '²' -> DecimalMath.mul(a, a)
                    '¹' -> DecimalMath.div(Num.ONE, a)
                    else -> throw IllegalStateException()
                }
            }
            is Node.Binary -> binary(n, ctx)
            is Node.Call -> {
                val a = eval(n.arg, ctx)
                when (n.fn) {
                    "sin" -> ScientificMath.sin(a, ctx.angle)
                    "cos" -> ScientificMath.cos(a, ctx.angle)
                    "tan" -> ScientificMath.tan(a, ctx.angle)
                    "asin" -> ScientificMath.asin(a, ctx.angle)
                    "acos" -> ScientificMath.acos(a, ctx.angle)
                    "atan" -> ScientificMath.atan(a, ctx.angle)
                    "ln" -> ScientificMath.ln(a)
                    "log" -> ScientificMath.log(a)
                    "log2" -> ScientificMath.log2(a)
                    "abs" -> DecimalMath.abs(a)
                    else -> throw CalcError("Unknown: ${n.fn}")
                }
            }
        }
    }

    private fun binary(n: Node.Binary, ctx: EvalContext): Num {
        if (n.op == '+' || n.op == '-') {
            Percent.asPercentOperand(n.right)?.let { p ->
                return Percent.addOrSubtract(eval(n.left, ctx), eval(p, ctx), n.op == '+')
            }
        }
        val a = eval(n.left, ctx)
        val b = eval(n.right, ctx)
        return when (n.op) {
            '+' -> DecimalMath.add(a, b)
            '-' -> DecimalMath.sub(a, b)
            '×' -> DecimalMath.mul(a, b)
            '÷' -> DecimalMath.div(a, b)
            'm' -> DecimalMath.mod(a, b)
            '^' -> ScientificMath.pow(a, b, ctx.budget)
            'r' -> ScientificMath.yroot(a, b, ctx.budget)
            else -> throw IllegalStateException()
        }
    }
}
