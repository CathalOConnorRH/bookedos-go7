// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.bookedos.files.App
import com.bookedos.files.R
import com.bookedos.files.core.CancelToken
import com.bookedos.files.core.FilesException
import com.bookedos.files.core.JobState
import com.bookedos.files.core.LocalFileOps
import com.bookedos.files.core.Progress
import com.bookedos.files.core.Recovery
import com.bookedos.files.core.Sizes
import com.bookedos.files.core.SpaceProbe
import com.bookedos.files.data.Access
import com.bookedos.files.data.Volumes
import com.bookedos.files.ui.FilesActivity
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue

/** One piece of work for the runner: a journaled local job (run, resume, keep or remove partial), or a plain task. */
sealed class Work(val title: String) {
    enum class Mode { RUN, RESUME, KEEP, REMOVE }
    class Journaled(title: String, val jobId: Long, val mode: Mode = Mode.RUN) : Work(title)
    /** Not journaled: copies into or out of selected folders (SAF), whose only safety is the provider's. Returns its result line. */
    class Task(title: String, val body: (CancelToken, (String) -> Unit) -> String) : Work(title)
}

/** What the job page shows of a piece of work while it runs and after. */
class Live(val key: Long, val title: String, val journalId: Long?) {
    @Volatile var line: String = "Waiting"
    @Volatile var finished = false
    @Volatile var failed = false
    val cancel = CancelToken()
}

/**
 * The queue of jobs, one at a time, run by [OperationService] (a foreground service of type dataSync, one
 * notification) or, if the system refuses to start it, by a thread in this process while the app is open.
 */
object Jobs {
    private val queue = LinkedBlockingQueue<Pair<Work, Live>>()
    val live = CopyOnWriteArrayList<Live>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var next = 1L
    @Volatile private var lastNotify = 0L
    @Volatile var draining = false; private set

    fun listen(l: () -> Unit) { listeners += l }
    fun forget(l: () -> Unit) { listeners -= l }

    /** Listeners run on the main thread, at most every 1.5 s while a job reports progress (each update is a panel refresh). */
    internal fun changed(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotify < 1500) return
        lastNotify = now
        main.post { listeners.forEach { it() } }
    }

    fun running(): Live? = live.firstOrNull { !it.finished }

    fun submit(ctx: Context, work: Work): Live {
        val l = Live(next++, work.title, (work as? Work.Journaled)?.jobId)
        live.removeAll { it.finished && it.journalId != null && it.journalId == l.journalId }
        live += l
        synchronized(this) { queue += work to l }
        changed(true)
        // the job's one notification needs this; asked once, at the first job, through the system's own screen
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (ctx is android.app.Activity && !prefs.getBoolean("asked_notifications", false) &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("asked_notifications", true).apply()
            ctx.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 3)
        }
        try {
            ctx.startForegroundService(Intent(ctx, OperationService::class.java))
        } catch (x: Exception) {
            // ForegroundServiceStartNotAllowedException or a SecurityException: run here while the app is open
            Log.w("BookedFiles", "foreground service refused, running in process", x)
            fallback(ctx.applicationContext)
        }
        return l
    }

    fun cancel(l: Live) { l.cancel.cancel(); l.line = "Stopping"; changed(true) }

    fun cancelAll(why: String) { live.filter { !it.finished }.forEach { it.cancel.cancel(); it.line = why }; changed(true) }

    fun dismiss(l: Live) { if (l.finished) { live -= l; changed(true) } }

    @Synchronized private fun fallback(ctx: Context) {
        if (!draining) Thread({ drain(ctx) { _, _ -> } }, "files-jobs").start()
    }

    /** Runs everything queued, one after another. [report] gets each change of title and line. */
    internal fun drain(ctx: Context, report: (String, String) -> Unit) {
        synchronized(this) { if (draining) return; draining = true }
        while (true) {
            // taken under the same lock as submit adds, so an item is either taken here or finds draining false
            val (work, l) = synchronized(this) { queue.poll() ?: run { draining = false; null } } ?: return
            if (l.cancel.cancelled) { l.line = "Cancelled"; l.finished = true; changed(true); continue }
            report(l.title, "Starting")
            try { run(ctx, work, l) { line -> l.line = line; changed(); report(l.title, line) } }
            catch (x: Exception) { l.failed = true; l.line = (x as? FilesException)?.message ?: "Could not finish"; Log.w("BookedFiles", "job failed", x) }
            l.finished = true
            changed(true)
        }
    }

    private fun run(ctx: Context, work: Work, l: Live, line: (String) -> Unit) {
        when (work) {
            is Work.Task -> { line("Working"); l.line = work.body(l.cancel, line) }
            is Work.Journaled -> {
                val app = App.of(ctx)
                if (!Access.allFiles()) {
                    // plan R1a: the grant can be revoked at any time; nothing local runs without it
                    val j = app.journal.job(work.jobId)
                    if (j.state == JobState.PLANNED) app.journal.setJob(work.jobId, JobState.FAILED, "All files access is off")
                    l.failed = true; l.line = "All files access is off"; return
                }
                val policy = Volumes.policy(ctx)
                val ops = LocalFileOps(policy, app.journal, space = SpaceProbe.REAL)
                val rec = Recovery(policy, ops)
                val progress: (Progress) -> Unit = { p ->
                    line(if (p.bytesTotal > 0) "${Sizes.format(p.bytesDone)} of ${Sizes.format(p.bytesTotal)}" else "Step ${p.step + 1} of ${p.steps}")
                }
                val end = when (work.mode) {
                    Work.Mode.RUN -> ops.run(work.jobId, l.cancel, progress)
                    Work.Mode.RESUME -> rec.resume(work.jobId, l.cancel, progress)
                    Work.Mode.KEEP -> rec.keepPartial(work.jobId)
                    Work.Mode.REMOVE -> rec.removePartial(work.jobId)
                }
                l.failed = end.state == JobState.FAILED
                l.line = end.message ?: end.state.name
            }
        }
    }
}

/**
 * The foreground service for long jobs. Type dataSync: Android's type for local file processing (the developer
 * pages, Android 14 to 16; no change for Android 17 was found when this was written, 2026-11-15). It is started only
 * from a tap in the app, never at boot (Android 15 forbids dataSync from BOOT_COMPLETED). Android 15+ gives dataSync
 * 6 hours in 24: [onTimeout] cancels the job, which stops at its next safe point (a journaled job then shows
 * Resume), and the service stops itself at once as the system requires.
 */
class OperationService : Service() {

    private var lastPost = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "File jobs", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTE_ID, note("Files", "Starting"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (!Jobs.draining) {
            // each worker stops the service only if no later start came in (stopSelfResult with its own start id)
            Thread({ Jobs.drain(this) { title, line -> post(title, line) }; stopSelfResult(startId) }, "files-service").start()
        }
        return START_NOT_STICKY
    }

    @Deprecated("Android 14's form; Android 15+ calls the two-argument one")
    override fun onTimeout(startId: Int) = onTimeout(startId, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    override fun onTimeout(startId: Int, fgsType: Int) {
        Jobs.cancelAll("Stopped: time limit")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun post(title: String, line: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPost < 2000) return
        lastPost = now
        getSystemService(NotificationManager::class.java)?.notify(NOTE_ID, note(title, line))
    }

    private fun note(title: String, line: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_JOBS, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_files)
            .setContentTitle(title)
            .setContentText(line)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val CHANNEL = "jobs"
        const val NOTE_ID = 7
    }
}
