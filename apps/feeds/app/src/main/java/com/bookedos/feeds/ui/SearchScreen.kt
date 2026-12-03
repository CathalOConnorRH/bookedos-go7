// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.ui

import android.view.View
import android.view.inputmethod.InputMethodManager
import com.bookedos.feeds.MainActivity
import com.bookedos.feeds.data.Scope
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Ui

/** Search: words in titles, authors and article text (the database's full-text index), each word matched as a prefix. */
class SearchScreen(host: MainActivity) : Screen(host) {
    private val field = Fields.field(host, "Words to find") { go() }
    override val view: View = Ui.vertical(host).apply {
        addView(HeaderView(host).apply { setTitle("Search"); setNavigation { host.back() }; addText("Find", chosen = true) { go() } })
        addView(Ui.vertical(host).apply {
            setPadding(Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 12f), Ui.dp(host, Ui.MARGIN_DP), 0)
            addView(field, Ui.matchWrap())
        })
    }

    override fun onShow() { field.requestFocus(); host.getSystemService(InputMethodManager::class.java)?.showSoftInput(field, 0) }

    private fun go() {
        val q = field.text.toString().trim()
        if (q.isEmpty()) return
        host.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
        host.push(ListScreen(host, "“$q”", Scope.Search(q)))
    }
}
