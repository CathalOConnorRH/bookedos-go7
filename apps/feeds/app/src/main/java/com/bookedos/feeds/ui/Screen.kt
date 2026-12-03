// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.ui

import android.view.View
import com.bookedos.feeds.MainActivity

/**
 * One screen of the app (Home, a list, an article, Add, Settings, Search). The activity keeps a stack of them and shows
 * the top one; nothing animates between them (every animated frame is a panel update on e-ink).
 */
abstract class Screen(val host: MainActivity) {
    abstract val view: View
    /** shown again (first time or after the screen above it closed): bring counts and rows up to date */
    open fun onShow() {}
    open fun onHide() {}
    /** a key the screen uses (page keys, volume keys in an article, keyboard shortcuts) */
    open fun onKey(keyCode: Int): Boolean = false
    /** true when the screen handled Back itself */
    open fun onBack(): Boolean = false
    open fun onDestroy() {}
}
