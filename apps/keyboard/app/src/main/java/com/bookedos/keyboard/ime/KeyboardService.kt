// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.ime

import android.content.SharedPreferences
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import com.bookedos.keyboard.device.PanelSupport
import com.bookedos.keyboard.input.FieldInfo
import com.bookedos.keyboard.input.NextContext
import com.bookedos.keyboard.input.SuggestionResult
import com.bookedos.keyboard.input.TypingController
import com.bookedos.keyboard.layout.Board
import com.bookedos.keyboard.layout.Key
import com.bookedos.keyboard.layout.KeyKind
import com.bookedos.keyboard.layout.Layout
import com.bookedos.keyboard.layout.LayoutOptions
import com.bookedos.keyboard.layout.Layouts
import com.bookedos.keyboard.render.KeyboardView
import com.bookedos.keyboard.render.Palette
import com.bookedos.keyboard.settings.Prefs
import com.bookedos.keyboard.settings.ThemeChoice
import com.bookedos.keyboard.suggest.NextWords
import com.bookedos.keyboard.suggest.Suggester
import com.bookedos.keyboard.suggest.Suggestion
import com.bookedos.keyboard.suggest.WordList

/**
 * The input method. It wires the field (ConnectionPort) to the typing logic (TypingController) and the logic to the
 * view (KeyboardView); suggestions are looked up on a thread of their own, and the word list is read there the
 * first time a field wants them. It logs only its own state, never text.
 */
class KeyboardService : InputMethodService(), TypingController.Host, KeyboardView.Actions,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private lateinit var prefs: Prefs
    private val controller = TypingController(this)
    private var view: KeyboardView? = null
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("suggest").apply { start() }
    private val worker = Handler(thread.looper)
    @Volatile private var suggester: Suggester? = null
    @Volatile private var nextWords: NextWords? = null
    private var loading = false
    private var port: ConnectionPort? = null
    private val layouts = HashMap<Pair<Board, LayoutOptions>, Layout>()
    private val panel = PanelSupport.detect()

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        prefs.store.registerOnSharedPreferenceChangeListener(this)
        com.bookedos.keyboard.IconTheme.start(this)   // the launcher icon follows the theme while the keyboard runs
        getSystemService(InputManager::class.java)?.registerInputDeviceListener(devices, main)
        Log.i(TAG, "display: ${panel.description}${if (panel.managesRefresh) ", refresh managed there" else ""}")
    }

    override fun onDestroy() {
        prefs.store.unregisterOnSharedPreferenceChangeListener(this)
        getSystemService(InputManager::class.java)?.unregisterInputDeviceListener(devices)
        thread.quitSafely()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- the view

    override fun onCreateInputView(): View = KeyboardView(this).also { v ->
        v.actions = this
        view = v
        applyLook()
    }

    /**
     * Shown unless a real typing keyboard is attached. Android hides on-screen keyboards whenever its configuration
     * says a QWERTY keyboard is present, and on this build the display service's page-button device (booxos-buttons,
     * an internal virtual alphabetic keyboard, so that Kindle takes its keys) makes it say so all the time. A real one
     * is external (USB or Bluetooth); the system's "show on-screen keyboard" choice still wins when it is on.
     */
    override fun onEvaluateInputViewShown(): Boolean = super.onEvaluateInputViewShown() || !realKeyboardAttached()

    private fun realKeyboardAttached(): Boolean {
        val im = getSystemService(InputManager::class.java) ?: return false
        return im.inputDeviceIds.any { id ->
            val d = im.getInputDevice(id)
            d != null && !d.isVirtual && d.isExternal && d.isEnabled && d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
        }
    }

    private val devices = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = updateInputViewShown()
        override fun onInputDeviceRemoved(deviceId: Int) = updateInputViewShown()
        override fun onInputDeviceChanged(deviceId: Int) = updateInputViewShown()
    }

    /** Never the full-screen extract editor: in landscape the app's own field stays, as in portrait. */
    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun night(): Boolean = when (prefs.theme) {
        ThemeChoice.LIGHT -> false
        ThemeChoice.DARK -> true
        ThemeChoice.SYSTEM -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    /** The navigation bar's bottom inset for the display, ignoring whether it is showing: the keys' floor. */
    private fun navFloor(): Int = try {
        val wm = getSystemService(android.view.WindowManager::class.java)
        wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.navigationBars() or android.view.WindowInsets.Type.tappableElement()).bottom
    } catch (_: Exception) { 0 }

    private fun applyLook() {
        val v = view ?: return
        v.navFloor = navFloor()
        val dark = night()
        v.setPalette(Palette(dark))
        v.setHeightScale(prefs.heightPct / 100f)
        v.setStripShown(prefs.suggestions || prefs.predictions)
        v.feedback = prefs.feedback
        v.onPress = if (prefs.keyClick) ({ k -> click(k) }) else null
        // the window behind the keys, and the navigation handle drawn over it, in the keyboard's own colours
        window?.window?.let { w ->
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(v.palette.paper))
            w.insetsController?.setSystemBarsAppearance(if (dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        }
        v.setLayout(layoutFor(controller.board))
        v.setShift(controller.shift.mode)
        v.setEnterKind(controller.field.enter)
    }

    private val audio by lazy { getSystemService(android.media.AudioManager::class.java) }

    /**
     * The key click: the system's own key sounds (space, delete and enter have their own), quiet, on the system stream.
     * Played as the finger lands, so it answers at once while the glass catches up.
     */
    private fun click(k: com.bookedos.keyboard.layout.Key) {
        val fx = when (k.kind) {
            com.bookedos.keyboard.layout.KeyKind.SPACE -> android.media.AudioManager.FX_KEYPRESS_SPACEBAR
            com.bookedos.keyboard.layout.KeyKind.BACKSPACE -> android.media.AudioManager.FX_KEYPRESS_DELETE
            com.bookedos.keyboard.layout.KeyKind.ENTER -> android.media.AudioManager.FX_KEYPRESS_RETURN
            else -> android.media.AudioManager.FX_KEYPRESS_STANDARD
        }
        runCatching { audio?.playSoundEffect(fx, CLICK_VOLUME) }
    }

    private fun layoutFor(board: Board): Layout {
        val f = controller.field
        val o = LayoutOptions(numberRow = prefs.numberRow, variant = f.variant, signed = f.signed, decimal = f.decimal)
        return layouts.getOrPut(board to o) { Layouts.of(board, o) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLook()   // the system's dark theme or the orientation: drawn again, the field and its text untouched
        com.bookedos.keyboard.IconTheme.configChanged(this, newConfig)
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        layouts.clear()
        controller.updateSettings(prefs.typing())
        applyLook()
    }

    // ---------------------------------------------------------------- the field

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        lineTop = -1; lineBottom = -1
        try { currentInputConnection?.requestCursorUpdates(android.view.inputmethod.InputConnection.CURSOR_UPDATE_IMMEDIATE or android.view.inputmethod.InputConnection.CURSOR_UPDATE_MONITOR) } catch (_: Exception) {}
        val field = FieldInfo.from(info)
        val p = port ?: ConnectionPort(this).also { port = it }
        val cursor = if (info != null && info.initialSelStart >= 0 && info.initialSelStart == info.initialSelEnd) info.initialSelStart else -1
        controller.start(p, field, prefs.typing(), cursor)
        applyLook()
        if (field.suggestions && (prefs.suggestions || prefs.predictions)) loadWords()
    }

    /** Whether the keys are on screen, for the e-paper bridge: one byte in device-protected storage ("1" shown, "0" hidden),
     *  read at each touch. Window events alone missed a keyboard Android restored on wake, so keystrokes were taken for taps
     *  on the page (2026-10-25). */
    private fun reportShown(shown: Boolean) {
        // "1 <pid> <top>": the bridge treats a pid that is gone as unknown, and keeps its deferred page above <top>, the
        // keyboard window's top edge on screen (2026-10-26)
        val top = if (shown) view?.let { v -> val loc = IntArray(2); v.getLocationOnScreen(loc); if (v.height > 0) loc[1] else -1 } ?: -1 else -1
        val line = if (shown) "1 ${android.os.Process.myPid()} $top $lineTop $lineBottom" else "0 ${android.os.Process.myPid()}"
        try { java.io.File(createDeviceProtectedStorageContext().filesDir, "shown").writeText(line) } catch (_: Exception) {}
    }
    /** The line the cursor is on, in screen pixels, from the app's own text layout (CursorAnchorInfo): the bridge paints
     *  that line first while keys come. -1 until the app reports one; apps that do not support it leave it at -1. */
    private var lineTop = -1
    private var lineBottom = -1
    override fun onUpdateCursorAnchorInfo(info: android.view.inputmethod.CursorAnchorInfo?) {
        super.onUpdateCursorAnchorInfo(info)
        if (info == null || info.insertionMarkerFlags and android.view.inputmethod.CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION != 0 && info.insertionMarkerTop.isNaN()) return
        val t = info.insertionMarkerTop; val b = info.insertionMarkerBottom
        if (t.isNaN() || b.isNaN() || b <= t) return
        val pts = floatArrayOf(0f, t, 0f, b); info.matrix?.mapPoints(pts)
        val nt = pts[1].toInt(); val nb = pts[3].toInt()
        if (nt != lineTop || nb != lineBottom) { lineTop = nt; lineBottom = nb; if (isInputViewShown) reportShown(true) }
    }

    override fun onWindowShown() { super.onWindowShown(); reportShown(true); view?.postDelayed({ if (isInputViewShown) reportShown(true) }, 250) }
    override fun onWindowHidden() { super.onWindowHidden(); reportShown(false) }

    override fun onFinishInputView(finishingInput: Boolean) {
        view?.cancelAll()
        controller.finish()
        super.onFinishInputView(finishingInput)
    }

    override fun onFinishInput() {
        controller.finish()
        super.onFinishInput()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        controller.onSelection(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // a hardware keyboard typing into the field: whatever was being composed is left as typed first
        // (the keyboard's own keys go to the field through the InputConnection, never through here)
        if (event != null && !event.isSystem) controller.onHardwareKey()
        return super.onKeyDown(keyCode, event)
    }

    // ---------------------------------------------------------------- suggestions, off the input path

    /** Reads of the word list this service has started (once a life), and whether it is in: for the tests, which share
     *  one log with other services' threads. */
    internal var wordListReads = 0; private set
    internal val wordsReady: Boolean get() = suggester != null

    private fun loadWords() {
        if (suggester != null || loading) return
        loading = true
        wordListReads++
        worker.post {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val list = assets.open("dict/en.wl").use { WordList.load(it) }
                suggester = Suggester(list)
                Log.i(TAG, "word list: ${list.size} words in ${SystemClock.elapsedRealtime() - t0} ms")
                // the words likely to come next, built against this list; without it the strip still suggests completions
                try {
                    val n = assets.open("dict/en.ng").use { NextWords.load(it, list) }
                    nextWords = n
                    Log.i(TAG, "next words: ${n.size} keys")
                } catch (e: Exception) {
                    Log.w(TAG, "next-word table could not be read: ${e.javaClass.simpleName}")
                }
            } catch (e: Exception) {
                Log.w(TAG, "word list could not be read: ${e.javaClass.simpleName}")
            }
            main.post { loading = false; controller.refreshPredictions() }
        }
    }

    override fun lookUp(seq: Int, word: String) {
        val autocorrect = prefs.autocorrect && controller.field.autoCorrect
        worker.post {
            val s = suggester ?: return@post
            val words = s.suggest(word, 3)
            val fix = if (autocorrect) s.autocorrection(word) else null
            main.post { controller.onSuggestions(SuggestionResult(seq, word, words.map(Suggestion::text), fix)) }
        }
    }

    override fun predict(seq: Int, context: NextContext) {
        worker.post {
            val n = nextWords ?: return@post
            val words = n.after(context.previous, context.sentenceStart, context.afterComma, 3, context.before, context.previousOpensSentence)
            main.post { controller.onPredictions(seq, words) }
        }
    }

    /** The strip: the best word in the middle; with a correction pending, what was typed on the left to keep it. */
    private var stripWords: List<String> = emptyList()

    override fun showSuggestions(result: SuggestionResult?) {
        val v = view ?: return
        if (result == null || result.words.isEmpty() && result.autocorrection == null) { stripWords = emptyList(); v.setStrip(emptyList(), -1); return }
        val fix = result.autocorrection
        val slots = if (fix != null) {
            val rest = result.words.filter { !it.equals(fix, true) && !it.equals(result.word, true) }
            listOf(result.word, fix, rest.firstOrNull() ?: "")
        } else {
            val w = result.words
            listOf(w.getOrElse(1) { "" }, w.getOrElse(0) { "" }, w.getOrElse(2) { "" })
        }
        stripWords = slots
        v.setStrip(slots, if (fix != null) 1 else -1)
    }

    // ---------------------------------------------------------------- the view's actions

    override fun onKey(key: Key) {
        when (key.kind) {
            KeyKind.CHAR -> controller.onChar(key.text)
            KeyKind.SPACE -> controller.onSpace()
            KeyKind.ENTER -> controller.onEnter()
            KeyKind.SHIFT -> controller.onShift()
            KeyKind.BACKSPACE -> controller.onBackspace(false)
            KeyKind.TO_SYMBOLS -> controller.onBoard(Board.SYMBOLS)
            KeyKind.TO_LETTERS -> controller.onBoard(Board.LETTERS)
            KeyKind.TO_MORE_SYMBOLS -> controller.onBoard(Board.MORE_SYMBOLS)
            KeyKind.GAP -> {}
        }
    }

    override fun onBackspace(repeat: Boolean) = controller.onBackspace(repeat)
    override fun onAlternate(text: String) = controller.onChar(text)
    override fun onPick(slot: Int) { stripWords.getOrNull(slot)?.takeIf { it.isNotEmpty() }?.let { controller.onPick(it) } }
    override fun onSpaceHeld() { getSystemService(InputMethodManager::class.java)?.showInputMethodPicker() }
    override fun canSwitchInputMethod(): Boolean = shouldOfferSwitchingToNextInputMethod()

    // ---------------------------------------------------------------- the logic's host

    override fun now(): Long = SystemClock.uptimeMillis()
    override fun shiftChanged() { view?.setShift(controller.shift.mode) }
    override fun boardChanged() {
        view?.let { it.setLayout(layoutFor(controller.board)); it.setEnterKind(controller.field.enter); it.setShift(controller.shift.mode) }
    }

    companion object { private const val TAG = "BookedKeyboard"; private const val CLICK_VOLUME = 0.3f }
}
