// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.graphics.Rect
import android.os.Looper
import android.view.Surface
import android.view.View
import android.widget.TextView
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.engine.Timers
import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.Schedule
import com.bookedos.clock.model.StopwatchState
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.MainActivity
import com.bookedos.clock.ui.Panel
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * The seconds reach the panel: the running timer and the stopwatch ask the display daemon to paint their digits once a
 * second, in Regal, for a box that covers the old digits and the new. And the ring's slot layout, which the daemon
 * reads byte for byte.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PanelTest {

    @get:Rule val tmp = TemporaryFolder()
    private lateinit var act: MainActivity
    private lateinit var ctl: org.robolectric.android.controller.ActivityController<MainActivity>
    private lateinit var store: Store
    private val asked = mutableListOf<Pair<Rect, Int>>()

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        store = Store.forTest(File(tmp.root, "clock.json"))
        Panel.sink = { r, w -> asked += Rect(r) to w }
        // in front, with the window's focus, as on the device (the shade coming down takes it away)
        ctl = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        act = ctl.get()
    }

    @After fun tearDown() { Panel.sink = null; Store.reset() }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    /** A real second: the pages read the wall clock, which Robolectric does not move for app code. Then its tick runs. */
    private fun second() { Thread.sleep(1_000); layout(); idle(1_000) }
    private fun layout() {
        val v = act.window.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1264, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1264, 1680)
    }

    @Test fun theTimerAsksOnceASecondInRegal() {
        Timers.start(act, 3 * 60_000L)
        act.show(MainActivity.TAB_TIMER); layout(); idle(10)
        asked.clear()
        repeat(4) { second() }
        assertTrue("one a second, not fewer: ${asked.size}", asked.size in 3..5)
        assertTrue(asked.all { it.second == Panel.WAVE_REGAL })
        val digits = findDigits()
        val xy = IntArray(2); digits.getLocationOnScreen(xy)
        val r = asked.last().first
        assertTrue("the box holds the digits' line: $r vs y ${xy[1]}", r.top <= xy[1] && r.bottom >= xy[1] + digits.height)
        assertTrue("and is narrower than the page, the digits' own width: $r", r.width() < 1264 / 2)
    }

    @Test fun theStopwatchAsksOnceASecond() {
        com.bookedos.clock.engine.Stopwatches.start(act)
        act.show(MainActivity.TAB_STOPWATCH); layout(); idle(10)
        asked.clear()
        repeat(4) { second() }
        assertTrue("${asked.size}", asked.size in 3..5)
    }

    @Test fun nothingIsAskedUnderASheetOrTheShade() {
        Timers.start(act, 3 * 60_000L)
        act.show(MainActivity.TAB_TIMER); layout(); idle(10)
        act.openSheet(com.bookedos.clock.ui.SettingsSheet(act)); layout(); idle(10)
        asked.clear()
        repeat(2) { second() }
        assertEquals("the settings cover the digits", 0, asked.size)
        act.closeSheet(); layout(); idle(10)
        repeat(2) { second() }
        assertTrue("back in front: ${asked.size}", asked.size >= 1)
        // the shade coming down takes the window's focus
        ctl.windowFocusChanged(false); idle(10)
        asked.clear()
        repeat(2) { second() }
        assertEquals("under the shade", 0, asked.size)
    }

    @Test fun nothingIsAskedWhenTheTextIsTheSame() {
        val v = TextView(act).apply { text = "4:05" }
        act.setContentView(v); layout()
        act.panel.digits(v, "4:05")
        assertEquals(0, asked.size)
        act.panel.digits(v, "4:04")
        assertEquals(1, asked.size)
    }

    @Test fun theBoxCoversTheWiderOfTheOldTextAndTheNew() {
        // 10:00 to 9:59 loses a digit: the box must still cover where "1" was
        val r = Panel.box(cx = 632, w = 400, top = 300, bottom = 480, pad = 12)
        assertEquals(Rect(632 - 200 - 12, 288, 632 + 200 + 12, 492), r)
    }

    @Test fun aSlotIsWrittenAsTheDaemonReadsIt() {
        val buf = ByteBuffer.allocate(Panel.RING_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        Panel.put(buf, 257, Rect(592, 336, 824, 512), Panel.WAVE_REGAL, 7)
        val slot = Panel.OFF_SLOTS + 1 * 12            // 257 wraps to slot 1, as the daemon's unsigned modulo does
        assertEquals(592, buf.getShort(slot).toInt())
        assertEquals(336, buf.getShort(slot + 2).toInt())
        assertEquals(232, buf.getShort(slot + 4).toInt())
        assertEquals(176, buf.getShort(slot + 6).toInt())
        assertEquals(5, buf.get(slot + 8).toInt())
        assertEquals("a plain partial: never the flash-clean bit", 0, buf.get(slot + 9).toInt())
        assertEquals(7, buf.getShort(slot + 10).toInt())
    }

    @Test fun rectanglesTurnToThePanelsOwnOrientation() {
        val r = Rect(100, 200, 300, 260)
        assertEquals(r, Panel.toPanel(r, Surface.ROTATION_0, 1264, 1680))
        assertEquals(Rect(1264 - 260, 100, 1264 - 200, 300), Panel.toPanel(r, Surface.ROTATION_90, 1264, 1680))
        assertEquals(Rect(1264 - 300, 1680 - 260, 1264 - 100, 1680 - 200), Panel.toPanel(r, Surface.ROTATION_180, 1264, 1680))
        assertEquals(Rect(200, 1680 - 300, 260, 1680 - 100), Panel.toPanel(r, Surface.ROTATION_270, 1264, 1680))
    }

    @Test fun aSkippedAlarmShowsOnItsRowWithUndo() {
        val now = System.currentTimeMillis()
        Scheduler.save(act, Alarm(1, 7, 0, Days.ALL))
        val next = Schedule.nextRing(store.alarm(1)!!, Instant.ofEpochMilli(now), ZoneId.systemDefault())!!
        Scheduler.save(act, store.alarm(1)!!.copy(skipDay = next.toLocalDate().toEpochDay()))
        act.show(MainActivity.TAB_ALARMS); idle(10)
        val found = ArrayList<View>()
        act.page().view.findViewsWithText(found, "Skipping", View.FIND_VIEWS_WITH_TEXT)
        assertEquals(1, found.size)
        val undo = ArrayList<View>(); act.page().view.findViewsWithText(undo, "Undo", View.FIND_VIEWS_WITH_TEXT)
        (undo.single().parent as View).performClick(); idle(10)
        assertEquals(0L, store.alarm(1)!!.skipDay)
        found.clear(); act.page().view.findViewsWithText(found, "Skipping", View.FIND_VIEWS_WITH_TEXT)
        assertEquals("gone once undone", 0, found.size)
    }

    private fun findDigits(): TextView {
        val out = ArrayList<View>()
        fun walk(v: View) {
            if (v is TextView) out += v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(act.page().view)
        return out.maxBy { (it as TextView).textSize } as TextView
    }
}
