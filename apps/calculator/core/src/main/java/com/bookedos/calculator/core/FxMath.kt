// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * One validated set of euro reference rates: 1 EUR = rates[code] units of each currency, all from one day. The euro
 * itself is implied (1).
 */
data class RateSnapshot(val date: LocalDate, val rates: Map<String, BigDecimal>, val fetchedAtMillis: Long, val source: String = "ECB") {
    fun has(code: String) = code == "EUR" || rates.containsKey(code)
    fun rate(code: String): BigDecimal = if (code == "EUR") BigDecimal.ONE else rates[code] ?: throw CalcError("No rate for $code")
    /** EUR and every currency in the snapshot, sorted. */
    val codes: List<String> get() = (rates.keys + "EUR").sorted()
}

/** A rate the user typed: 1 [from] = [rate] [to], set on [setOn]. Never replaced by an update. */
data class ManualRate(val from: String, val to: String, val rate: BigDecimal, val setOn: LocalDate)

/** ISO 4217 minor units (decimals) of the currencies that are not 2. */
object MinorUnits {
    private val zero = setOf("BIF", "CLP", "DJF", "GNF", "ISK", "JPY", "KMF", "KRW", "PYG", "RWF", "UGX", "UYI", "VND", "VUV", "XAF", "XOF", "XPF")
    private val three = setOf("BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND")
    private val four = setOf("CLF", "UYW")
    fun of(code: String): Int = when (code) { in zero -> 0; in three -> 3; in four -> 4; else -> 2 }
}

/**
 * Currency maths (plan section 3): amount x target / source from one snapshot, at 34 digits HALF_EVEN, rounded once to
 * the target currency's minor unit. A fee % is taken from the result: gross and net are both shown, each rounded once
 * from the unrounded value.
 */
object FxMath {
    const val FEE_RANGE = "Fee must be 0 to 100%"
    const val OLDER_AFTER_DAYS = 7L

    data class Result(
        val from: String, val to: String, val amount: BigDecimal,
        /** target units per 1 source unit, 34 digits */
        val rate: BigDecimal,
        /** amount x rate before rounding, 34 digits */
        val unrounded: BigDecimal,
        val gross: BigDecimal,
        val feePercent: BigDecimal,
        val net: BigDecimal,
        val decimals: Int,
        val manual: Boolean,
    ) {
        val fee: BigDecimal get() = gross.subtract(net)
    }

    private fun checkFee(fee: BigDecimal) { if (fee.signum() < 0 || fee > BigDecimal(100)) throw CalcError(FEE_RANGE) }

    private fun round(v: BigDecimal, code: String) = v.setScale(MinorUnits.of(code), RoundingMode.HALF_EVEN)

    private fun finish(from: String, to: String, amount: BigDecimal, rate: BigDecimal, unrounded: BigDecimal, fee: BigDecimal, manual: Boolean): Result {
        val net = unrounded.multiply(BigDecimal.ONE.subtract(fee.movePointLeft(2)), DecimalMath.MC34)
        return Result(from, to, amount, rate, unrounded, round(unrounded, to), fee, round(net, to), MinorUnits.of(to), manual)
    }

    /** [amount] of [from] in [to] through the euro rates of [s]. */
    fun convert(amount: BigDecimal, from: String, to: String, s: RateSnapshot, feePercent: BigDecimal = BigDecimal.ZERO): Result {
        checkFee(feePercent)
        val src = s.rate(from); val dst = s.rate(to)
        // one division: amount x target / source
        val unrounded = amount.multiply(dst).divide(src, DecimalMath.MC34)
        val rate = dst.divide(src, DecimalMath.MC34)
        return finish(from, to, amount, rate, unrounded, feePercent, false)
    }

    /** [amount] of [from] in [to] through a manual rate, used in either direction. */
    fun convertManual(amount: BigDecimal, from: String, to: String, m: ManualRate, feePercent: BigDecimal = BigDecimal.ZERO): Result {
        checkFee(feePercent)
        val rate = when {
            m.from == from && m.to == to -> m.rate
            m.from == to && m.to == from -> BigDecimal.ONE.divide(m.rate, DecimalMath.MC34)
            else -> throw IllegalArgumentException("manual rate is for ${m.from}/${m.to}")
        }
        val unrounded = amount.multiply(rate, DecimalMath.MC34)
        return finish(from, to, amount, rate, unrounded, feePercent, true)
    }

    /** "Older rate" (in bold) once the rates' own date is more than 7 days before today. */
    fun isOlder(rateDate: LocalDate, today: LocalDate): Boolean = ChronoUnit.DAYS.between(rateDate, today) > OLDER_AFTER_DAYS

    /**
     * "Update when opened" (R7): one request when Currency opens, with the setting on, Wi-Fi up, and no saved rates or
     * the last success more than 24 h ago (or in the future: the clock moved back).
     */
    fun shouldUpdateOnOpen(autoUpdate: Boolean, onWifi: Boolean, lastSuccessMillis: Long?, nowMillis: Long): Boolean {
        if (!autoUpdate || !onWifi) return false
        if (lastSuccessMillis == null) return true
        val age = nowMillis - lastSuccessMillis
        return age < 0 || age > 24L * 60 * 60 * 1000
    }
}
