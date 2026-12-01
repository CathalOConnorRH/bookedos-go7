// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import java.io.File

/**
 * Pictures of views for looking at, from tests that run with @GraphicsMode(NATIVE): each is drawn at the Boox Go 7's
 * size (1264 x 1680 px) or its own, onto paper, and written to app/build/shots/<name>.png.
 */
object Shots {
    val dir: File get() = File(System.getProperty("user.dir"), "build/shots").also { it.mkdirs() }

    /** Lays [v] out at [w] x [h] (height WRAP when [h] is 0) and draws it over [paper]. */
    fun save(v: View, name: String, w: Int = 1264, h: Int = 1680, paper: Int = Color.WHITE): File {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            if (h > 0) View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY) else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bm = Bitmap.createBitmap(v.measuredWidth.coerceAtLeast(1), v.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bm); c.drawColor(paper); v.draw(c)
        return File(dir, "$name.png").also { f -> f.outputStream().use { bm.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
}
