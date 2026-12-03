// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.ui

import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import com.bookedos.feeds.ArticlePages
import com.bookedos.feeds.MainActivity
import com.bookedos.feeds.PageView
import com.bookedos.feeds.Settings
import com.bookedos.feeds.core.extract.Extract
import com.bookedos.feeds.core.html.Sanitize
import com.bookedos.feeds.data.Article
import com.bookedos.feeds.sync.Net
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Palette
import com.bookedos.ui.Sheet
import com.bookedos.ui.Ui
import java.util.concurrent.Executors

/**
 * One article, in pages laid out by Reader's engine. Turn with the side buttons, the volume keys (setting), a tap (left
 * 30% back, the rest forward) or a swipe; past the last page comes the next article of the list, before the first the
 * previous one. Links and pictures take a tap before the page turn does. The header holds Star, the text the article
 * shows (Feed, Webpage, Both: Unread's display modes, per article or for the whole feed), type settings and Share.
 * Webpage text and pictures not yet downloaded are fetched here in the background and the pages laid out again, the
 * reader kept on the same page.
 */
class ArticleScreen(host: MainActivity, private val ids: List<Long>, private val index: Int, private val startAtEnd: Boolean = false,
                    private val onIndex: ((Int) -> Unit)? = null) : Screen(host) {
    private var article: Article? = host.store.article(ids[index])
    /** null: the feed's own choice; "feed", "web" or "both" for this article only */
    private var mode: String? = null
    private var pages: ArticlePages? = null
    private var page = 0
    private var w = 0; private var h = 0
    private val header = HeaderView(host)
    private val pageView = PageView(host)
    private val footer = Ui.text(host, "", Ui.SMALL_SP).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private var fetching = ""
    private var alive = true

    override val view: View = Ui.vertical(host).apply {
        header.setNavigation { host.back() }
        addView(header); addView(Ui.hairline(host))
        addView(pageView, Ui.fill())
        addView(Ui.horizontal(host).apply {
            setPadding(Ui.dp(host, Ui.MARGIN_DP), 0, Ui.dp(host, Ui.MARGIN_DP), 0)
            addView(footer, Ui.weighted())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dpText(host, 40f))
        })
    }

    init {
        pageView.dark = Palette.isNight(host)
        pageView.turn = { d -> turn(d) }
        pageView.hit = { x, y -> hit(x, y) }
        pageView.sizeChanged = { nw, nh -> w = nw; h = nh; layout(keep = pages != null) }   // a rotation keeps the place
        pageView.describe = { pages?.text(page).orEmpty() }
    }

    private var marked = false
    private var turns = 0
    private val region = com.bookedos.ui.DaemonRegion(host)

    override fun onShow() {
        val a = article ?: return host.pop()
        // read once, when the article first shows: a later return (from the browser, after M) leaves the state alone
        if (!marked) { marked = true; if (!a.read) host.store.setRead(listOf(a.id), true, System.currentTimeMillis()) }
        region.attach()
        onIndex?.invoke(index)
        actions()
        if (w > 0) layout(keep = true)
        fetchMissing()
    }

    override fun onDestroy() { alive = false; pages?.close() }

    // ------------------------------------------------------------------ what the article shows

    private fun effectiveMode(a: Article): String {
        val m = mode ?: a.feedDisplay
        return when (m) {
            "auto" -> if (a.webHtml != null && a.webUsable && host.store.feed(a.feedId)?.summaryOnly == true) "web" else "feed"
            "web", "both" -> if (a.webHtml != null && a.webUsable) m else "feed"
            else -> "feed"
        }
    }

    private fun wantsWeb(a: Article): Boolean {
        val m = mode ?: a.feedDisplay
        return a.url.isNotEmpty() && a.webHtml == null && (m == "web" || m == "both" || (m == "auto" && host.store.feed(a.feedId)?.summaryOnly == true))
    }

    private fun html(a: Article): String {
        val sb = StringBuilder()
        val line1 = listOf(a.feedTitle, a.author).filter { it.isNotBlank() }.joinToString("  ·  ")
        sb.append("<p><small>").append(esc(line1)).append("</small></p>")
        sb.append("<h1>").append(esc(a.title.ifEmpty { "Untitled" })).append("</h1>")
        val m = effectiveMode(a)
        val feedHtml = Sanitize.feedHtml(a.content, a.url)
        val body = dropRepeatedTitle(when (m) { "web" -> a.webHtml!!; "both" -> feedHtml + "<hr/>" + a.webHtml; else -> feedHtml }, a.title)
        val words = Sanitize.plainText(body).split(Regex("\\s+")).size
        sb.append("<p><small>").append(esc(listOf(Format.long(a.published), "${maxOf(1, (words + 120) / 240)} min read").filter { it.isNotEmpty() }.joinToString("  ·  "))).append("</small></p>")
        if (a.externalUrl.isNotEmpty()) sb.append("<p><a href=\"").append(esc(a.externalUrl)).append("\">Linked: ").append(esc(hostOf(a.externalUrl))).append("</a></p>")
        sb.append(body)
        if (fetching.isNotEmpty()) sb.append("<p><small>").append(esc(fetching)).append("</small></p>")
        return sb.toString()
    }

    private fun layout(keep: Boolean) {
        val a = article ?: return
        if (w <= 0 || h <= 0) return
        val old = pages; val oldCount = old?.count ?: 0; val oldPage = page
        val p = ArticlePages(html(a), a.title) { url -> host.pictures.cached(url) }
        p.layout(w, h, Settings.typography(host))
        pages = p; old?.close()
        page = when {
            startAtEnd && oldCount == 0 -> p.count - 1
            keep && oldCount > 0 -> (oldPage.toLong() * p.count / oldCount).toInt().coerceIn(0, p.count - 1)
            else -> 0
        }
        show()
    }

    private fun show() {
        val p = pages ?: return
        pageView.page = p.render(page)
        pageView.pictures = p.pictures(page)
        val last = page == p.count - 1
        footer.text = "${page + 1} of ${p.count}" + if (last && index < ids.size - 1) "     Next article ›" else ""
        footer.contentDescription = "Page ${page + 1} of ${p.count}"
    }

    private fun turn(d: Int) {
        val p = pages ?: return
        val to = page + d
        when {
            to >= p.count -> if (index < ids.size - 1) host.replace(ArticleScreen(host, ids, index + 1, onIndex = onIndex)) else host.back()
            to < 0 -> if (index > 0) host.replace(ArticleScreen(host, ids, index - 1, startAtEnd = true, onIndex = onIndex))
            else -> {
                page = to; show()
                // the panel's own clean every N turns (Settings, 0 = never): one quality pass over the page, no flash
                val n = Settings.cleanEvery(host)
                if (n > 0 && ++turns % n == 0) pageView.post { region.wave(pageView, com.bookedos.ui.DaemonRegion.WAVE_GC16) }
            }
        }
    }

    // ------------------------------------------------------------------ taps on links and pictures

    private fun hit(x: Float, y: Float): Boolean {
        val p = pages ?: return false
        val slop = Ui.dpf(host, 8f)
        p.links(page).firstOrNull { it.box.left - slop <= x && x <= it.box.right + slop && it.box.top - slop <= y && y <= it.box.bottom + slop }?.let { l ->
            val ext = l.external
            if (ext == null) { page = l.page.coerceIn(0, p.count - 1); show() } else linkSheet(ext)
            return true
        }
        return false
    }

    private fun linkSheet(url: String) {
        val s = Sheet(host, hostOf(url)) { host.sheets.close() }
        s.body.addView(Ui.text(host, url, Ui.SMALL_SP).apply { setPadding(Ui.dp(host, Ui.MARGIN_DP), 0, Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 8f)) })
        s.row("Open in browser") { host.sheets.close(); Share.browser(host, url) }
        s.row("Share") { host.sheets.close(); Share.link(host, url, url) }
        s.row("Copy link") { host.sheets.close(); Share.copy(host, url) }
        host.sheets.open(s)
    }

    // ------------------------------------------------------------------ header actions

    private fun actions() {
        val a = article ?: return
        header.setTitle(a.feedTitle)
        header.clearActions()
        header.addText(if (a.starred) "Starred" else "Star", chosen = a.starred) { star() }
        header.addText("Text") { modeSheet() }
        header.addText("Aa") { typeSheet() }
        if (a.url.isNotEmpty()) header.addText("Share") { shareSheet() }
    }

    /** Share: the system sheet, the browser, the link, then the person's own actions and read-later services. */
    private fun shareSheet() {
        val a = article ?: return
        val s = Sheet(host, "Share") { host.sheets.close() }
        s.row("Share…") { host.sheets.close(); Share.link(host, a.title, a.url) }
        s.row("Open in browser") { host.sheets.close(); Share.browser(host, a.url) }
        s.row("Copy link") { host.sheets.close(); Share.copy(host, a.url) }
        for (act in com.bookedos.feeds.Actions.list(host)) s.row(act.name) { host.sheets.close(); com.bookedos.feeds.Actions.run(host, act, a) }
        for (svc in com.bookedos.feeds.sync.ReadLater.signedIn(host)) s.row("Send to ${svc.title}") {
            host.sheets.close()
            Thread { val ok = svc.send(host, a.url, a.title); host.runOnUiThread { host.toast(if (ok) "Sent to ${svc.title}." else "${svc.title} did not take it. Check its sign-in in Settings.") } }.start()
        }
        host.sheets.open(s)
    }

    private fun star() {
        val a = article ?: return
        host.store.setStarred(a.id, !a.starred, System.currentTimeMillis())
        article = host.store.article(a.id); actions()
    }

    private fun modeSheet() {
        val a = article ?: return
        val s = Sheet(host, "Article text") { host.sheets.close() }
        val cur = effectiveMode(a)
        fun item(label: String, m: String, sub: String) = s.row((if (cur == m) "✓  " else "") + label, sub) {
            host.sheets.close(); mode = m; layout(keep = false); fetchMissing()
        }
        item("Feed text", "feed", "What the feed sends")
        item("Webpage text", "web", "The full article from its page")
        item("Both", "both", "The feed's text, then the page's")
        s.row("Use “${effectiveMode(a).let { if (it == "web") "Webpage text" else if (it == "both") "Both" else "Feed text" }}” for ${a.feedTitle}") {
            host.sheets.close()
            host.store.setFeed(a.feedId, android.content.ContentValues().apply { put("display", mode ?: effectiveMode(a)) })
            article = host.store.article(a.id)
        }
        host.sheets.open(s)
    }

    private fun typeSheet() {
        var changed = false
        val s = Sheet(host, "Type") { host.sheets.close() }
        s.onClosed = { if (changed) layout(keep = true) }   // laid out once, when the sheet goes: each step costs no page update
        var t = Settings.typography(host)
        fun apply(key: String, v: Any) { Settings.put(host, key, v); t = Settings.typography(host); changed = true }
        for ((name, family) in listOf("Literata" to "Literata", "Source Serif" to "Source Serif 4", "Merriweather" to "Merriweather", "Atkinson Hyperlegible" to "Atkinson Hyperlegible"))
            s.row((if (t.font == family) "✓  " else "") + name) { apply("font", family); host.sheets.close() }
        // value text changes in place (one small update); the article is laid out again when the sheet closes
        fun stepper(label: String, value: () -> String, less: String, more: String, onLess: () -> Unit, onMore: () -> Unit) {
            val v = Ui.text(host, "$label  ${value()}", Ui.BODY_SP)
            s.body.addView(Ui.horizontal(host).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 6f), Ui.dp(host, Ui.MARGIN_DP), Ui.dp(host, 6f))
                addView(v, Ui.weighted())
                addView(Ui.button(host, less, false, heightDp = Ui.TAP_DP, labelSp = 15f) { onLess(); v.text = "$label  ${value()}" })
                addView(View(host), LinearLayout.LayoutParams(Ui.dp(host, 8f), 1))
                addView(Ui.button(host, more, false, heightDp = Ui.TAP_DP, labelSp = 15f) { onMore(); v.text = "$label  ${value()}" })
            })
        }
        stepper("Size", { "%.1f pt".format(t.fontSize) }, "Smaller", "Larger", { apply("font_size", (t.fontSize - 0.5f).coerceAtLeast(7f)) }, { apply("font_size", (t.fontSize + 0.5f).coerceAtMost(20f)) })
        stepper("Line spacing", { "%.2f".format(t.lineHeight) }, "Tighter", "Looser", { apply("line_height", (t.lineHeight - 0.05f).coerceAtLeast(1.1f)) }, { apply("line_height", (t.lineHeight + 0.05f).coerceAtMost(2f)) })
        stepper("Margins", { "%.0f pt".format(t.marginH) }, "Narrower", "Wider", { apply("margin_h", (t.marginH - 4f).coerceAtLeast(8f)) }, { apply("margin_h", (t.marginH + 4f).coerceAtMost(60f)) })
        s.row((if (t.align == "justify") "✓  " else "") + "Justified") { apply("justify", t.align != "justify"); host.sheets.close() }
        host.sheets.open(s)
    }

    // ------------------------------------------------------------------ fetching what is missing

    private fun fetchMissing() {
        val a = article ?: return
        val pictures = if (Settings.pictures(host)) IMG.findAll(html(a)).map { src(it.groupValues[1]) }.filter { it.startsWith("http") && host.pictures.cached(it) == null }.toList() else emptyList()
        val web = wantsWeb(a)
        if (!web && pictures.isEmpty()) return
        fetching = if (web) "Getting the full article…" else ""
        if (web) layout(keep = true)
        BG.execute {
            if (web) try {
                val ans = Net.get(a.externalUrl.ifEmpty { a.url }, "", "")   // a link post's text is the linked page's
                val x = Extract.webpageText(com.bookedos.feeds.sync.Refresher.text(ans), ans.url)
                host.store.putText(a.id, x.html, x.usable, x.leadImageUrl, System.currentTimeMillis())
            } catch (_: java.io.IOException) {   // the network: tried again next time, never stored as "no text"
            } catch (_: Exception) { host.store.putText(a.id, "", false, "", System.currentTimeMillis()) }
            val fresh = host.store.article(a.id)
            val more = if (fresh != null && Settings.pictures(host)) IMG.findAll(html(fresh)).map { src(it.groupValues[1]) }.filter { it.startsWith("http") }.toList() else pictures
            var any = false
            for (u in more) { if (!alive) break; if (host.pictures.cached(u) == null && host.pictures.fetch(u, a.id)) any = true }
            host.runOnUiThread {
                if (!alive) return@runOnUiThread
                fetching = ""; article = fresh ?: article
                if (web || any) layout(keep = true)
            }
        }
    }

    // ------------------------------------------------------------------ keys

    override fun onKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_PAGE_DOWN -> { turn(1); true }
        KeyEvent.KEYCODE_PAGE_UP -> { turn(-1); true }
        KeyEvent.KEYCODE_VOLUME_DOWN -> if (Settings.volumeTurns(host)) { turn(1); true } else false
        KeyEvent.KEYCODE_VOLUME_UP -> if (Settings.volumeTurns(host)) { turn(-1); true } else false
        else -> when (com.bookedos.feeds.Keys.actionFor(host, keyCode)) {
            "next_page" -> { turn(1); true }
            "prev_page" -> { turn(-1); true }
            "next_article" -> { if (index < ids.size - 1) host.replace(ArticleScreen(host, ids, index + 1, onIndex = onIndex)); true }
            "prev_article" -> { if (index > 0) host.replace(ArticleScreen(host, ids, index - 1, onIndex = onIndex)); true }
            "star" -> { star(); true }
            "read" -> { article?.let { host.store.setRead(listOf(it.id), !it.read, System.currentTimeMillis()); article = host.store.article(it.id) }; true }
            "browser" -> { article?.url?.takeIf { it.isNotEmpty() }?.let { Share.browser(host, it) }; true }
            "share" -> { if (article?.url?.isNotEmpty() == true) shareSheet(); true }
            else -> false
        }
    }

    companion object {
        private val BG = Executors.newSingleThreadExecutor()
        private val IMG = Regex("<img[^>]+src=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
        /** a src as the page engine will ask for it: the attribute's entities decoded (jsoup writes & as &amp;) */
        fun src(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        /** Many feeds and pages open with the article's own title as a heading: it is already the page's title, so it goes
         *  (only a first heading, h1 to h3, within the opening of the text, whose words match the title's). */
        fun dropRepeatedTitle(html: String, title: String): String {
            if (title.isBlank()) return html
            val m = Regex("<(h[1-3])[^>]*>(.*?)</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html) ?: return html
            if (m.range.first > 600) return html
            fun norm(s: String) = s.replace(Regex("<[^>]+>"), "").replace(Regex("&[a-z#0-9]+;"), " ").lowercase().filter { it.isLetterOrDigit() }
            return if (norm(m.groupValues[2]) == norm(title)) html.removeRange(m.range) else html
        }
        fun hostOf(u: String) = try { java.net.URI(u).host?.removePrefix("www.") ?: u } catch (_: Exception) { u }
    }
}
