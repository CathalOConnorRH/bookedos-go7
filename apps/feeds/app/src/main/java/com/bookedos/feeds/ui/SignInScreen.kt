// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.ui

import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.bookedos.feeds.MainActivity
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Ui

/**
 * Sign in to a site (Unread's website accounts, for text behind a subscription): the site's own page in a web view; its
 * cookies stay in this app's cookie store and are sent only with Feeds' requests to that site ([com.bookedos.feeds.sync.Net]).
 * The person types their own sign-in into the site's page; Feeds never sees or stores it.
 */
class SignInScreen(host: MainActivity, private val url: String) : Screen(host) {
    private val web = WebView(host).apply {
        settings.javaScriptEnabled = true; settings.domStorageEnabled = true
        webViewClient = WebViewClient()
        CookieManager.getInstance().setAcceptCookie(true)
    }
    override val view: View = Ui.vertical(host).apply {
        addView(HeaderView(host).apply {
            setTitle(ArticleScreen.hostOf(url)); setNavigation { host.back() }
            addText("Done", chosen = true) {
                CookieManager.getInstance().flush()
                ArticleScreen.hostOf(url).let { h ->
                    com.bookedos.feeds.sync.SignIns.add(host, h)
                    host.store.forgetUnusableTexts(h)   // pages fetched before signing in (the paywall) are fetched again
                }
                com.bookedos.feeds.sync.Net.cookies = com.bookedos.feeds.sync.SignIns.cookieSource(host)
                host.back()
            }
        })
        addView(Ui.hairline(host))
        addView(web, Ui.fill())
    }

    override fun onShow() { if (web.url == null) web.loadUrl(url) }
    override fun onBack(): Boolean = if (web.canGoBack()) { web.goBack(); true } else { CookieManager.getInstance().flush(); false }
    override fun onDestroy() { web.destroy() }
}
