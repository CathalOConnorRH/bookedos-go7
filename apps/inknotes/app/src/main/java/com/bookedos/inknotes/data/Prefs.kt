// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.data

import android.content.Context
import android.content.SharedPreferences

/**
 * The handful of things a person can set. One file, plain keys, defaults in one place.
 *
 * What is NOT here, on purpose: autosave. Finishing a stroke is the save, there is no version of
 * this app that does not do that, and a switch that cannot be turned off is furniture.
 */
class Prefs(context: Context) {
    private val p: SharedPreferences =
        context.applicationContext.getSharedPreferences("inknotes", Context.MODE_PRIVATE)

    /** Index into the editor's nib sizes, 0..3. */
    var defaultWidthIndex: Int
        get() = p.getInt("width", 1).coerceIn(0, 3)
        set(v) = p.edit().putInt("width", v.coerceIn(0, 3)).apply()

    /** Pressure changes the stroke width. Off gives every stroke the nib's plain width. */
    var pressure: Boolean
        get() = p.getBoolean("pressure", true)
        set(v) = p.edit().putBoolean("pressure", v).apply()

    /**
     * Settings > Draw with finger. On: a finger or a passive stylus (anything the touchscreen reads) writes too, through
     * the pen's own stroke path, drawn by the app since the panel daemon only plots the active pen. Off (the default):
     * only the active pen writes; a finger selects, places text and, with the zoom toggle on, zooms and pans.
     * Kept under the old "palm" key (true = palm rejection on = finger off), so a choice made before the rename holds.
     */
    var drawWithFinger: Boolean
        get() = !p.getBoolean("palm", true)
        set(v) = p.edit().putBoolean("palm", !v).apply()

    /** The paper a new note starts with (Settings > Paper), and the one pre-selected in the New note card. */
    var defaultTemplate: Template
        get() = runCatching { Template.valueOf(p.getString("paper", "RULED") ?: "RULED") }.getOrDefault(Template.RULED)
        set(v) = p.edit().putString("paper", v.name).apply()

    /** How the shelf lists notes: 0 recent, 1 by name, 2 newest made first. */
    var librarySort: Int
        get() = p.getInt("lib_sort", 0).coerceIn(0, 2)
        set(v) = p.edit().putInt("lib_sort", v.coerceIn(0, 2)).apply()

    /** Which way that order runs: true is A first and oldest first. */
    var librarySortAsc: Boolean
        get() = p.getBoolean("lib_sort_asc", false)
        set(v) = p.edit().putBoolean("lib_sort_asc", v).apply()

    /**
     * Ask for the device's own screen lock before the notes open. Off by default: an app that locks
     * itself the first time it is run has decided something for the person who installed it.
     */
    var requireUnlock: Boolean
        get() = p.getBoolean("require_unlock", false)
        set(v) = p.edit().putBoolean("require_unlock", v).apply()

    /** Read a page's handwriting when it is left, so search can find it. */
    var indexForSearch: Boolean
        get() = p.getBoolean("index", true)
        set(v) = p.edit().putBoolean("index", v).apply()

    /** BCP 47 tag of the recognition model, e.g. en-US. */
    var language: String
        get() = p.getString("language", "en-US") ?: "en-US"
        set(v) = p.edit().putString("language", v).apply()

    /** The type the last text box was given, so the next one starts the same way. */
    var textSize: Float
        get() = p.getFloat("text_size_f", 30f).coerceIn(8f, 400f)
        set(v) = p.edit().putFloat("text_size_f", v.coerceIn(8f, 400f)).apply()
    var textFont: Int
        get() = p.getInt("text_font", 0).coerceIn(0, 3)
        set(v) = p.edit().putInt("text_font", v.coerceIn(0, 3)).apply()
    var textBold: Boolean
        get() = p.getBoolean("text_bold", false)
        set(v) = p.edit().putBoolean("text_bold", v).apply()

    /** The rail's zoom toggle: only while on do two fingers zoom and one finger pans the page. */
    var pinchZoom: Boolean
        get() = p.getBoolean("pinch", false)
        set(v) = p.edit().putBoolean("pinch", v).apply()

    /** The brush the pen button selects: an ordinal of [com.bookedos.inknotes.ink.Tool]. */
    var brush: Int
        get() = p.getInt("brush", 0)
        set(v) = p.edit().putInt("brush", v).apply()

    companion object {
        /** The languages offered. One built-in model reads them all (Latin script); the choice names the page language. */
        val LANGUAGES = listOf(
            "en-US" to "English (US)",
            "en-GB" to "English (UK)",
            "fr-FR" to "French",
            "de-DE" to "German",
            "es-ES" to "Spanish",
        )
        fun languageName(tag: String) = LANGUAGES.firstOrNull { it.first == tag }?.second ?: tag
    }
}
