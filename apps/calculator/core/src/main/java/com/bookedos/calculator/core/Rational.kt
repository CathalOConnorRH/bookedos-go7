// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal
import java.math.BigInteger

/** An exact fraction, so unit factors built from their definitions (1 ft = 12 in, 1 gal = 231 in³) stay exact. */
class Rational private constructor(val num: BigInteger, val den: BigInteger) {
    companion object {
        fun of(n: BigInteger, d: BigInteger): Rational {
            require(d.signum() != 0)
            val g = n.gcd(d).let { if (it.signum() == 0) BigInteger.ONE else it }
            val s = if (d.signum() < 0) -1 else 1
            return Rational(n.divide(g).multiply(BigInteger.valueOf(s.toLong())), d.divide(g).abs())
        }
        fun of(v: BigDecimal): Rational {
            val s = v.stripTrailingZeros()
            return if (s.scale() <= 0) of(s.toBigIntegerExact(), BigInteger.ONE)
            else of(s.unscaledValue(), BigInteger.TEN.pow(s.scale()))
        }
        fun of(s: String): Rational = of(BigDecimal(s))
        fun of(n: Long, d: Long = 1): Rational = of(BigInteger.valueOf(n), BigInteger.valueOf(d))
        val ZERO = of(0)
        val ONE = of(1)
    }

    operator fun plus(o: Rational) = of(num * o.den + o.num * den, den * o.den)
    operator fun minus(o: Rational) = of(num * o.den - o.num * den, den * o.den)
    operator fun times(o: Rational) = of(num * o.num, den * o.den)
    operator fun div(o: Rational): Rational { require(o.num.signum() != 0); return of(num * o.den, den * o.num) }
    fun signum() = num.signum()

    /** As a decimal: exact when it terminates within the exact limit, else 34 digits HALF_EVEN and approximate. */
    fun toNum(exact: Boolean = true): Num {
        val q = DecimalMath.exactQuotient(BigDecimal(num), BigDecimal(den))
        return if (q != null) DecimalMath.normalize(q, exact)
        else DecimalMath.normalize(BigDecimal(num).divide(BigDecimal(den), DecimalMath.MC34), false)
    }

    override fun equals(other: Any?) = other is Rational && num == other.num && den == other.den
    override fun hashCode() = num.hashCode() * 31 + den.hashCode()
    override fun toString() = "$num/$den"
}
