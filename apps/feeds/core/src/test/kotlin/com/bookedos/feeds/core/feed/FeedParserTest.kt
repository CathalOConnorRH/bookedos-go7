// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

import com.bookedos.feeds.core.Enclosure
import com.bookedos.feeds.core.ParsedFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant

class FeedParserTest {
    private fun bytes(name: String): ByteArray =
        FeedParserTest::class.java.getResourceAsStream("/feeds/$name")?.readBytes() ?: error("missing fixture $name")

    private fun feed(name: String, base: String = "https://fixture.example/feed", type: String? = null): ParsedFeed =
        FeedParser.parse(bytes(name), base, type)

    private fun parse(xml: String, base: String = "https://inline.example/feed.xml", type: String? = null) =
        FeedParser.parse(xml.toByteArray(Charsets.UTF_8), base, type)

    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun assertNotAFeed(bytes: ByteArray, type: String? = null, messagePart: String = "not a feed"): NotAFeed {
        try {
            FeedParser.parse(bytes, "https://x.example/", type)
        } catch (e: NotAFeed) {
            assertTrue("message: ${e.message}", e.message!!.contains(messagePart, ignoreCase = true))
            return e
        }
        fail("parsed as a feed")
        throw AssertionError()
    }

    // Generators ----------------------------------------------------------------------------------------------------

    @Test fun wordpressRss2() {
        val f = feed("wordpress-rss2.xml")
        assertEquals("rss", f.format)
        assertEquals("Garden Notebook", f.title)
        assertEquals("https://gardennotebook.example", f.siteUrl)
        assertEquals("https://gardennotebook.example/feed/", f.selfUrl)
        assertEquals("Small experiments with soil, seeds & patience", f.description)
        assertEquals("https://gardennotebook.example/wp-content/uploads/2026/01/cropped-leaf-32x32.png", f.iconUrl)
        assertEquals(2, f.items.size)
        val i = f.items[0]
        assertEquals("Why the tomatoes split after rain \u2013 and what helped", i.title)
        assertEquals("https://gardennotebook.example/?p=1042", i.id)
        assertEquals("https://gardennotebook.example/2026/12/01/tomatoes-split/", i.url)
        assertEquals("", i.externalUrl)
        assertEquals("Pat Fieldmouse", i.author)
        assertEquals(at("2026-12-01T18:20:09Z"), i.published)
        assertNull(i.updated)
        assertEquals(listOf("Vegetables", "Watering"), i.categories)
        assertTrue(i.summaryHtml.contains("Continue reading"))
        assertTrue(i.contentHtml.startsWith("<p><img src=\"https://pixel.wp.com/"))
        assertTrue(i.contentHtml.contains("deeper watering every third day"))
        // the 1x1 pixel.wp.com counter comes first and is skipped
        assertEquals("https://gardennotebook.example/wp-content/uploads/2026/12/split-tomato-1024x683.jpg", i.imageUrl)
        assertEquals("", f.items[1].imageUrl)
    }

    @Test fun bloggerAtom() {
        val f = feed("blogger-atom.xml")
        assertEquals("atom", f.format)
        assertEquals("Tiny Rail Yard", f.title)
        assertEquals("Notes from a very small layout", f.description)
        assertEquals("https://tinyrailyard.blogspot.com/", f.siteUrl)
        assertEquals("https://www.blogger.com/feeds/1234567890123456789/posts/default", f.selfUrl)
        val i = f.items[0]
        assertEquals("tag:blogger.com,1999:blog-1234567890123456789.post-1111111111111111111", i.id)
        assertEquals("Painting the water tower", i.title)
        assertEquals("https://tinyrailyard.blogspot.com/2026/12/painting-water-tower.html", i.url)
        assertEquals("Railyard Keeper", i.author)
        assertEquals(at("2026-12-02T05:10:00Z"), i.published)
        assertEquals(at("2026-12-02T05:14:03.420Z"), i.updated)
        // media:thumbnail declared on the entry itself
        assertEquals("https://blogger.googleusercontent.com/img/b/R29vZ2xl/s72-c/tower.jpg", i.imageUrl)
        assertTrue(i.contentHtml.startsWith("<div class=\"separator\">"))
        assertEquals("Signals & switches", f.items[1].title)
        assertEquals("Guest Conductor", f.items[1].author)
    }

    @Test fun githubReleasesAtom() {
        val f = feed("github-releases-atom.xml")
        assertEquals("Release notes from widgetkit", f.title)
        assertEquals("https://github.com/example-org/widgetkit/releases", f.siteUrl)
        val i = f.items[0]
        assertEquals("v3.2.0", i.title)
        assertEquals("tag:github.com,2008:Repository/100000001/v3.2.0", i.id)
        assertEquals("octo-builder", i.author)
        // only <updated>: it is both dates
        assertEquals(at("2026-11-30T16:42:10Z"), i.published)
        assertEquals(at("2026-11-30T16:42:10Z"), i.updated)
        assertTrue(i.contentHtml, i.contentHtml.startsWith("<h2>What&#39;s new</h2>"))
        assertTrue(i.contentHtml.contains("<li>Faster layout for long lists</li>"))
        assertEquals("https://avatars.githubusercontent.com/u/100000002?s=60&v=4", i.imageUrl)
    }

    @Test fun youtubeChannelAtomWithMediaGroup() {
        val f = feed("youtube-atom.xml")
        assertEquals("Workbench Sessions", f.title)
        assertEquals("https://www.youtube.com/channel/UCaaaaaaaaaaaaaaaaaaaaaa", f.siteUrl)
        assertEquals("http://www.youtube.com/feeds/videos.xml?channel_id=UCaaaaaaaaaaaaaaaaaaaaaa", f.selfUrl)
        val i = f.items.single()
        assertEquals("yt:video:AbCdEfGhIjK", i.id)
        assertEquals("https://www.youtube.com/watch?v=AbCdEfGhIjK", i.url)
        assertEquals("https://i2.ytimg.com/vi/AbCdEfGhIjK/hqdefault.jpg", i.imageUrl)
        assertEquals("<p>One pine board, a hand saw and a block plane.<br>Cut list in the first comment.</p>", i.summaryHtml)
        assertEquals("", i.contentHtml)
        assertEquals("Workbench Sessions", i.author)
        assertEquals(at("2026-11-29T15:00:07Z"), i.published)
        assertEquals(at("2026-11-30T02:11:45Z"), i.updated)
        assertTrue(i.enclosures.isEmpty())
    }

    @Test fun podcastWithItunesAndEnclosures() {
        val f = feed("podcast-rss.xml")
        assertEquals("Harbour Radio Hour", f.title)
        assertEquals("https://harbourradio.example/art/show-3000.jpg", f.iconUrl)
        assertEquals("Weekly talk about boats, tides and the people who fix them.", f.description)
        assertEquals("https://feeds.harbourradio.example/show.xml", f.selfUrl)
        val a = f.items[0]
        assertEquals("harbour-radio-ep-42", a.id)
        assertEquals("", a.url) // no link, guid is not a permalink
        assertEquals(listOf(Enclosure("https://cdn.harbourradio.example/audio/ep42.mp3?src=rss", "audio/mpeg", 34567890L)), a.enclosures)
        assertEquals("https://harbourradio.example/art/ep42.jpg", a.imageUrl)
        assertEquals("Harbour Radio", a.author) // the feed's author
        assertEquals(at("2026-11-30T10:00:00Z"), a.published)
        val b = f.items[1]
        assertNull(b.enclosures.single().length) // length="0" means unknown
        assertEquals("Guest Host", b.author)
        assertEquals(at("2026-11-23T10:00:00Z"), b.published)
        assertEquals("Antifouling, plainly.", b.summaryHtml)
    }

    @Test fun substackRss() {
        val f = feed("substack-rss.xml")
        assertEquals("Quiet Numbers", f.title)
        assertEquals("https://quietnumbers.substack.com", f.siteUrl)
        assertEquals("https://quietnumbers.substack.com/feed", f.selfUrl)
        assertTrue(f.iconUrl.startsWith("https://substackcdn.com/image/fetch/"))
        val i = f.items.single()
        assertEquals("How long is a queue, really?", i.title)
        assertEquals("https://quietnumbers.substack.com/p/how-long-is-a-queue", i.id)
        assertEquals("https://quietnumbers.substack.com/p/how-long-is-a-queue", i.url)
        assertEquals("", i.externalUrl)
        assertEquals("Ada Tally", i.author)
        assertTrue(i.imageUrl.endsWith("queue.jpg")) // the image enclosure
        assertEquals("image/jpeg", i.enclosures.single().type)
        assertEquals("Counting people at a bakery for a month.", i.summaryHtml)
    }

    @Test fun ghostRss() {
        val i = feed("ghost-rss.xml").items.single()
        assertEquals("The canal path in fog", i.title)
        assertEquals("6750f0e1c2a4b30001a1b2c3", i.id)
        assertEquals("https://lanternnotes.example/canal-path-in-fog/", i.url)
        assertEquals("Robin Wayfarer", i.author)
        assertEquals(listOf("Walks", "Water"), i.categories)
        assertEquals("https://lanternnotes.example/content/images/2026/12/fog.jpg", i.imageUrl)
        assertEquals(at("2026-12-01T08:30:00Z"), i.published)
    }

    @Test fun mediumRss() {
        val f = feed("medium-rss.xml")
        assertEquals("Stories by Lee Compass on Medium", f.title)
        val i = f.items.single()
        assertEquals("https://medium.com/p/1a2b3c4d5e6f", i.id)
        assertEquals("https://medium.com/@leecompass/maps-drawn-from-memory-1a2b3c4d5e6f?source=rss-abc123------2", i.url)
        assertEquals("Lee Compass", i.author)
        assertEquals("", i.summaryHtml)
        assertEquals("https://cdn-images-1.medium.com/max/1024/1*hand-drawn-map.jpeg", i.imageUrl)
        assertEquals(at("2026-12-02T10:09:58Z"), i.published)
        assertEquals(at("2026-12-02T10:09:58.123Z"), i.updated)
        assertEquals(listOf("maps", "memory"), i.categories)
    }

    @Test fun mastodonItemsWithoutTitles() {
        val f = feed("mastodon-rss.xml")
        assertEquals("Birdwatch Bot", f.title)
        assertEquals(2, f.items.size)
        val i = f.items[0]
        assertEquals("", i.title)
        assertEquals("https://social.example/@birdwatch/113000000000000001", i.id)
        assertEquals("https://social.example/@birdwatch/113000000000000001", i.url)
        assertEquals("", i.externalUrl)
        assertEquals("<p>Three robins on the feeder this morning. One of them is clearly in charge.</p>", i.summaryHtml)
        assertEquals("https://files.social.example/media_attachments/files/113/000/000/original/robins.jpg", i.imageUrl)
        assertEquals(listOf("birds"), i.categories)
        assertEquals("", f.items[1].imageUrl)
    }

    @Test fun redditAtom() {
        val f = feed("reddit-atom.xml")
        assertEquals("handtools", f.title)
        assertEquals("https://www.reddit.com/r/handtools/", f.siteUrl)
        assertEquals("https://www.redditstatic.com/icon.png/", f.iconUrl)
        assertEquals("A place to talk about planes, saws and chisels.", f.description)
        val i = f.items.single()
        assertEquals("t3_1abcde", i.id)
        assertEquals("Old plane & a rusty iron", i.title) // double-escaped in a type="text" title
        assertEquals("https://www.reddit.com/r/handtools/comments/1abcde/old_plane/", i.url)
        assertEquals("/u/shavings_everywhere", i.author)
        assertEquals("https://b.thumbs.redditmedia.com/abcdef123456.jpg", i.imageUrl)
        assertEquals(listOf("r/handtools"), i.categories)
        assertTrue(i.contentHtml.contains("<p>Found this at a flea market. Worth restoring?</p>"))
    }

    @Test fun jsonFeed11() {
        val f = feed("jsonfeed-11.json", base = "https://smallsoftware.example/feed.json", type = "application/feed+json")
        assertEquals("json", f.format)
        assertEquals("Small Software Log", f.title)
        assertEquals("https://smallsoftware.example/", f.siteUrl)
        assertEquals("https://smallsoftware.example/feed.json", f.selfUrl)
        assertEquals("Notes on tiny tools", f.description)
        assertEquals("https://smallsoftware.example/icon-512.png", f.iconUrl)
        val a = f.items[0]
        assertEquals("https://smallsoftware.example/2026/12/02/link-to-a-good-essay", a.url)
        assertEquals("https://essays.example/on-small-tools", a.externalUrl)
        assertEquals("A good essay on small tools \u2192", a.title)
        assertEquals("<p>Worth reading twice. It says \u201Csmall\u201D means <em>finished</em>.</p>", a.contentHtml)
        assertEquals("<p>A link to an essay.</p>", a.summaryHtml)
        assertEquals("Guest Writer", a.author)
        assertEquals(at("2026-12-02T14:30:00Z"), a.published)
        assertEquals(listOf("links", "tools"), a.categories)
        val b = f.items[1]
        assertEquals("1042", b.id) // a number id
        assertEquals("", b.title)
        assertEquals("https://smallsoftware.example/2026/11/30/plain-text-post", b.url)
        assertEquals("<p>No title on this one.</p><p>Just two paragraphs &amp; an ampersand. \uD83D\uDE00</p>", b.contentHtml)
        assertEquals("Sam Kettle", b.author) // feed-level authors
        assertEquals("https://smallsoftware.example/images/plain.png", b.imageUrl)
        assertEquals(listOf(Enclosure("https://smallsoftware.example/audio/note.m4a", "audio/x-m4a", 123456L)), b.enclosures)
        assertEquals(at("2026-11-30T12:00:00Z"), b.published)
        assertEquals(at("2026-12-01T08:00:00Z"), b.updated)
    }

    @Test fun jsonFeed10AuthorAndLeadingWhitespace() {
        val json = """

            {"version":"https://jsonfeed.org/version/1","title":"Old JSON","author":{"name":"Solo Writer"},
             "items":[{"id":"a","content_html":"<p>x</p>","url":"https://old.example/a"}]}
        """
        val f = FeedParser.parse(json.toByteArray(), "https://old.example/feed.json", "application/json; charset=utf-8")
        assertEquals("Old JSON", f.title)
        assertEquals("Solo Writer", f.items.single().author)
        assertEquals("", f.items.single().externalUrl)
    }

    @Test fun rdfRss10() {
        val f = feed("rdf-rss10.xml")
        assertEquals("rdf", f.format)
        assertEquals("Lab Notes", f.title)
        assertEquals("https://lab-notes.example/", f.siteUrl)
        assertEquals("Results that did not make a paper", f.description)
        assertEquals("https://lab-notes.example/logo.gif", f.iconUrl)
        assertEquals(2, f.items.size)
        val i = f.items[0]
        assertEquals("https://lab-notes.example/2026/12/yeast-at-cold", i.id)
        assertEquals("https://lab-notes.example/2026/12/yeast-at-cold", i.url)
        assertEquals("Yeast at four degrees", i.title)
        assertEquals("Lab Group B", i.author)
        assertEquals(at("2026-12-01T08:00:00Z"), i.published)
        assertEquals(listOf("biology"), i.categories)
        assertEquals("<p>Slower, but <strong>not</strong> stopped.</p>", i.contentHtml)
        assertEquals(at("2026-11-15T00:00:00Z"), f.items[1].published)
    }

    @Test fun atom03() {
        val f = feed("atom03.xml")
        assertEquals("atom", f.format)
        assertEquals("Old & Still Running", f.title)
        assertEquals("http://oldblog.example/", f.siteUrl)
        assertEquals("Posting since the early days", f.description)
        val a = f.items[0]
        assertEquals("tag:oldblog.example,2026:entry-123", a.id)
        assertEquals("http://oldblog.example/archives/000123.html", a.url)
        assertEquals(at("2026-11-29T22:10:00Z"), a.published) // issued
        assertEquals(at("2026-11-29T22:10:00Z"), a.updated) // modified
        assertEquals("<p>The server in the closet keeps going.</p>", a.summaryHtml)
        assertEquals("<p>The server in the closet keeps <em>going</em>.</p>", a.contentHtml)
        assertEquals("Webmaster Jo", a.author)
        assertEquals("<p>Hello from base64</p>", f.items[1].contentHtml)
        assertEquals("<p>A <b>bold</b> claim.</p>", f.items[2].contentHtml)
    }

    // Addresses -----------------------------------------------------------------------------------------------------

    @Test fun xmlBaseAndRelativeLinks() {
        val f = feed("xml-base-atom.xml", base = "https://elsewhere.example/feeds/relative.xml")
        assertEquals("https://relative.example/blog/", f.siteUrl)
        assertEquals("https://relative.example/blog/atom.xml", f.selfUrl)
        assertEquals("https://relative.example/favicon.ico", f.iconUrl)
        val a = f.items[0]
        assertEquals("https://relative.example/blog/posts/first.html", a.url)
        assertEquals("<p>See <a href=\"https://relative.example/blog/about.html\">about</a>.</p>" +
            "<img src=\"https://relative.example/blog/posts/img/first.png\" alt=\"\">", a.contentHtml)
        assertEquals("https://relative.example/blog/posts/img/first.png", a.imageUrl)
        val b = f.items[1]
        assertEquals("https://relative.example/root-relative.html", b.url)
        assertEquals(listOf(Enclosure("https://relative.example/blog/media/clip.mp4", "video/mp4", 1000L)), b.enclosures)
        assertNull(b.updated)
        assertEquals(at("2026-11-30T00:00:00Z"), b.published)
    }

    @Test fun relativeRssLinksResolveAgainstTheSiteLinkThenTheFeedAddress() {
        val f = feed("rss091.xml", base = "http://weatherdesk.example/rss/feed.xml")
        assertEquals("Weather Desk", f.title)
        assertEquals("http://weatherdesk.example/sun.gif", f.iconUrl)
        assertEquals("http://weatherdesk.example/forecast/wind.html", f.items[1].url)
        assertEquals("http://weatherdesk.example/forecast/wind.html", f.items[1].id)
        assertNull(f.items[1].published)
        val noSite = parse("<rss><channel><title>t</title><item><link>p/1.html</link></item></channel></rss>",
            base = "https://nosite.example/feeds/main.xml")
        assertEquals("", noSite.siteUrl)
        assertEquals("https://nosite.example/feeds/p/1.html", noSite.items.single().url)
    }

    @Test fun relativeImagesInContentResolveAgainstTheItemPage() {
        val f = parse("""<rss><channel><link>https://site.example/</link><item><link>https://site.example/2026/12/post/</link>
            <description><![CDATA[<p><img src="pic.png" srcset="pic.png 1x, /big/pic.png 2x"><a href="#note">n</a></p>]]></description>
            </item></channel></rss>""")
        val i = f.items.single()
        assertEquals("https://site.example/2026/12/post/pic.png", i.imageUrl)
        assertTrue(i.summaryHtml, i.summaryHtml.contains("srcset=\"https://site.example/2026/12/post/pic.png 1x, https://site.example/big/pic.png 2x\""))
        assertTrue(i.summaryHtml.contains("href=\"#note\""))
    }

    // Link posts ----------------------------------------------------------------------------------------------------

    @Test fun rssLinkPostUsesThePermalinkGuid() {
        val f = feed("linkblog-rss.xml")
        val a = f.items[0]
        assertEquals("https://pointernotes.example/linked/2026/12/02/quiet-keyboards", a.url)
        assertEquals("https://elsewhere.example/essays/quiet-keyboards", a.externalUrl)
        assertEquals("https://pointernotes.example/linked/2026/12/02/quiet-keyboards", a.id)
        // own post: link and guid agree
        assertEquals("https://pointernotes.example/2026/12/01/own-post", f.items[1].url)
        assertEquals("", f.items[1].externalUrl)
        // www. on one side only is the same site
        assertEquals("https://www.pointernotes.example/2026/11/30/www-variant", f.items[2].url)
        assertEquals("", f.items[2].externalUrl)
        // an opaque guid is no permalink: nothing to swap
        assertEquals("https://elsewhere.example/another", f.items[3].url)
        assertEquals("", f.items[3].externalUrl)
        assertEquals("pointer-9001", f.items[3].id)
    }

    @Test fun atomLinkPostUsesTheRelatedLink() {
        val f = feed("linkblog-atom.xml")
        val a = f.items[0]
        assertEquals("https://pointernotes.example/linked/2026/12/02/quiet-keyboards", a.url)
        assertEquals("https://elsewhere.example/essays/quiet-keyboards", a.externalUrl)
        assertEquals("Pointer Editor", a.author)
        assertEquals(at("2026-12-02T20:05:00Z"), a.updated)
        val b = f.items[1]
        assertEquals("https://pointernotes.example/2026/12/01/own-post", b.url)
        assertEquals("", b.externalUrl)
        assertEquals("", b.author)
    }

    @Test fun linkPostNeedsAKnownSite() {
        val f = parse("""<rss><channel><title>t</title><item><link>https://other.example/x</link>
            <guid>https://inline.example/p/1</guid></item></channel></rss>""")
        assertEquals("https://other.example/x", f.items.single().url)
        assertEquals("", f.items.single().externalUrl)
    }

    // Text ----------------------------------------------------------------------------------------------------------

    @Test fun undeclaredEntitiesAndBareAmpersands() {
        val f = feed("entities-ampersands.xml")
        assertEquals("Fish & Chips Weekly", f.title)
        assertEquals("https://fishandchips.example/?a=1&b=2", f.siteUrl)
        assertEquals("Batter, salt & vinegar \u2013 no, just batter", f.description)
        val i = f.items.single()
        assertEquals("Salt & vinegar: a ranking \u00A9 2026", i.title)
        assertEquals("https://fishandchips.example/post?id=7&ref=rss", i.url)
        assertEquals("Ranked by crunch & by tang. Caf\u00E9 style \u2026", i.summaryHtml)
        assertEquals("Head Fryer", i.author)
        assertEquals(at("2026-12-02T09:05:00Z"), i.published)
    }

    @Test fun cdataAndDoubleEscapedHtml() {
        val f = feed("cdata-double-escaped.xml")
        assertEquals("Kettle & Pot", f.title)
        val a = f.items[0]
        assertEquals("Green & black: a side by side", a.title)
        assertEquals("<p>Two cups, &amp; one timer.</p>", a.summaryHtml)
        assertEquals("<p>Two cups, &amp; one <a href=\"https://kettleandpot.example/timer\">timer</a>.</p>" +
            "<p>Brew   the green cooler.</p>", a.contentHtml)
        assertEquals("The Tea Desk", a.author)
        assertEquals(at("2026-12-01T15:00:00Z"), a.published)
        val b = f.items[1]
        assertEquals("Why I stopped using <video> in posts", b.title) // not a formatting tag: kept
        assertEquals("kettle-video-post", b.id)
        assertEquals("", b.url)
        assertEquals("Short answer: <i>bandwidth</i>.", b.summaryHtml)
    }

    @Test fun atomTextTypesAreHandled() {
        val f = feed("xml-base-atom.xml")
        assertEquals("Use <b> for bold", f.items[0].title) // type="text": the brackets are words
        assertEquals("<p>Plain &lt;text&gt; with<br>two lines &amp; more</p>", f.items[0].summaryHtml)
        assertEquals("Second post", f.items[1].title) // type="html": markup removed
        assertEquals("<p>Second body</p>", f.items[1].contentHtml)
    }

    @Test fun atomOutOfLineContentIsIgnored() {
        val f = parse("""<feed xmlns="http://www.w3.org/2005/Atom"><title>t</title><entry><id>e1</id><title>x</title>
            <content type="video/mp4" src="https://v.example/clip.mp4"/><summary>s</summary></entry></feed>""")
        assertEquals("", f.items.single().contentHtml)
        assertEquals("<p>s</p>", f.items.single().summaryHtml)
    }

    @Test fun unescapedHtmlInsideDescriptionIsKept() {
        val f = parse("""<rss><channel><item><title>t</title><description>Hello <b>world</b> &amp; friends</description>
            </item></channel></rss>""")
        assertEquals("Hello <b>world</b> &amp; friends", f.items.single().summaryHtml)
    }

    @Test fun authorForms() {
        val f = parse("""<rss><channel><title>t</title><managingEditor>desk@site.example (Night Desk)</managingEditor>
            <item><title>a</title><author>someone@site.example (River Stone)</author></item>
            <item><title>b</title><author>Field Writer &lt;field@site.example&gt;</author></item>
            <item><title>c</title><author>noreply@site.example</author></item>
            <item><title>d</title></item>
            </channel></rss>""")
        assertEquals(listOf("River Stone", "Field Writer", "Night Desk", "Night Desk"), f.items.map { it.author })
    }

    // Images --------------------------------------------------------------------------------------------------------

    @Test fun trackersAreSkippedWhenPickingTheListImage() {
        val f = feed("feedburner-rss.xml")
        val i = f.items.single()
        assertEquals("https://pocketscience.example/images/egg.jpg", i.imageUrl)
    }

    @Test fun mediaContentWithImageTypeAndNestedThumbnail() {
        val f = parse("""<rss xmlns:media="http://search.yahoo.com/mrss/"><channel><title>t</title>
            <item><title>a</title><media:content url="https://m.example/a.mp4" type="video/mp4"/>
              <media:content url="https://m.example/a.webp" type="image/webp"/></item>
            <item><title>b</title><media:content url="https://m.example/b.mp4" medium="video">
              <media:thumbnail url="https://m.example/b-thumb.jpg"/></media:content></item>
            <item><title>c</title><enclosure url="https://m.example/c.png" type="image/png" length="99"/></item>
            <item><title>d</title><media:content url="https://m.example/d.jpeg"/></item>
            </channel></rss>""")
        assertEquals(
            listOf("https://m.example/a.webp", "https://m.example/b-thumb.jpg", "https://m.example/c.png", "https://m.example/d.jpeg"),
            f.items.map { it.imageUrl },
        )
    }

    // Namespaces ----------------------------------------------------------------------------------------------------

    @Test fun feedburnerOrigLinkAndUnusualPrefixes() {
        val f = feed("feedburner-rss.xml")
        assertEquals("https://feeds.feedburner.com/PocketScience", f.selfUrl) // a10:link
        val i = f.items.single()
        assertEquals("https://pocketscience.example/2026/12/floating-eggs.html", i.url) // feedburner:origLink
        assertEquals("pocket-science-504", i.id)
        assertEquals("Kitchen Lab", i.author) // dcterms:creator
        assertEquals(at("2026-12-02T07:00:00Z"), i.published) // dcterms:date
    }

    @Test fun prefixedAtomRoot() {
        val f = parse("""<?xml version="1.0"?><a:feed xmlns:a="http://www.w3.org/2005/Atom"><a:title>Prefixed</a:title>
            <a:link href="https://prefixed.example/"/><a:entry><a:id>p1</a:id><a:title>One</a:title>
            <a:link href="https://prefixed.example/1"/><a:updated>2026-12-02T00:00:00Z</a:updated></a:entry></a:feed>""")
        assertEquals("atom", f.format)
        assertEquals("Prefixed", f.title)
        assertEquals("https://prefixed.example/", f.siteUrl)
        assertEquals("https://prefixed.example/1", f.items.single().url)
        assertEquals("One", f.items.single().title)
    }

    @Test fun rssWithoutRootElementAndUppercaseTags() {
        val f = parse("<CHANNEL><TITLE>Shouty</TITLE><LINK>https://shout.example/</LINK><ITEM><TITLE>Hi</TITLE>" +
            "<LINK>https://shout.example/hi</LINK><PUBDATE>Wed, 02 Dec 2026 10:00:00 GMT</PUBDATE></ITEM></CHANNEL>")
        assertEquals("Shouty", f.title)
        assertEquals("https://shout.example/hi", f.items.single().url)
        assertEquals(at("2026-12-02T10:00:00Z"), f.items.single().published)
    }

    @Test fun serverWarningBeforeTheFeed() {
        val f = parse("<br />\n<b>Warning</b>:  Cannot modify header information in <b>/srv/site/inc.php</b> on line <b>9</b><br />\n" +
            "<?xml version=\"1.0\"?><rss version=\"2.0\"><channel><title>Noisy</title><item><title>a</title>" +
            "<guid>n1</guid></item></channel></rss>")
        assertEquals("Noisy", f.title)
        assertEquals("n1", f.items.single().id)
    }

    // Ids -----------------------------------------------------------------------------------------------------------

    @Test fun itemIdsFallBackToAStableHash() {
        val xml = """<rss><channel><title>t</title>
            <item><title>Alpha</title><pubDate>Wed, 02 Dec 2026 10:00:00 GMT</pubDate></item>
            <item><title>Beta</title><pubDate>Wed, 02 Dec 2026 10:00:00 GMT</pubDate></item>
            <item><description>only words</description></item>
            <item></item>
            </channel></rss>"""
        val ids = parse(xml).items.map { it.id }
        assertEquals(ids, parse(xml).items.map { it.id })
        assertTrue(ids.all { it.startsWith("h:") && it.length == 42 })
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(FeedParser.itemId("Alpha", "Wed, 02 Dec 2026 10:00:00 GMT"), ids[0])
    }

    @Test fun guidWinsOverLinkAndAtomIdOverLink() {
        val rss = parse("<rss><channel><item><guid>g-1</guid><link>https://inline.example/1</link></item></channel></rss>")
        assertEquals("g-1", rss.items.single().id)
        val noGuid = parse("<rss><channel><item><link>https://inline.example/2</link></item></channel></rss>")
        assertEquals("https://inline.example/2", noGuid.items.single().id)
        val atomNoId = parse("""<feed xmlns="http://www.w3.org/2005/Atom"><entry><link href="https://inline.example/3"/></entry></feed>""")
        assertEquals("https://inline.example/3", atomNoId.items.single().id)
    }

    @Test fun jsonItemsWithoutIdOrUrlGetAHash() {
        val f = parse("""{"version":"https://jsonfeed.org/version/1.1","title":"t","items":[{"title":"x","date_published":"2026-12-02"}]}""")
        assertTrue(f.items.single().id.startsWith("h:"))
        assertEquals(at("2026-12-02T00:00:00Z"), f.items.single().published)
    }

    // Encodings -----------------------------------------------------------------------------------------------------

    private fun assertCafe(f: ParsedFeed) {
        assertEquals("Caf\u00E9 Corner", f.title)
        assertEquals("Cr\u00E8me, cr\u00EApes and \u201Cproper\u201D coffee", f.description)
        assertEquals("The na\u00EFve barista\u2019s guide \u2013 part 2", f.items.single().title)
        assertEquals("Price: \u20AC3 or \u00A32.50", f.items.single().summaryHtml)
    }

    @Test fun windows1252FromTheXmlDeclaration() = assertCafe(feed("windows-1252.xml"))

    @Test fun windows1252FromTheContentType() =
        assertCafe(feed("windows-1252-undeclared.xml", type = "application/rss+xml; charset=windows-1252"))

    @Test fun invalidUtf8WithNoDeclarationFallsBackToWindows1252() = assertCafe(feed("windows-1252-undeclared.xml"))

    @Test fun declarationWinsOverTheContentType() =
        assertCafe(feed("windows-1252.xml", type = "text/xml; charset=utf-8"))

    @Test fun iso88591IsReadAsWindows1252() {
        val head = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><rss><channel><title>".toByteArray(Charsets.US_ASCII)
        val tail = "</title></channel></rss>".toByteArray(Charsets.US_ASCII)
        val body = byteArrayOf(0x93.toByte(), 'Q'.code.toByte(), 0x94.toByte(), ' '.code.toByte(), 0xE9.toByte())
        val f = FeedParser.parse(head + body + tail, "https://x.example/")
        assertEquals("\u201CQ\u201D \u00E9", f.title)
    }

    @Test fun utf16WithBom() {
        val f = feed("utf16-bom.xml")
        assertEquals("atom", f.format)
        assertEquals("\u5C0F\u3055\u306A\u5E97 Notes", f.title)
        assertEquals("\u00DCber den Gartenzaun", f.items.single().title)
        assertEquals("<p>Gr\u00FC\u00DFe \uD83C\uDF3B</p>", f.items.single().contentHtml)
        assertEquals(at("2026-12-01T16:02:03Z"), f.items.single().updated)
    }

    @Test fun utf16BigEndianWithoutBom() {
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><rss><channel><title>\u00C5ngstr\u00F6m</title></channel></rss>"
        assertEquals("\u00C5ngstr\u00F6m", FeedParser.parse(xml.toByteArray(Charsets.UTF_16BE), "https://x.example/").title)
    }

    @Test fun aFalseUtf16DeclarationOnUtf8BytesIsIgnored() {
        val xml = "<?xml version=\"1.0\" encoding=\"utf-16\"?><rss><channel><title>na\u00EFve</title></channel></rss>"
        assertEquals("na\u00EFve", FeedParser.parse(xml.toByteArray(Charsets.UTF_8), "https://x.example/").title)
    }

    @Test fun leadingBomAndBlankLinesBeforeTheDeclaration() {
        val f = feed("leading-bom-blank.xml")
        assertEquals("Leading Blank \u2605", f.title)
        assertEquals("https://leading.example/1", f.items.single().url)
    }

    // Not feeds -----------------------------------------------------------------------------------------------------

    @Test fun anHtmlPageIsNotAFeed() {
        assertNotAFeed(bytes("html-page.html"), "text/html", "HTML")
        assertNotAFeed("<html><body><p>hi</p></body></html>".toByteArray(), null, "HTML")
    }

    @Test fun otherThingsAreNotFeeds() {
        assertNotAFeed(ByteArray(0), null, "empty")
        assertNotAFeed("   \n ".toByteArray(), null, "empty")
        assertNotAFeed("just some words".toByteArray())
        assertNotAFeed("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray(), null, "svg")
        assertNotAFeed("<opml version=\"2.0\"><body/></opml>".toByteArray(), null, "OPML")
        assertNotAFeed("{\"hello\": 1}".toByteArray(), "application/json", "JSON Feed")
        assertNotAFeed("{oops".toByteArray(), null, "not valid JSON")
        assertNotAFeed("[1, 2]".toByteArray(), "application/json", "JSON Feed")
    }

    // Whole-fixture sanity ------------------------------------------------------------------------------------------

    @Test fun everyFixtureGivesNonEmptyIdsAndAbsoluteUrls() {
        val names = listOf(
            "wordpress-rss2.xml", "blogger-atom.xml", "github-releases-atom.xml", "youtube-atom.xml", "podcast-rss.xml",
            "substack-rss.xml", "ghost-rss.xml", "medium-rss.xml", "mastodon-rss.xml", "reddit-atom.xml",
            "jsonfeed-11.json", "rdf-rss10.xml", "atom03.xml", "xml-base-atom.xml", "windows-1252.xml",
            "utf16-bom.xml", "entities-ampersands.xml", "leading-bom-blank.xml", "cdata-double-escaped.xml",
            "linkblog-rss.xml", "linkblog-atom.xml", "rss091.xml", "feedburner-rss.xml",
        )
        for (n in names) {
            val f = feed(n)
            assertFalse(n, f.items.isEmpty())
            for (i in f.items) {
                assertTrue("$n id", i.id.isNotBlank())
                for (u in listOf(i.url, i.externalUrl, i.imageUrl) + i.enclosures.map { it.url }) {
                    assertTrue("$n url '$u'", u.isEmpty() || u.startsWith("http://") || u.startsWith("https://"))
                }
                assertNotEquals("$n title has markup", true, i.title.contains("&amp;"))
            }
        }
    }
}
