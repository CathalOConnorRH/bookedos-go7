// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Read-later services an article can be sent to (Unread's premium article actions). Each needs what its own API asks
 * for, typed by the person in Settings and kept in the app's private preferences (credential-protected storage), never
 * logged. [send] runs off the main thread and says only whether the service took the article.
 */
sealed class ReadLater(val id: String, val title: String, val fields: List<Pair<String, String>>) {

    protected fun value(ctx: Context, key: String) = prefs(ctx).getString("$id.$key", "")!!
    fun isSignedIn(ctx: Context) = fields.all { value(ctx, it.first).isNotEmpty() }
    /** An empty field keeps what is stored (the sheet opens empty: secrets are never shown again). */
    fun save(ctx: Context, values: Map<String, String>) = prefs(ctx).edit().apply { values.forEach { (k, v) -> if (v.isNotBlank()) putString("$id.$k", v.trim()) } }.apply()
    fun signOut(ctx: Context) = prefs(ctx).edit().apply { fields.forEach { remove("$id.${it.first}") } }.apply()

    abstract fun send(ctx: Context, url: String, title: String): Boolean

    /** Instapaper's Simple API: HTTP Basic sign-in, url and title. 201 = added. */
    object Instapaper : ReadLater("instapaper", "Instapaper", listOf("user" to "Email or username", "password" to "Password (if you set one)")) {
        override fun send(ctx: Context, url: String, title: String) = post("https://www.instapaper.com/api/add",
            form("url" to url, "title" to title), "application/x-www-form-urlencoded",
            "Basic " + android.util.Base64.encodeToString("${value(ctx, "user")}:${value(ctx, "password")}".toByteArray(), android.util.Base64.NO_WRAP)) in 200..201
        override fun isSignedInFields() = listOf("user")
    }

    /** Readwise Reader: an access token (readwise.io/access_token), JSON body. */
    object Readwise : ReadLater("readwise", "Readwise Reader", listOf("token" to "Access token")) {
        override fun send(ctx: Context, url: String, title: String) = post("https://readwise.io/api/v3/save/",
            JSONObject().put("url", url).put("title", title).toString(), "application/json", "Token ${value(ctx, "token")}") in 200..201
    }

    /** Pinboard: the API token from its settings (user:hex). */
    object Pinboard : ReadLater("pinboard", "Pinboard", listOf("token" to "API token (user:token)")) {
        override fun send(ctx: Context, url: String, title: String): Boolean {
            val q = "auth_token=${enc(value(ctx, "token"))}&url=${enc(url)}&description=${enc(title.ifEmpty { url })}&toread=yes&format=json"
            return try { get("https://api.pinboard.in/v1/posts/add?$q").contains("\"done\"") } catch (_: Exception) { false }
        }
    }

    /** Raindrop.io: a test token from an app made in its integrations settings. */
    object Raindrop : ReadLater("raindrop", "Raindrop.io", listOf("token" to "Test token")) {
        override fun send(ctx: Context, url: String, title: String) = post("https://api.raindrop.io/rest/v1/raindrop",
            JSONObject().put("link", url).put("title", title).put("pleaseParse", JSONObject()).toString(), "application/json", "Bearer ${value(ctx, "token")}") in 200..201
    }

    /** wallabag: its server, an API client (id and secret, made in the server's API clients page) and the account. */
    object Wallabag : ReadLater("wallabag", "wallabag", listOf("server" to "Server address", "client_id" to "Client ID",
        "client_secret" to "Client secret", "user" to "Username", "password" to "Password")) {
        override fun send(ctx: Context, url: String, title: String): Boolean = try {
            val base = value(ctx, "server").trimEnd('/').let { if ("://" in it) it else "https://$it" }
            require(base.startsWith("https://")) { "wallabag over plain http" }   // the password goes in this request: never over http
            val tok = JSONObject(postText("$base/oauth/v2/token", form("grant_type" to "password", "client_id" to value(ctx, "client_id"),
                "client_secret" to value(ctx, "client_secret"), "username" to value(ctx, "user"), "password" to value(ctx, "password")),
                "application/x-www-form-urlencoded", null)).getString("access_token")
            post("$base/api/entries.json", form("url" to url, "title" to title), "application/x-www-form-urlencoded", "Bearer $tok") in 200..201
        } catch (_: Exception) { false }
    }

    /** The fields that must be filled for the service to count as signed in (Instapaper's password may be empty). */
    open fun isSignedInFields(): List<String> = fields.map { it.first }

    companion object {
        val ALL: List<ReadLater> get() = listOf(Instapaper, Readwise, Pinboard, Raindrop, Wallabag)
        fun signedIn(ctx: Context) = ALL.filter { s -> s.isSignedInFields().all { s.prefs(ctx).getString("${s.id}.$it", "")!!.isNotEmpty() } }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun form(vararg kv: Pair<String, String>) = kv.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }

        private fun open(url: String, method: String, type: String?, auth: String?): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 20_000; readTimeout = 20_000
            setRequestProperty("User-Agent", Net.AGENT)
            if (type != null) setRequestProperty("Content-Type", "$type; charset=utf-8")
            if (auth != null) setRequestProperty("Authorization", auth)
        }

        private fun post(url: String, body: String, type: String, auth: String?): Int = try {
            val c = open(url, "POST", type, auth); c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray()) }
            c.responseCode.also { c.disconnect() }
        } catch (_: Exception) { -1 }

        private fun postText(url: String, body: String, type: String, auth: String?): String {
            val c = open(url, "POST", type, auth); c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray()) }
            return try { c.inputStream.use { it.readBytes().decodeToString() } } finally { c.disconnect() }
        }

        private fun get(url: String): String { val c = open(url, "GET", null, null); return try { c.inputStream.use { it.readBytes().decodeToString() } } finally { c.disconnect() } }
    }

    internal fun prefs(ctx: Context) = ctx.getSharedPreferences("services", Context.MODE_PRIVATE)
}
