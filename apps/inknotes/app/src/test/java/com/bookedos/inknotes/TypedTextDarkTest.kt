// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import com.bookedos.inknotes.data.Library
import com.bookedos.inknotes.data.Page
import com.bookedos.inknotes.ui.Design
import com.bookedos.inknotes.ui.NoteActivity
import com.bookedos.inknotes.ui.NoteCanvasView
import org.junit.After
import org.junit.Assert.assertEquals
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
 * Typed words on a dark note (2026-11-18: "in dark mode when you type a word, it vanishes. I think maybe it's
 * just black"). The words were drawn onto the page in the palette's ink, white on a dark note, and the page is drawn
 * black on white and shown inverted: white on white, then black on black. They must show while typing and after, in
 * both palettes, and the saved page must stay black on white.
 *
 * Writes build/screens/typed-{light,dark}-{typing,done}.png for a look.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-port-340dpi")
class TypedTextDarkTest {

    @After fun restorePalette() = Design.setDark(false)

    @Test @Config(qualifiers = "w595dp-h790dp-port-notnight-340dpi") fun light() = run("light", dark = false)
    @Test @Config(qualifiers = "w595dp-h790dp-port-night-340dpi") fun dark() = run("dark", dark = true)

    private fun idle(decor: View) = repeat(3) {
        decor.measure(View.MeasureSpec.makeMeasureSpec(1264, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 1264, 1680)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shot(decor: View, name: String): IntArray {
        idle(decor)
        val bmp = Bitmap.createBitmap(1264, 1680, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File("build/screens").mkdirs()
        File("build/screens/$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return IntArray(1264 * 1680).also { bmp.getPixels(it, 0, 1264, 0, 0, 1264, 1680) }
    }

    private fun field(a: Any, name: String): Any? =
        NoteActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(a)

    private fun find(v: View, cls: Class<*>): View? {
        if (cls.isInstance(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), cls)?.let { return it }
        return null
    }

    /** Pixels in the box (decor coordinates) as light as the palette's ink would show: white on dark, black on light. */
    private fun inkIn(px: IntArray, l: Int, t: Int, r: Int, b: Int, dark: Boolean): Int {
        var n = 0
        for (y in t.coerceAtLeast(0) until b.coerceAtMost(1680)) for (x in l.coerceAtLeast(0) until r.coerceAtMost(1264)) {
            val g = px[y * 1264 + x] and 0xFF
            if (if (dark) g > 180 else g < 75) n++
        }
        return n
    }

    private fun run(name: String, dark: Boolean) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val nb = Library(ctx).create("Typed")
        val act = Robolectric.buildActivity(NoteActivity::class.java,
            Intent(ctx, NoteActivity::class.java).putExtra(NoteActivity.EXTRA_NOTEBOOK, nb.id)).setup().get()
        assertEquals("the palette follows the theme", dark, Design.dark)
        val decor = act.window.decorView
        idle(decor)
        val canvas = field(act, "canvas") as NoteCanvasView
        val loc = IntArray(2).also { canvas.getLocationInWindow(it) }

        // a tap in text mode opens the editor where the words go
        val docX = 120f; val docY = 300f
        NoteActivity::class.java.getDeclaredMethod("openTextEditor", java.lang.Long::class.java, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(act, null, docX, docY)
        idle(decor)
        val editor = find(decor, EditText::class.java) as EditText
        editor.setText("Hello there")
        editor.setSelection(editor.text.length)
        val typing = shot(decor, "typed-$name-typing")
        val el = IntArray(2).also { editor.getLocationInWindow(it) }
        val whileTyping = inkIn(typing, el[0], el[1], el[0] + editor.width, el[1] + editor.height, dark)

        NoteActivity::class.java.getDeclaredMethod("commitEditor").apply { isAccessible = true }.invoke(act)
        val done = shot(decor, "typed-$name-done")
        val page = field(act, "page") as Page
        val box = page.texts.single()
        val r = canvas.docToView(box.bounds())
        val afterCommit = inkIn(done, loc[0] + r.left.toInt(), loc[1] + r.top.toInt(), loc[0] + r.right.toInt() + 1, loc[1] + r.bottom.toInt() + 1, dark)
        val blankCanvas = inkIn(done, loc[0] + 20, loc[1] + canvas.height - 200, loc[0] + 20 + r.width().toInt(), loc[1] + canvas.height - 200 + r.height().toInt(), dark)
        assertTrue("words visible while typing ($whileTyping px)", whileTyping > 150)
        assertTrue("words visible on the page after ($afterCommit px against $blankCanvas on bare paper)", afterCommit > 150 && afterCommit > blankCanvas * 4)

        // the saved page is light whatever the palette: dark words on white
        val out = Bitmap.createBitmap(632, 840, Bitmap.Config.ARGB_8888)
        com.bookedos.inknotes.data.PageExport.draw(Canvas(out), page, 632, 840, withTemplate = false)
        val ex = IntArray(632 * 840).also { out.getPixels(it, 0, 632, 0, 0, 632, 840) }
        assertTrue("export: dark words on white", ex.count { (it and 0xFF) < 75 } > 100 && ex.count { (it and 0xFF) > 200 } > ex.size / 2)
    }
}
