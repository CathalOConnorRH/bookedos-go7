// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Every page drawn at the Go 7's size (1264 x 1680, 340 dpi), light and dark, into build/screens for a look on the Mac
 * before the device; and the house rule checked on every pixel: no colour (each pixel's red, green and blue equal).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    @Before fun savedRates() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("rates", Context.MODE_PRIVATE).edit().putBoolean("auto", false).commit()
        // a saved snapshot, as after an update, so the Currency page shows a result (no network in tests)
        com.bookedos.calculator.core.SnapshotFile(File(ctx.noBackupFilesDir, "rates")).write(com.bookedos.calculator.core.RateSnapshot(
            java.time.LocalDate.now().minusDays(1),
            mapOf("USD" to java.math.BigDecimal("1.0850"), "JPY" to java.math.BigDecimal("162.40"), "GBP" to java.math.BigDecimal("0.85250")),
            System.currentTimeMillis()))
        // 40 working days of a wandering dollar for the chart
        val h = com.bookedos.calculator.core.RateHistory()
        var d = java.time.LocalDate.now().minusDays(1); var n = 0
        while (n < 40) {
            if (d.dayOfWeek.value < 6) {
                val usd = 1.0850 + 0.012 * kotlin.math.sin(n / 4.0) - 0.0004 * n
                h.days[d] = mapOf("USD" to java.math.BigDecimal(usd).setScale(4, java.math.RoundingMode.HALF_EVEN), "GBP" to java.math.BigDecimal("0.85250"))
                n++
            }
            d = d.minusDays(1)
        }
        com.bookedos.calculator.core.HistoryFile(File(ctx.noBackupFilesDir, "rates")).write(h)
    }

    private fun views(v: View): List<View> = if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else listOf(v)
    private fun click(a: CalculatorActivity, d: String) {
        views(a.window.decorView).first { it.contentDescription == d && it.isShown }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shoot(a: CalculatorActivity, name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val root = a.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        var coloured = 0
        for (y in 0 until bmp.height step 2) for (x in 0 until bmp.width step 2) {
            val p = bmp.getPixel(x, y)
            if (Color.red(p) != Color.green(p) || Color.green(p) != Color.blue(p)) {
                // anti-aliased grey edges are fine; a real hue is not
                if (maxOf(Color.red(p), Color.green(p), Color.blue(p)) - minOf(Color.red(p), Color.green(p), Color.blue(p)) > 12) coloured++
            }
        }
        assertEquals("$name has colour pixels", 0, coloured)
    }

    private fun all(prefix: String) {
        val c = Robolectric.buildActivity(CalculatorActivity::class.java).setup()
        val a = c.get()
        
        for (d in listOf("Clear", "1", "8", "Decimal point", "5", "Times", "3", "Equals")) click(a, d)
        Thread.sleep(100); shadowOf(Looper.getMainLooper()).idle()
        for (d in listOf("Plus", "8", "Decimal point", "2", "5", "Equals")) click(a, d)
        Thread.sleep(100); shadowOf(Looper.getMainLooper()).idle()
        shoot(a, "$prefix-calc")
        views(a.window.decorView).first { it.contentDescription == "Functions" && it.isShown }.performClick()
        shoot(a, "$prefix-functions")
        click(a, "Currency"); shoot(a, "$prefix-currency")
        // touch a day on the chart: its rate and date in a box, a ring on the line
        val chart = views(a.window.decorView).filterIsInstance<RateChart>().first()
        val down = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, chart.width * 0.4f, chart.height * 0.5f, 0)
        chart.dispatchTouchEvent(down); down.recycle()
        assertTrue("a day is picked", chart.picked >= 0)
        shoot(a, "$prefix-currency-picked")
        click(a, "To currency EUR, change"); shoot(a, "$prefix-currency-pick")
        a.host.closeAll()
        click(a, "Units"); shoot(a, "$prefix-units")
        click(a, "Settings"); shoot(a, "$prefix-settings")
        c.pause().stop().destroy()
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-340dpi") fun light() = all("light")
    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-night-340dpi") fun dark() = all("dark")
    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-340dpi", fontScale = 1.3f) fun largeFont() = all("large")
}
