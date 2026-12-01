// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.bookedos.clock.engine.Clocks
import com.bookedos.clock.engine.Stopwatches
import com.bookedos.clock.model.Now
import com.bookedos.clock.model.StopwatchState
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.Format
import com.bookedos.clock.ui.MainActivity
import com.bookedos.clock.ui.StopwatchPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File

/**
 * The stopwatch page (plan section 6): the big reading in whole seconds (2026-09-23), laps to the hundredth in a
 * Lap / Split / Total table that pages without moving, Start then Pause and Lap then Resume and Reset, Reset asking first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-xhdpi")
class StopwatchPageTest {

    @get:Rule val tmp = TemporaryFolder()
    private lateinit var act: MainActivity
    private lateinit var store: Store
    private var clock = Now(1_794_765_360_000L, 3_600_000L, 4)

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        Clocks.fake = { clock }
        store = Store.forTest(File(tmp.root, "clock.json"))
        act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    }

    @After fun tearDown() { Clocks.fake = null; Store.reset() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun later(ms: Long) { clock = clock.copy(wall = clock.wall + ms, elapsed = clock.elapsed + ms) }
    private fun open() { act.show(MainActivity.TAB_STOPWATCH); idle() }

    /** Text of every view that is on screen, in the whole window (the action area is outside the page). */
    private fun texts(): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(act.window.decorView)
        return out
    }

    private fun tap(label: String) {
        val found = ArrayList<View>()
        act.window.decorView.findViewsWithText(found, label, View.FIND_VIEWS_WITH_TEXT)
        val v = found.first { it.isShown && (it as TextView).text.toString() == label }
        (if (v.isClickable) v else v.parent as View).performClick(); idle()
    }

    @Test fun zeroReadsZeroSecondsWithStartOnly() {
        open()
        val t = texts()
        assertTrue(t.toString(), "0:00" in t)
        assertTrue("Start" in t); assertFalse("Reset" in t); assertFalse("Lap" in t)
    }

    @Test fun startThenPauseAndLapThenResumeAndReset() {
        open(); tap("Start")
        assertTrue(store.stopwatch.running)
        assertTrue(texts().containsAll(listOf("Pause", "Lap")))
        later(1_234L); tap("Lap"); later(2_000L); tap("Pause")
        assertTrue(texts().containsAll(listOf("Resume", "Reset")))
        tap("Reset")
        assertTrue("asks first", "Reset the stopwatch and its laps?" in texts())
        assertFalse(store.stopwatch.zero)
        tap("Keep")
        assertFalse(store.stopwatch.zero)
        tap("Reset"); tap("Reset")                             // asked, then confirmed (the filled Reset in the question)
        assertTrue(store.stopwatch.zero)
    }

    @Test fun theReadingAndTheLapsAreWholeSeconds() {
        store.setStopwatch(StopwatchState(accumulatedMs = 8_370L, laps = listOf(1_609L, 3_204L)))
        open()
        val t = texts()
        assertTrue("the reading: $t", "0:08" in t)
        // lap 2 is 3.2 s in (shown 00:03), lap 1 1.6 s (00:01): totals are cut to the second before subtracting, so the split column adds up
        val lap2 = t.lastIndexOf("2")
        assertEquals(listOf("2", "00:02", "00:03"), t.subList(lap2, lap2 + 3))
        val lap1 = t.indexOf("1")
        assertEquals(listOf("1", "00:01", "00:01"), t.subList(lap1, lap1 + 3))
        assertTrue("Lap" in t && "Split" in t && "Total" in t)
    }

    @Test fun aPageStaysPutWhenALapIsAddedAndNewLapsTakesYouThere() {
        Stopwatches.start(act)
        repeat(40) { later(1_000L); Stopwatches.lap(act) }
        open()
        val first = texts()
        assertTrue("on the last page, with lap 40: $first", "00:40" in first)
        // back a page, then a lap: the page shown does not change, a link appears
        act.page().pageBy(-1); idle()
        val before = texts().filter { Regex("\\d\\d:\\d\\d\\.\\d\\d").matches(it) }
        later(1_000L); Stopwatches.lap(act); idle()
        val after = texts()
        assertEquals(before, after.filter { Regex("\\d\\d:\\d\\d\\.\\d\\d").matches(it) })
        assertTrue("New laps" in after)
        tap("New laps")
        assertTrue("now on the newest: ${texts()}", "00:41" in texts())
        assertFalse("New laps" in texts())
    }

    @Test fun lapStopsAtOneThousand() {
        store.setStopwatch(StopwatchState(running = true, startElapsed = clock.elapsed, bootId = clock.boot, laps = List(1_000) { it * 10L }))
        open()
        assertTrue(texts().toString(), "1,000 laps, the most kept" in texts())
        tap("Lap")
        assertEquals(1_000, store.stopwatch.laps.size)
    }

    @Test fun interruptedSaysSo() {
        store.setStopwatch(StopwatchState(accumulatedMs = 61_000L, checkpointMs = 61_000L, interrupted = true))
        open()
        assertTrue(texts().containsAll(listOf("1:01", "Interrupted by a restart", "Resume", "Reset")))
    }

    @Test fun theLapsGoOutAsCsvThroughTheCreateDocumentScreen() {
        store.setStopwatch(StopwatchState(accumulatedMs = 5_000L, laps = listOf(1_609L, 3_204L)))
        open()
        val export = ArrayList<View>()
        act.window.decorView.findViewsWithText(export, "Export laps", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        export.single().performClick(); idle()
        val asked = shadowOf(act).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, asked.intent.action)
        assertEquals("text/csv", asked.intent.type)
        val out = File(tmp.root, "laps.csv")
        shadowOf(act).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(out)))
        idle()
        assertEquals("Lap,Split,Total\n1,00:01,00:01\n2,00:02,00:03\n", out.readText())
        assertTrue("Laps saved" in texts())
        assertEquals((act.page() as StopwatchPage).csv(store.stopwatch.laps), out.readText())
    }

    @Test fun lapFormat() {
        assertEquals("00:42", Format.lap(42_319L))
        assertEquals("12:10", Format.lap(730_080L))
        assertEquals("1:02:03", Format.lap(3_723_450L))
    }
}
