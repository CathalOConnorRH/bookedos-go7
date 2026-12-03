// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.extract

import com.bookedos.feeds.core.Extracted
import com.bookedos.feeds.core.html.Sanitize
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Webpage Text against synthetic pages (core/src/test/resources/pages), each written to mimic one kind of site's
 * markup. All text in them is invented for these tests.
 */
class ExtractTest {

    private fun page(name: String): String =
        requireNotNull(javaClass.getResource("/pages/$name.html")) { "missing fixture $name" }.readText()

    private fun extract(name: String, url: String): Extracted = Extract.webpageText(page(name), url)

    private fun text(r: Extracted) = Sanitize.plainText(r.html)

    /** Elements the page layout engine understands. */
    private val engineTags = setOf(
        "p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "ul", "ol", "li", "pre", "code", "figure", "img",
        "figcaption", "a", "em", "i", "strong", "b", "sup", "sub", "br", "hr", "small", "table", "caption", "thead",
        "tbody", "tfoot", "tr", "th", "td",
    )

    private fun assertArticle(
        r: Extracted,
        present: List<String>,
        absent: List<String> = emptyList(),
        captions: List<String> = emptyList(),
        title: String? = null,
        byline: String? = null,
    ) {
        val t = text(r)
        assertTrue("expected usable, got length ${r.textLength}: $t", r.usable)
        for (s in present) assertTrue("missing: $s\n--- in ---\n$t", t.contains(s))
        for (s in absent) assertFalse("should be gone: $s\n--- in ---\n$t", t.contains(s))
        val body = Jsoup.parseBodyFragment(r.html).body()
        val figcaptions = body.select("figcaption").map { it.text() }
        for (c in captions) assertTrue("caption missing: $c in $figcaptions", figcaptions.any { it.contains(c) })
        for (img in body.select("img")) {
            assertTrue("image not absolute: ${img.attr("src")}", img.attr("src").startsWith("https://") || img.attr("src").startsWith("http://"))
        }
        for (a in body.select("a[href]")) {
            val h = a.attr("href")
            assertTrue("bad link: $h", h.startsWith("http://") || h.startsWith("https://") || h.startsWith("mailto:") || h.startsWith("#"))
        }
        val stray = body.allElements.drop(1).map { it.normalName() }.filter { it !in engineTags }.toSet()
        assertTrue("tags the engine does not know: $stray", stray.isEmpty())
        assertEquals(t.length, r.textLength)
        if (title != null) assertEquals(title, r.title)
        if (byline != null) assertEquals(byline, r.byline)
    }

    private fun assertNotArticle(r: Extracted) {
        assertFalse("expected not usable: ${text(r)}", r.usable)
    }

    // ---- articles -------------------------------------------------------------------------------------------------

    @Test
    fun wordpressPostWithSidebarCommentsAndShareBar() {
        val r = extract("wordpress", "https://hearthnotes.example/2026/03/cast-iron/")
        assertArticle(
            r,
            present = listOf(
                "The skillet arrived from a garage sale with a crust of rust",
                "Seasoning is polymerised oil, and it bonds best in many thin coats",
                "which is the real secret of keeping it nonstick.",
                "Seasoning in thin layers",
            ),
            absent = listOf(
                "Share on Facebook", "Why I switched my wok to carbon steel", "potato halves dipped in salt",
                "Leave a Reply", "Recent Posts", "About the Kitchen", "Proudly powered", "Previous: Sourdough",
                "Kitchen projects for patient people",
            ),
            captions = listOf("The skillet on day one, before the vinegar bath."),
            title = "Restoring a Cast Iron Skillet the Slow Way",
            byline = "Odile Brannigan",
        )
        assertEquals("https://hearthnotes.example/wp-content/uploads/2026/03/skillet-before-1200x800.jpg", r.leadImageUrl)
        // srcset: the smallest candidate at least 1200 px wide
        assertTrue(r.html.contains("skillet-before-1536x1024.jpg"))
        assertFalse("tracking pixel kept", r.html.contains("pixel.wp.com"))
    }

    @Test
    fun newsSiteWithNavAdsRelatedAndNewsletter() {
        val r = extract("news", "https://valleyledger.example/local/2026/04/flood-barrier")
        assertArticle(
            r,
            present = listOf(
                "met in a school gymnasium on Thursday night",
                "Several homeowners on Mill Street reported that their flood premiums had nearly doubled",
                "The councils plan to vote in June",
            ),
            absent = listOf(
                "Advertisement", "Get the Morning Ledger", "Our newsletter lands", "Related coverage",
                "Insurers retreat from riverside policies", "Most read", "Obituaries", "Subscribe for \$1",
                "All rights reserved",
            ),
            captions = listOf("Volunteers stacked sandbags along Mill Street"),
            title = "River towns weigh a shared flood barrier as insurance costs climb",
            byline = "Corin Matsuda",
        )
        // og:image wins over twitter:image and is made absolute
        assertEquals("https://valleyledger.example/media/2026/04/levee-wide.jpg", r.leadImageUrl)
        assertTrue(r.html.contains("https://valleyledger.example/media/2026/04/levee-wide-1200.jpg"))
    }

    @Test
    fun substackPost() {
        val r = extract("substack", "https://spincycle.substack.com/p/laundromat-economics")
        assertArticle(
            r,
            present = listOf(
                "the business is not about washing clothes",
                "Owners watch those cycle counts the way farmers watch the sky.",
                "the place is never, ever empty.",
            ),
            absent = listOf(
                "reader-supported publication", "Type your email", "Discussion about this post",
                "Recommended posts", "Start writing", "Like 214",
            ),
            captions = listOf("Machine number seven"),
            title = "The quiet economics of the corner laundromat",
            byline = "Ines Okafor-Lind",
        )
        assertTrue(r.html.contains("https://substackcdn.example/image/fetch/w_1456/machines.jpg"))
    }

    @Test
    fun mediumStylePostWithPictureSourcesOnly() {
        val r = extract("medium", "https://medium.com/@rafedh/sleep-log-3f2a9c")
        assertArticle(
            r,
            present = listOf(
                "I kept the promise for three hundred and sixty one days",
                "consistency mattered more than duration",
                "the boring advice is boring because it works.",
            ),
            absent = listOf("Recommended from Medium", "More from Rafe", "Responses (18)", "6 min read", "Sign up"),
            captions = listOf("Bedtimes drifted later every winter weekend"),
            title = "What a year of logging my sleep actually taught me",
            byline = "Rafe Delacroix-Hume",
        )
        // the img had no src: the <source> srcset gives one (closest to 1200 px, at least as wide)
        assertTrue(r.html.contains("https://miro.medium.example/v2/resize:fit:1400/1*sleepchart.png"))
    }

    @Test
    fun ghostBlogWithJsonLdAuthor() {
        val r = extract("ghost", "https://wrenandreed.example/winter-birding/")
        assertArticle(
            r,
            present = listOf(
                "I have been teaching myself to bird with my ears instead",
                "robins leave thoughtful gaps",
                "If you are not sure what it is, it is probably a robin.",
            ),
            absent = listOf("Read next", "Owls of the ring road", "Sign up for more like this", "Join the discussion"),
            captions = listOf("The hedge behind the allotments"),
            title = "Field notes from a winter of birding by ear",
            byline = "Saoirse Vandermeer",
        )
        assertTrue(r.html.contains("<blockquote>"))
        assertTrue(r.html.contains("https://wrenandreed.example/content/images/size/w2000/2026/02/hedge.jpg"))
    }

    @Test
    fun documentationPageKeepsCodeAndDropsSideNav() {
        val r = extract("docs", "https://tidewater.example/docs/retries/")
        assertArticle(
            r,
            present = listOf(
                "Retries are off by default",
                "maxAttempts = 4",
                "A payment retried after a timeout may be charged twice.",
                "A sudden rise in retries is often the first visible sign",
            ),
            absent = listOf("Testing with fakes", "On this page", "Edit this page", "Next: Timeouts", "Search docs"),
        )
        assertTrue(r.title.contains("Configuring retries"))
        val pre = Jsoup.parseBodyFragment(r.html).select("pre code").first()!!.wholeText()
        assertTrue("code lines kept", pre.contains("    retry {\n        maxAttempts = 4"))
    }

    @Test
    fun longReadWithLazyImagesAndCaptions() {
        val r = extract("longread", "https://longformquarterly.example/2026/ledger/")
        assertArticle(
            r,
            present = listOf(
                "smells, faintly but unmistakably, of paraffin",
                "consistent noise, it turns out, can be corrected for",
                "some things should stay where they were written.",
            ),
            absent = listOf("Longform Quarterly is published", "Issues"),
            captions = listOf(
                "Entries from the winter of 1911",
                "The last three keepers to serve together",
                "Carrow Rock from the air",
            ),
            title = "The Lighthouse Keepers' Ledger",
            byline = "Hollis Antwerp",
        )
        // data-srcset with widths 400 to 2400: 1200 is the target
        assertTrue(r.html.contains("https://longformquarterly.example/images/ledger-open-1200.jpg"))
        // data-src over a placeholder src
        assertTrue(r.html.contains("https://longformquarterly.example/images/keepers-1938.jpg"))
        assertFalse(r.html.contains("placeholder.png"))
        assertFalse(r.html.contains("data:image"))
        assertEquals("https://longformquarterly.example/images/ledger-open-1200.jpg", r.leadImageUrl)
    }

    @Test
    fun shortTwoParagraphPostIsUsable() {
        val r = extract("short", "https://pellworth.example/2026/05/gate")
        assertArticle(
            r,
            present = listOf("replaced the rotten gate on the east side", "Keys for the new padlock are in the shed tin"),
            absent = listOf("Archive"),
        )
        assertTrue("about 400 characters: ${r.textLength}", r.textLength in Extract.MIN_TEXT..500)
    }

    @Test
    fun footnotesKeepWorkingLinks() {
        val r = extract("footnotes", "https://marginalia.example/essays/sheep")
        assertArticle(
            r,
            present = listOf(
                "special number words that had nothing to do with everyday speech",
                "The sets varied from valley to valley",
                "learned it as a skipping game",
            ),
            absent = listOf("Marginalia is written slowly", "Essays"),
            title = "On the counting of sheep",
            byline = "Dov Ellery-Prinz",
        )
        val body = Jsoup.parseBodyFragment(r.html).body()
        assertEquals("#fn-1", body.selectFirst("sup a")!!.attr("href"))
        assertTrue(body.getElementById("fn-1") != null)
        assertTrue(body.getElementById("fnref-1") != null)
    }

    @Test
    fun dataTableIsKept() {
        val r = extract("table", "https://quietpages.example/reviews/budget-readers")
        assertArticle(
            r,
            present = listOf("used each of them as my only reading device", "Quire Seven", "Touch and pen", "missed least"),
            absent = listOf("Best lamps for reading", "Popular"),
            title = "Comparing four budget e-readers after six months",
            byline = "Liesl Moraga",
        )
        val table = Jsoup.parseBodyFragment(r.html).selectFirst("table")!!
        assertEquals(5, table.select("tr").size)
        assertEquals("What I measured", table.selectFirst("caption")!!.text())
        assertEquals(5, table.select("th").size)
    }

    @Test
    fun forumThreadKeepsThePosts() {
        val r = extract("forum", "https://spokewise.example/threads/ticking-hub.4471/")
        assertArticle(
            r,
            present = listOf(
                "faint ticking sound, once per wheel revolution",
                "very often a spoke rather than the hub",
                "the ticking stopped completely",
            ),
            absent = listOf("Similar threads", "Creaking bottom bracket", "Terms and rules", "Register"),
            title = "Old bicycle hub making a ticking noise under load",
        )
        // the <br><br> inside a post becomes a paragraph break
        val paragraphs = Jsoup.parseBodyFragment(r.html).select("p").map { it.text() }
        assertTrue(paragraphs.any { it.startsWith("The bike is about twenty years old") })
    }

    @Test
    fun recipePageKeepsStoryAndRecipeCard() {
        val r = extract("recipe", "https://crumbandkettle.example/brown-butter-oat-cookies/")
        assertArticle(
            r,
            present = listOf(
                "These cookies started as an accident.",
                "A pinch of flaky salt on top",
                "1 cup packed brown sugar",
                "Pour it over the sugar, let it cool for ten minutes",
            ),
            absent = listOf(
                "Advertisement", "Made these twice this week", "coconut oil instead", "Popular recipes",
                "Grab a cup of tea", "Pin it",
            ),
            title = "Brown Butter Oat Cookies with Sea Salt",
            byline = "Marisol Tennant",
        )
        assertTrue(r.html.contains("<ol>"))
    }

    @Test
    fun spanishArticle() {
        val r = extract("spanish", "https://diariodelsur.example/local/mercados-jovenes")
        assertArticle(
            r,
            present = listOf(
                "los puestos del mercado de San Bartolom\u00E9 cerraban uno tras otro",
                "\u00ABLa gente quiere saber de d\u00F3nde viene lo que come\u00BB",
                "un lugar de paso para turistas.",
            ),
            absent = listOf("Compartir en redes", "Noticias relacionadas", "Todos los derechos reservados", "Deportes"),
            title = "Los mercados de abastos recuperan a los vecinos j\u00F3venes",
            byline = "Luc\u00EDa Ferr\u00E1ndiz",
        )
    }

    @Test
    fun inlineStylesAndDivsInsteadOfParagraphs() {
        val r = extract("divsoup", "https://tinkerbench.example/watch-repair.html")
        assertArticle(
            r,
            present = listOf(
                "bought a broken wristwatch for the price of a sandwich",
                "I ground my own blade on an oil stone",
                "found it only by sweeping a magnet slowly across the tiles",
                "kept time within a minute a day ever since.",
            ),
            absent = listOf("Contact", "share this", "Filed under"),
            title = "Notes on repairing a mechanical wristwatch at the kitchen table",
        )
        assertFalse("inline styles stripped", r.html.contains("style="))
        val paragraphs = Jsoup.parseBodyFragment(r.html).select("p")
        assertTrue("divs became paragraphs: ${paragraphs.size}", paragraphs.size >= 5)
    }

    @Test
    fun ampPageWithAmpImg() {
        val r = extract("amp", "https://prairieweekly.example/2026/05/telescopes/amp/")
        assertArticle(
            r,
            present = listOf(
                "owns four telescopes, and on any given night three of them are out on loan",
                "A local astronomy club donated the first telescope",
                "a piece of equipment from a real observatory.",
            ),
            absent = listOf("View the full site", "Sports"),
            captions = listOf("One of the four loaner telescopes"),
            title = "A small town library lends out telescopes, and the waiting list is long",
            byline = "Bram Okonjo",
        )
        assertTrue(r.html.contains("<img src=\"https://prairieweekly.example/img/telescope-1200.jpg\""))
    }

    @Test
    fun articleInsideMainWithoutArticleTag() {
        val r = extract("mainonly", "https://transitfieldguide.example/green-light-holds")
        assertArticle(
            r,
            present = listOf(
                "buses pausing at bus stops even when the light ahead is green",
                "Bus bunching happens because a late bus picks up more passengers",
                "extend the system to four more routes next year.",
            ),
            absent = listOf("Trains", "independent newsletter about getting around"),
            title = "Why our city's buses now wait at green lights",
        )
    }

    @Test
    fun commentSectionLongerThanTheArticleIsDropped() {
        val html = page("bigcomments")
        val r = Extract.webpageText(html, "https://smallgreenspaces.example/garage-meadow/")
        val commentsLength = Jsoup.parse(html).selectFirst("#comments")!!.text().length
        assertTrue("fixture: comments longer than the article", commentsLength > 3 * r.textLength)
        assertArticle(
            r,
            present = listOf(
                "four inches of poor, gritty soil",
                "Bird's-foot trefoil spread across the whole roof",
                "lets it go over several hours.",
            ),
            absent = listOf("48 responses", "north facing roof", "leafcutter bees", "Leave a comment", "says:"),
            title = "What happened when we planted a meadow on the garage roof",
            byline = "Wilhelmina Strand",
        )
    }

    @Test
    fun relativeLinksAndImagesBecomeAbsolute() {
        val r = extract("relative", "https://offcuts.example/projects/bookshelf/")
        assertArticle(
            r,
            present = listOf("A single four by eight sheet of birch plywood", "Show more photos", "Three thin coats"),
            captions = listOf("The sheet marked out in pencil"),
            title = "Building a bookshelf from one sheet of plywood",
        )
        val body = Jsoup.parseBodyFragment(r.html).body()
        val hrefs = body.select("a").map { it.attr("href") }
        assertTrue(hrefs.toString(), "https://offcuts.example/projects/diagrams/bookshelf-cuts.pdf" in hrefs)
        assertTrue(hrefs.toString(), "https://offcuts.example/guides/dado-basics/" in hrefs)
        assertTrue(hrefs.toString(), "https://woodnotes.example/dados" in hrefs)
        assertTrue(hrefs.toString(), "https://offcuts.example/projects/bookshelf/?page=2" in hrefs)
        assertTrue(hrefs.toString(), "#finishing" in hrefs)
        assertTrue(hrefs.toString(), "mailto:editor@offcuts.example" in hrefs)
        assertTrue("javascript: link removed", hrefs.none { it.startsWith("javascript") })
        val srcs = body.select("img").map { it.attr("src") }
        assertEquals(
            listOf("https://offcuts.example/projects/bookshelf/images/sheet-layout.jpg", "https://offcuts.example/static/edge-detail.jpg"),
            srcs,
        )
        assertEquals("https://offcuts.example/projects/bookshelf/images/sheet-layout.jpg", r.leadImageUrl)
    }

    @Test
    fun daringFireballStyleLinkPost() {
        val r = extract("linkpost", "https://plaintextfireside.example/2026/06/smaller-phones")
        assertArticle(
            r,
            present = listOf(
                "Nell Arcadi, writing for Gadget Quarterly:",
                "We have quietly decided that a phone is something you hold with two hands",
                "The sales argument against small phones is circular",
            ),
            absent = listOf("Sponsored: a calendar app", "Previous: Keyboards again", "Archive", "Copyright 2026"),
            title = "The Case for Smaller Phones",
        )
        assertTrue(r.html.contains("<blockquote>"))
    }

    @Test
    fun bloggerPostWithBrParagraphs() {
        val r = extract("blogger", "https://railghosts.blogspot.example/2026/06/tram-lines.html")
        assertArticle(
            r,
            present = listOf(
                "The trams stopped running in our town in 1949",
                "I counted twenty seven of them",
                "the boundary wall looks suspiciously old.",
            ),
            absent = listOf("Blog Archive", "Retired surveyor", "Newer Post", "My grandfather drove", "BlogThis", "Labels:"),
            title = "Mapping the old tram lines with a bicycle and a notebook",
            byline = "Ottoline Marsh",
        )
        val paragraphs = Jsoup.parseBodyFragment(r.html).select("p").map { it.text() }
        assertTrue(paragraphs.any { it.startsWith("The easiest finds are the rosettes") })
    }

    @Test
    fun listicleKeepsItsSectionHeadings() {
        val r = extract("listicle", "https://leafandlamp.example/care/five-habits")
        assertArticle(
            r,
            present = listOf("2. They turn their pots", "Dust blocks light.", "treated each loss as information"),
            absent = listOf("Grow with us", "monthly care tips"),
            captions = listOf("A quarter turn a week keeps growth even."),
            title = "Five quiet habits of people who keep houseplants alive",
            byline = "Priya Halvorsen",
        )
        assertEquals(5, Jsoup.parseBodyFragment(r.html).select("h2").size)
    }

    @Test
    fun interviewWithProtocolRelativeOgImage() {
        val r = extract("interview", "https://infraweekly.example/2026/bridge-inspector")
        assertArticle(
            r,
            present = listOf("How often is a typical road bridge inspected?", "Water. Nearly every serious defect", "a humbling thing for an engineer"),
            absent = listOf("Most popular", "Potholes explained"),
            title = "Ten questions for a bridge inspector",
        )
        assertEquals("https://infraweekly.example/img/inspector.jpg", r.leadImageUrl)
        assertTrue(r.byline.contains("Keshet Amalfi"))
    }

    // ---- pages that are not articles --------------------------------------------------------------------------------

    @Test
    fun loginPageIsNotUsable() = assertNotArticle(extract("login", "https://brightfold.example/login"))

    @Test
    fun paywallStubIsNotUsable() {
        val r = extract("paywall", "https://northerndispatch.example/business/heat-pumps")
        assertNotArticle(r)
        // the teaser itself was found; it is just not the whole article
        assertTrue(text(r).contains("a team of eleven engineers"))
    }

    @Test
    fun notFoundPageIsNotUsable() = assertNotArticle(extract("notfound", "https://orchardstreet.example/news/missing"))

    @Test
    fun forbiddenPageIsNotUsable() = assertNotArticle(extract("forbidden", "https://secure.example/report"))

    @Test
    fun categoryIndexIsNotUsable() = assertNotArticle(extract("category", "https://weekendalmanac.example/gardening/"))

    @Test
    fun scriptOnlyAppShellIsNotUsable() = assertNotArticle(extract("jsrequired", "https://app.example/dashboard"))

    // ---- edge cases -------------------------------------------------------------------------------------------------

    @Test
    fun emptyAndGarbageInputNeverThrow() {
        for (html in listOf("", "   ", "<html></html>", "<<<>>>", "plain words", "<div><p>Hi</p>")) {
            val r = Extract.webpageText(html, "https://example.com/")
            assertFalse(r.usable)
        }
    }

    @Test
    fun usableThresholdSitsBetweenATeaserAndAShortPost() {
        fun pageWith(text: String) = "<html><head><title>Note</title></head><body><article><p>$text</p></article></body></html>"
        val teaser = "A quick note to say the shop will be closed on Monday for a stock take. " +
            "Orders placed over the weekend will ship on Tuesday morning instead."
        val post = teaser + " We are also moving the returns desk to the back of the building, next to the loading door, " +
            "so please follow the new signs. Thanks for your patience while we get the shelves in order."
        assertTrue(teaser.length < Extract.MIN_TEXT)
        assertFalse(Extract.webpageText(pageWith(teaser), "https://shop.example/note").usable)
        assertTrue(post.length > Extract.MIN_TEXT)
        assertTrue(Extract.webpageText(pageWith(post), "https://shop.example/note").usable)
    }

    @Test
    fun youtubeEmbedInArticleBecomesALink() {
        val para = "<p>" + "The river walk is best in the early morning, when the herons are fishing. ".repeat(8) + "</p>"
        val html = "<html><head><title>Herons on the river walk at dawn</title></head><body><article>$para" +
            "<iframe src=\"https://www.youtube.com/embed/abcDEF12345?rel=0\" title=\"Herons at dawn\"></iframe>$para</article></body></html>"
        val r = Extract.webpageText(html, "https://example.com/herons")
        assertTrue(r.html, r.html.contains("<a href=\"https://www.youtube.com/watch?v=abcDEF12345\">Herons at dawn</a>"))
        assertFalse(r.html.contains("<iframe"))
    }

    @Test
    fun titleSeparatorsAreTrimmed() {
        val body = "<p>" + "A long paragraph about canal boats, locks and the people who work them every day. ".repeat(8) + "</p>"
        val r = Extract.webpageText(
            "<html><head><title>How canal locks are repaired in winter | Waterways Monthly</title></head><body><article>$body</article></body></html>",
            "https://example.com/locks",
        )
        assertEquals("How canal locks are repaired in winter", r.title)
    }
}
