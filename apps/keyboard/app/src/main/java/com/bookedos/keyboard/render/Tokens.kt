// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.render

import android.graphics.Typeface

/**
 * Every size, weight and colour the keyboard draws with, in one place. Lengths are dp and type sizes sp; the view
 * scales them by the display's density, and row heights by the height setting. The panel decides the palette: pure
 * black and pure white, nothing between them, no shadow, no transparency, no gradient.
 *
 * The geometry is the same in both themes. Only the outline weight may differ, and only if the panel shows a white
 * line on black thinner than a black line on white (checked on the device, see CHECKLIST.md).
 */
object Tokens {
    // ---- spacing and key geometry (dp)
    const val SIDE_PAD = 3f            // the keyboard's edge to its outer keys
    const val KEY_GAP_H = 6f           // between two keys of a row
    const val KEY_GAP_V = 9f           // between two rows
    const val ROW_PORTRAIT = 57f       // one row's pitch, key and gap: the whole of it is the touch target
    const val ROW_LANDSCAPE = 46f
    const val STRIP_PORTRAIT = 44f     // the suggestion strip, always this tall when it is shown
    const val STRIP_LANDSCAPE = 38f
    const val BOTTOM_PAD = 16f         // under the last row, above the navigation bar: its hide arrow and keyboard switcher sit clear of ?123 and Enter (2026-11-13: "too close" at 5)
    const val CORNER = 6f              // restrained rounding

    // ---- borders (dp)
    const val OUTLINE_LIGHT = 1f
    const val OUTLINE_DARK = 1f
    const val OUTLINE_STRONG = 2.25f   // Enter, and a shift that is on, in the light theme
    const val OUTLINE_PRESSED = 3.5f   // a key under the finger (PressFeedback.OUTLINE): bold enough to read on the panel
    const val POPUP_OUTLINE = 2f
    const val STRIP_DIVIDER = 1f
    /** The rule along the keyboard's top edge when the strip is shown: without it the strip's blank paper runs into
     *  the app's own paper above (asked 2026-10-08). */
    const val TOP_RULE = 1.5f

    // ---- typography (sp)
    const val LETTER = 24f
    const val SYMBOL = 22f
    const val DIGIT_PAD = 26f          // the number and phone pads' digits
    const val FUNCTION = 16f           // ?123, ABC, =\<
    const val STRIP_TEXT = 18f
    const val POPUP_TEXT = 24f

    // ---- icons: drawn on a 24 unit grid, one stroke weight, as the other apps' sets
    const val ICON_BOX = 24f           // dp
    const val ICON_STROKE = 1.8f       // grid units

    val LABEL: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val TEXT: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    const val BLACK = 0xFF000000.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
}

/** Who is ink and who is paper. */
class Palette(val dark: Boolean) {
    /** The keyboard's background and every key's fill. */
    val paper: Int = if (dark) Tokens.BLACK else Tokens.WHITE
    /** Outlines, labels, icons, the strip's text. */
    val ink: Int = if (dark) Tokens.WHITE else Tokens.BLACK
    val outlineDp: Float = if (dark) Tokens.OUTLINE_DARK else Tokens.OUTLINE_LIGHT
}
