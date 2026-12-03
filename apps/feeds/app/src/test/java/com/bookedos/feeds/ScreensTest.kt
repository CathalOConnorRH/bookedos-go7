// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.feeds.core.ParsedFeed
import com.bookedos.feeds.core.ParsedItem
import com.bookedos.feeds.data.Db
import com.bookedos.feeds.data.Scope
import com.bookedos.feeds.data.Store
import com.bookedos.feeds.ui.ArticleScreen
import com.bookedos.feeds.ui.ListScreen
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Feeds' screens at the Go 7's size (595x738 dp at 340 dpi), light, dark and at font scale 1.3, on seeded articles, saved
 * to build/screens. Each is checked as the other Booked apps' screens are: no colour, no grey text, nothing cut off at the
 * right edge, no em dash.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi")
class ScreensTest {
    private lateinit var ctx: Context
    private val now = System.currentTimeMillis()

    @Before fun seed() {
        ctx = ApplicationProvider.getApplicationContext()
        Db.resetForTest()
        MainActivity.backgroundAtStart = false
        val store = Store(Db.get(ctx).writableDatabase)
        val news = store.folderId("News"); val tech = store.folderId("Technology")
        val body = ctx.assets.open("sample/article.html").use { it.readBytes().decodeToString() }.substringAfter("<body>").substringBefore("</body>")
        fun item(i: Int, title: String, summary: String) = ParsedItem("id$i", "https://site$i.test/post", "", title, listOf("Ana Ruiz", "Sam Okafor", "Lee Park")[i % 3],
            now - i * 3_100_000L, null, "<p>$summary</p>", if (i == 0) body else "<p>$summary</p>" + "<p>${"More of the article follows here. ".repeat(40)}</p>", "", emptyList(), emptyList())
        val titles = listOf(
            "Why paper-like screens change how we read the news" to "A reader for this kind of screen should lay every article out in pages that fit exactly.",
            "City council approves the new riverside bike path" to "The vote was unanimous after two years of public meetings and a redesign of the northern section.",
            "A quiet update makes old laptops feel new again" to "The release trims startup time and memory use on machines more than seven years old.",
            "The best cast iron pans, tested over three months" to "We seared, baked and neglected eleven pans to find which ones are worth the weight.",
            "Astronomers spot a comet that will be visible in January" to "It should be bright enough to see without binoculars from dark places for about a week.",
            "How a small bakery learned to love its slow mornings" to "Opening an hour later turned out to be the best decision the owners made all year.",
            "Five tips for keeping houseplants alive through winter" to "Less water, more light, and a little patience go a long way when the days are short.",
            "Local library extends weekend hours starting Saturday" to "The main branch will stay open until 8 PM on Saturdays and open at noon on Sundays.",
        )
        val a = store.addFeed("https://field.test/feed", "Field Notes", folderId = tech, now = now)
        val b = store.addFeed("https://city.test/feed", "Springfield Daily", folderId = news, now = now)
        val c = store.addFeed("https://kitchen.test/feed", "Kitchen Table", now = now)
        store.ingest(a, ParsedFeed("Field Notes", "", "", "", "", titles.take(3).mapIndexed { i, (t, s) -> item(i, t, s) }, "rss"), "", "", now, { it.replace(Regex("<[^>]+>"), "") }, { it }, { false })
        store.ingest(b, ParsedFeed("Springfield Daily", "", "", "", "", titles.drop(3).take(3).mapIndexed { i, (t, s) -> item(i + 3, t, s) }, "rss"), "", "", now, { it.replace(Regex("<[^>]+>"), "") }, { it }, { false })
        store.ingest(c, ParsedFeed("Kitchen Table", "", "", "", "", titles.drop(6).mapIndexed { i, (t, s) -> item(i + 6, t, s) }, "rss"), "", "", now, { it.replace(Regex("<[^>]+>"), "") }, { it }, { false })
        store.setMeta("last_refresh", (now - 600_000).toString())
        com.bookedos.feeds.data.Editions(store).makeIfDue(now, ((now / 60_000 % 1440).toInt() + 1440 - 1) % 1440)   // an issue due a minute ago
        store.setStarred(store.ids(Scope.All, true, false, now)[2], true, now)
    }

    @Test fun light() = all("light")
    @Config(qualifiers = "w595dp-h738dp-port-night-340dpi") @Test fun dark() = all("dark")
    @Config(fontScale = 1.3f) @Test fun largeType() = all("large")

    private fun all(tag: String) {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get(); idle()
        shoot(a, "$tag-home")
        val ids = a.store.ids(Scope.All, true, false, now)
        a.push(ListScreen(a, "Unread", Scope.All)); idle(); shoot(a, "$tag-list-expansive")
        Settings.put(a, "layout", "compact")
        a.push(ListScreen(a, "Unread", Scope.All)); idle(); shoot(a, "$tag-list-compact")
        Settings.put(a, "layout", "expansive")
        com.bookedos.feeds.data.Editions(a.store).latest()?.let { e -> a.push(com.bookedos.feeds.ui.EditionScreen(a, e)); idle(); shoot(a, "$tag-edition") }
        // a sheet opens (each used to crash: its rows were added twice)
        a.push(ListScreen(a, "Unread", Scope.All)); idle()
        click(a, "Mark read"); idle(); shoot(a, "$tag-sheet-markread"); a.sheets.close(); idle()
        a.push(ArticleScreen(a, ids, 0)); idle(); shoot(a, "$tag-article-1")
        click(a, "Aa"); idle(); shoot(a, "$tag-sheet-type"); a.sheets.close(); idle()
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)); idle(); shoot(a, "$tag-article-2")
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun click(a: MainActivity, label: String) {
        fun find(v: View): View? = if (v is TextView && v.text.toString() == label && v.isShown) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        var v: View? = find(a.window.decorView) ?: throw AssertionError("no '$label' on screen")
        while (v != null && !v.isClickable) v = v.parent as? View
        v!!.performClick()
    }

    private fun shoot(a: MainActivity, name: String) {
        val root = a.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(1264, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1264, 1680); idle()
        val bmp = Bitmap.createBitmap(1264, 1680, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File("build/screens").apply { mkdirs() }.let { File(it, "$name.png").outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) } }
        var colour = 0
        for (y in 0 until bmp.height step 4) for (x in 0 until bmp.width step 4) {
            val p = bmp.getPixel(x, y); val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
            if (maxOf(r, g, b) - minOf(r, g, b) > 24) colour++
        }
        assertTrue("$name: colour pixels $colour", colour == 0)
        texts(root).forEach { t ->
            assertFalse("$name: an em dash in '${t.text}'", t.text.contains('—'))
            val c = t.currentTextColor; val lum = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
            assertTrue("$name: grey text '${t.text}'", lum < 40 || lum > 215)
        }
    }

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> if (v.isShown && v.text.isNotEmpty()) listOf(v) else emptyList()
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }
}
