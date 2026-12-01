// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A book as a converter leaves one, written here from numbered words: the shape of the owner's copy of Life of Pi
 * (2026-10-01) and none of its text. Twelve chapters in two files, and a contents table (toc.ncx) that lists six
 * entries: "Author's Note" and chapters 1, 2, 3, 5 and 6, each pointing at the empty paragraph that marks a page of the
 * print edition, just before the chapter's name.
 *
 * The chapters' names in the text, as that copy has them:
 *  - a paragraph of their own: 1, 2, 3, 5, 6, 8, 11, 12 ("Chapter 8");
 *  - closing the paragraph before, after a full stop: 4 ("... the night ended. Chapter 4");
 *  - opening a paragraph of capitals: 7 ("CHAPTER 7 BUT THAT FIRST TIME");
 *  - two in one paragraph: 9 and 10 ("CHAPTER 9 THE STORY. CHAPTER 10 MR.").
 * And what must not be taken for a chapter's start: a contents page printed in the text, each line a link; the
 * converter's "Document Outline" at the end, links again; prose that names chapters ("as Chapter 9 will show",
 * "See Chapter 8.", "Chapter 11 was the hardest ...", "... he said. Chapter 8" before chapter 8 begins); and a
 * paragraph that reads "Chapter 12" in the middle of chapter 8.
 *
 * Every body word is a number of its own: chapter 7's are w7000, w7001, ... So a test finds a place by its words.
 */
object HalfTableEpub {
    const val CHAPTERS = 12
    const val TITLE = "The Long Table"
    /** the chapters toc.ncx lists */
    val LISTED = listOf(1, 2, 3, 5, 6)
    /** paragraphs of 60 words in each chapter's body; chapter 9 is two words long, as the copy's chapter 97 is */
    fun paragraphs(n: Int) = if (n == 9) 0 else 4 + n % 3

    /** Words that are in the text once, at the start of chapter [n]: its name as written there and what follows it. */
    fun needle(n: Int): String = when (n) {
        7 -> "CHAPTER 7 BUT THAT FIRST TIME"
        9 -> "CHAPTER 9 THE STORY."
        10 -> "CHAPTER 10 MR."
        else -> "Chapter $n ${word(n, 0)}"
    }

    fun word(chapter: Int, k: Int) = "w%04d".format(chapter * 1000 + k)
    private fun words(chapter: Int, from: Int, n: Int = 60) = (from until from + n).joinToString(" ") { word(chapter, it) }

    private fun p(text: String) = "<p class=\"calibre1\">$text</p>\n"
    /** the converter's mark for a page of the print edition, and the empty paragraphs it leaves after it */
    private fun page(n: Int) = "<p class=\"calibre1\"><a id=\"p$n\"></a> </p>\n<p class=\"calibre1\"></p>\n<p class=\"calibre1\"></p>\n"
    private fun html(body: String) = "<?xml version='1.0' encoding='utf-8'?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\">\n<head><title>$TITLE</title>" +
        "<link href=\"stylesheet.css\" rel=\"stylesheet\" type=\"text/css\"/></head>\n<body class=\"calibre\">\n$body</body></html>\n"

    /** the file chapter [n] is in, and the print page its name stands on */
    private fun file(n: Int) = if (n <= 4) "index_split_000.html" else "index_split_001.html"
    private fun printPage(n: Int) = 10 + 3 * n

    /** The body of chapter [n]: its paragraphs, [extra] put in after the second, and [tail] closing the last. */
    private fun body(n: Int, extra: String = "", tail: String = ""): String {
        val sb = StringBuilder()
        val count = paragraphs(n)
        for (i in 0 until count) {
            sb.append(p(words(n, i * 60) + if (i == count - 1) tail else "."))
            if (i == 1) sb.append(extra)
        }
        return sb.toString()
    }

    private fun own(n: Int) = page(printPage(n)) + p("Chapter $n")

    fun write(file: File): File {
        val first = StringBuilder()
        first.append(p(TITLE)).append(p("A Test Book")).append(page(3)).append(p("TABLE OF CONTENTS"))
        first.append(p("<a href=\"index_split_000.html#p6\">Author's Note</a>"))
        for (n in listOf(1, 2, 3, 5, 6, 8, 11, 12)) first.append(p("<a href=\"${file(n)}#p${printPage(n)}\">Chapter $n</a>"))
        first.append(page(6)).append(p("Author's Note")).append(body(0))
        first.append(own(1)).append(body(1))
        first.append(own(2)).append(body(2, extra = p("It went on, as Chapter 9 will show, for ${words(2, 900, 20)}.")))
        // chapter 4's name got no line of its own: it closes chapter 3's last paragraph
        first.append(own(3)).append(body(3, tail = " and so the night ended. Chapter 4"))
        first.append(body(4))

        val second = StringBuilder()
        second.append(own(5)).append(body(5, extra = p("Chapter 11 was the hardest to tell, ${words(5, 900, 20)}.")))
        second.append(own(6)).append(body(6, tail = ". See Chapter 8."))
        // chapter 7 opens with a line of capitals, its name the first words of it
        second.append(page(printPage(7))).append(p("<b class=\"calibre3\">CHAPTER 7 BUT THAT FIRST TIME</b>"))
        second.append(body(7, extra = p("${words(7, 900, 20)}, he said. Chapter 8")))
        second.append(own(8)).append(body(8, extra = p("Chapter 12") + p("${words(8, 900, 20)}.")))
        // chapter 9 is two words long, and chapter 10 begins on its line
        second.append(page(printPage(9))).append(p("<b class=\"calibre3\">CHAPTER 9 THE STORY. CHAPTER 10 MR.</b>"))
        second.append(body(10))
        second.append(own(11)).append(body(11))
        second.append(own(12)).append(body(12))

        val outline = StringBuilder(p("Document Outline"))
        outline.append(p("<a href=\"index_split_000.html#p6\">Author's Note</a>"))
        for (n in LISTED) outline.append(p("<a href=\"${file(n)}#p${printPage(n)}\">Chapter $n</a>"))

        val ncx = StringBuilder("<?xml version='1.0' encoding='utf-8'?>\n<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n" +
            "<docTitle><text>$TITLE</text></docTitle>\n<navMap>\n")
        var order = 0
        fun point(title: String, src: String) { order++; ncx.append("<navPoint id=\"n$order\" playOrder=\"$order\"><navLabel><text>$title</text></navLabel><content src=\"$src\"/></navPoint>\n") }
        point("Author's Note", "index_split_000.html#p6")
        for (n in LISTED) point("Chapter $n", "${file(n)}#p${printPage(n)}")
        ncx.append("</navMap>\n</ncx>\n")

        val opf = "<?xml version='1.0' encoding='utf-8'?>\n<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"2.0\" unique-identifier=\"id\">\n" +
            "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>$TITLE</dc:title><dc:creator>Nobody</dc:creator><dc:language>en</dc:language></metadata>\n" +
            "<manifest>\n<item id=\"titlepage\" href=\"titlepage.xhtml\" media-type=\"application/xhtml+xml\"/>\n" +
            (0..2).joinToString("") { "<item id=\"s$it\" href=\"index_split_00$it.html\" media-type=\"application/xhtml+xml\"/>\n" } +
            "<item id=\"css\" href=\"stylesheet.css\" media-type=\"text/css\"/>\n<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n</manifest>\n" +
            "<spine toc=\"ncx\"><itemref idref=\"titlepage\"/><itemref idref=\"s0\"/><itemref idref=\"s1\"/><itemref idref=\"s2\"/></spine>\n</package>\n"

        ZipOutputStream(file.outputStream()).use { z ->
            fun put(name: String, text: String) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", "<?xml version=\"1.0\"?>\n<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">" +
                "<rootfiles><rootfile full-path=\"content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>")
            put("content.opf", opf)
            put("toc.ncx", ncx.toString())
            put("stylesheet.css", ".calibre { display: block; margin: 0 5pt }\n.calibre1 { display: block; margin: 0 }\n.calibre3 { font-weight: bold }\n")
            put("titlepage.xhtml", html(p(TITLE)))
            put("index_split_000.html", html(first.toString()))
            put("index_split_001.html", html(second.toString()))
            put("index_split_002.html", html(outline.toString()))
        }
        return file
    }
}
