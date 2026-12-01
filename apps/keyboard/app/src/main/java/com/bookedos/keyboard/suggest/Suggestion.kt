// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.suggest

/**
 * One word for the suggestion strip, in the case it is to be written. [score] is how good a match it is, higher
 * better (Suggester says how it is made); the list Suggester.suggest returns is already in order. [Kind.TYPED] is the
 * typed word itself, offered only when it is a word, so the strip can show it is valid.
 */
data class Suggestion(val text: String, val kind: Kind, val score: Int) {
    enum class Kind { TYPED, COMPLETION, CORRECTION }
}
