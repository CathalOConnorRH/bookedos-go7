// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.bookedos.calculator.core.FeedFetcher
import com.bookedos.calculator.core.FxMath
import com.bookedos.calculator.core.EcbHistoryZip
import com.bookedos.calculator.core.HistoryFile
import com.bookedos.calculator.core.HttpsFeedFetcher
import com.bookedos.calculator.core.RateHistory
import com.bookedos.calculator.core.ManualRate
import com.bookedos.calculator.core.RateSnapshot
import com.bookedos.calculator.core.RateUpdater
import com.bookedos.calculator.core.SnapshotFile
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * The saved euro reference rates and the user's manual rates.
 *
 * The snapshot lives in the no-backup folder and is replaced atomically by a validated one (core SnapshotFile). The
 * only request is [RateUpdater.FEED_URL], over HTTPS with the plan's limits (core HttpsFeedFetcher: 10 s timeouts,
 * 20 s in all, 1 MiB, no redirects, a plain "BookedCalculator" user agent). Nothing polls in the background and a
 * failed update is not retried: "Update when opened" is one request when the page opens, and Update rates is one more.
 */
class RatesRepository(private val ctx: Context, private val fetcher: FeedFetcher = HttpsFeedFetcher()) {
    private val prefs = ctx.getSharedPreferences("rates", Context.MODE_PRIVATE)
    private val store = SnapshotFile(File(ctx.noBackupFilesDir, "rates"))
    private val historyFile = HistoryFile(File(ctx.noBackupFilesDir, "rates"))
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "rates").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    private var cached: RateSnapshot? = null
    private var loaded = false

    var updating = false; private set

    fun snapshot(): RateSnapshot? {
        if (!loaded) { cached = store.read(); loaded = true }
        return cached
    }

    /** Tests: rates in place without the network. */
    fun saveForTest(s: RateSnapshot, h: RateHistory? = null) { cached = s; loaded = true; if (h != null) history = h }

    // ------------------------------------------------------------------ the chart's past rates

    /** The past rates once read (off the main thread: the full history is a few MB of text), or null before. */
    var history: RateHistory? = null; private set
    var gettingHistory = false; private set
    /** Why the last fetch of the full history failed, until the next try. */
    var historyFailure: String? = null; private set
    /** True once the years back to 1999 have been fetched (the 90-day updates keep them current after that). */
    val hasFullHistory: Boolean get() = prefs.getLong("fullHistory", -1L) >= 0

    fun loadHistory(done: () -> kotlin.Unit) {
        if (history != null) { done(); return }
        io.execute { val h = historyFile.read(); main.post { if (history == null) history = h; done() } }
    }

    /** One request for every working day since 1999, on the person's tap of 1Y, 5Y or Max. */
    fun fetchFullHistory(done: () -> kotlin.Unit) {
        if (gettingHistory) return
        gettingHistory = true; historyFailure = null
        io.execute {
            var h: RateHistory? = null; var why: String? = null
            try {
                val days = EcbHistoryZip.parse(fetcher.fetch(RateUpdater.HISTORY_URL), LocalDate.now(RateUpdater.FRANKFURT))
                h = historyFile.read().apply { merge(days) }
                historyFile.write(h)
                prefs.edit().putLong("fullHistory", System.currentTimeMillis()).apply()
            } catch (e: Exception) { why = e.message ?: "No connection" }
            main.post { gettingHistory = false; if (h != null) history = h; historyFailure = why; done() }
        }
    }

    /** The last update's failure in words, or null after a success. Kept until the next attempt. */
    val lastFailure: String? get() = prefs.getString("failure", null)

    val lastSuccessMillis: Long? get() = prefs.getLong("success", -1L).takeIf { it >= 0 }

    var autoUpdate: Boolean
        get() = prefs.getBoolean("auto", true)
        set(v) { prefs.edit().putBoolean("auto", v).apply() }

    fun onWifi(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** Called when the Currency page opens: one update if the setting, Wi-Fi and the rates' age call for it. */
    fun maybeUpdateOnOpen(done: () -> Unit): Boolean {
        if (updating || !FxMath.shouldUpdateOnOpen(autoUpdate, onWifi(), lastSuccessMillis, System.currentTimeMillis())) return false
        update(done)
        return true
    }

    /** One request; [done] runs on the main thread when it is over, whatever happened. */
    fun update(done: () -> Unit) {
        if (updating) return
        updating = true
        val updater = RateUpdater(fetcher, store, { System.currentTimeMillis() }, { LocalDate.now(RateUpdater.FRANKFURT) }, historyFile)
        io.execute {
            val outcome = updater.update()
            main.post {
                updating = false
                when (outcome) {
                    is RateUpdater.Outcome.Updated -> {
                        cached = outcome.snapshot; loaded = true
                        history = null      // the update wrote new days: read again when the chart asks
                        prefs.edit().putLong("success", System.currentTimeMillis()).remove("failure").apply()
                    }
                    is RateUpdater.Outcome.Failed -> prefs.edit().putString("failure", outcome.reason).apply()
                }
                done()
            }
        }
    }

    // ------------------------------------------------------------------ manual rates

    private fun key(a: String, b: String) = "manual:" + listOf(a, b).sorted().joinToString(":")

    /** A manual rate for the pair, in either direction. */
    fun manual(a: String, b: String): ManualRate? {
        val s = prefs.getString(key(a, b), null) ?: return null
        return runCatching {
            val (from, to, rate, day) = s.split("|")
            ManualRate(from, to, BigDecimal(rate), LocalDate.parse(day))
        }.getOrNull()
    }

    fun setManual(m: ManualRate) {
        prefs.edit().putString(key(m.from, m.to), "${m.from}|${m.to}|${m.rate.toPlainString()}|${m.setOn}").apply()
    }

    fun removeManual(a: String, b: String) { prefs.edit().remove(key(a, b)).apply() }

    fun manualCodes(): Set<String> = prefs.all.keys.filter { it.startsWith("manual:") }.flatMap { it.removePrefix("manual:").split(":") }.toSet()
}
