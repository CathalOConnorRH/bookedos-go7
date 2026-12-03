// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.html

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SanitizeTest {
    private val base = "https://blog.example/2026/05/post/"

    private fun clean(html: String) = Sanitize.feedHtml(html, base)

    @Test
    fun youtubeEmbedBecomesWatchLink() {
        val out = clean("<p>Before.</p><iframe width=\"560\" src=\"https://www.youtube.com/embed/dQw4w9WgXcQ?si=abc\" title=\"A walk in the hills\"></iframe>")
        assertEquals(
            "<p>Before.</p><p>Video: <a href=\"https://www.youtube.com/watch?v=dQw4w9WgXcQ\">A walk in the hills</a></p>",
            out,
        )
    }

    @Test
    fun youtubeNocookieAndProtocolRelativeEmbeds() {
        val out = clean("<iframe src=\"//www.youtube-nocookie.com/embed/AbC_dEf-123\"></iframe>")
        assertEquals("<p>Video: <a href=\"https://www.youtube.com/watch?v=AbC_dEf-123\">https://www.youtube.com/watch?v=AbC_dEf-123</a></p>", out)
    }

    @Test
    fun youtubePlaylistEmbedBecomesPlaylistLink() {
        val out = clean("<iframe src=\"https://www.youtube.com/embed/videoseries?list=PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG\"></iframe>")
        assertTrue(out, out.contains("href=\"https://www.youtube.com/playlist?list=PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG\""))
    }

    @Test
    fun vimeoPlayerBecomesVimeoLink() {
        val out = clean("<div><iframe src=\"https://player.vimeo.com/video/76979871?h=8272103f6e\" title=\"Glass\"></iframe></div>")
        assertEquals("<p>Video: <a href=\"https://vimeo.com/76979871\">Glass</a></p>", out)
    }

    @Test
    fun lazyIframeSourceIsRead() {
        val out = clean("<iframe data-src=\"https://www.youtube.com/embed/xyz987ABCde\" src=\"about:blank\"></iframe>")
        assertTrue(out, out.contains("https://www.youtube.com/watch?v=xyz987ABCde"))
    }

    @Test
    fun otherIframesAndEmbedsAreDropped() {
        val out = clean("<p>Text stays.</p><iframe src=\"https://maps.example/embed?q=x\"></iframe><embed src=\"x.swf\"><object data=\"y.swf\"></object>")
        assertEquals("<p>Text stays.</p>", out)
    }

    @Test
    fun videoInsideParagraphStaysInline() {
        val out = clean("<p>Watch this: <iframe src=\"https://youtu.be/abcdefghijk\"></iframe></p>")
        assertEquals("<p>Watch this: Video: <a href=\"https://www.youtube.com/watch?v=abcdefghijk\">https://www.youtube.com/watch?v=abcdefghijk</a></p>", out)
    }

    @Test
    fun html5VideoWithSourceBecomesLink() {
        val out = clean("<video controls poster=\"p.jpg\"><source src=\"/media/clip.mp4\" type=\"video/mp4\"></video>")
        assertEquals("<p>Video: <a href=\"https://blog.example/media/clip.mp4\">https://blog.example/media/clip.mp4</a></p>", out)
    }

    @Test
    fun trackingPixelsAreRemoved() {
        val out = clean(
            "<p>Real words.<img src=\"https://feeds.feedburner.com/~r/blog/~4/abc\" height=\"1\" width=\"1\" alt=\"\"></p>" +
                "<img src=\"https://pixel.wp.com/b.gif?host=x\"><img src=\"https://stats.wordpress.com/g.gif\">" +
                "<img src=\"https://cdn.example/tiny.gif\" width=\"1\" height=\"1\">" +
                "<img src=\"https://newsletter.example/open.gif?u=42\" style=\"width:1px;height:1px\">" +
                "<img src=\"https://cdn.example/photo.jpg\" alt=\"A real photo\">",
        )
        assertEquals("<p>Real words.</p><p><img src=\"https://cdn.example/photo.jpg\" alt=\"A real photo\"></p>", out)
    }

    @Test
    fun relativeUrlsResolveAgainstBase() {
        val out = clean(
            "<p><a href=\"../older/\">older</a> <a href=\"/about\">about</a> <a href=\"//other.example/x\">x</a> " +
                "<a href=\"?page=2\">next</a> <img src=\"pic.jpg\" alt=\"p\"></p>",
        )
        val doc = Jsoup.parseBodyFragment(out)
        assertEquals(
            listOf("https://blog.example/2026/05/older/", "https://blog.example/about", "https://other.example/x", "https://blog.example/2026/05/post/?page=2"),
            doc.select("a").map { it.attr("href") },
        )
        assertEquals("https://blog.example/2026/05/post/pic.jpg", doc.selectFirst("img")!!.attr("src"))
    }

    @Test
    fun onlyHttpHttpsAndMailtoLinksSurvive() {
        val out = clean(
            "<p><a href=\"javascript:alert(1)\">js</a> <a href=\"JavaScript:void(0)\">js2</a> <a href=\"data:text/html,x\">data</a> " +
                "<a href=\"tel:+15550100\">call</a> <a href=\"mailto:hi@blog.example\">mail</a> <a href=\"http://plain.example/\">plain</a> " +
                "<a href=\"ftp://files.example/a\">ftp</a></p>",
        )
        assertEquals(
            "<p>js js2 data call <a href=\"mailto:hi@blog.example\">mail</a> <a href=\"http://plain.example/\">plain</a> ftp</p>",
            out,
        )
    }

    @Test
    fun dangerousAndInteractiveElementsAreRemovedWithContent() {
        val out = clean(
            "<p>Keep me.</p><script>steal()</script><style>p{color:red}</style><noscript>Enable JS</noscript>" +
                "<form><input value=\"x\"><button>Go</button></form><svg><text>logo</text></svg><canvas>c</canvas>" +
                "<select><option>one</option></select><textarea>notes</textarea>",
        )
        assertEquals("<p>Keep me.</p>", out)
    }

    @Test
    fun eventHandlersStylesAndClassesAreStripped() {
        val out = clean("<p class=\"lead\" style=\"color:red\" onclick=\"x()\">Hello <a href=\"/a\" onmouseover=\"y()\" target=\"_blank\" rel=\"nofollow\">there</a></p>")
        assertEquals("<p>Hello <a href=\"https://blog.example/a\">there</a></p>", out)
    }

    @Test
    fun layoutWrappersAreUnwrappedAndLooseTextBecomesParagraphs() {
        val out = clean("<div class=\"post\"><div>First line of text.</div><section><span>Second</span> part.</section>Tail words.</div>")
        assertEquals("<p>First line of text.</p><p>Second part.</p><p>Tail words.</p>", out)
    }

    @Test
    fun plainTextFeedContentIsWrapped() {
        assertEquals("<p>Just a sentence with <em>one</em> emphasis.</p>", clean("Just a sentence with <em>one</em> emphasis."))
    }

    @Test
    fun emptyWrappersAreRemoved() {
        val out = clean("<p></p><div><span> </span></div><p><br></p><p>&nbsp;</p><ul><li></li></ul><p>Real.</p><figure></figure><a href=\"/x\"></a>")
        assertEquals("<p>Real.</p>", out)
    }

    @Test
    fun whitespaceIsNormalizedButPreformattedTextIsKept() {
        val out = clean("<p>\n   Lots   of\n\n spaces   here.  </p>\n\n<pre><code>fun main() {\n    println(\"hi\")\n}</code></pre>")
        assertEquals("<p>Lots of spaces here.</p><pre><code>fun main() {\n    println(\"hi\")\n}</code></pre>", out)
    }

    @Test
    fun srcsetPicksAWidthNear1200() {
        val out = clean("<img src=\"s.jpg\" srcset=\"a-480.jpg 480w, a-960.jpg 960w, a-1280.jpg 1280w, a-2560.jpg 2560w\" alt=\"a\">")
        assertTrue(out, out.contains("src=\"https://blog.example/2026/05/post/a-1280.jpg\""))
        assertFalse(out.contains("srcset"))
    }

    @Test
    fun srcsetWithDensitiesPicksUpTo2x() {
        val out = clean("<img srcset=\"b.jpg 1x, b@2x.jpg 2x, b@3x.jpg 3x\" alt=\"b\">")
        assertTrue(out, out.contains("src=\"https://blog.example/2026/05/post/b@2x.jpg\""))
    }

    @Test
    fun srcsetUrlsWithCommasAreParsed() {
        val picked = Images.pickFromSrcset("https://img.example/w_400,h_300/c.jpg 400w, https://img.example/w_1200,h_900/c.jpg 1200w")
        assertEquals("https://img.example/w_1200,h_900/c.jpg", picked)
    }

    @Test
    fun lazyImagesUseTheirRealSource() {
        val out = clean(
            "<img src=\"data:image/gif;base64,R0lGODlhAQABAAAAACw=\" data-src=\"/img/real.jpg\" alt=\"r\">" +
                "<img src=\"/img/blank.gif\" data-lazy-src=\"/img/real2.jpg\" alt=\"r2\">",
        )
        assertEquals(
            "<p><img src=\"https://blog.example/img/real.jpg\" alt=\"r\"><img src=\"https://blog.example/img/real2.jpg\" alt=\"r2\"></p>",
            out,
        )
    }

    @Test
    fun pictureElementBecomesOneImage() {
        val out = clean("<figure><picture><source type=\"image/avif\" srcset=\"/p-800.avif 800w, /p-1600.avif 1600w\"><img alt=\"p\"></picture><figcaption>Caption.</figcaption></figure>")
        assertEquals("<figure><img alt=\"p\" src=\"https://blog.example/p-1600.avif\"><figcaption>Caption.</figcaption></figure>", out)
    }

    @Test
    fun structureTheEngineKnowsIsKept() {
        val html = "<h2>Heading</h2><blockquote><p>Quote.</p></blockquote><ol start=\"3\"><li>Three</li></ol><ul><li>Dot</li></ul>" +
            "<p>H<sub>2</sub>O and E=mc<sup>2</sup>, <small>small</small>, <b>b</b>, <i>i</i>, <strong>s</strong>.<br>Line two.</p><hr>" +
            "<table><thead><tr><th>A</th></tr></thead><tbody><tr><td colspan=\"2\">1</td></tr></tbody></table>"
        assertEquals(html, clean(html))
    }

    @Test
    fun inPageLinksKeepTheirTargets() {
        val out = clean("<p>Claim.<sup id=\"r1\"><a href=\"#n1\">1</a></sup> See <a href=\"#missing\">elsewhere</a>.</p><ol><li id=\"n1\">Note. <a href=\"#r1\">Back</a></li></ol>")
        val doc = Jsoup.parseBodyFragment(out)
        assertEquals("#n1", doc.selectFirst("sup a")!!.attr("href"))
        assertEquals("https://blog.example/2026/05/post/#missing", doc.select("a")[1].attr("href"))
        assertTrue(doc.getElementById("n1") != null)
        assertTrue(doc.getElementById("r1") != null)
    }

    @Test
    fun unusedIdsAreDropped() {
        assertEquals("<p>Text.</p>", clean("<p id=\"intro\">Text.</p>"))
    }

    @Test
    fun hiddenContentIsRemoved() {
        assertEquals("<p>Seen.</p>", clean("<p>Seen.</p><p style=\"display: none\">Unseen.</p><div hidden>Also unseen.</div>"))
    }

    @Test
    fun plainTextDecodesAndCollapses() {
        assertEquals(
            "Fish & chips cost \$5. Next paragraph.",
            Sanitize.plainText("<p>Fish &amp; chips\n\n cost   &#36;5.</p><script>var a=1;</script><p>Next   paragraph.</p>"),
        )
        assertEquals("", Sanitize.plainText(""))
    }

    @Test
    fun summaryReturnsShortTextUnchanged() {
        assertEquals("Short and sweet.", Sanitize.summary("<p>Short and <b>sweet</b>.</p>"))
    }

    @Test
    fun summaryKeepsWholeSentences() {
        val html = "<p>The first sentence is here. The second one follows it closely. " +
            "A third sentence would push the total well past the limit we set for this test.</p>"
        assertEquals("The first sentence is here. The second one follows it closely.", Sanitize.summary(html, maxChars = 80))
    }

    @Test
    fun summaryCutsALongSentenceAtAWordWithAnEllipsis() {
        val html = "<p>This single sentence just keeps going and going without any full stop for a very long time indeed</p>"
        val s = Sanitize.summary(html, maxChars = 40)
        assertEquals("This single sentence just keeps going\u2026", s)
        assertTrue(s.length <= 40)
    }

    @Test
    fun summaryOfTextWithoutSentencesEndsWithEllipsis() {
        val out = Sanitize.summary("<p>" + "word ".repeat(100) + "</p>", 50)
        assertTrue(out.endsWith(ELLIPSIS))
        assertTrue(out.length <= 50)
        assertFalse(out.contains("wor$ELLIPSIS"))
    }

    private companion object {
        val ELLIPSIS = Char(0x2026).toString()
    }
}
