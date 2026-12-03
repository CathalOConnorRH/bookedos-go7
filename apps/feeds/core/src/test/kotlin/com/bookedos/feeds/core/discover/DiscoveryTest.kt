// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.discover

import com.bookedos.feeds.core.FoundFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {

    private fun page(name: String): String =
        requireNotNull(javaClass.getResource("/pages/$name.html")) { "missing fixture $name" }.readText()

    // ---- fromHtml -------------------------------------------------------------------------------------------------

    @Test
    fun declaredFeedsOfAllTypes() {
        val html = """
            <html><head><title>Example Site</title>
            <link rel="alternate" type="application/rss+xml" title="Posts (RSS)" href="/feed.xml">
            <link rel="alternate" type="application/atom+xml" title="Posts (Atom)" href="https://example.org/atom.xml">
            <link rel="alternate" type="application/feed+json" title="Posts (JSON)" href="feed.json">
            <link rel="alternate" type="application/json" href="/feeds/all.json">
            <link rel="alternate" type="application/rdf+xml" href="/index.rdf">
            <link rel="alternate" type="text/html" hreflang="fr" href="/fr/">
            <link rel="stylesheet" type="text/css" href="/style.css">
            </head><body></body></html>
        """.trimIndent()
        assertEquals(
            listOf(
                FoundFeed("https://example.org/feed.xml", "Posts (RSS)", "rss"),
                FoundFeed("https://example.org/atom.xml", "Posts (Atom)", "atom"),
                FoundFeed("https://example.org/blog/feed.json", "Posts (JSON)", "json"),
                FoundFeed("https://example.org/feeds/all.json", "Example Site", "json"),
                FoundFeed("https://example.org/index.rdf", "Example Site", "rdf"),
            ),
            Discovery.fromHtml(html, "https://example.org/blog/post-1"),
        )
    }

    @Test
    fun relTokensAndTypeAreCaseInsensitiveAndMayHaveParameters() {
        val html = """
            <link rel="Alternate Home" type="Application/RSS+XML; charset=UTF-8" href="/a.rss">
            <link rel="feed alternate" type="application/atom+xml" href="/b.atom">
            <link rel="alternateX" type="application/rss+xml" href="/not-this.rss">
            <link rel="preload" type="application/rss+xml" href="/nor-this.rss">
        """.trimIndent()
        val found = Discovery.fromHtml(html, "https://site.example/")
        assertEquals(
            listOf("https://site.example/a.rss", "https://site.example/b.atom"),
            found.take(2).map { it.url },
        )
        assertEquals(listOf("rss", "atom"), found.take(2).map { it.type })
        assertTrue(found.none { it.url.contains("not-this") || it.url.contains("nor-this") })
    }

    @Test
    fun duplicatesAreRemoved() {
        val html = """
            <link rel="alternate" type="application/rss+xml" href="https://site.example/feed/">
            <link rel="alternate" type="application/rss+xml" href="https://site.example/feed">
            <link rel="alternate" type="application/rss+xml" href="https://www.site.example/feed/#top">
            <a href="/feed/">Subscribe via RSS</a>
        """.trimIndent()
        val found = Discovery.fromHtml(html, "https://site.example/")
        assertEquals(1, found.size)
        assertEquals("https://site.example/feed/", found[0].url)
    }

    @Test
    fun wordpressPageGivesMainFeedThenCommentsAndSkipsRestApi() {
        val found = Discovery.fromHtml(page("wordpress"), "https://hearthnotes.example/2026/03/cast-iron/")
        assertEquals("https://hearthnotes.example/feed/", found[0].url)
        assertEquals("Hearth Notes \u00BB Feed", found[0].title)
        assertEquals("https://hearthnotes.example/comments/feed/", found[1].url)
        assertTrue(found.none { it.url.contains("wp-json") })
    }

    @Test
    fun commentFeedsGoAfterMainFeedsWhateverTheOrder() {
        val html = """
            <link rel="alternate" type="application/rss+xml" title="Site Comments" href="/comments/feed/">
            <link rel="alternate" type="application/rss+xml" title="Site" href="/feed/">
        """.trimIndent()
        assertEquals(
            listOf("https://s.example/feed/", "https://s.example/comments/feed/"),
            Discovery.fromHtml(html, "https://s.example/").map { it.url },
        )
    }

    @Test
    fun feedLikeAnchorsComeAfterDeclaredFeedsSameSiteFirst() {
        val html = """
            <html><head><link rel="alternate" type="application/atom+xml" href="/feeds/main"></head><body>
            <a href="https://friend.example/index.xml">A friend's blog</a>
            <a href="/rss">RSS</a>
            <a href="/podcast.rss">Podcast</a>
            <a href="/atom.xml">Atom</a>
            <a href="/sitemap.xml">Sitemap</a>
            <a href="/feed.json">JSON Feed</a>
            <a href="/?feed=rss2">Old style</a>
            <a href="/about">About</a>
            <a href="/feeds/main">Atom again</a>
            </body></html>
        """.trimIndent()
        val found = Discovery.fromHtml(html, "https://blog.example/")
        assertEquals(
            listOf(
                "https://blog.example/feeds/main",
                "https://blog.example/rss",
                "https://blog.example/podcast.rss",
                "https://blog.example/atom.xml",
                "https://blog.example/feed.json",
                "https://blog.example/?feed=rss2",
                "https://friend.example/index.xml",
            ),
            found.map { it.url },
        )
        assertEquals("atom", found[0].type)
        assertEquals("", found[1].type)
        assertEquals("RSS", found[1].title)
    }

    @Test
    fun linkPostFixtureDeclaresAtomAndJson() {
        val found = Discovery.fromHtml(page("linkpost"), "https://plaintextfireside.example/2026/06/smaller-phones")
        assertEquals(listOf("atom", "json"), found.take(2).map { it.type })
        assertEquals("https://plaintextfireside.example/feeds/main", found[0].url)
        assertEquals("https://plaintextfireside.example/feeds/main.json", found[1].url)
        assertEquals(2, found.size) // the sidebar's "RSS Feed" link is the same address
    }

    @Test
    fun baseElementIsRespected() {
        val html = """<html><head><base href="https://cdn.example/site/"><link rel="alternate" type="application/rss+xml" href="rss.xml"></head></html>"""
        assertEquals("https://cdn.example/site/rss.xml", Discovery.fromHtml(html, "https://www.example/page")[0].url)
    }

    @Test
    fun pageWithoutFeedsGivesNothing() {
        assertEquals(emptyList<FoundFeed>(), Discovery.fromHtml(page("short"), "https://pellworth.example/2026/05/gate"))
    }

    // ---- guesses --------------------------------------------------------------------------------------------------

    @Test
    fun guessesAtTheRoot() {
        assertEquals(
            listOf(
                "https://example.com/feed", "https://example.com/rss", "https://example.com/rss.xml",
                "https://example.com/atom.xml", "https://example.com/feed.xml", "https://example.com/index.xml",
                "https://example.com/feed.json", "https://example.com/?feed=rss2",
            ),
            Discovery.guesses("https://Example.com"),
        )
    }

    @Test
    fun guessesAlsoTryThePagesDirectory() {
        val g = Discovery.guesses("https://example.com:8443/blog/2026/my-post?utm=x#top")
        assertEquals(16, g.size)
        assertEquals("https://example.com:8443/feed", g.first())
        assertTrue("https://example.com:8443/blog/2026/feed" in g)
        assertTrue("https://example.com:8443/blog/2026/?feed=rss2" in g)
        assertEquals(g.size, g.toSet().size)
    }

    @Test
    fun guessesNeedAWebAddress() {
        assertEquals(emptyList<String>(), Discovery.guesses("mailto:someone@example.com"))
        assertEquals(emptyList<String>(), Discovery.guesses("not a url at all"))
    }

    // ---- special --------------------------------------------------------------------------------------------------

    @Test
    fun youtubeChannelPlaylistAndUser() {
        assertEquals(
            "https://www.youtube.com/feeds/videos.xml?channel_id=UCabcdefghijklmnopqrstuv",
            Discovery.special("https://www.youtube.com/channel/UCabcdefghijklmnopqrstuv/videos"),
        )
        assertEquals(
            "https://www.youtube.com/feeds/videos.xml?playlist_id=PL1234567890abcdef",
            Discovery.special("https://youtube.com/playlist?list=PL1234567890abcdef"),
        )
        assertEquals(
            "https://www.youtube.com/feeds/videos.xml?playlist_id=PLzz",
            Discovery.special("https://m.youtube.com/watch?v=abc&list=PLzz&index=3"),
        )
        assertEquals("https://www.youtube.com/feeds/videos.xml?user=oldstyleuser", Discovery.special("https://www.youtube.com/user/oldstyleuser"))
    }

    @Test
    fun youtubeHandlesNeedThePage() {
        assertNull(Discovery.special("https://www.youtube.com/@somecreator"))
        assertNull(Discovery.special("https://www.youtube.com/c/SomeCreator"))
        assertNull(Discovery.special("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    }

    @Test
    fun youtubeChannelIdFromThePage() {
        val id = "UC0123456789abcdefghijkl"
        val feed = "https://www.youtube.com/feeds/videos.xml?channel_id=$id"
        assertEquals(feed, Discovery.youtubeFromHtml("""<meta itemprop="channelId" content="$id">"""))
        assertEquals(feed, Discovery.youtubeFromHtml("""<link rel="canonical" href="https://www.youtube.com/channel/$id">"""))
        assertEquals(feed, Discovery.youtubeFromHtml("""<script>var ytInitialData = {"header":{"channelId":"$id"}};</script>"""))
        assertNull(Discovery.youtubeFromHtml("<html><body>No channel here</body></html>"))
        assertNull(Discovery.youtubeFromHtml("""<meta itemprop="channelId" content="not-an-id">"""))
    }

    @Test
    fun mastodonStyleProfiles() {
        assertEquals("https://mastodon.example/@someone.rss", Discovery.special("https://mastodon.example/@someone"))
        assertEquals("https://social.example/@a_b.rss", Discovery.special("https://social.example/@a_b/"))
        assertEquals("https://social.example/@writer.rss", Discovery.special("https://social.example/@writer/112233445566"))
        assertNull(Discovery.special("https://social.example/@writer@elsewhere.example"))
        assertNull(Discovery.special("https://www.threads.net/@someone"))
        assertNull(Discovery.special("https://www.tiktok.com/@someone"))
    }

    @Test
    fun substackPublications() {
        assertEquals("https://spincycle.substack.com/feed", Discovery.special("https://spincycle.substack.com"))
        assertEquals("https://spincycle.substack.com/feed", Discovery.special("https://spincycle.substack.com/p/laundromat-economics"))
        assertNull(Discovery.special("https://substack.com/home"))
    }

    @Test
    fun mediumProfilesPublicationsAndTags() {
        assertEquals("https://medium.com/feed/@rafedh", Discovery.special("https://medium.com/@rafedh"))
        assertEquals("https://medium.com/feed/@rafedh", Discovery.special("https://medium.com/@rafedh/sleep-log-3f2a9c"))
        assertEquals("https://medium.com/feed/some-publication", Discovery.special("https://medium.com/some-publication/a-story-123"))
        assertEquals("https://medium.com/feed/tag/gardening", Discovery.special("https://medium.com/tag/gardening"))
        assertEquals("https://writer.medium.com/feed", Discovery.special("https://writer.medium.com/a-post-99"))
        assertNull(Discovery.special("https://medium.com/m/signin"))
        assertNull(Discovery.special("https://medium.com/"))
    }

    @Test
    fun githubRepositoriesGiveReleases() {
        assertEquals("https://github.com/owner/project/releases.atom", Discovery.special("https://github.com/owner/project"))
        assertEquals("https://github.com/owner/project/releases.atom", Discovery.special("https://github.com/owner/project.git"))
        assertEquals("https://github.com/owner/project/releases.atom", Discovery.special("https://github.com/owner/project/issues/12"))
        assertNull(Discovery.special("https://github.com/owner"))
        assertNull(Discovery.special("https://github.com/orgs/someorg/repositories"))
        assertNull(Discovery.special("https://github.com/settings/profile"))
    }

    @Test
    fun redditNoLongerHasFeeds() {
        assertNull(Discovery.special("https://www.reddit.com/r/bicycling/"))
        assertNull(Discovery.special("https://old.reddit.com/r/bicycling/.rss"))
    }

    @Test
    fun ordinaryAddressesAreNotSpecial() {
        assertNull(Discovery.special("https://hearthnotes.example/2026/03/cast-iron/"))
        assertNull(Discovery.special("not a url"))
        assertNull(Discovery.special(""))
    }
}
