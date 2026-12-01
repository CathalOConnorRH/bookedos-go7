// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Background work that must run one at a time per key, in the order it was asked for.
 *
 * Added 2026-09-26 for the search index. Every time a changed page is left (Home, back, the screen
 * going off) its index is rebuilt in the background, and nothing stopped a second leave from
 * starting a second read of the same page while the first was still going: two copies of the model
 * working on the same ink, the later one overwriting the earlier. Now a job for a page waits for
 * the one before it on that page, then starts from what that one saved, which usually leaves it
 * nothing to read. Jobs for different pages still run side by side.
 */
class SerialJobs(private val scope: CoroutineScope) {

    private val last = HashMap<String, Job>()

    /** Run [work] once every job enqueued before it under [key] has finished. */
    fun enqueue(key: String, work: suspend () -> Unit): Job = synchronized(last) {
        val before = last[key]
        // created stopped and filed first, so a job that ends at once still finds itself to remove
        val job = scope.launch(start = CoroutineStart.LAZY) {
            before?.join()
            work()
        }
        last[key] = job
        job.invokeOnCompletion { synchronized(last) { if (last[key] === job) last.remove(key) } }
        job.start()
        job
    }

    /** How many keys have work queued or running. For tests. */
    internal val pendingKeys: Int get() = synchronized(last) { last.size }
}
