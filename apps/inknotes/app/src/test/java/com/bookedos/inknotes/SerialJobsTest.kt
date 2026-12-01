// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.data.SerialJobs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Collections

/** Leaving a page twice reads it once at a time (2026-09-26): jobs for one page queue, others do not wait. */
class SerialJobsTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test fun `a second job for the same page waits for the first`() = runBlocking {
        val jobs = SerialJobs(scope)
        val order = Collections.synchronizedList(ArrayList<String>())
        val gate = CompletableDeferred<Unit>()
        val first = jobs.enqueue("page-1") { order.add("first starts"); gate.await(); order.add("first ends") }
        val second = jobs.enqueue("page-1") { order.add("second starts") }
        // the first is held open; give the second every chance to jump the queue
        kotlinx.coroutines.delay(100)
        assertEquals(listOf("first starts"), order.toList())
        gate.complete(Unit)
        withTimeout(5_000) { first.join(); second.join() }
        assertEquals(listOf("first starts", "first ends", "second starts"), order.toList())
    }

    @Test fun `another page does not wait`() = runBlocking {
        val jobs = SerialJobs(scope)
        val gate = CompletableDeferred<Unit>()
        val other = CompletableDeferred<Unit>()
        val held = jobs.enqueue("page-1") { gate.await() }
        jobs.enqueue("page-2") { other.complete(Unit) }
        withTimeout(5_000) { other.await() }       // ran while page 1 was still held
        gate.complete(Unit)
        withTimeout(5_000) { held.join() }
    }

    @Test fun `finished work leaves nothing behind`() = runBlocking {
        val jobs = SerialJobs(scope)
        val a = jobs.enqueue("page-1") {}
        val b = jobs.enqueue("page-2") {}
        withTimeout(5_000) {
            a.join(); b.join()
            while (jobs.pendingKeys != 0) kotlinx.coroutines.delay(10)
        }
        assertEquals(0, jobs.pendingKeys)
    }
}
