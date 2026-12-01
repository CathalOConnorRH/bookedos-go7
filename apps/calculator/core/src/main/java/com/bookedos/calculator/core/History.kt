// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.TreeMap
import java.util.zip.ZipInputStream

/**
 * Past euro rates, one set a working day, for the Currency chart (2026-11-18: the converter's top like a web
 * search's, with its chart, in an e-ink form). The last 90 days come with every rate update (the European Central
 * Bank's 90-day file carries today's rates too); the years back to 1999 come from its full history file, fetched only
 * when the person picks 1Y, 5Y or Max.
 */
class RateHistory(val days: TreeMap<LocalDate, Map<String, BigDecimal>> = TreeMap()) {
    fun merge(more: Map<LocalDate, Map<String, BigDecimal>>) { days.putAll(more) }
    val first: LocalDate? get() = days.firstEntry()?.key
    val last: LocalDate? get() = days.lastEntry()?.key

    private fun rate(day: Map<String, BigDecimal>, code: String): BigDecimal? = if (code == "EUR") BigDecimal.ONE else day[code]

    /** Units of [to] per one [from] on each working day from [since] on, oldest first; days missing either are left out. */
    fun series(from: String, to: String, since: LocalDate): List<Pair<LocalDate, Double>> =
        days.tailMap(since, true).mapNotNull { (d, r) ->
            val a = rate(r, from) ?: return@mapNotNull null
            val b = rate(r, to) ?: return@mapNotNull null
            d to b.divide(a, MathContext.DECIMAL64).toDouble()
        }

    /** At most [n] points of [s], each the last of its stretch, so a chart of 27 years stays a few hundred points. */
    companion object {
        fun thin(s: List<Pair<LocalDate, Double>>, n: Int): List<Pair<LocalDate, Double>> {
            if (s.size <= n) return s
            val step = s.size.toDouble() / n
            return (0 until n).map { s[minOf(s.size - 1, ((it + 1) * step).toInt() - 1)] }.let { if (it.first() != s.first()) listOf(s.first()) + it else it }
        }
    }
}

/** The history as text: "2026-11-17 USD=1.0989 JPY=175.05", one line a day, then "end <days>". */
object HistoryCodec {
    private const val HEADER = "bookedcalculator-history 1"

    fun encode(h: RateHistory): String = buildString {
        append(HEADER).append('\n')
        for ((d, r) in h.days) {
            append(d)
            for ((k, v) in r.toSortedMap()) append(' ').append(k).append('=').append(v.toPlainString())
            append('\n')
        }
        append("end ").append(h.days.size).append('\n')
    }

    fun decode(text: String): RateHistory? = try {
        val lines = text.split('\n').filter { it.isNotEmpty() }
        require(lines.size >= 2 && lines[0] == HEADER && lines.last().startsWith("end "))
        val body = lines.subList(1, lines.size - 1)
        require(body.size == lines.last().removePrefix("end ").toInt())
        val days = TreeMap<LocalDate, Map<String, BigDecimal>>()
        for (l in body) {
            val parts = l.split(' ')
            days[LocalDate.parse(parts[0])] = parts.drop(1).associate { p -> p.substringBefore('=') to BigDecimal(p.substringAfter('=')) }
        }
        RateHistory(days)
    } catch (_: Exception) { null }
}

/** The saved history, replaced atomically like the snapshot. */
class HistoryFile(private val dir: File) {
    private val file get() = File(dir, "history.txt")
    private val tmp get() = File(dir, "history.txt.tmp")

    fun read(): RateHistory = if (file.isFile) HistoryCodec.decode(file.readText()) ?: RateHistory() else RateHistory()

    @Throws(IOException::class)
    fun write(h: RateHistory) {
        dir.mkdirs()
        FileOutputStream(tmp).use { out -> out.write(HistoryCodec.encode(h).toByteArray(Charsets.UTF_8)); out.flush(); out.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

/** The full history file: a zip holding one CSV, "Date,USD,JPY,...", a row a working day, "N/A" where no rate. */
object EcbHistoryZip {
    const val MAX_CSV_BYTES = 16 shl 20

    fun parse(bytes: ByteArray, today: LocalDate): Map<LocalDate, Map<String, BigDecimal>> {
        val csv = ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            z.nextEntry ?: throw EcbParser.Invalid("Empty history file")
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = z.read(buf); if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_CSV_BYTES) throw EcbParser.Invalid("History file too large")
            }
            out.toString(Charsets.UTF_8.name())
        }
        val lines = csv.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) throw EcbParser.Invalid("Empty history file")
        val head = lines[0].split(',').map { it.trim() }
        if (head.firstOrNull() != "Date") throw EcbParser.Invalid("Not an ECB history file")
        val days = TreeMap<LocalDate, Map<String, BigDecimal>>()
        for (l in lines.drop(1)) {
            val f = l.split(',')
            val d = runCatching { LocalDate.parse(f[0].trim()) }.getOrNull() ?: continue
            if (d.isAfter(today)) continue
            val r = LinkedHashMap<String, BigDecimal>()
            for (i in 1 until minOf(f.size, head.size)) {
                val code = head[i]; val v = f[i].trim()
                if (code.length != 3 || v.isEmpty() || v == "N/A") continue
                val bd = v.toBigDecimalOrNull() ?: continue
                if (bd.signum() > 0) r[code] = bd
            }
            if (r.isNotEmpty()) days[d] = r
        }
        if (days.isEmpty()) throw EcbParser.Invalid("No rates in the history file")
        return days
    }
}
