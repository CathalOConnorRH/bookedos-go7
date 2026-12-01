// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import androidx.test.core.app.ApplicationProvider
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.Tool
import com.bookedos.inknotes.recognize.KnownLines
import com.bookedos.inknotes.recognize.LineReader
import com.bookedos.inknotes.recognize.Recognizer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A close never lands between a pass starting and the pass being counted (follow-up, 2026-09-26).
 *
 * The real engine (ONNX Runtime's native library) cannot run here, so a stand-in takes its place; what is tested is this class's
 * own bookkeeping of when the engine is started and when it is let go. The stand-in fails every
 * line, which the recogniser turns into an empty line, as it does on the device.
 */
@RunWith(RobolectricTestRunner::class)
class RecognizerCloseTest {

    private val r = Recognizer(ApplicationProvider.getApplicationContext())
    private val engines = ArrayList<Engine>()

    /** A stand-in engine that counts its reads and remembers being closed. */
    private inner class Engine(val onRead: () -> Unit = {}) : LineReader {
        var reads = 0
        var closed = false
        var readsAfterClose = 0
        override fun readLine(strokes: List<Stroke>): String {
            reads++; if (closed) readsAfterClose++
            onRead()
            throw IllegalStateException("stand-in engine")
        }
        override fun close() { closed = true }
    }

    private var id = 1L
    /** A letter-sized mark at a place on the page. */
    private fun mark(x: Float, y: Float): Stroke {
        val n = 6
        return Stroke.of(id++, Tool.PEN, 3f, FloatArray(n * Stroke.STRIDE) { i ->
            val k = (i / Stroke.STRIDE).toFloat() / (n - 1)
            when (i % Stroke.STRIDE) { 0 -> x + k * 20f; 1 -> y + k * 24f; 2 -> 0.5f; else -> k * 10f }
        })
    }
    /** Three written lines of four marks each. */
    private val page = listOf(200f, 300f, 400f).flatMap { y -> (0 until 4).map { mark(100f + it * 40f, y) } }

    private fun recognize(known: KnownLines? = null) = runBlocking { r.recognize(page, 1264f, 1680f, known) }

    @Test fun `the engine is started only once the pass is counted as running`() {
        val countedAtStart = ArrayList<Int>()
        r.startEngine = { countedAtStart.add(r.inFlight); Engine().also { engines.add(it) } }
        assertEquals(3, recognize().size)
        assertEquals("started once, inside the pass", listOf(1), countedAtStart)
        assertEquals(0, r.inFlight)
    }

    @Test fun `a close landing as the engine starts waits for the pass, then lets that engine go`() {
        // the note's onStop arriving while a leave-time read is just starting
        r.startEngine = { r.close(); Engine().also { engines.add(it) } }
        assertEquals(3, recognize().size)
        assertEquals("one engine for the whole pass", 1, engines.size)
        assertEquals(3, engines[0].reads)
        assertEquals("no line read on a closed engine", 0, engines[0].readsAfterClose)
        assertTrue("the engine must not be left open after the pass", engines[0].closed)
    }

    @Test fun `a close in the middle of a page lets every line finish on the same engine`() {
        var closedOnce = false
        r.startEngine = { Engine { if (!closedOnce) { closedOnce = true; r.close() } }.also { engines.add(it) } }
        recognize()
        assertEquals(1, engines.size)
        assertEquals(3, engines[0].reads)
        assertEquals(0, engines[0].readsAfterClose)
        assertTrue(engines[0].closed)
        // the deferred close was honoured once: the next pass starts its own engine and keeps it
        recognize()
        assertEquals(2, engines.size)
        assertTrue(!engines[1].closed)
    }

    @Test fun `a pass whose lines are all known starts no engine at all`() {
        r.startEngine = { Engine().also { engines.add(it) } }
        val lines = recognize(known = { _, _ -> "known" })
        assertEquals(listOf("known", "known", "known"), lines.map { it.text })
        assertEquals("a leave with no new lines costs no model load", 0, engines.size)
    }
}
