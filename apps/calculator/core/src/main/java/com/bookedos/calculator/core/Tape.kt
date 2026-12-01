// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * One line of the tape. A calculation keeps its expression in canonical form, the full-precision result (never the
 * display string), the angle unit, the percent rule version and the values of Ans and M it used, so it always means
 * the same thing. A currency record is unchangeable: amount, pair, rate date, rate, fee and rounding in [detail].
 */
data class TapeRecord(
    val id: Long,
    val createdMillis: Long,
    val kind: Kind,
    val expression: String,
    val result: String,
    val exact: Boolean,
    val angle: Angle = Angle.DEG,
    val ruleVersion: Int = Percent.RULE_VERSION,
    val vars: String = "",
    val label: String = "",
    val pinned: Boolean = false,
    val detail: String = "",
) {
    enum class Kind { CALC, CURRENCY }
    val value: Num get() = Num(BigDecimal(result), exact)
}

/** How long the tape is kept: 1,000 records (the oldest unpinned go first), at most 100 of them pinned. */
object TapePolicy {
    const val MAX_RECORDS = 1000
    const val MAX_PINNED = 100
    const val PIN_LIMIT = "100 pinned at most"

    /** The ids to remove from [records] (any order) to get back to [MAX_RECORDS]: the oldest unpinned. */
    fun pruneIds(records: List<TapeRecord>): List<Long> {
        val over = records.size - MAX_RECORDS
        if (over <= 0) return emptyList()
        return records.filter { !it.pinned }.sortedBy { it.id }.take(over).map { it.id }
    }

    fun canPin(pinnedCount: Int) = pinnedCount < MAX_PINNED

    /** "Ans=12.5;M=3" for the values a record used. */
    fun vars(ans: Num?, memory: Num?, expression: String): String = buildList {
        if (ans != null && expression.contains("Ans")) add("Ans=" + ans.v.toString())
        if (memory != null && expression.contains('M')) add("M=" + memory.v.toString())
    }.joinToString(";")
}

/** The tape as plain text or CSV, for the system create-file screen. */
object TapeExport {
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun text(records: List<TapeRecord>, sep: Separators, zone: ZoneId = ZoneId.systemDefault()): String = buildString {
        for (r in records) {
            val shown = Display.text(r.value, sep)
            append(stamp.format(Instant.ofEpochMilli(r.createdMillis).atZone(zone))).append("  ")
            append(Display.expression(r.expression, sep)).append(" = ").append(shown)
            if (r.label.isNotEmpty()) append("  (").append(r.label).append(')')
            if (r.pinned) append("  pinned")
            append('\n')
            if (r.detail.isNotEmpty()) append("    ").append(r.detail).append('\n')
        }
    }

    /** RFC 4180 CSV. Text cells that a spreadsheet would run as a formula get a leading apostrophe. */
    fun csv(records: List<TapeRecord>, zone: ZoneId = ZoneId.systemDefault()): String = buildString {
        append("time,kind,expression,result,exact,angle,rule,label,pinned,detail\r\n")
        for (r in records) {
            append(cell(stamp.format(Instant.ofEpochMilli(r.createdMillis).atZone(zone)))).append(',')
            append(r.kind.name.lowercase()).append(',')
            append(cell(text(r.expression))).append(',')
            append(cell(r.result)).append(',')
            append(if (r.exact) "yes" else "no").append(',')
            append(r.angle.name).append(',')
            append(r.ruleVersion).append(',')
            append(cell(text(r.label))).append(',')
            append(if (r.pinned) "yes" else "no").append(',')
            append(cell(text(r.detail))).append("\r\n")
        }
    }

    private fun text(s: String) = if (s.isNotEmpty() && s[0] in "=+-@\t\r") "'$s" else s

    private fun cell(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
