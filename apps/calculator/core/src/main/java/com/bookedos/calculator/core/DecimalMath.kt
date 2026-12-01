// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A result and whether it is exact. Approximate values carry at most 34 significant digits (functions: 12). The
 * display string is never the stored value: [v] is kept whole and shown through [Display].
 */
data class Num(val v: BigDecimal, val exact: Boolean) {
    /** The full value as text for storage and for carrying into an expression: plain digits unless the exponent is
     *  past 100 either way (then 1.22E+1134), never rounded. */
    val text: String get() = v.stripTrailingZeros().let { if (it.signum() == 0) "0" else if (kotlin.math.abs(it.precision() - it.scale() - 1) <= 100) it.toPlainString() else it.toString() }

    companion object {
        val ZERO = Num(BigDecimal.ZERO, true)
        val ONE = Num(BigDecimal.ONE, true)
        fun of(s: String) = Num(BigDecimal(s), true)
    }
}

/** An error shown in words on the result line; the input is kept. */
class CalcError(message: String) : Exception(message)

/** Errors in words (plan section 3: short, no em dashes). */
object Errors {
    const val DIVIDE_BY_ZERO = "Can't divide by 0"
    const val TOO_LARGE = "Too large"
    const val TOO_SMALL = "Too small"
    const val NOT_REAL = "Not a real number"
    const val UNDEFINED = "Undefined"
    const val TRIG_DOMAIN = "Needs a number from -1 to 1"
    const val LOG_DOMAIN = "Needs a number above 0"
    const val FACTORIAL = "Factorial needs a whole number, 0 to 500"
    const val ROOT_ZERO = "Root index can't be 0"
    const val ANGLE_TOO_LARGE = "Angle too large for radians"
    const val TIMEOUT = "Took too long"
    const val CANCELLED = "Cancelled"
}

/**
 * A time budget for one evaluation, with Cancel. Long loops (factorials, powers, roots) call [check]; evaluation runs
 * off the UI thread and the app's Cancel sets [cancel].
 */
class Budget(private val deadlineNanos: Long = Long.MAX_VALUE) {
    private val cancelled = AtomicBoolean(false)
    fun cancel() = cancelled.set(true)
    fun check() {
        if (cancelled.get()) throw CalcError(Errors.CANCELLED)
        if (System.nanoTime() > deadlineNanos) throw CalcError(Errors.TIMEOUT)
    }
    companion object {
        fun forMillis(ms: Long) = Budget(System.nanoTime() + ms * 1_000_000)
        val NONE = Budget()
    }
}

/**
 * The precision contract (plan agreement 2): + - x and whole powers are exact decimal arithmetic up to 1,000
 * significant digits; division and roots are exact when the answer terminates, otherwise 34 digits HALF_EVEN marked
 * approximate; a result past 1,000 digits is rounded to 34 and marked approximate. Magnitudes beyond 1E+9999 are
 * "Too large", below 1E-9999 "Too small".
 */
object DecimalMath {
    const val MAX_EXACT_DIGITS = 1000
    const val MAX_EXPONENT = 9999
    val MC34: MathContext = MathContext(34, RoundingMode.HALF_EVEN)
    private val MC_WORK = MathContext(45, RoundingMode.HALF_EVEN)
    private val HUNDRED = BigDecimal(100)

    /** The decimal exponent of a non-zero [v]: 123 -> 2, 0.05 -> -2. */
    fun exponent(v: BigDecimal): Int = v.precision() - v.scale() - 1

    /** Apply the contract to a raw result: strip, cap exact digits, round approximations, check the range. */
    fun normalize(v: BigDecimal, exact: Boolean): Num {
        if (v.signum() == 0) return Num(BigDecimal.ZERO, exact)
        var x = v.stripTrailingZeros()
        var ex = exact
        if (!ex || x.precision() > MAX_EXACT_DIGITS) {
            if (x.precision() > 34) { x = x.round(MC34).stripTrailingZeros(); ex = false }
        }
        val e = exponent(x)
        if (e > MAX_EXPONENT) throw CalcError(Errors.TOO_LARGE)
        if (e < -MAX_EXPONENT) throw CalcError(Errors.TOO_SMALL)
        return Num(x, ex)
    }

    fun add(a: Num, b: Num): Num = normalize(a.v.add(b.v), a.exact && b.exact)
    fun sub(a: Num, b: Num): Num = normalize(a.v.subtract(b.v), a.exact && b.exact)
    fun mul(a: Num, b: Num): Num = normalize(a.v.multiply(b.v), a.exact && b.exact)
    fun neg(a: Num): Num = Num(a.v.negate(), a.exact)
    fun abs(a: Num): Num = Num(a.v.abs(), a.exact)

    fun div(a: Num, b: Num): Num {
        if (b.v.signum() == 0) throw CalcError(Errors.DIVIDE_BY_ZERO)
        if (a.v.signum() == 0) return Num(BigDecimal.ZERO, a.exact && b.exact)
        if (a.exact && b.exact) {
            exactQuotient(a.v, b.v)?.let { return normalize(it, true) }
        }
        return normalize(a.v.divide(b.v, MC34), false)
    }

    /**
     * a / b when it terminates within the exact limit, else null. A quotient terminates only when b's reduced
     * denominator has no prime factors but 2 and 5, which is checked before dividing, so nothing long is attempted.
     */
    fun exactQuotient(a: BigDecimal, b: BigDecimal): BigDecimal? {
        val sa = a.stripTrailingZeros(); val sb = b.stripTrailingZeros()
        val ua = sa.unscaledValue(); val ub = sb.unscaledValue()
        val g = ua.gcd(ub)
        var d = ub.divide(g).abs()
        var twos = 0; var fives = 0
        while (!d.testBit(0)) { d = d.shiftRight(1); twos++ }
        val five = BigInteger.valueOf(5)
        while (d.mod(five).signum() == 0) { d = d.divide(five); fives++ }
        if (d != BigInteger.ONE) return null
        if (maxOf(twos, fives) > 4 * MAX_EXACT_DIGITS) return null
        return try {
            sa.divide(sb)
        } catch (_: ArithmeticException) { null }
    }

    /** a mod b, with the sign of b (floored): 7 mod 3 = 1, -7 mod 3 = 2, 7 mod -3 = -2. */
    fun mod(a: Num, b: Num): Num {
        if (b.v.signum() == 0) throw CalcError(Errors.DIVIDE_BY_ZERO)
        if (exponent(a.v.abs().max(BigDecimal.ONE)) - exponent(b.v.abs()) > 2 * MAX_EXACT_DIGITS) throw CalcError(Errors.TOO_LARGE)
        var r = a.v.remainder(b.v)
        if (r.signum() != 0 && r.signum() != b.v.signum()) r = r.add(b.v)
        return normalize(r, a.exact && b.exact)
    }

    fun percentOf(p: Num): Num = Num(p.v.movePointLeft(2).stripTrailingZeros(), p.exact)

    /** a x (1 + p/100) or a x (1 - p/100): R3's rule for a percent as the whole right operand of + or -. */
    fun applyPercent(a: Num, p: Num, plus: Boolean): Num {
        val f = if (plus) BigDecimal.ONE.add(p.v.divide(HUNDRED)) else BigDecimal.ONE.subtract(p.v.divide(HUNDRED))
        return mul(a, Num(f, p.exact))
    }

    fun isInteger(v: BigDecimal): Boolean = v.signum() == 0 || v.stripTrailingZeros().scale() <= 0

    /** log10 |v| as a double, for any magnitude (the mantissa in double range, the exponent added whole). */
    fun log10Abs(v: BigDecimal): Double {
        val s = v.abs().stripTrailingZeros()
        val e = exponent(s)
        val m = s.movePointLeft(e).toDouble()        // in [1, 10)
        return e + StrictMath.log10(m)
    }

    /** x^n for a whole n. Exact when x is and the answer fits the exact limit; 34 digits otherwise. */
    fun powInt(x: Num, n: BigInteger, budget: Budget = Budget.NONE): Num {
        if (n.signum() == 0) return Num(BigDecimal.ONE, x.exact)
        if (x.v.signum() == 0) {
            if (n.signum() < 0) throw CalcError(Errors.DIVIDE_BY_ZERO)
            return Num(BigDecimal.ZERO, x.exact)
        }
        val absX = x.v.abs()
        val negResult = x.v.signum() < 0 && n.testBit(0)
        if (absX.compareTo(BigDecimal.ONE) == 0) return Num(if (negResult) BigDecimal.ONE.negate() else BigDecimal.ONE, x.exact)
        val mag = log10Abs(absX) * n.toDouble()
        if (mag > MAX_EXPONENT + 1) throw CalcError(Errors.TOO_LARGE)
        if (mag < -MAX_EXPONENT - 1) throw CalcError(Errors.TOO_SMALL)
        if (n.abs() > BigInteger.valueOf(999_999_999)) return byLog(x.v, n.toDouble())
        val k = n.abs().toInt()
        val s = x.v.stripTrailingZeros()
        budget.check()
        val exactPow = x.exact && s.precision().toLong() * k <= 2L * MAX_EXACT_DIGITS
        val raw = if (exactPow) s.pow(k) else s.pow(k, MC_WORK)
        // a negative power divides by the raw power: 10^-10000 must be "Too small", not "Too large" on the way
        val pos = Num(raw, exactPow)
        return if (n.signum() > 0) normalize(raw, exactPow) else div(Num.ONE.copy(exact = x.exact), pos)
    }

    /**
     * x^y through logarithms in double precision, for powers no exact method can reach: 12 significant digits,
     * approximate. x must not be 0; a negative x needs a whole y.
     */
    fun byLog(x: BigDecimal, y: Double): Num {
        val t = log10Abs(x) * y
        if (t.isNaN()) throw CalcError(Errors.NOT_REAL)
        if (t > MAX_EXPONENT + 1) throw CalcError(Errors.TOO_LARGE)
        if (t < -MAX_EXPONENT - 1) throw CalcError(Errors.TOO_SMALL)
        val ip = StrictMath.floor(t)
        val m = StrictMath.pow(10.0, t - ip)
        var r = BigDecimal(m).round(MC12).scaleByPowerOfTen(ip.toInt())
        if (x.signum() < 0 && StrictMath.abs(y % 2.0) == 1.0) r = r.negate()
        return normalize(r, false)
    }

    val MC12: MathContext = MathContext(12, RoundingMode.HALF_EVEN)

    /** n! for a whole n from 0 to 500. Exact up to 1,000 significant digits (495!); past that 34 digits, approximate. */
    fun factorial(x: Num, budget: Budget = Budget.NONE): Num {
        if (!isInteger(x.v) || x.v.signum() < 0 || x.v > BigDecimal(500)) throw CalcError(Errors.FACTORIAL)
        val n = x.v.toInt()
        var r = BigInteger.ONE
        for (i in 2..n) { r = r.multiply(BigInteger.valueOf(i.toLong())); if (i % 64 == 0) budget.check() }
        return normalize(BigDecimal(r), x.exact)
    }

    /** The [n]th root of [x] for a whole n: exact when the root is, else 34 digits. */
    fun root(x: Num, n: Int, budget: Budget = Budget.NONE): Num {
        if (n == 0) throw CalcError(Errors.ROOT_ZERO)
        if (n < 0) return div(Num.ONE, root(x, -n, budget))
        if (x.v.signum() == 0) return Num(BigDecimal.ZERO, x.exact)
        if (x.v.signum() < 0) {
            if (n % 2 == 0) throw CalcError(Errors.NOT_REAL)
            return neg(root(neg(x), n, budget))
        }
        if (n == 1) return x
        val r = newtonRoot(x.v, n, budget)
        val r34 = r.round(MC34).stripTrailingZeros()
        // exact when the 34-digit root, raised back, is the input exactly
        if (x.exact && r34.precision().toLong() * n <= 4L * MAX_EXACT_DIGITS && r34.pow(n).compareTo(x.v) == 0) return normalize(r34, true)
        return normalize(r34, false)
    }

    private fun newtonRoot(a: BigDecimal, n: Int, budget: Budget): BigDecimal {
        val l = log10Abs(a) / n
        val e = StrictMath.floor(l)
        var r = BigDecimal(StrictMath.pow(10.0, l - e)).round(MC_WORK).scaleByPowerOfTen(e.toInt())
        val bn = BigDecimal(n); val bn1 = BigDecimal(n - 1)
        val tol = BigDecimal.ONE.movePointLeft(MC_WORK.precision - 2)
        for (i in 0 until 200) {
            budget.check()
            val next = bn1.multiply(r).add(a.divide(r.pow(n - 1, MC_WORK), MC_WORK)).divide(bn, MC_WORK)
            val diff = next.subtract(r).abs()
            r = next
            if (diff.signum() == 0 || diff.divide(r.abs(), MC_WORK) < tol) break
        }
        return r
    }
}
