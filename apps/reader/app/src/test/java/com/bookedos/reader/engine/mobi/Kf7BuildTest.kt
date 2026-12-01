// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The KF7 rewrites on hand-made HTML: the sample book has no images and its contents come from the index. */
class Kf7BuildTest {

    @Test fun recindexImagesAndFileposLinksAreRewritten() {
        val text = "<p>a</p><img recindex=\"00002\" align=\"baseline\"/><a filepos=0000000008>x</a><img hirecindex=\"3\"/>"
        val r = Kf7.build(text.toByteArray(Charsets.ISO_8859_1), MobiIndex.EMPTY)
        // Offset 8 is the img element: the anchor goes in front of it, and both attributes are rewritten.
        assertEquals(
            "<p>a</p><a id=\"pos8\"></a><img src=\"img2\" align=\"baseline\"/><a href=\"#pos8\">x</a><img src=\"img3\"/>",
            r.html,
        )
        assertTrue(r.toc.isEmpty())
    }

    @Test fun theGuideNamesTheContentsPageWhenThereIsNoIndex() {
        // The offset is ten digits wide whatever its value, so the layout can be measured with a placeholder.
        val layout = "<html><head><guide><reference type=\"toc\" title=\"Contents\" filepos=0000000000 /></guide></head>" +
            "<body><p>........................</p><p>Contents</p></body></html>"
        val at = layout.indexOf("<p>Contents")
        val text = layout.replace("0000000000", String.format("%010d", at))
        val r = Kf7.build(text.toByteArray(Charsets.ISO_8859_1), MobiIndex.EMPTY)
        assertEquals(listOf("Contents" to "pos$at"), r.toc)
        assertTrue(r.html, r.html.contains("<a id=\"pos$at\"></a><p>Contents</p>"))
    }

    @Test fun anOffsetInsideAMultibyteCharacterStillYieldsAnAnchor() {
        // Bytes 3..5 are one UTF-8 character; a link into its middle lands in the text, not inside a tag.
        val text = "<p>â\u0080\u0099<a filepos=0000000004>x</a></p>"
        val r = Kf7.build(text.toByteArray(Charsets.ISO_8859_1), MobiIndex.EMPTY)
        assertTrue(r.html, r.html.contains("<p><a id=\"pos4\"></a>â\u0080\u0099<a href=\"#pos4\">"))
    }
}
