// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.widget.EditText
import android.view.View
import android.view.ViewGroup
import com.bookedos.clock.engine.Clocks
import com.bookedos.clock.engine.RingService
import com.bookedos.clock.engine.Stopwatches
import com.bookedos.clock.model.Now
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.AlarmEditor
import com.bookedos.clock.ui.CitySheet
import com.bookedos.clock.ui.MainActivity
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.TimeZone

/** Pictures of the pages changed on 2026-11-18 (stopwatch reading, the alarm's name field, city search), in build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-xhdpi")
class ShotsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var act: MainActivity
    private var clock = Now(1_794_765_360_000L, 3_600_000L, 4)

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        Clocks.fake = { clock }
        Store.forTest(File(tmp.root, "clock.json"))
        RingService.forgetForTest()
        act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
    }
    @After fun tearDown() { Clocks.fake = null; Store.reset(); RingService.forgetForTest() }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun shoot(name: String) {
        idle()
        val root = act.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File("build/screens").apply { mkdirs() }.let { File(it, "$name.png").outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) } }
    }

    @Test fun stopwatch() {
        act.show(MainActivity.TAB_STOPWATCH); idle()
        shoot("stopwatch-zero")
        Stopwatches.start(act); clock = Now(clock.wall + 754_000L, clock.elapsed + 754_000L, 4); act.page().render(); idle()
        shoot("stopwatch-running")
        Stopwatches.lap(act); clock = Now(clock.wall + 3_000_000L, clock.elapsed + 3_000_000L, 4); Stopwatches.lap(act); act.page().render(); idle()
        shoot("stopwatch-laps-hour")
    }

    @Test fun alarmName() {
        act.show(MainActivity.TAB_ALARMS); idle()
        act.openSheet(AlarmEditor(act, null)); idle()
        shoot("alarm-new")
    }

    @Test fun citySearch() {
        act.show(MainActivity.TAB_CLOCK); idle()
        val sheet = CitySheet(act); act.openSheet(sheet); idle()
        fun find(v: View): EditText? = if (v is EditText) v else if (v is ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) } else null
        find(act.window.decorView)!!.setText("scranton"); idle()
        shoot("city-scranton")
        find(act.window.decorView)!!.setText("springfield"); idle()
        shoot("city-springfield")
    }
}
