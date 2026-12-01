// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.epd

import android.content.Context
import android.util.Log
import java.io.File

/**
 * What the APP costs, which is not the same thing as how long ink takes to appear.
 *
 * The panel is the slow part and only the daemon can see it, so it measures that and writes its
 * own percentiles. What is measured here is the part this process is responsible for: how long
 * after the pen lifts the stroke is committed to storage and drawn. If that number grows as a page
 * fills up, or while recognition is running, this is where it shows.
 *
 * Reported as p50 and p95 rather than an average, because an average hides exactly the occasional
 * long frame that a person actually notices.
 *
 * It is NOT pen-to-visible-ink latency and is never labelled as such.
 */
object Metrics {

    private const val TAG = "InkNotes/metrics"
    private const val CAP = 512

    class Series(val name: String) {
        private val v = DoubleArray(CAP)
        private var n = 0
        private var next = 0

        fun add(ms: Double) { v[next] = ms; next = (next + 1) % CAP; if (n < CAP) n++ }
        val count: Int get() = n

        fun pct(p: Double): Double {
            if (n == 0) return 0.0
            val s = v.copyOf(n); s.sort()
            val i = ((n - 1) * p).toInt().coerceIn(0, n - 1)
            return s[i]
        }

        fun line(): String =
            if (n == 0) "$name: nothing measured"
            else "%s: n=%d p50=%.1fms p95=%.1fms max=%.1fms".format(name, n, pct(0.5), pct(0.95), pct(1.0))

        fun reset() { n = 0; next = 0 }
    }

    /** Pen up to the stroke being stored and drawn. */
    val strokeCommit = Series("stroke commit")
    /** Rebuilding every stroke on the page, which happens on erase, undo and page open. */
    val fullPageRender = Series("full page render")
    /** The first stroke on a page that was just opened. */
    val firstStroke = Series("first stroke after opening")

    private val all = listOf(strokeCommit, fullPageRender, firstStroke)

    inline fun <T> time(s: Series, block: () -> T): T {
        val t0 = System.nanoTime()
        try { return block() } finally { s.add((System.nanoTime() - t0) / 1_000_000.0) }
    }

    fun report(): String = all.joinToString("\n") { it.line() }

    fun resetAll() = all.forEach { it.reset() }

    /**
     * Leave the numbers where a script can read them without the screen being on. Written to the
     * device-protected directory, beside the two channel files, so it survives a locked device.
     */
    fun dump(ctx: Context) {
        try {
            val f = File(ctx.createDeviceProtectedStorageContext().filesDir, "metrics.txt")
            f.writeText(report() + "\n")
            Log.i(TAG, report())
        } catch (e: Exception) {
            Log.w(TAG, "could not write metrics: ${e.message}")
        }
    }
}
