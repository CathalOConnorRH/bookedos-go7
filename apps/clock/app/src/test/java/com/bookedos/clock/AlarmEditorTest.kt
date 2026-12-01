// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.os.Looper
import android.view.View
import android.widget.EditText
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.AlarmEditor
import com.bookedos.clock.ui.MainActivity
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

/**
 * The alarm editor's time, typed on the keyboard. Text goes into the fields as a keyboard puts it there (through the
 * field's Editable, so through its input filter), and what the fields show and what gets saved is checked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmEditorTest {

    @get:Rule val tmp = TemporaryFolder()
    private lateinit var act: MainActivity
    private lateinit var editor: AlarmEditor
    private lateinit var hour: EditText
    private lateinit var minute: EditText

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        Store.forTest(File(tmp.root, "clock.json"))
        act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        editor = AlarmEditor(act, null)
        act.openSheet(editor)
        idle()
        hour = field("Hour"); minute = field("Minutes")
    }

    @After fun tearDown() = Store.reset()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun field(desc: String): EditText {
        val found = ArrayList<View>()
        editor.findViewsWithText(found, desc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return found.filterIsInstance<EditText>().single()
    }
    /** What a keyboard does: put each character into whichever field has the focus. */
    private fun type(keys: String) {
        for (k in keys) {
            val f = if (minute.hasFocus()) minute else hour
            f.text.append(k.toString()); idle()
        }
    }
    private fun delete() {
        val f = if (minute.hasFocus()) minute else hour
        f.text.delete(maxOf(0, f.text.length - 1), f.text.length); idle()
    }
    private fun shown() = "${hour.text}:${minute.text}"

    private fun save(e: AlarmEditor) {
        val found = ArrayList<View>(); e.findViewsWithText(found, "Save", View.FIND_VIEWS_WITH_TEXT)
        (found.single().parent as View).performClick(); idle()
    }

    @Test fun aSkipOrUndoFromTheShadeWhileTheEditorIsOpenIsKept() {
        act.closeSheet(); idle()
        val store = Store.get(act)
        com.bookedos.clock.engine.Scheduler.save(act, com.bookedos.clock.model.Alarm(1, 7, 0, com.bookedos.clock.model.Days.ALL))
        val next = com.bookedos.clock.model.Schedule.nextRing(store.alarm(1)!!, java.time.Instant.now(), java.time.ZoneId.systemDefault())!!
        // opened, then Skip tapped in the shade, then Save: the skip stands
        var e = AlarmEditor(act, store.alarm(1)); act.openSheet(e); idle()
        com.bookedos.clock.engine.Notices.skip(act, 1, next.toInstant().toEpochMilli())
        save(e)
        assertEquals(next.toLocalDate().toEpochDay(), store.alarm(1)!!.skipDay)
        // opened with the skip, then Undo in the shade, then Save: it rings after all
        e = AlarmEditor(act, store.alarm(1)); act.openSheet(e); idle()
        com.bookedos.clock.engine.Notices.unskip(act, 1, null)
        save(e)
        assertEquals(0L, store.alarm(1)!!.skipDay)
    }

    @Test fun aNewAlarmOpensWithTheHourReadyToType() {
        assertTrue("the hour field has the focus, so the number pad types into it", hour.hasFocus())
        assertEquals(android.text.InputType.TYPE_CLASS_NUMBER, hour.inputType and android.text.InputType.TYPE_MASK_CLASS)
    }

    @Test fun typedAsSaid() {
        type("645")
        assertEquals("6:45", shown())
        assertTrue("the entry moved on to the minutes by itself", minute.hasFocus())
    }

    @Test fun oneThenThreeIsOneOClock() {
        type("130")
        assertEquals("1:30", shown())
    }

    @Test fun twelveThirty() {
        type("1230")
        assertEquals("12:30", shown())
    }

    @Test fun deleteBacksUpToTheHour() {
        type("64")
        delete(); delete()
        assertTrue(hour.hasFocus())
        type("815")
        assertEquals("8:15", shown())
    }

    @Test fun whatIsTypedIsWhatIsSaved() {
        type("645")
        // Save is the last button in the sheet's footer
        val found = ArrayList<View>()
        editor.findViewsWithText(found, "Save", View.FIND_VIEWS_WITH_TEXT)
        (found.single().parent as View).performClick(); idle()
        val a = Store.get(act).alarms.single()
        assertEquals(6, a.hour); assertEquals(45, a.minute)
    }

    @Test fun lettersAndPastesAreIgnored() {
        type("6")
        minute.text.append("ab"); idle()
        assertEquals("6:00", shown())
    }
}
