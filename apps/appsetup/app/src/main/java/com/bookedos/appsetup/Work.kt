// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.bookedos.appsetup.core.Catalog
import com.bookedos.appsetup.core.FdroidApi
import com.bookedos.appsetup.core.Group
import com.bookedos.appsetup.core.Journal
import com.bookedos.appsetup.core.MicrogIndex
import com.bookedos.appsetup.core.OnDevice
import com.bookedos.appsetup.core.Release
import com.bookedos.appsetup.core.SourceException
import com.bookedos.appsetup.core.Status
import java.io.File
import java.io.IOException

/**
 * The work, owned by the process and not by a page: leaving the page never stops a download or an install.
 *
 * check(): asks the publishers for the current versions (microG's signed list, F-Droid's API) and works out the plan:
 * what to install, what is already there, and anything that blocks it (no network, no room, a copy signed by someone
 * else, which is never removed for the person). run(): for each package, download (continuing a part file), check
 * (hash, package, version, key), install; the journal is written before and after each, so a restart of the app or the
 * device leaves a setup that Continue picks up. Nothing is turned on in microG and no account is touched: the Finish
 * page opens each app's own screens.
 */
object Work {
    enum class Phase { IDLE, CHECKING, READY, RUNNING, DONE, FAILED, REMOVING }
    enum class Step { WAITING, DOWNLOADING, CHECKING, INSTALLING, INSTALLED, ALREADY, STOPPED }
    data class Row(val step: Step, val done: Long = 0, val total: Long = 0, val reason: String? = null)

    @Volatile var phase = Phase.IDLE; private set
    @Volatile var plan: List<Release> = emptyList(); private set
    /** The groups the current check or run is for. */
    @Volatile var groups: List<Group> = emptyList(); private set
    /** True when the check was "Check for updates": the plan holds only newer versions of what is installed. */
    @Volatile var updates = false; private set
    @Volatile var message: String? = null; private set
    val rows = java.util.concurrent.ConcurrentHashMap<String, Row>()
    @Volatile private var stop = false
    /** The signed microG list's date (ms) at the last check that read it, for the update result. */
    @Volatile var microgListDate: Long = 0; private set
    /**
     * Whether the foreground service is up for the current work. Started on the person's tap (Android allows a start
     * only while the page is in front), held from the check through the run, and stopped before a resting phase is
     * published, so a retry's new service is never stopped by the run before it.
     */
    @Volatile private var held = false
    /** False when Android refused the foreground service: the page then asks to stay open. */
    @Volatile var shielded = true; private set

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<() -> Unit>()
    /** For the screen tests: what the package manager would say. */
    var deviceForTest: Map<String, OnDevice>? = null

    val journalFile: File get() = File(app.filesDir, "journal.json")
    private val dlDir: File get() = File(app.filesDir, "downloads")

    fun init(ctx: Context) { if (!::app.isInitialized) app = ctx.applicationContext }

    fun journal(): Journal = Journal.read(journalFile)
    private fun save(j: Journal) = Journal.write(journalFile, j)
    fun device(): Map<String, OnDevice> = deviceForTest ?: Device.state(app)

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() = main.post { listeners.toList().forEach { it() } }

    private fun thread(body: () -> Unit) = Thread(body, "appsetup").apply { isDaemon = true }.start()

    /** Back to the first page's state once a finished or failed run has been seen. */
    fun reset() { if (!busy()) { phase = Phase.IDLE; plan = emptyList(); message = null; rows.clear(); changed() } }

    private fun busy() = phase == Phase.RUNNING || phase == Phase.CHECKING || phase == Phase.REMOVING

    /** On the main thread, at the person's tap. */
    private fun hold() {
        if (held) return
        held = SetupService.start(app)
        shielded = held
    }

    /** The work is at rest: the service goes first, then the phase is published. */
    private fun rest(p: Phase) {
        if (held) { held = false; SetupService.stop(app) }
        phase = p; changed()
    }

    fun check(want: List<Group>, forUpdates: Boolean = false, thenRun: Boolean = false) {
        if (busy()) return
        groups = want; updates = forUpdates; phase = Phase.CHECKING; message = null; plan = emptyList(); rows.clear()
        hold(); changed()
        thread {
            try {
                Device.netProblem(app)?.let { throw SourceException(it) }
                val device = device()
                // a package Android installed for this app just before the app was stopped is recorded now
                var j = journal().reconcile(device, System.currentTimeMillis()) { Device.installedByUs(app, it) }
                Catalog.of(want).firstOrNull { device[it.id]?.rightKey == false }?.let {
                    throw SourceException("A copy of ${it.name} signed by someone else is installed. Remove it in Settings > Apps, then try again.")
                }
                val found = mutableListOf<Release>()
                if (Group.MICROG in want) {
                    val jar = File(app.cacheDir, "microg-entry.jar")
                    jar.writeBytes(Device.fetch("${Catalog.MICROG_REPO}/entry.jar"))
                    val entry = MicrogIndex.entry(jar, notBefore = j.microgStamp)
                    val index = Device.fetch(Catalog.MICROG_REPO + "/" + entry.indexName.removePrefix("/"))
                    found += MicrogIndex.releases(entry, index, Catalog.of(Group.MICROG), Build.VERSION.SDK_INT, j.floors)
                    j = j.copy(microgStamp = maxOf(j.microgStamp, entry.timestamp))
                    microgListDate = entry.timestamp
                }
                // microG's list is signed, so its versions raise the floors now; F-Droid's answer is not, so its versions
                // raise them only once the APK has passed its signature check (run)
                for (r in found) j = j.seen(r)
                for (p in Catalog.of(want).filter { !it.fromMicrog }) {
                    val r = FdroidApi.release(String(Device.fetch(Catalog.FDROID_API + p.id), Charsets.UTF_8), p, j.floors)
                    found += r.copy(size = Device.size(r.url) ?: throw SourceException("F-Droid does not have ${p.name} ${r.versionName} right now. Try again later."))
                }
                // what is already there at that version (or newer) is not fetched again
                val need = found.filter { r -> (device[r.pkg.id]?.versionCode ?: -1) < r.versionCode }
                // a setup cut short whose packages are all on the device now is finished
                if (need.isEmpty() && j.run != null && j.run!!.all { device[it]?.rightKey == true || Catalog.byId(it) == null }) j = j.finished()
                save(j)
                found.filter { it !in need }.forEach { rows[it.pkg.id] = Row(Step.ALREADY) }
                need.forEach { rows[it.pkg.id] = Row(Step.WAITING) }
                plan = need
                when {
                    thenRun && need.isNotEmpty() -> { phase = Phase.READY; changed(); main.post { run() } }   // the service stays up
                    thenRun -> rest(Phase.DONE)            // Continue found everything installed: the setup is finished
                    else -> rest(Phase.READY)
                }
            } catch (e: Exception) {
                message = reason(e); rest(Phase.FAILED)
            }
        }
    }

    fun run() {
        if (phase != Phase.READY) return
        val todo = plan
        if (todo.isEmpty()) { rest(Phase.DONE); return }
        stop = false; phase = Phase.RUNNING; message = null
        // a foreground service while it runs: the page may be left and the screen go off without Android freezing it
        hold(); changed()
        thread {
            try {
                save(journal().begin(todo.map { it.pkg.id }))
                Device.abandonStale(app)
                val need = todo.filter { rows[it.pkg.id]?.step != Step.INSTALLED }.sumOf { it.size }
                Device.spaceProblem(dlDir, need)?.let { throw SourceException(it) }
                for (r in todo) {
                    if (rows[r.pkg.id]?.step == Step.INSTALLED) continue
                    if (stop) throw Device.StoppedException()
                    val f = File(dlDir, "${r.pkg.id}-${r.versionCode}.apk")
                    if (!f.exists()) download(r, f)
                    rows[r.pkg.id] = Row(Step.CHECKING); changed()
                    Device.verify(app, f, r)?.let { f.delete(); throw SourceException("${r.pkg.name}: $it. It was deleted; try again.") }
                    // whether it is on the device NOW, just before this install, decides whether it becomes ours; the
                    // note is written first so a crash after Android installs it can still be reconciled
                    val introducing = device()[r.pkg.id] == null
                    var j = journal().seen(r)
                    if (introducing) j = j.introducing(r.pkg.id)
                    save(j)
                    rows[r.pkg.id] = Row(Step.INSTALLING); changed()
                    Device.install(app, f, r.pkg)?.let { throw SourceException("${r.pkg.name} was not installed: $it") }
                    f.delete()
                    save(journal().installed(r, System.currentTimeMillis()))
                    rows[r.pkg.id] = Row(Step.INSTALLED); changed()
                }
                save(journal().reconcile(device(), System.currentTimeMillis()) { Device.installedByUs(app, it) }.finished())
                dlDir.listFiles()?.forEach { it.delete() }
                rest(Phase.DONE)
            } catch (e: Exception) {
                val why = if (e is Device.StoppedException) "Stopped. Continue picks up where it left off." else reason(e)
                todo.firstOrNull { rows[it.pkg.id]?.step.let { s -> s != Step.INSTALLED && s != Step.ALREADY && s != Step.WAITING } }
                    ?.let { rows[it.pkg.id] = Row(Step.STOPPED, reason = "Stopped") }
                message = why; rest(Phase.FAILED)
            } catch (e: Throwable) {
                message = "Something went wrong (${e.javaClass.simpleName}). Try again."; rest(Phase.FAILED)
            }
        }
    }

    private fun download(r: Release, f: File) {
        var tries = 0
        var shown = -1L
        while (true) {
            try {
                Device.downloadParallel(r.url, f, r.size, { done, total ->
                    val t = if (total > 0) total else r.size
                    // the row changes in 10% steps (or every 10 MB when the size is unknown): each change is a panel update
                    val step = if (t > 0) done * 10 / t else done / 10_000_000
                    if (step != shown) { shown = step; rows[r.pkg.id] = Row(Step.DOWNLOADING, if (t > 0) t * step / 10 else done, t); changed() }
                }, { stop })
                return
            } catch (e: IOException) {
                if (++tries >= 3) throw e
                rows[r.pkg.id] = Row(Step.DOWNLOADING, rows[r.pkg.id]?.done ?: 0, r.size, "Retrying"); changed()
                Thread.sleep(3000L * tries)
            }
        }
    }

    fun stop() { stop = true }

    /** Removes the packages of [g] that this app introduced and that still carry the pinned key; nothing else. */
    fun remove(g: Group) {
        if (busy()) return
        phase = Phase.REMOVING; message = null
        hold(); changed()
        thread {
            val failed = mutableListOf<String>()
            try {
                var j = journal()
                val device = device()
                // the stores first, then microG in reverse order of install; the journal after each, so a failure to
                // save leaves the record matching what is gone
                for (p in Catalog.of(g).reversed().filter { it.id in j.owned }) {
                    val d = device[p.id]
                    if (d == null) { j = j.removed(listOf(p.id)); save(j); continue }
                    if (!d.rightKey) { failed += "${p.name} is now a copy signed by someone else and was left alone"; continue }
                    val err = Device.uninstall(app, p)
                    if (err == null) { j = j.removed(listOf(p.id)); save(j) } else failed += "${p.name}: $err"
                }
            } catch (e: Throwable) {
                failed += "Could not finish: ${if (e is Exception) reason(e) else e.javaClass.simpleName}. Open this page again to see what is left."
            } finally {
                message = if (failed.isEmpty()) null else failed.joinToString("\n")
                rest(Phase.IDLE)
            }
        }
    }

    private fun reason(e: Exception): String = when (e) {
        is SourceException -> e.message ?: "Something went wrong."
        is com.bookedos.appsetup.core.JsonException -> "A publisher's answer could not be read. Try again later."
        is SecurityException -> "A publisher's list did not match its signature. Nothing was installed."
        is java.net.UnknownHostException, is java.net.SocketTimeoutException, is java.net.ConnectException ->
            "The server could not be reached. Check Wi-Fi, then try again."
        is IOException -> "The download stopped (${e.message}). Try again: it continues where it stopped."
        else -> "Something went wrong (${e.javaClass.simpleName}). Try again."
    }

    // ------------------------------------------------------------------ for the screen tests
    fun initForTest(ctx: Context) { app = ctx.applicationContext }
    fun setForTest(p: Phase, plan: List<Release> = emptyList(), groups: List<Group> = emptyList(), rows: Map<String, Row> = emptyMap(),
                   message: String? = null, updates: Boolean = false) {
        phase = p; this.plan = plan; this.groups = groups; this.message = message; this.updates = updates
        this.rows.clear(); this.rows.putAll(rows); changed()
    }
    fun resetForTest() { phase = Phase.IDLE; plan = emptyList(); groups = emptyList(); message = null; rows.clear(); listeners.clear(); deviceForTest = null }

    /** One row's line on the Installing page. */
    fun line(r: Row): String = when (r.step) {
        Step.WAITING -> "Waiting"
        // a percentage in 10% steps (each change is a panel update); without a size, no number at all
        Step.DOWNLOADING -> (if (r.reason != null) "${r.reason}: " else "") +
            if (r.total > 0) "Downloading ${(r.done * 100 / r.total / 10 * 10).coerceIn(0, 100)}%" else "Downloading"
        Step.CHECKING -> "Checking the publisher's signature"
        Step.INSTALLING -> "Installing"
        Step.INSTALLED -> "Installed"
        Step.ALREADY -> "Already installed"
        Step.STOPPED -> r.reason ?: "Stopped"
    }
}
