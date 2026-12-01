// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.bookedos.keyboard.layout.Board
import com.bookedos.keyboard.layout.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogicTest {

    // ---------------------------------------------------------------- shift

    @Test fun shiftTapDoubleTapAndOff() {
        val s = ShiftState()
        s.tap(1000); assertEquals(ShiftMode.ONE_SHOT, s.mode)
        s.tap(1200); assertEquals(ShiftMode.LOCKED, s.mode)
        s.afterChar(); assertEquals(ShiftMode.LOCKED, s.mode)          // a lock outlives letters
        s.tap(3000); assertEquals(ShiftMode.OFF, s.mode)
        s.tap(5000); s.afterChar(); assertEquals(ShiftMode.OFF, s.mode) // a one shot is spent by one letter
    }

    @Test fun aTapAfterALetterIsNotTheSecondOfADoubleTap() {
        val s = ShiftState()
        s.tap(1000); s.afterChar()
        s.tap(1250); assertEquals("a new one shot, not caps lock", ShiftMode.ONE_SHOT, s.mode)
        s.tap(1400); assertEquals("two taps in a row still lock", ShiftMode.LOCKED, s.mode)
    }

    @Test fun theFieldsCapitalsNeverTouchALock() {
        val s = ShiftState()
        s.auto(true); assertTrue(s.automatic); assertEquals(ShiftMode.ONE_SHOT, s.mode)
        s.auto(false); assertEquals(ShiftMode.OFF, s.mode)
        s.tap(1000); s.tap(1100); s.auto(false); assertEquals(ShiftMode.LOCKED, s.mode)
        val t = ShiftState(); t.tap(1000); t.auto(false); assertEquals("a shot the hand set stays", ShiftMode.ONE_SHOT, t.mode)
    }

    // ---------------------------------------------------------------- clusters

    @Test fun clusterLengths() {
        assertEquals(0, TextOps.lastClusterLength(""))
        assertEquals(1, TextOps.lastClusterLength("abc"))
        assertEquals(2, TextOps.lastClusterLength("x👍"))                                  // thumbs up
        assertEquals(2, TextOps.lastClusterLength("xé"))                                       // e + combining acute
        assertEquals(4, TextOps.lastClusterLength("x🇺🇸"))                      // a flag
        assertEquals(8, TextOps.lastClusterLength("x👨‍👩‍👧")) // a family
        assertEquals(4, TextOps.lastClusterLength("x👍🏽"))                      // with a skin tone
        assertEquals(3, TextOps.lastClusterLength("x1️⃣"))                                 // a keycap
        assertEquals(2, TextOps.lastClusterLength("x\r\n"))
    }

    @Test fun wordCharacters() {
        assertTrue(TextOps.isWordChar("a")); assertTrue(TextOps.isWordChar("É")); assertTrue(TextOps.isWordChar("'"))
        assertFalse(TextOps.isWordChar("1")); assertFalse(TextOps.isWordChar(".")); assertFalse(TextOps.isWordChar(""))
    }

    // ---------------------------------------------------------------- repeat

    @Test fun backspaceRepeatSpeedsUpToAFloor() {
        assertEquals(KeyRepeat.FIRST_MS, KeyRepeat.delayBefore(1))
        val d = (2..40).map(KeyRepeat::delayBefore)
        assertTrue(d.zipWithNext().all { (a, b) -> b <= a })
        assertTrue(d.last() >= 40)
    }

    // ---------------------------------------------------------------- fields

    private fun info(type: Int, options: Int = 0) = EditorInfo().apply { inputType = type; imeOptions = options }

    @Test fun passwordFields() {
        for (v in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) {
            val f = FieldInfo.from(info(InputType.TYPE_CLASS_TEXT or v))
            assertTrue(f.password); assertFalse(f.suggestions); assertFalse(f.autoCorrect); assertFalse(f.autoCaps)
            assertEquals(Variant.PASSWORD, f.variant)
        }
        val pin = FieldInfo.from(info(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertTrue(pin.password); assertEquals(Board.NUMBER, pin.board)
    }

    @Test fun emailUrlAndNames() {
        assertEquals(Variant.EMAIL, FieldInfo.from(info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)).variant)
        val url = FieldInfo.from(info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI))
        assertEquals(Variant.URL, url.variant); assertFalse(url.suggestions)
        val name = FieldInfo.from(info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME or InputType.TYPE_TEXT_FLAG_CAP_WORDS))
        assertTrue(name.suggestions); assertFalse(name.autoCorrect); assertTrue(name.autoCaps)
        assertFalse(FieldInfo.from(info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)).suggestions)
    }

    @Test fun numbersAndPhones() {
        val n = FieldInfo.from(info(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL))
        assertEquals(Board.NUMBER, n.board); assertTrue(n.signed); assertTrue(n.decimal); assertFalse(n.suggestions)
        assertEquals(Board.PHONE, FieldInfo.from(info(InputType.TYPE_CLASS_PHONE)).board)
        assertEquals(Board.SYMBOLS, FieldInfo.from(info(InputType.TYPE_CLASS_DATETIME)).board)
        assertTrue(FieldInfo.from(info(InputType.TYPE_NULL)).raw)
    }

    @Test fun enterFollowsTheField() {
        assertEquals(EnterKind.SEARCH, FieldInfo.from(info(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH)).enter)
        assertEquals(EnterKind.SEND, FieldInfo.from(info(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEND)).enter)
        assertEquals(EnterKind.NEXT, FieldInfo.from(info(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_NEXT)).enter)
        assertEquals(EnterKind.DONE, FieldInfo.from(info(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_DONE)).enter)
        val multi = FieldInfo.from(info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, EditorInfo.IME_ACTION_UNSPECIFIED))
        assertEquals(EnterKind.NEWLINE, multi.enter); assertTrue(multi.multiLine)
        val noAction = FieldInfo.from(info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION))
        assertEquals(EnterKind.NEWLINE, noAction.enter)
        val custom = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; actionLabel = "Post"; actionId = 42; imeOptions = EditorInfo.IME_ACTION_DONE }
        assertEquals(42, FieldInfo.from(custom).actionId)
    }
}
