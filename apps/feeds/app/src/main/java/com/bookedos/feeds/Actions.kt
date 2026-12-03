// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.bookedos.feeds.data.Article
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The person's own article actions (Unread's custom actions, which run a Shortcut with the article's fields): each one
 * either opens a web address or shares a text, built from a template with {url} {title} {feed} {author} {date} {summary}.
 * In an "open" template the fields are URL-encoded. Kept in the app's preferences as JSON.
 */
object Actions {
    data class Action(val name: String, val template: String, val open: Boolean)

    val FIELDS = listOf("{url}", "{title}", "{feed}", "{author}", "{date}", "{summary}")

    fun list(ctx: Context): List<Action> = try {
        val a = JSONArray(ctx.getSharedPreferences("settings", 0).getString("actions", "[]"))
        List(a.length()) { a.getJSONObject(it).let { o -> Action(o.getString("name"), o.getString("template"), o.optBoolean("open", true)) } }
    } catch (_: Exception) { emptyList() }

    fun save(ctx: Context, all: List<Action>) = ctx.getSharedPreferences("settings", 0).edit().putString("actions",
        JSONArray(all.map { JSONObject().put("name", it.name).put("template", it.template).put("open", it.open) }).toString()).apply()

    fun fill(template: String, a: Article, encode: Boolean): String {
        fun v(s: String) = if (encode) URLEncoder.encode(s, "UTF-8").replace("+", "%20") else s
        val date = a.published?.let { SimpleDateFormat("MMMM d, yyyy", Locale.US).format(Date(it)) } ?: ""
        return template.replace("{url}", v(a.url)).replace("{title}", v(a.title)).replace("{feed}", v(a.feedTitle))
            .replace("{author}", v(a.author)).replace("{date}", v(date)).replace("{summary}", v(a.summary))
    }

    fun run(ctx: Context, act: Action, a: Article) {
        try {
            if (act.open) ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fill(act.template, a, true))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            else ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, fill(act.template, a, false)) }, act.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }
}

/** Keyboard shortcuts for the article screen: defaults, each changeable in Settings > Keyboard (stored by key code). */
object Keys {
    /** action id to (name, default key codes) */
    val ACTIONS = linkedMapOf(
        "next_page" to ("Next page" to listOf(android.view.KeyEvent.KEYCODE_SPACE, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)),
        "prev_page" to ("Previous page" to listOf(android.view.KeyEvent.KEYCODE_DPAD_LEFT)),
        "next_article" to ("Next article" to listOf(android.view.KeyEvent.KEYCODE_J, android.view.KeyEvent.KEYCODE_N)),
        "prev_article" to ("Previous article" to listOf(android.view.KeyEvent.KEYCODE_K, android.view.KeyEvent.KEYCODE_P)),
        "star" to ("Star" to listOf(android.view.KeyEvent.KEYCODE_S)),
        "read" to ("Mark read or unread" to listOf(android.view.KeyEvent.KEYCODE_M)),
        "browser" to ("Open in browser" to listOf(android.view.KeyEvent.KEYCODE_O)),
        "share" to ("Share" to listOf(android.view.KeyEvent.KEYCODE_H)),
    )

    fun codes(ctx: Context, action: String): List<Int> {
        val custom = ctx.getSharedPreferences("settings", 0).getInt("key_$action", -1)
        return if (custom > 0) listOf(custom) else ACTIONS[action]!!.second
    }

    fun set(ctx: Context, action: String, code: Int) = ctx.getSharedPreferences("settings", 0).edit().putInt("key_$action", code).apply()

    fun actionFor(ctx: Context, code: Int): String? = ACTIONS.keys.firstOrNull { code in codes(ctx, it) }

    fun label(code: Int): String = android.view.KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
}
