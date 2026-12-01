// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.render

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.view.ViewGroup
import com.bookedos.keyboard.input.KeyRepeat
import com.bookedos.keyboard.layout.Geometry
import com.bookedos.keyboard.layout.Key
import com.bookedos.keyboard.layout.KeyKind
import com.bookedos.keyboard.layout.Layout
import com.bookedos.keyboard.layout.LayoutOptions
import com.bookedos.keyboard.layout.Layouts
import com.bookedos.keyboard.layout.PlacedKey
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The keyboard view's touch handling, with real MotionEvents on a view attached to a window (Robolectric). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardViewTest {

    private val width = 1264
    private val letters = Layouts.letters(LayoutOptions())
    private val symbols = Layouts.symbols(LayoutOptions())

    private lateinit var view: KeyboardView
    private val typed = mutableListOf<String>()
    private var backspaces = 0
    private var repeats = 0

    // What the service does with a key that switches the board: the view gets the other layout at once.
    private val actions = object : KeyboardView.Actions {
        override fun onKey(key: Key) {
            typed += if (key.kind == KeyKind.CHAR) key.text else key.kind.name
            when (key.kind) {
                KeyKind.TO_SYMBOLS -> view.setLayout(symbols)
                KeyKind.TO_LETTERS -> view.setLayout(letters)
                else -> {}
            }
        }
        override fun onBackspace(repeat: Boolean) { if (repeat) repeats++ else backspaces++ }
        override fun onAlternate(text: String) { typed += text }
        override fun onPick(slot: Int) {}
        override fun onSpaceHeld() {}
        override fun canSwitchInputMethod() = false
    }

    @Before fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        view = KeyboardView(activity).also { it.actions = actions }
        view.setLayout(letters)
        activity.setContentView(view, ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    // ---------------------------------------------------------------- fingers

    private val touches = LinkedHashMap<Int, Pair<Float, Float>>()
    private var downTime = 0L

    private fun fingerDown(id: Int, at: Pair<Float, Float>) {
        if (touches.isEmpty()) downTime = SystemClock.uptimeMillis()
        touches[id] = at
        val index = touches.keys.indexOf(id)
        send(if (touches.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
    }

    private fun fingerUp(id: Int) {
        val index = touches.keys.indexOf(id)
        send(if (touches.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
        touches.remove(id)
    }

    private fun send(action: Int) {
        val props = touches.keys.map { id -> MotionEvent.PointerProperties().also { it.id = id; it.toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
        val coords = touches.values.map { (x, y) -> MotionEvent.PointerCoords().also { it.x = x; it.y = y; it.pressure = 1f; it.size = 1f } }.toTypedArray()
        val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, props.size, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        view.dispatchTouchEvent(e)
        e.recycle()
    }

    /** The middle of a key, where the view puts it (the same geometry the view asks for). */
    private fun centerOf(layout: Layout, match: (PlacedKey) -> Boolean): Pair<Float, Float> {
        val density = view.resources.displayMetrics.density
        val k = Geometry.place(layout, width, density, landscape = false, heightScale = 1f, strip = true, bottomInsetPx = 0).keys.first(match)
        return k.box.centerX() to k.box.centerY()
    }

    private fun letter(c: String) = centerOf(letters) { it.key.text == c }
    private fun symbolsKey() = centerOf(letters) { it.key.kind == KeyKind.TO_SYMBOLS }
    private fun backspaceKey() = centerOf(letters) { it.key.kind == KeyKind.BACKSPACE }

    private fun idle(ms: Long) = shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    // ---------------------------------------------------------------- the basics, so the cases below stand on something

    @Test fun aTapTypesTheKeyOnLift() {
        fingerDown(0, letter("q"))
        assertEquals(emptyList<String>(), typed)
        fingerUp(0)
        assertEquals(listOf("q"), typed)
    }

    @Test fun rollingTapsTypeEachKeyOnceInOrder() {
        fingerDown(0, letter("q")); fingerDown(1, letter("w"))
        assertEquals("the first key is typed as the second lands", listOf("q"), typed)
        fingerUp(0); fingerUp(1)
        assertEquals(listOf("q", "w"), typed)
    }

    @Test fun backspaceRepeatsWhileHeldAndStopsOnLift() {
        fingerDown(0, backspaceKey())
        assertEquals(1, backspaces)
        idle(KeyRepeat.FIRST_MS + 10)
        assertEquals(1, repeats)
        fingerUp(0)
        idle(3000)
        assertEquals(1, repeats)
    }

    @Test fun hidingTheKeyboardStopsABackspaceRepeat() {
        fingerDown(0, backspaceKey())
        idle(KeyRepeat.FIRST_MS + 10)
        assertEquals(1, repeats)
        view.cancelAll()                  // what the service does when the keyboard is hidden
        idle(3000)
        assertEquals(1, repeats)
    }

    // ---------------------------------------------------------------- a layout still to be laid out

    @Test fun aLiftIsHeardWhileTheViewWaitsToBeLaidOutAgain() {
        fingerDown(0, backspaceKey())
        idle(KeyRepeat.FIRST_MS + 10)
        assertEquals(1, repeats)
        view.setHeightScale(1.1f)         // the placement is dropped until the next frame measures the view
        fingerUp(0)
        val before = repeats
        idle(3000)
        assertEquals("the lift stops the repeat", before, repeats)
    }

    @Test fun theNextKeyLandsOnTheBoardTheLastOneSwitchedTo() {
        fingerDown(0, symbolsKey()); fingerUp(0)    // typed on lift: the board changes, no frame has laid it out yet
        fingerDown(0, letter("q")); fingerUp(0)     // the same place is "1" on the symbols board
        assertEquals(listOf("TO_SYMBOLS", "1"), typed)
    }

    @Test fun aFingerRollingOntoTheKeyAfterABoardSwitchIsOnTheNewBoard() {
        fingerDown(0, symbolsKey())
        fingerDown(1, letter("q"))                  // ?123 is typed now, so this finger is on the symbols board
        idle(50)                                    // a frame lays the new board out while the finger is down
        fingerUp(0); fingerUp(1)
        assertEquals(listOf("TO_SYMBOLS", "1"), typed)
    }

    @Test fun aBoardOfAnotherHeightIsNotGuessedAt() {
        // with the number row the letters are one row taller than the symbols: until the view is laid out again a
        // finger cannot be placed on the new board, and it types nothing rather than a key of another row
        view.setLayout(Layouts.letters(LayoutOptions(numberRow = true)))
        idle(50)
        val tall = Geometry.place(Layouts.letters(LayoutOptions(numberRow = true)), width, view.resources.displayMetrics.density, false, 1f, true, 0)
        val toSymbols = tall.keys.first { it.key.kind == KeyKind.TO_SYMBOLS }
        fingerDown(0, toSymbols.box.centerX() to toSymbols.box.centerY()); fingerUp(0)
        fingerDown(0, letter("q")); fingerUp(0)
        assertEquals(listOf("TO_SYMBOLS"), typed)
        idle(50)
        fingerDown(0, letter("q")); fingerUp(0)
        assertEquals("laid out again, it types", listOf("TO_SYMBOLS", "1"), typed)
    }

    @Test fun aBoardSwitchWithSeveralFingersDownDropsThemWithoutAFault() {
        fingerDown(1, backspaceKey())               // held, acted at the press
        fingerDown(0, symbolsKey())                 // the lowest id and not yet typed
        fingerDown(2, letter("a"))                  // ?123 is typed, the board changes and every finger is dropped
        assertEquals(listOf("TO_SYMBOLS"), typed)
        fingerUp(2); fingerUp(0); fingerUp(1)
        idle(3000)
        assertEquals("the dropped Backspace repeats no more", 0, repeats)
    }

    // ---------------------------------------------------------------- drawing

    @Test fun everyBoardDrawsEveryLabel() {
        val bmp = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
        for (l in listOf(letters, symbols)) {
            view.setLayout(l)
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val canvas = Canvas(bmp)
            view.draw(canvas)
            val labels = l.rows.sumOf { r -> r.keys.count { it.kind == KeyKind.CHAR || it.kind == KeyKind.TO_SYMBOLS || it.kind == KeyKind.TO_LETTERS || it.kind == KeyKind.TO_MORE_SYMBOLS } }
            assertEquals("${l.board} labels drawn", labels, shadowOf(canvas).textHistoryCount)
        }
    }
}
