// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import com.bookedos.feeds.data.Db
import com.bookedos.feeds.data.Scope
import com.bookedos.feeds.data.Store
import com.bookedos.ui.HeaderView
import com.bookedos.ui.PagedListView
import com.bookedos.ui.Palette
import com.bookedos.ui.Rows
import com.bookedos.ui.Ui

/**
 * The widgets (Unread's articles and unread-count widgets, with Unread's premium choice of list free here): each widget
 * shows one list, chosen when it is placed (or later, Reconfigure): Unread, Today, Starred, Saved, a folder or a feed.
 * Drawn from the database after every refresh ([Widgets.updateAll]); a tap opens Feeds.
 */
object Widgets {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("widgets", Context.MODE_PRIVATE)
    fun scopeOf(ctx: Context, id: Int): String = prefs(ctx).getString("w$id", "all")!!
    fun setScope(ctx: Context, id: Int, s: String) = prefs(ctx).edit().putString("w$id", s).apply()

    fun parse(s: String): Scope = when {
        s == "today" -> Scope.Today
        s == "starred" -> Scope.Starred
        s == "saved" -> Scope.Saved
        s.startsWith("folder:") -> Scope.InFolder(s.substringAfter(':').toLong())
        s.startsWith("feed:") -> Scope.InFeed(s.substringAfter(':').toLong())
        else -> Scope.All
    }

    fun name(store: Store, s: String): String = when {
        s == "today" -> "Today"; s == "starred" -> "Starred"; s == "saved" -> "Saved"
        s.startsWith("folder:") -> store.folders().firstOrNull { it.id == s.substringAfter(':').toLong() }?.name ?: "Folder"
        s.startsWith("feed:") -> store.feed(s.substringAfter(':').toLong())?.title ?: "Feed"
        else -> "Unread"
    }

    fun updateAll(ctx: Context) {
        val m = AppWidgetManager.getInstance(ctx) ?: return
        for (cls in listOf(UnreadWidget::class.java, HeadlinesWidget::class.java))
            m.getAppWidgetIds(ComponentName(ctx, cls)).forEach { draw(ctx, m, it, cls == HeadlinesWidget::class.java) }
    }

    /** What a widget shows, worked out once: also used to render the previews in the Widgets sheet (WidgetPreviewTest). */
    data class Content(val list: String, val count: Int, val today: Int, val updated: Long?, val headlines: List<Pair<String, String>>)

    fun content(ctx: Context, s: String): Content {
        val store = Store(Db.get(ctx).writableDatabase)
        val scope = parse(s); val now = System.currentTimeMillis()
        val ids = store.ids(scope, unreadOnly = scope != Scope.Starred, oldestFirst = false, now = now)
        val today = store.startOfDayCount(ids, now)
        return Content(name(store, s), ids.size, today, store.meta("last_refresh")?.toLongOrNull(),
            store.rows(ids.take(5)).map { it.title.ifEmpty { it.summary.take(80) } to it.feedTitle })
    }

    /** The widget's views from [c]: the same for the live widget and its preview. */
    fun views(ctx: Context, c: Content, headlines: Boolean): RemoteViews {
        val time = c.updated?.let { java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date(it)) }
        val more = listOfNotNull(if (c.today > 0) "${c.today} new today" else null, time?.let { "Updated $it" }).joinToString("  ·  ").ifEmpty { "Not updated yet" }
        return if (headlines) RemoteViews(ctx.packageName, R.layout.widget_headlines).apply {
            setTextViewText(R.id.w_label, if (c.list == "Unread") "Feeds" else "Feeds  ·  ${c.list}")
            setTextViewText(R.id.w_count, "${c.count} unread")
            listOf(R.id.w_h1, R.id.w_h2, R.id.w_h3, R.id.w_h4, R.id.w_h5).forEachIndexed { i, tv ->
                val h = c.headlines.getOrNull(i)
                setTextViewText(tv, when {
                    h != null -> android.text.SpannableStringBuilder(h.first).apply {
                        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, length, 0)
                        append("  ").append(h.second)
                    }
                    i == 0 -> "All read. New articles show here."
                    else -> ""
                })
            }
            setTextViewText(R.id.w_more, more)
        } else RemoteViews(ctx.packageName, R.layout.widget_unread).apply {
            setTextViewText(R.id.w_label, if (c.list == "Unread") "Feeds" else "Feeds  ·  ${c.list}")
            setTextViewText(R.id.w_count, c.count.toString())
            setTextViewText(R.id.w_what, if (c.count == 1) "unread article" else "unread articles")
            setTextViewText(R.id.w_more, more)
        }
    }

    fun draw(ctx: Context, m: AppWidgetManager, id: Int, headlines: Boolean) {
        val s = scopeOf(ctx, id)
        val v = views(ctx, content(ctx, s), headlines)
        // a tap opens this widget's own list, not Feeds' home
        val open = PendingIntent.getActivity(ctx, id, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_LIST, s)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        v.setOnClickPendingIntent(android.R.id.background, open)
        m.updateAppWidget(id, v)
    }
}

class UnreadWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, m: AppWidgetManager, ids: IntArray) = ids.forEach { Widgets.draw(ctx, m, it, false) }
}

class HeadlinesWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, m: AppWidgetManager, ids: IntArray) = ids.forEach { Widgets.draw(ctx, m, it, true) }
}

/** The list a widget shows: a page of choices, in the app's look. */
class WidgetConfigure : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        val store = Store(Db.get(this).writableDatabase)
        val choices = listOf("all", "today", "starred", "saved") + store.folders().map { "folder:${it.id}" } + store.feeds().map { "feed:${it.id}" }
        val list = PagedListView<String>(this, 60f) { s, _ ->
            Rows.row(this, Widgets.name(store, s), if (s.startsWith("folder:")) "Folder" else if (s.startsWith("feed:")) "Feed" else "") {
                Widgets.setScope(this, id, s)
                val m = AppWidgetManager.getInstance(this)
                val headlines = m.getAppWidgetInfo(id)?.provider?.className?.endsWith("HeadlinesWidget") == true
                Widgets.draw(this, m, id, headlines)
                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)); finish()
            }
        }.apply { compactBar(); hideSinglePage = true }
        val root = Ui.vertical(this).apply {
            addView(HeaderView(this@WidgetConfigure).apply { setTitle("Widget shows") })
            addView(Ui.hairline(this@WidgetConfigure))
            addView(list, Ui.fill())
        }
        setContentView(root); Ui.insetForSystemBars(root)
        list.setItems(choices)
    }
}
