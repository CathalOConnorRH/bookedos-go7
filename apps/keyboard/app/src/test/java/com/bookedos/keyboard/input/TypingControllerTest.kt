// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.input

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import com.bookedos.keyboard.layout.Board
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The typing logic against an in-memory field (Robolectric: the platform's ICU does the clusters). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TypingControllerTest {

    private var clock = 10_000L
    private val lookups = mutableListOf<Pair<Int, String>>()
    private val predicts = mutableListOf<Pair<Int, NextContext>>()
    private var shown: SuggestionResult? = null
    private var shiftChanges = 0
    private var boardChanges = 0

    private val host = object : TypingController.Host {
        override fun now() = clock
        override fun shiftChanged() { shiftChanges++ }
        override fun boardChanged() { boardChanges++ }
        override fun lookUp(seq: Int, word: String) { lookups += seq to word }
        override fun showSuggestions(result: SuggestionResult?) { shown = result }
        override fun predict(seq: Int, context: NextContext) { predicts += seq to context }
    }

    private lateinit var c: TypingController
    private lateinit var ed: FakeEditor

    private val text = FieldInfo(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, autoCaps = true)

    private fun start(field: FieldInfo = text, initial: String = "", settings: TypingSettings = TypingSettings()) {
        ed = FakeEditor(initial)
        c = TypingController(host)
        ed.onSelection = { a, b, cs, ce -> c.onSelection(a, b, cs, ce) }
        c.start(ed, field, settings, initial.length)
    }

    private fun type(s: String) { for (ch in s) { clock += 120; if (ch == ' ') c.onSpace() else c.onChar(ch.toString()) } }

    /** The last lookup answered as the word list would, with [fix] as the autocorrection. */
    private fun answer(words: List<String>, fix: String?) { val (seq, w) = lookups.last(); c.onSuggestions(SuggestionResult(seq, w, words, fix)) }

    /** The last next-word request answered as the table would. */
    private fun answerNext(words: List<String>) = c.onPredictions(predicts.last().first, words)

    @Before fun setUp() { start() }

    @Test fun lettersComposeAndSpaceCommits() {
        type("hello")
        assertEquals("Hello", ed.composing)          // the sentence's first letter is a capital
        type(" ")
        assertEquals("Hello ", ed.toString())
        assertNull(ed.composing)
    }

    @Test fun capitalsAfterASentence() {
        type("hi. there")
        assertEquals("Hi. There", ed.toString())
    }

    @Test fun shiftOneShotAndLock() {
        c.onShift()                                   // the automatic capital is taken off
        type("a")
        c.onShift(); type("b")                        // one shot
        clock += 1000; c.onShift(); clock += 100; c.onShift()   // a double tap locks
        type("cd")
        assertEquals("aBCD", ed.composing)
        assertEquals(ShiftMode.LOCKED, c.shift.mode)
    }

    @Test fun backspaceInsideAndOutsideAWord() {
        type("abc")
        c.onBackspace(false)
        assertEquals("Ab", ed.composing)
        type(" x")
        c.onBackspace(false); c.onBackspace(false)    // the x, then the space
        assertEquals("Ab", ed.toString())
    }

    @Test fun backspaceOnAnEmptyFieldSendsTheKey() {
        c.onBackspace(false)
        assertEquals(listOf(KeyEvent.KEYCODE_DEL), ed.keys)
    }

    @Test fun deletionNeverSplitsACharacter() {
        val cases = listOf("a👍", "aé", "a🇺🇸", "a👨‍👩‍👧", "a1️⃣")
        for (s in cases) {
            start(text.copy(suggestions = false), initial = s)
            c.onBackspace(false)
            assertEquals("deleting the last character of ${s.length} units", "a", ed.toString())
        }
    }

    @Test fun deletingASelectionTakesTheSelection() {
        start(initial = "one two")
        ed.select(4, 7)
        c.onBackspace(false)
        assertEquals("one ", ed.toString())
    }

    @Test fun autocorrectionAndItsUndo() {
        type("teh")
        answer(listOf("the", "ten"), "the")
        type(" ")
        assertEquals("The ", ed.toString())
        c.onBackspace(false)                          // takes the correction back: as typed, still composed, no space
        assertEquals("Teh", ed.toString())
        assertEquals("Teh", ed.composing)
    }

    @Test fun aStaleAnswerIsDropped() {
        type("te")
        val stale = lookups.last()
        type("h")
        c.onSuggestions(SuggestionResult(stale.first, stale.second, listOf("ten"), "ten"))
        assertNull(shown)
        type(" ")
        assertEquals("Teh ", ed.toString())           // no answer for "teh" yet: what was typed goes in
    }

    @Test fun autocorrectionOffKeepsTheWord() {
        start(settings = TypingSettings(autocorrect = false))
        type("teh")
        answer(listOf("the"), "the")
        type(" ")
        assertEquals("Teh ", ed.toString())
    }

    @Test fun doubleSpaceMakesAPeriod() {
        type("word  ")
        assertEquals("Word. ", ed.toString())
        type("next")
        assertEquals("Word. Next", ed.toString())
    }

    @Test fun doubleSpaceNeedsTwoQuickSpaces() {
        type("word "); clock += 3000; c.onSpace()
        assertEquals("Word  ", ed.toString())
    }

    @Test fun punctuationTakesThePlaceOfAPickedWordsSpace() {
        type("hel")
        c.onPick("hello")
        type(",")
        assertEquals("hello, ", ed.toString())
    }

    @Test fun enterInAMultiLineField() {
        start(text.copy(multiLine = true))
        type("a"); c.onEnter()
        assertEquals("A\n", ed.toString())
    }

    @Test fun enterRunsTheFieldsAction() {
        start(text.copy(enter = EnterKind.SEARCH, actionId = EditorInfo.IME_ACTION_SEARCH))
        type("cats"); c.onEnter()
        assertEquals("Cats", ed.toString())
        assertEquals(listOf(EditorInfo.IME_ACTION_SEARCH), ed.actions)
    }

    @Test fun enterInAOneLineFieldWithNoActionSendsTheKey() {
        type("x"); c.onEnter()
        assertEquals(listOf(KeyEvent.KEYCODE_ENTER), ed.keys)
    }

    @Test fun aPasswordIsNeverComposedNorLookedUp() {
        start(FieldInfo(password = true, suggestions = false, autoCorrect = false, inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        type("secret")
        assertEquals("secret", ed.toString())
        assertNull(ed.composing)
        assertTrue(lookups.isEmpty())
    }

    @Test fun movingTheCursorLeavesTheWordAsTyped() {
        start(initial = "abc ")
        type("de")
        ed.moveCursor(1)
        assertNull(ed.composing)
        assertEquals("abc de", ed.toString())
        assertEquals("", c.composing)
    }

    @Test fun aSpaceAfterSymbolsGoesBackToTheLetters() {
        c.onBoard(Board.SYMBOLS)
        type("1 ")
        assertEquals(Board.LETTERS, c.board)
    }

    @Test fun rapidTypingLosesNothing() {
        start(text.copy(autoCaps = false))
        val s = "the quick brown fox jumps over the lazy dog ".repeat(5)
        for (ch in s) { clock += 40; if (ch == ' ') c.onSpace() else c.onChar(ch.toString()) }
        assertEquals(s, ed.toString())
    }

    @Test fun aRestartWithAWordInProgressLeavesItAsTyped() {
        // the service starts again in the same field after a configuration change, with no finish between
        type("hel")
        assertEquals("Hel", ed.composing)
        c.start(ed, text, TypingSettings(), 3)
        assertNull("the word is no longer being composed", ed.composing)
        type("x")
        assertEquals("the next key adds to it, it does not take its place", "Helx", ed.toString())
    }

    @Test fun shiftBeforeEachOfTwoCapitalsDoesNotLockCapitals() {
        start(text.copy(autoCaps = false))
        c.onShift(); clock += 120; c.onChar("u")
        clock += 120; c.onShift(); clock += 120; c.onChar("s")      // the second tap comes 240 ms after the first
        clock += 120; c.onChar("a")
        assertEquals("USa", ed.composing)
        assertEquals(ShiftMode.OFF, c.shift.mode)
    }

    @Test fun anApostropheStartingAWordIsAQuoteMark() {
        start(text.copy(autoCaps = false))
        type("'tis")
        assertEquals("'tis", ed.toString())
        assertEquals("tis", ed.composing)
    }

    // ------------------------------------------------------------------ the words likely to come next

    @Test fun aSpaceAfterAWordAsksForTheNextWords() {
        type("good ")
        assertEquals(NextContext("Good", false, false, previousOpensSentence = true), predicts.last().second)
    }

    @Test fun anEmptyFieldOffersSentenceStartsWithTheirCapital() {
        assertEquals(NextContext(null, true, false), predicts.last().second)
        answerNext(listOf("I", "the", "it"))
        assertEquals(listOf("I", "The", "It"), shown?.words)
    }

    @Test fun pickingANextWordTypesItAndAsksAgain() {
        start(initial = "Have a ")
        assertEquals(NextContext("a", false, false, before = "Have"), predicts.last().second)
        answerNext(listOf("good", "great", "nice"))
        assertEquals(listOf("good", "great", "nice"), shown?.words)
        c.onPick("good")
        assertEquals("Have a good ", ed.toString())
        assertEquals(NextContext("good", false, false, before = "a"), predicts.last().second)
    }

    @Test fun punctuationAfterAPickedWordTakesTheSpaceAndAsksAfterIt() {
        start(initial = "Have a ")
        answerNext(listOf("good"))
        c.onPick("good")
        type(",")
        assertEquals("Have a good, ", ed.toString())
        assertEquals(NextContext(null, false, true), predicts.last().second)
    }

    @Test fun aLetterTakesThemAwayWhenSuggestionsAreOff() {
        start(settings = TypingSettings(suggestions = false))
        answerNext(listOf("I", "the", "it"))
        assertEquals(listOf("I", "The", "It"), shown?.words)
        type("t")
        assertNull(shown)
        assertEquals("T", ed.toString())
    }

    @Test fun anAnswerForAPlaceTheCursorHasLeftIsDropped() {
        start(initial = "Have a ")
        val stale = predicts.last().first
        type("g")
        c.onPredictions(stale, listOf("good"))
        assertTrue(shown?.words?.contains("good") != true)
    }

    @Test fun shiftRecasesTheStrip() {
        start(initial = "Have a ")
        answerNext(listOf("good"))
        assertEquals(listOf("good"), shown?.words)
        clock += 1000; c.onShift()
        assertEquals(listOf("Good"), shown?.words)
    }

    @Test fun passwordsAndTheSettingOffGetNone() {
        predicts.clear()
        start(field = FieldInfo(password = true, suggestions = false, autoCorrect = false))
        type("abc ")
        assertTrue(predicts.isEmpty())
        start(settings = TypingSettings(predictions = false))
        type("good ")
        assertTrue(predicts.isEmpty())
    }

    @Test fun insideAWordNothingIsAsked() {
        predicts.clear()
        start(initial = "Hello wor")
        assertTrue(predicts.isEmpty())
    }
}
