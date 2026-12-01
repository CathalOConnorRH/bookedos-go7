// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.graphics.Matrix
import android.graphics.RectF
import com.bookedos.inknotes.data.PageIndex
import com.bookedos.inknotes.data.transformed
import com.bookedos.inknotes.ink.Stroke
import com.bookedos.inknotes.ink.Tool
import com.bookedos.inknotes.recognize.KnownLines
import com.bookedos.inknotes.recognize.LineSegmenter
import com.bookedos.inknotes.recognize.RecognizedLine
import com.bookedos.inknotes.recognize.Recognizer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Leaving a page reads again only the lines that changed (2026-09-26).
 *
 * The rule these tests hold it to: whatever is reused, the lines that come out are exactly the
 * lines a full read of the page would give. The stand-in recogniser below writes the pre-context
 * it was handed into its answer, so a line fed a different context than a full read would feed it
 * shows up as a different answer.
 */
@RunWith(RobolectricTestRunner::class)
class IndexReuseTest {

    private var id = 1L
    private var reads = 0

    /** A letter-sized mark at a place on the page. */
    private fun mark(x: Float, y: Float): Stroke {
        val n = 6
        return Stroke.of(id++, Tool.PEN, 3f, FloatArray(n * Stroke.STRIDE) { i ->
            val k = (i / Stroke.STRIDE).toFloat() / (n - 1)
            when (i % Stroke.STRIDE) { 0 -> x + k * 20f; 1 -> y + k * 24f; 2 -> 0.5f; else -> k * 10f }
        })
    }

    /** A written line of four marks at height [y]. */
    private fun line(y: Float) = (0 until 4).map { mark(100f + it * 40f, y) }

    /** The stand-in: names the line by its first stroke, and shows the context it was given. */
    private fun fakeText(line: LineSegmenter.Line, pre: String) = "w${line.strokes.first().id}[$pre]"

    private fun read(strokes: List<Stroke>, known: KnownLines?, blankFor: Long = -1L): List<RecognizedLine> = runBlocking {
        Recognizer.readLines(LineSegmenter.segment(strokes), known) { _, line, pre ->
            reads++
            if (line.strokes.any { it.id == blankFor }) "" else fakeText(line, pre)
        }
    }

    private fun fullRead(strokes: List<Stroke>) = read(strokes, null).also { reads = 0 }

    private fun tmp() = File.createTempFile("idx", ".json").also { it.delete() }
    private val box = { _: List<Long> -> RectF(0f, 0f, 100f, 20f) }

    private fun indexOf(lines: List<RecognizedLine>, f: File = tmp()) = PageIndex(f).apply {
        merge(lines, box, revision = 1, strokes = 0, languageTag = "en-US", writingWidth = 1264f, writingHeight = 1680f)
    }

    private fun known(idx: PageIndex) = idx.known("en-US", 1264f, 1680f)

    @Test fun `a page read again with nothing changed reads nothing and gives the same lines`() {
        val page = line(200f) + line(300f) + line(400f)
        val first = read(page, null)
        assertEquals(3, reads)
        reads = 0
        val again = read(page, known(indexOf(first)))
        assertEquals("no line should go to the model", 0, reads)
        assertEquals(first, again)
    }

    @Test fun `a line added at the end is the only one read`() {
        val before = line(200f) + line(300f)
        val idx = indexOf(read(before, null))
        val after = before + line(400f)
        val want = fullRead(after)
        val got = read(after, known(idx))
        assertEquals(1, reads)
        assertEquals(want, got)
    }

    @Test fun `a line written above the rest changes their context, so they are read again`() {
        val before = line(300f) + line(400f)
        val idx = indexOf(read(before, null))
        val after = line(200f) + before
        val want = fullRead(after)
        assertEquals(want, read(after, known(idx)))
    }

    @Test fun `a moved line is read again, and the lines after it still match a full read`() {
        val top = line(200f); val middle = line(300f); val bottom = line(400f)
        val idx = indexOf(read(top + middle + bottom, null))
        val nudge = Matrix().apply { setTranslate(6f, 0f) }
        val after = top + middle.map { it.transformed(nudge) } + bottom
        val want = fullRead(after)
        val got = read(after, known(idx))
        assertEquals(want, got)
        assertTrue("the moved line must be read", reads >= 1)
        assertNotEquals(Recognizer.signature(middle), Recognizer.signature(middle.map { it.transformed(nudge) }))
    }

    @Test fun `a line that read as nothing is read again`() {
        val first = line(200f); val second = line(300f)
        val idx = indexOf(read(first + second, null, blankFor = second.first().id))
        reads = 0
        read(first + second, known(idx))
        assertEquals("only the blank line", 1, reads)
    }

    @Test fun `another language or another paper size reuses nothing`() {
        val idx = indexOf(read(line(200f), null))
        assertNotNull(known(idx))
        assertNull(idx.known("en-GB", 1264f, 1680f))
        assertNull(idx.known("en-US", 1000f, 1680f))
    }

    @Test fun `an index written before reuse existed offers nothing and still loads`() {
        val f = tmp()
        f.writeText("""{"revision":3,"strokes":4,"lines":[{"text":"old words","ids":[1,2],"l":0,"t":0,"r":10,"b":10,"edited":false}]}""")
        val idx = PageIndex(f).load()
        assertEquals("old words", idx.text)
        assertNull(known(idx))
    }

    @Test fun `a correction keeps its words while the model's own reading carries the context on`() {
        val first = line(200f); val second = line(300f)
        val f = tmp()
        val original = read(first + second, null)
        indexOf(original, f).correct(0, "what I wrote")

        reads = 0
        val again = read(first + second, known(PageIndex(f).load()))
        assertEquals(0, reads)
        assertEquals("the next line's context is the model's reading, as a full read gives", original, again)

        PageIndex(f).load().merge(again, box, 2, 0, "en-US", 1264f, 1680f)
        val back = PageIndex(f).load().lines[0]
        assertEquals("what I wrote", back.text)
        assertTrue(back.edited)
        assertEquals(original[0].text, back.seen)
    }

    @Test fun `with no engine nothing comes back, unless no line needed one`() {
        val page = line(200f) + line(300f)
        val none = runBlocking { Recognizer.readLines(LineSegmenter.segment(page), null) { _, _, _ -> null } }
        assertTrue(none.isEmpty())
        val idx = indexOf(read(page, null))
        val reused = runBlocking { Recognizer.readLines(LineSegmenter.segment(page), known(idx)) { _, _, _ -> null } }
        assertEquals(2, reused.size)
    }

    @Test fun `what reuse needs survives the file`() {
        val f = tmp()
        val lines = read(line(200f) + line(300f), null)
        indexOf(lines, f)
        val back = PageIndex(f).load()
        assertEquals("en-US", back.languageTag)
        assertEquals(1264f, back.writingWidth)
        assertEquals(lines.map { it.signature }, back.lines.map { it.signature })
        assertEquals(lines.map { it.preContext }, back.lines.map { it.preContext })
        assertEquals(lines.map { it.text }, back.lines.map { it.seen })
    }
}
