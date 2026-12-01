// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.bookedos.adblock.core.BlockList
import com.bookedos.adblock.core.DayCounts
import com.bookedos.adblock.core.Mode
import com.bookedos.adblock.core.Recent
import com.bookedos.adblock.core.Rules
import com.bookedos.adblock.core.Source
import com.bookedos.adblock.core.Sources
import com.bookedos.adblock.core.Status
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blocker's state, shared by the pages, the filter and the list job (one process): what you chose (on, paused,
 * which lists, your rules), the list in use, the day's counts and the recently blocked log, and the filter's live state.
 *
 * The list in use is the downloaded lists (list.bin, hashes only) with your rules on top (Rules.applyTo), so a rule
 * applies at once. Everything stays on this device: the lists are fetched from their publishers, lookups go to the
 * network's own DNS servers (then 1.1.1.1, 8.8.8.8), and nothing is reported anywhere.
 */
object Blocker {
    private const val TAG = "AdBlock"
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var base = LongArray(0)
    /** The list the filter checks: the downloaded lists plus your rules. */
    @Volatile var list: BlockList = BlockList.EMPTY; private set
    /** The blocked names (newest first, 300 at most). */
    val recent = Recent()
    /** The allowed names (newest first, 500 at most, each shown for 24 hours after its last lookup). */
    val allowedLog = Recent(500)
    @Volatile var counts = DayCounts(); private set

    /** The filter's live state, set by FilterService. */
    @Volatile var running = false
    @Volatile var privateDns: String? = null
    @Volatile var syncing = false; private set

    private val listeners = LinkedHashSet<() -> Unit>()
    private var initialized = false

    @Synchronized fun init(ctx: Context) {
        if (initialized) return
        app = ctx.applicationContext
        prefs = app.getSharedPreferences("adblock", Context.MODE_PRIVATE)
        counts = DayCounts(prefs.getLong("countsDay", 0), prefs.getLong("countsBlocked", 0), prefs.getLong("countsAllowed", 0))
        recent.decodeInto(prefs.getString("recent", null))
        allowedLog.decodeInto(prefs.getString("allowed", null))
        base = readBase()
        list = rules.applyTo(base)
        initialized = true
    }

    // ------------------------------------------------------------------ what you chose

    /** You turned it on (kept across restarts: BootReceiver starts it again). */
    var wanted: Boolean
        get() = prefs.getBoolean("wanted", false)
        set(v) { prefs.edit().putBoolean("wanted", v).apply(); if (v) offWhy = null; changed() }

    var pausedUntil: Long
        get() = prefs.getLong("pausedUntil", 0)
        set(v) { prefs.edit().putLong("pausedUntil", v).apply(); changed() }

    /** Why the filter is off when Android stopped it, not you (another VPN took over, Android refused it). */
    var offWhy: String?
        get() = prefs.getString("offWhy", null)
        set(v) { prefs.edit().putString("offWhy", v).apply() }

    var rules: Rules
        get() = Rules.decode(prefs.getString("rules", null))
        set(v) { prefs.edit().putString("rules", v.encode()).apply(); list = v.applyTo(base); changed() }

    fun sourceOn(s: Source): Boolean = prefs.getBoolean("source." + s.id, s.byDefault)
    fun setSource(s: Source, on: Boolean) { prefs.edit().putBoolean("source." + s.id, on).apply(); changed() }
    val chosenSources get() = Sources.ALL.filter { sourceOn(it) }

    /** When the lists last arrived (ms), and the last update's outcome: "" when it worked, else what went wrong. */
    val listUpdated get() = prefs.getLong("listUpdated", 0)
    val listProblem: String get() = prefs.getString("listProblem", "") ?: ""
    val listProblemAt get() = prefs.getLong("listProblemAt", 0)
    val downloadedSize get() = base.size

    fun mode(now: Long = System.currentTimeMillis()): Mode = Status.mode(running, pausedUntil, now, privateDns, list.size)

    // ------------------------------------------------------------------ counts and the recently blocked log

    private var lastSave = 0L

    fun recordBlocked(name: String) {
        val now = System.currentTimeMillis()
        recent.add(name, now)
        synchronized(this) { counts = counts.block(Status.epochDay(now)) }
        saveSoon(now); traffic()
    }

    fun recordAllowed(name: String) {
        val now = System.currentTimeMillis()
        allowedLog.add(name, now)
        synchronized(this) { counts = counts.allow(Status.epochDay(now)) }
        saveSoon(now); traffic()
    }

    /** The allowed names seen in the last 24 hours, newest first. */
    fun allowedNames(now: Long = System.currentTimeMillis()): List<Recent.Entry> = allowedLog.list().filter { now - it.last < ALLOWED_KEEP_MS }

    const val ALLOWED_KEEP_MS = 24 * 3_600_000L

    /** Today's counts (zero when the last lookup was on another day). */
    fun today(now: Long = System.currentTimeMillis()): DayCounts = counts.on(Status.epochDay(now))

    /** Counts and the log are written at most once a minute, and when the filter stops. */
    private fun saveSoon(now: Long) { if (now - lastSave > 60_000) save() }

    @Synchronized fun save() {
        lastSave = System.currentTimeMillis()
        val c = counts
        prefs.edit().putLong("countsDay", c.day).putLong("countsBlocked", c.blocked).putLong("countsAllowed", c.allowed)
            .putString("recent", recent.encode())
            .putString("allowed", allowedLog.list().filter { System.currentTimeMillis() - it.last < ALLOWED_KEEP_MS }.joinToString("\n") { "${it.name}\t${it.count}\t${it.last}" })
            .apply()
    }

    /** Allows a name from the recently blocked log: an exception at once, and the name leaves the log. */
    /** Lets a blocked name through from now on (and the names under it); it leaves the blocked log. */
    fun allow(name: String) { rules = rules.allow(name).first; recent.forget(name); save() }

    /** Blocks an allowed name from now on (and the names under it); it leaves the allowed log. */
    fun block(name: String) { rules = rules.block(name).first; allowedLog.forget(name); save() }

    /** Takes your own rule for this exact name away. */
    fun removeRule(name: String) { rules = rules.remove(name) }

    fun clearLogs() { recent.clear(); allowedLog.clear(); save(); changed() }

    // ------------------------------------------------------------------ listeners (the pages)

    fun listen(l: () -> Unit) { synchronized(listeners) { listeners += l } }
    fun unlisten(l: () -> Unit) { synchronized(listeners) { listeners -= l } }
    /**
     * Lookups happen many times a second: the pages hear of them at most every 2 s (one post), so a busy app never
     * floods the main thread or the panel.
     */
    @Volatile private var trafficPosted = false
    private fun traffic() {
        if (trafficPosted) return
        trafficPosted = true
        main.postDelayed({ trafficPosted = false; changed() }, 2_000)
    }

    fun changed() {
        val ls = synchronized(listeners) { listeners.toList() }
        if (ls.isEmpty()) return
        main.post { ls.forEach { it() } }
    }

    // ------------------------------------------------------------------ the downloaded lists

    private val file get() = File(app.filesDir, "list.bin")

    private fun readBase(): LongArray = runCatching {
        if (!file.exists()) return LongArray(0)
        DataInputStream(file.inputStream().buffered(1 shl 16)).use { i -> LongArray(i.readInt()) { i.readLong() } }
    }.getOrElse { Log.w(TAG, "list read failed: $it"); LongArray(0) }

    /**
     * Downloads the chosen lists and puts them in use. True when every chosen list arrived. A partial result replaces
     * only an empty list, never a good one; the reason is kept for the Block lists page. Blocking, call off the main
     * thread. The app's own traffic bypasses the filter (FilterService disallows it), so it never asks itself.
     */
    fun sync(): Boolean {
        synchronized(this) { if (syncing) return false; syncing = true }
        changed()
        try {
            val chosen = chosenSources
            val b = BlockList.Builder(); val failed = ArrayList<String>()
            for (s in chosen) try {
                val c = URL(s.url).openConnection() as HttpURLConnection
                c.connectTimeout = 20_000; c.readTimeout = 60_000; c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "BookedOS-AdBlock/1.0")
                try {
                    if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
                    val before = b.count
                    c.inputStream.bufferedReader().use { b.addFrom(it) }
                    if (b.count - before < 1000) throw java.io.IOException("only ${b.count - before} names")
                } finally { c.disconnect() }
            } catch (e: Exception) { failed += s.name; Log.w(TAG, "${s.url}: $e") }
            Log.i(TAG, "fetched ${b.count} names from ${chosen.size} lists, failed=$failed")
            val now = System.currentTimeMillis()
            if (failed.isNotEmpty() && (base.isNotEmpty() || b.count == 0)) {
                problem(if (failed.size == chosen.size) "Could not download the lists. Check the connection." else "Could not download ${failed.joinToString(" and ")}.", now)
                return false
            }
            val l = b.build()
            val tmp = File(app.filesDir, "list.tmp")
            DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { o -> o.writeInt(l.size); l.hashes.forEach { o.writeLong(it) } }
            if (!tmp.renameTo(file)) { tmp.delete(); problem("Could not save the list.", now); return false }
            base = l.hashes
            list = rules.applyTo(base)
            prefs.edit().putLong("listUpdated", now).apply()
            problem(if (failed.isEmpty()) "" else "Could not download ${failed.joinToString(" and ")}.", now)
            return failed.isEmpty()
        } finally {
            syncing = false
            changed()
        }
    }

    private fun problem(s: String, at: Long) { prefs.edit().putString("listProblem", s).putLong("listProblemAt", at).apply() }

    // ------------------------------------------------------------------ tests (ScreensTest)

    /** A fresh state for a test: nothing chosen, nothing downloaded, nothing logged. */
    fun resetForTest(ctx: Context) {
        initialized = false
        ctx.getSharedPreferences("adblock", Context.MODE_PRIVATE).edit().clear().commit()
        java.io.File(ctx.filesDir, "list.bin").delete()
        recent.clear(); allowedLog.clear(); running = false; privateDns = null
        init(ctx)
    }

    /** As if [n] names had been downloaded at [at]. */
    fun downloadedForTest(n: Int, at: Long) {
        base = LongArray(n) { it.toLong() * 7919L + 1 }; list = rules.applyTo(base)
        prefs.edit().putLong("listUpdated", at).apply()
    }

    fun problemForTest(s: String, at: Long) = problem(s, at)

    /** No list chosen: nothing downloaded is in use, only your rules. */
    fun dropDownloaded() {
        file.delete(); base = LongArray(0); list = rules.applyTo(base)
        prefs.edit().remove("listUpdated").putString("listProblem", "").apply(); changed()
    }
}
