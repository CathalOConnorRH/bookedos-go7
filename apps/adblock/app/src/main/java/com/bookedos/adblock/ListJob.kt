// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.TimeUnit

/**
 * The daily list update while the blocker is on: on Wi-Fi (the lists are about 7.5 MB) with the battery not low, kept
 * across restarts. Android picks the moment inside the day, with other jobs, so it costs no wake-up of its own.
 */
class ListJob : JobService() {
    @Volatile private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        Blocker.init(this)
        worker = Thread({
            val ok = runCatching { Blocker.sync() }.getOrDefault(false)
            jobFinished(params, !ok)
        }, "list-job").apply { start() }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { worker?.interrupt(); return true }

    companion object {
        private const val DAILY = 1
        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(DAILY) != null) return
            js.schedule(JobInfo.Builder(DAILY, ComponentName(ctx, ListJob::class.java))
                .setPeriodic(TimeUnit.HOURS.toMillis(24), TimeUnit.HOURS.toMillis(6))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build())
        }
        fun cancel(ctx: Context) = ctx.getSystemService(JobScheduler::class.java).cancel(DAILY)
    }
}
