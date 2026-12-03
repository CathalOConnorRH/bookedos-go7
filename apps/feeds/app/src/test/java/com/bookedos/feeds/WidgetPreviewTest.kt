// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The Widgets sheet's previews, drawn by the widgets' own code (Widgets.views) on sample content, light and dark, at the
 * Go 7's density, into build/previews. tools/feeds/widget-previews.sh copies them into res/drawable(-night)-nodpi, so a
 * preview always looks like the widget it adds. Sample text is invented.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi")
class WidgetPreviewTest {
    private val sample = Widgets.Content("Unread", 24, 9, 1795029300000L, listOf(
        "City council approves the new riverside bike path" to "Springfield Daily",
        "Astronomers spot a comet that will be visible in January" to "Night Sky Notes",
        "A quiet update makes old laptops feel new again" to "Field Notes",
        "The best cast iron pans, tested over three months" to "Kitchen Table",
        "Local library extends weekend hours starting Saturday" to "Springfield Daily"))

    @Test fun light() = render("")
    @Config(qualifiers = "w595dp-h738dp-port-night-340dpi") @Test fun dark() = render("-night")

    private fun render(suffix: String) {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Denver"))
        for ((name, headlines, wDp, hDp) in listOf(Quad("wprev_unread", false, 220, 100), Quad("wprev_headlines", true, 360, 280))) {
            val parent = FrameLayout(ctx)
            val v = Widgets.views(ctx, sample, headlines).apply(ctx, parent)
            val d = ctx.resources.displayMetrics.density
            val w = (wDp * d).toInt(); val h = (hDp * d).toInt()
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)   // transparent round the card's corners
            v.draw(Canvas(bmp))
            File("build/previews").apply { mkdirs() }.let { File(it, "$name$suffix.png").outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) } }
        }
    }

    private data class Quad(val a: String, val b: Boolean, val c: Int, val d: Int)
}
