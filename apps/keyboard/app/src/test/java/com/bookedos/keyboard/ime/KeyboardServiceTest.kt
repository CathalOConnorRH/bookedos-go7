// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.ime

import android.content.res.Configuration
import android.os.HandlerThread
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import com.bookedos.keyboard.layout.Key
import com.bookedos.keyboard.layout.KeyKind
import com.bookedos.keyboard.settings.Prefs
import com.bookedos.keyboard.settings.ThemeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the service holds and starts, against a real service object (Robolectric). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardServiceTest {

    private val field = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }


    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "timed out: $what" }
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun theWordListIsReadOnceHoweverOftenAFieldStartsOrTheLookChanges() {
        val c = Robolectric.buildService(KeyboardService::class.java).create()
        val s = c.get()
        repeat(3) { s.onStartInputView(field, false); s.onFinishInputView(false) }
        s.onCreateInputView(); s.onCreateInputView()                       // the view rebuilt, as for a new configuration
        Prefs(s).theme = ThemeChoice.DARK                                  // a theme change
        waitFor("the word list") { s.wordsReady }
        repeat(2) { s.onStartInputView(field, false) }
        Prefs(s).theme = ThemeChoice.LIGHT
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, s.wordListReads)
        c.destroy()
    }

    @Test fun noWordListIsReadForAPasswordOrWhenSuggestionsAndNextWordsAreOff() {
        val c = Robolectric.buildService(KeyboardService::class.java).create()
        val s = c.get()
        s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }, false)
        Prefs(s).suggestions = false
        Prefs(s).predictions = false
        s.onStartInputView(field, false)
        Thread.sleep(200); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, s.wordListReads)
        c.destroy()
    }

    @Test fun everyKeyIsHarmlessWithNoConnectionToAField() {
        // no field has started in this service, so there is no InputConnection: nothing may fault
        val c = Robolectric.buildService(KeyboardService::class.java).create()
        val s = c.get()
        s.onCreateInputView()
        for (kind in KeyKind.entries) s.onKey(Key(kind, "a"))
        s.onBackspace(true); s.onAlternate("é"); s.onPick(1); s.onSpaceHeld()
        s.onKeyDown(KeyEvent.KEYCODE_A, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
        s.onUpdateSelection(0, 0, 3, 3, 0, 3)
        s.onStartInputView(null, true)
        for (ch in "teh ") s.onKey(Key(if (ch == ' ') KeyKind.SPACE else KeyKind.CHAR, ch.toString()))
        s.onConfigurationChanged(Configuration(s.resources.configuration).apply { orientation = Configuration.ORIENTATION_LANDSCAPE })
        s.onFinishInputView(true); s.onFinishInput()
        c.destroy()
    }

    @Test fun destroyingTheServiceEndsItsSuggestionThread() {
        val c = Robolectric.buildService(KeyboardService::class.java).create()
        val thread = KeyboardService::class.java.getDeclaredField("thread").apply { isAccessible = true }.get(c.get()) as HandlerThread
        assertTrue(thread.isAlive)
        c.destroy()
        thread.join(10_000)
        assertFalse("the thread must not outlive the service", thread.isAlive)
    }
}
