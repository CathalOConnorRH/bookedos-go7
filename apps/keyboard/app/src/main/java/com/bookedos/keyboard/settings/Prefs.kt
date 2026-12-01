// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.settings

import android.content.Context
import android.content.SharedPreferences
import com.bookedos.keyboard.input.TypingSettings
import com.bookedos.keyboard.render.PressFeedback

enum class ThemeChoice { SYSTEM, LIGHT, DARK }

/**
 * The keyboard's settings, in device-protected storage so the keyboard reads them before the first unlock. Only
 * settings: the keyboard stores no typed text, no learned words and no history anywhere.
 */
class Prefs(context: Context) {
    val store: SharedPreferences = context.createDeviceProtectedStorageContext().getSharedPreferences("keyboard", Context.MODE_PRIVATE)

    var theme: ThemeChoice
        get() = runCatching { ThemeChoice.valueOf(store.getString(THEME, null) ?: "SYSTEM") }.getOrDefault(ThemeChoice.SYSTEM)
        set(v) = store.edit().putString(THEME, v.name).apply()

    /** The rows' height, in percent of the standard. */
    var heightPct: Int
        get() = store.getInt(HEIGHT, 100).coerceIn(HEIGHT_MIN, HEIGHT_MAX)
        set(v) = store.edit().putInt(HEIGHT, v.coerceIn(HEIGHT_MIN, HEIGHT_MAX)).apply()

    var numberRow: Boolean get() = store.getBoolean(NUMBER_ROW, false); set(v) = store.edit().putBoolean(NUMBER_ROW, v).apply()
    var suggestions: Boolean get() = store.getBoolean(SUGGESTIONS, true); set(v) = store.edit().putBoolean(SUGGESTIONS, v).apply()
    var autocorrect: Boolean get() = store.getBoolean(AUTOCORRECT, true); set(v) = store.edit().putBoolean(AUTOCORRECT, v).apply()
    var autoCaps: Boolean get() = store.getBoolean(AUTO_CAPS, true); set(v) = store.edit().putBoolean(AUTO_CAPS, v).apply()
    var doubleSpace: Boolean get() = store.getBoolean(DOUBLE_SPACE, true); set(v) = store.edit().putBoolean(DOUBLE_SPACE, v).apply()
    /** The strip offers the words likely to come next once a word is finished (2026-10-09, replaced the space bar cursor). */
    var predictions: Boolean get() = store.getBoolean(NEXT_WORDS, true); set(v) = store.edit().putBoolean(NEXT_WORDS, v).apply()

    /** A light click as a finger lands on a key, in place of the haptic tap this device lacks (2026-11-18). Off by default. */
    var keyClick: Boolean get() = store.getBoolean(KEY_CLICK, false); set(v) = store.edit().putBoolean(KEY_CLICK, v).apply()

    var feedback: PressFeedback
        get() = runCatching { PressFeedback.valueOf(store.getString(FEEDBACK, null) ?: DEFAULT_FEEDBACK.name) }.getOrDefault(DEFAULT_FEEDBACK)
        set(v) = store.edit().putString(FEEDBACK, v.name).apply()

    fun typing() = TypingSettings(autoCaps = autoCaps, doubleSpacePeriod = doubleSpace, autocorrect = autocorrect, suggestions = suggestions, predictions = predictions)

    companion object {
        const val THEME = "theme"; const val HEIGHT = "height"; const val NUMBER_ROW = "number_row"
        const val SUGGESTIONS = "suggestions"; const val AUTOCORRECT = "autocorrect"; const val AUTO_CAPS = "auto_caps"
        const val DOUBLE_SPACE = "double_space"; const val NEXT_WORDS = "next_words"; const val FEEDBACK = "press_feedback"; const val KEY_CLICK = "key_click"
        const val HEIGHT_MIN = 80; const val HEIGHT_MAX = 125; const val HEIGHT_STEP = 5
        /** A bold outline under the finger (2026-10-25); Minimal and Invert remain choices. */
        val DEFAULT_FEEDBACK = PressFeedback.OUTLINE
    }
}
