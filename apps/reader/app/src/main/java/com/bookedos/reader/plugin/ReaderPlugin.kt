// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin

import android.app.Activity
import android.content.Context
import android.widget.LinearLayout

/**
 * A plugin: a source of books built into the reader, with a section in Settings, a tab on the shelf next to "Books"
 * while it is switched on, and the books it downloads shown on the home in a row of their own (docs/plugins-design.md).
 *
 * Plugins are compiled in and listed in [Plugins.all]. Nothing is downloaded or loaded at run time: a plugin is code
 * that shipped with the app, like the rest of it. Off by default; a plugin that is off touches nothing.
 */
interface ReaderPlugin {
    /** Stable: stored with the books it brings in (the plugin_books table) and in its settings file's name. */
    val id: String
    /** On its tab, its Settings section and its row on the home. */
    val name: String

    fun isEnabled(ctx: Context): Boolean
    fun setEnabled(ctx: Context, on: Boolean)

    /** Its rows in Settings, under a section labelled with its name. [rebuild] redraws Settings. */
    fun settings(a: Activity, body: LinearLayout, rebuild: () -> Unit)

    /** Its tab on the shelf, made when the tab is chosen. */
    fun tab(host: Host): Tab

    /** What a tab can ask of the shelf it sits in. */
    interface Host {
        val activity: Activity
        /** Draw the shelf again (the tab's [Tab.render] is called into its body). */
        fun redraw()
        /**
         * Draw the shelf again, and with [clean], the panel cleaned once it is drawn: for a tab whose page has been swapped
         * for another (results shown or put away), which a partial repaint would leave ghosted.
         */
        fun redraw(clean: Boolean) { redraw() }
        fun openBook(id: Long)
        /** A line under the search field for progress ("Downloading, 40%") or null to hide it. */
        fun status(text: String?)
        /** Puts [text] in the shelf's search field without searching: the tab has moved off the words there (Clear, a Browse list). */
        fun setQuery(text: String) {}
    }

    /** A plugin's tab. It draws into the shelf's body; the shelf's search field searches it (on the search key). */
    interface Tab {
        /** The search field's hint while this tab is showing. */
        val searchHint: String
        fun render(body: LinearLayout)
        fun search(query: String)
        /** The shelf is back in front: a tab may refresh what it shows. */
        fun resumed() {}
        /** The tab is being left or the shelf closed: stop anything under way. */
        fun close() {}
        /** The Back key, while the tab shows: true when the tab has gone back itself (from results to its first page). */
        fun back(): Boolean = false
    }
}
