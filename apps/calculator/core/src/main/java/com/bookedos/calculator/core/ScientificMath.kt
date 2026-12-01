// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

enum class Angle { DEG, RAD }

/**
 * Functions (plan agreement 2): StrictMath in double precision, rounded to 12 significant digits and marked
 * approximate. Angles are reduced to turns in decimal first, so the exact angles give exact answers: sin 30 deg is 0.5,
 * cos 90 deg is 0, tan 45 deg is 1, tan 90 deg is Undefined, and sin(pi) in radians is 0.
 */
object ScientificMath {
    private const val PI_TEXT = "3.14159265358979323846264338327950288419716939937510582097494459230781640628620899"
    private const val E_TEXT = "2.71828182845904523536028747135266249775724709369995957496696762772407663035354759"
    private val MC60 = MathContext(60, RoundingMode.HALF_EVEN)
    private val PI_FULL = BigDecimal(PI_TEXT)
    private val TWO_PI = PI_FULL.multiply(BigDecimal(2))
    private val DEG_TURN = BigDecimal(360)
    /** How close (in turns) an angle must be to a multiple of 30 degrees to count as one: far below any typed angle,
     *  far above the error of a 34-digit pi. */
    private val SNAP = BigDecimal("1E-30")
    private val HALF = BigDecimal("0.5")

    val PI: Num = Num(PI_FULL.round(DecimalMath.MC34), false)
    val E: Num = Num(BigDecimal(E_TEXT).round(DecimalMath.MC34), false)

    private fun approx(d: Double): Num {
        if (d.isNaN() || d.isInfinite()) throw CalcError(Errors.UNDEFINED)
        if (d == 0.0) return Num(BigDecimal.ZERO, false)
        return DecimalMath.normalize(BigDecimal(d).round(DecimalMath.MC12), false)
    }

    /** The angle as a fraction of a turn, in [0, 1). */
    private fun turns(x: Num, mode: Angle): BigDecimal {
        val t = when (mode) {
            Angle.DEG -> x.v.remainder(DEG_TURN).divide(DEG_TURN, MC60)
            Angle.RAD -> {
                if (x.v.abs() >= BigDecimal("1E20")) throw CalcError(Errors.ANGLE_TOO_LARGE)
                x.v.divide(TWO_PI, MC60).let { it.subtract(BigDecimal(it.toBigInteger())) }
            }
        }
        return if (t.signum() < 0) t.add(BigDecimal.ONE) else t
    }

    /** k when [t] turns is k twelfths of a turn (a multiple of 30 degrees), else null. */
    private fun twelfths(t: BigDecimal): Int? {
        val m = t.multiply(BigDecimal(12))
        val k = m.setScale(0, RoundingMode.HALF_EVEN)
        return if (m.subtract(k).abs() < SNAP) k.toInt().mod(12) else null
    }

    private fun eighths(t: BigDecimal): Int? {
        val m = t.multiply(BigDecimal(8))
        val k = m.setScale(0, RoundingMode.HALF_EVEN)
        return if (m.subtract(k).abs() < SNAP) k.toInt().mod(8) else null
    }

    private val SIN_TABLE: Map<Int, BigDecimal> = mapOf(
        0 to BigDecimal.ZERO, 1 to HALF, 3 to BigDecimal.ONE, 5 to HALF,
        6 to BigDecimal.ZERO, 7 to HALF.negate(), 9 to BigDecimal.ONE.negate(), 11 to HALF.negate(),
    )

    private fun sinTurns(t: BigDecimal, exactIn: Boolean): Num {
        twelfths(t)?.let { k -> SIN_TABLE[k]?.let { return Num(it, exactIn) } }
        return approx(StrictMath.sin(t.toDouble() * 2 * StrictMath.PI))
    }

    fun sin(x: Num, mode: Angle): Num = sinTurns(turns(x, mode), x.exact && mode == Angle.DEG || isExactZero(x))

    fun cos(x: Num, mode: Angle): Num {
        val t = turns(x, mode).add(BigDecimal("0.25")).let { if (it >= BigDecimal.ONE) it.subtract(BigDecimal.ONE) else it }
        return sinTurns(t, x.exact && mode == Angle.DEG || isExactZero(x))
    }

    fun tan(x: Num, mode: Angle): Num {
        val t = turns(x, mode)
        val exactIn = x.exact && mode == Angle.DEG || isExactZero(x)
        when (twelfths(t)) {
            0, 6 -> return Num(BigDecimal.ZERO, exactIn)
            3, 9 -> throw CalcError(Errors.UNDEFINED)
        }
        when (eighths(t)) {
            1, 5 -> return Num(BigDecimal.ONE, exactIn)
            3, 7 -> return Num(BigDecimal.ONE.negate(), exactIn)
        }
        val a = t.toDouble() * 2 * StrictMath.PI
        return approx(StrictMath.sin(a) / StrictMath.cos(a))
    }

    private fun isExactZero(x: Num) = x.exact && x.v.signum() == 0

    /** An angle in [mode] from degrees: exact in degrees, through pi (approximate) in radians. */
    private fun fromDegrees(deg: BigDecimal, mode: Angle): Num = when (mode) {
        Angle.DEG -> Num(deg, true)
        Angle.RAD -> if (deg.signum() == 0) Num(BigDecimal.ZERO, true)
            else DecimalMath.normalize(deg.multiply(PI_FULL).divide(BigDecimal(180), MC60), false)
    }

    private fun fromRadians(r: Double, mode: Angle): Num = when (mode) {
        Angle.RAD -> approx(r)
        Angle.DEG -> approx(StrictMath.toDegrees(r))
    }

    private fun checkUnit(x: Num) { if (x.v.abs() > BigDecimal.ONE) throw CalcError(Errors.TRIG_DOMAIN) }

    fun asin(x: Num, mode: Angle): Num {
        checkUnit(x)
        val known = mapOf("0" to 0, "0.5" to 30, "1" to 90, "-0.5" to -30, "-1" to -90)[x.v.stripTrailingZeros().toPlainString()]
        if (known != null && x.exact) return fromDegrees(BigDecimal(known), mode)
        return fromRadians(StrictMath.asin(x.v.toDouble()), mode)
    }

    fun acos(x: Num, mode: Angle): Num {
        checkUnit(x)
        val known = mapOf("1" to 0, "0.5" to 60, "0" to 90, "-0.5" to 120, "-1" to 180)[x.v.stripTrailingZeros().toPlainString()]
        if (known != null && x.exact) return fromDegrees(BigDecimal(known), mode)
        return fromRadians(StrictMath.acos(x.v.toDouble()), mode)
    }

    fun atan(x: Num, mode: Angle): Num {
        val known = mapOf("0" to 0, "1" to 45, "-1" to -45)[x.v.stripTrailingZeros().toPlainString()]
        if (known != null && x.exact) return fromDegrees(BigDecimal(known), mode)
        val d = if (x.v.abs() > BigDecimal("1E300")) StrictMath.PI / 2 * x.v.signum() else StrictMath.atan(x.v.toDouble())
        return fromRadians(d, mode)
    }

    private fun checkLog(x: Num) { if (x.v.signum() <= 0) throw CalcError(Errors.LOG_DOMAIN) }

    /** log10: exact for a power of ten. */
    fun log(x: Num): Num {
        checkLog(x)
        val s = x.v.stripTrailingZeros()
        if (s.unscaledValue() == BigInteger.ONE) return Num(BigDecimal(DecimalMath.exponent(s)), x.exact)
        return approx(DecimalMath.log10Abs(x.v))
    }

    fun ln(x: Num): Num {
        checkLog(x)
        if (x.v.compareTo(BigDecimal.ONE) == 0) return Num(BigDecimal.ZERO, x.exact)
        return approx(DecimalMath.log10Abs(x.v) * StrictMath.log(10.0))
    }

    /** log2: exact for a power of two (2^k, k negative too). */
    fun log2(x: Num): Num {
        checkLog(x)
        powerOfTwo(x.v)?.let { return Num(BigDecimal(it), x.exact) }
        return approx(DecimalMath.log10Abs(x.v) / StrictMath.log10(2.0))
    }

    private fun powerOfTwo(v: BigDecimal): Int? {
        val s = v.stripTrailingZeros()
        if (s.scale() <= 0) {
            val i = s.toBigInteger()
            return if (i.bitCount() == 1) i.bitLength() - 1 else null
        }
        val inv = DecimalMath.exactQuotient(BigDecimal.ONE, s) ?: return null
        val si = inv.stripTrailingZeros()
        if (si.scale() > 0) return null
        val i = si.toBigInteger()
        return if (i.bitCount() == 1) -(i.bitLength() - 1) else null
    }

    /**
     * x^y. A whole y goes through [DecimalMath.powInt] (exact where it can be); any other y through logarithms at 12
     * digits. A negative x needs a whole y.
     */
    fun pow(x: Num, y: Num, budget: Budget = Budget.NONE): Num {
        if (DecimalMath.isInteger(y.v) && y.exact) return DecimalMath.powInt(x, y.v.toBigIntegerExact(), budget)
        if (DecimalMath.isInteger(y.v) && y.v.abs() < BigDecimal("1E9")) {
            val r = DecimalMath.powInt(x, y.v.toBigIntegerExact(), budget)
            return r.copy(exact = false)
        }
        if (x.v.signum() == 0) {
            if (y.v.signum() > 0) return Num(BigDecimal.ZERO, x.exact && y.exact)
            throw CalcError(Errors.DIVIDE_BY_ZERO)
        }
        if (x.v.signum() < 0) throw CalcError(Errors.NOT_REAL)
        return DecimalMath.byLog(x.v, y.v.toDouble())
    }

    /** The y-th root of x (y √ x): whole y through [DecimalMath.root], any other y as x^(1/y). */
    fun yroot(y: Num, x: Num, budget: Budget = Budget.NONE): Num {
        if (y.v.signum() == 0) throw CalcError(Errors.ROOT_ZERO)
        if (DecimalMath.isInteger(y.v) && y.v.abs() <= BigDecimal(1_000_000)) {
            val r = DecimalMath.root(x, y.v.toInt(), budget)
            return if (y.exact) r else r.copy(exact = false)
        }
        if (x.v.signum() < 0) throw CalcError(Errors.NOT_REAL)
        if (x.v.signum() == 0) return Num(BigDecimal.ZERO, x.exact)
        return DecimalMath.byLog(x.v, 1.0 / y.v.toDouble())
    }
}
