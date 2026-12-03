// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync

import android.content.Context

/**
 * Sites the person signed in to in Feeds (SignInScreen). Only these sites' cookies are sent with Feeds' requests, read
 * from the sign-in web view's cookie store; any other request carries none, and the web view is never loaded for them.
 */
object SignIns {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("signins", Context.MODE_PRIVATE)
    fun hosts(ctx: Context): Set<String> = prefs(ctx).getStringSet("hosts", emptySet())!!
    fun add(ctx: Context, host: String) = prefs(ctx).edit().putStringSet("hosts", hosts(ctx) + host.removePrefix("www.")).apply()

    /** The cookie source Net uses: a signed-in site (or its subdomains) gets its cookies, every other address none. */
    fun cookieSource(ctx: Context): (String) -> String? {
        val app = ctx.applicationContext
        return { u ->
            val host = try { java.net.URI(u).host?.lowercase()?.removePrefix("www.") } catch (_: Exception) { null }
            val signed = hosts(app)
            if (host == null || signed.none { host == it || host.endsWith(".$it") }) null
            else try { android.webkit.CookieManager.getInstance().getCookie(u) } catch (_: Throwable) { null }
        }
    }
}
