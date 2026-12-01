// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Runs a piece of work away from the screen's thread and hands back only the newest answer.
 *
 * Added 2026-09-26 for the library's search. Finding typed text means replaying every page's log
 * (every stroke on every page decoded), and that ran on the screen's own thread, 500 ms after each
 * key: the keyboard and the list stood still while it did. Now the search runs on a thread of its
 * own. An answer that a newer request has overtaken is dropped rather than shown, and the answer
 * that is shown is still put up in one go, as before, so the list changes on the glass once per
 * search just as it did.
 *
 * [submit] and [cancel] are called from the main thread; [deliver] runs on it.
 */
class LatestOnly(
    private val executor: Executor = defaultExecutor(),
    private val main: Handler = Handler(Looper.getMainLooper()),
) {
    @Volatile private var generation = 0

    fun <T> submit(work: () -> T, deliver: (T) -> Unit) {
        val mine = ++generation
        executor.execute {
            if (mine != generation) return@execute        // overtaken before it started: skip the work too
            // A failure is logged and answers nothing (follow-up, 2026-09-26). An exception left to
            // escape here ends the whole app, not just the search, and one can: a notebook deleted
            // on the main thread while its pages are read throws outside Search's per-page catch.
            // The list keeps what it shows, and the next search runs on this same thread as usual.
            val result = try { work() } catch (e: Exception) { Log.w(TAG, "search failed, nothing shown", e); return@execute }
            main.post { if (mine == generation) deliver(result) }
        }
    }

    /** Drop whatever is running or queued; nothing from it will be delivered. */
    fun cancel() { generation++ }

    /** Stop the thread. Only for a runner made with its own thread. */
    fun shutdown() { cancel(); (executor as? ExecutorService)?.shutdown() }

    private companion object {
        const val TAG = "InkNotes/search"
        /** One thread, so searches never pile up side by side; a daemon, so it never holds the process. */
        fun defaultExecutor(): ExecutorService = Executors.newSingleThreadExecutor { r ->
            Thread(r, "InkNotes-search").apply { isDaemon = true }
        }
    }
}
