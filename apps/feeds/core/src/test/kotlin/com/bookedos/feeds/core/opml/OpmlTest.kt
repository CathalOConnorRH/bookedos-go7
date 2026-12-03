// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.opml

import com.bookedos.feeds.core.OpmlFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class OpmlTest {
    private fun bytes(name: String): ByteArray =
        OpmlTest::class.java.getResourceAsStream("/opml/$name")?.readBytes() ?: error("missing fixture $name")

    @Test fun readsAFlatList() {
        val feeds = Opml.read(bytes("flat.opml"))
        assertEquals(
            listOf(
                OpmlFeed("https://gardennotebook.example/feed/", "Garden Notebook", "https://gardennotebook.example/", emptyList()),
                OpmlFeed("https://fishandchips.example/feed?a=1&b=2", "Fish & Chips Weekly", "", emptyList()),
                OpmlFeed("https://untitled.example/rss.xml", "https://untitled.example/rss.xml", "", emptyList()),
            ),
            feeds,
        )
    }

    @Test fun readsNestedFoldersWithFullPaths() {
        val feeds = Opml.read(bytes("nested.opml"))
        assertEquals(
            listOf(
                "Top Level Feed" to emptyList(),
                "Pocket Science" to listOf("Tech"),
                "Small Software Log" to listOf("Tech", "Mobile"),
                "Deep Feed" to listOf("Tech", "Mobile", "Android"),
                "Kettle & Pot" to listOf("Food"), // folder named by its title attribute
            ),
            feeds.map { it.title to it.folders },
        )
        assertEquals("https://pocketscience.example/", feeds[1].htmlUrl)
    }

    @Test fun keepsDuplicatesOnceInTheFirstFolder() {
        val feeds = Opml.read(bytes("duplicates.opml"))
        assertEquals(2, feeds.size)
        assertEquals(OpmlFeed("http://weatherdesk.example/rss", "Weather Desk", "", listOf("News")), feeds[0])
        assertEquals("https://lab-notes.example/index.rdf", feeds[1].xmlUrl)
    }

    @Test fun matchesAttributeAndTagNamesInAnyCase() {
        val feeds = Opml.read(bytes("odd-case.opml"))
        assertEquals(
            listOf(
                OpmlFeed("http://oldblog.example/atom.xml", "Old & Still Running", "http://oldblog.example/", listOf("Blogs")),
                OpmlFeed("https://lower.example/rss", "Lowercase attrs", "https://lower.example/", listOf("Blogs")),
                OpmlFeed("https://mixed.example/feed", "Mixed \"Summer\"", "", listOf("Blogs")),
            ),
            feeds,
        )
    }

    @Test fun anEmptyOrForeignFileGivesNoFeeds() {
        assertTrue(Opml.read(ByteArray(0)).isEmpty())
        assertTrue(Opml.read("<opml><body/></opml>".toByteArray()).isEmpty())
        assertTrue(Opml.read("<html><body><p>no</p></body></html>".toByteArray()).isEmpty())
    }

    private val tricky = listOf(
        OpmlFeed("https://a.example/feed?x=1&y=<2>", "Ampersands & \"quotes\" & 'apostrophes' <tags>", "https://a.example/", emptyList()),
        OpmlFeed("https://b.example/rss", "Caf\u00E9 \u2615 \uD83D\uDCF0", "", listOf("News & Views")),
        OpmlFeed("https://c.example/rss", "Deep one", "https://c.example/", listOf("News & Views", "Local <city>")),
        OpmlFeed("https://d.example/rss", "Second in folder", "", listOf("News & Views")),
        OpmlFeed("https://e.example/rss", "Top again", "", emptyList()),
    )

    @Test fun writesWellFormedOpml20() {
        val xml = Opml.write(tricky, "My \"Feeds\" & more")
        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">"))
        assertTrue(xml.contains("<title>My &quot;Feeds&quot; &amp; more</title>"))
        // a strict XML parser accepts it
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
        assertEquals("opml", doc.documentElement.tagName)
        assertEquals(1, doc.getElementsByTagName("body").length)
        assertEquals(tricky.size + 2, doc.getElementsByTagName("outline").length) // 5 feeds + 2 folders
    }

    @Test fun roundTripKeepsEverything() {
        val again = Opml.read(Opml.write(tricky, "x").toByteArray(Charsets.UTF_8))
        assertEquals(tricky, again)
    }

    @Test fun interleavedFoldersComeBackGroupedWithNothingLost() {
        val x = OpmlFeed("https://x.example/", "X", "", listOf("F"))
        val y = OpmlFeed("https://y.example/", "Y", "", emptyList())
        val z = OpmlFeed("https://z.example/", "Z", "", listOf("F"))
        // folders are written together, so feeds come back folder by folder in first-appearance order
        assertEquals(listOf(x, z, y), Opml.read(Opml.write(listOf(x, y, z), "t").toByteArray()))
    }

    @Test fun roundTripOfAnImportedFile() {
        val first = Opml.read(bytes("nested.opml"))
        val second = Opml.read(Opml.write(first, "Exported").toByteArray(Charsets.UTF_8))
        assertEquals(first, second)
        val odd = Opml.read(bytes("odd-case.opml"))
        assertEquals(odd, Opml.read(Opml.write(odd, "x").toByteArray(Charsets.UTF_8)))
    }
}
