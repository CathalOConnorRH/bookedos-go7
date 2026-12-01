// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.model

import com.bookedos.reader.engine.HalfTableEpub
import com.bookedos.reader.engine.TestDocs
import com.bookedos.reader.engine.epub.Epub
import com.bookedos.reader.engine.fb2.Fb2
import com.bookedos.reader.engine.html.Html
import com.bookedos.reader.engine.mobi.MobiDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The contents completed from the text where a book's own table stops short (2026-10-01: the page read
 * "Chapter 92", the status line "Chapter 50", the last entry of his copy's table). The made-up book of HalfTableEpub
 * has that copy's shape; the small documents below hold one rule each.
 */
class ContentsTest {

    // ------------------------------------------------------------------ a document by hand

    private fun p(text: String, id: String? = null) = Block.Paragraph(listOf(Run(text)), BlockStyle.BODY, id)
    private fun linked(text: String) = Block.Paragraph(listOf(Run(text, link = Target.Internal(0, "x"))))
    private fun story(k: Int) = p("The story goes on in paragraph $k, with words enough to be a paragraph of a book.")
    private fun entry(title: String, id: String, depth: Int = 0, chapter: Int = 0) = TocEntry(title, Target.Internal(chapter, id), depth)
    private fun doc(blocks: List<Block>, toc: List<TocEntry>) = Doc(listOf(Chapter("book.xhtml", blocks)), Meta("A Book", "Nobody"), toc)

    /** Chapters [from]..[to], each a name on a line of its own that carries the id "cN", and two paragraphs. */
    private fun chapters(from: Int, to: Int, name: (Int) -> String = { "Chapter $it" }): List<Block> =
        (from..to).flatMap { listOf(p(name(it), id = "c$it"), story(it * 10), story(it * 10 + 1)) }
    private fun listing(from: Int, to: Int) = (from..to).map { entry("Chapter $it", "c$it") }

    /** The text at the place [e] points: from its mark, or from the element that carries its id. */
    private fun at(d: Doc, e: TocEntry): String {
        val t = e.target!!
        val m = d.marks.firstOrNull { it.chapter == t.chapter && it.id == t.fragment }
        if (m != null) return (d.chapters[m.chapter].blocks[m.block] as Block.Paragraph).text.substring(m.char)
        return d.chapters[t.chapter].blocks.filterIsInstance<Block.Paragraph>().first { b -> b.id == t.fragment || b.runs.any { it.id == t.fragment } }.text
    }
    private fun block(d: Doc, e: TocEntry): Int = d.marks.first { it.id == e.target!!.fragment }.block
    private fun titles(d: Doc) = d.toc.map { it.title }

    // ------------------------------------------------------------------ the book as a converter left it

    private fun halfTable(publisherStyles: Boolean): Doc {
        val f = File.createTempFile("half-table", ".epub")
        try { return Epub.open(HalfTableEpub.write(f), publisherStyles) } finally { f.delete() }
    }

    @Test fun theFileListsHalfItsChapters() {
        val d = halfTable(true)
        assertEquals(listOf("Author's Note") + HalfTableEpub.LISTED.map { "Chapter $it" }, titles(d))
        assertTrue(d.marks.isEmpty())
    }

    /** Every chapter the text has is in the contents, in reading order, each where its name stands. */
    @Test fun aTableThatStopsShortIsCompletedFromTheText() {
        for (publisherStyles in listOf(true, false)) {
            val given = halfTable(publisherStyles)
            val d = Contents.completed(given)
            assertEquals(listOf("Author's Note") + (1..HalfTableEpub.CHAPTERS).map { "Chapter $it" }, titles(d))
            assertTrue("all at the depth of the file's own", d.toc.all { it.depth == 0 })
            // the file's own entries are kept as they are, the very objects
            for (e in given.toc) assertTrue(e.title, d.toc.any { it === e })
            assertSame(given.meta, d.meta); assertSame(given.resources, d.resources)
            // and the text is the file's: the paragraphs that hold a name after other text (chapter 4's, closing chapter 3's
            // last; chapter 10's, after chapter 9's two words) are cut there, at the space before the name, and nothing else
            assertEquals(given.chapters.size, d.chapters.size)
            for ((ci, ch) in given.chapters.withIndex()) {
                val out = d.chapters[ci]
                fun running(c: Chapter) = c.blocks.sumOf { b -> (b as? Block.Paragraph)?.let { it.text.length + 1 } ?: 0 }
                fun words(c: Chapter) = c.blocks.filterIsInstance<Block.Paragraph>().joinToString(" ") { it.text }.split(Regex("\\s+")).filter { it.isNotEmpty() }
                assertEquals("chapter $ci: as many characters in the running text", running(ch), running(out))
                assertEquals("chapter $ci: the same words", words(ch), words(out))
                if (out.blocks.size == ch.blocks.size) assertSame("chapter $ci is the file's own", ch, out)
            }
            assertEquals("two paragraphs cut", given.chapters.sumOf { it.blocks.size } + 2, d.chapters.sumOf { it.blocks.size })
            // and each new one stands at its name in the text
            val added = d.toc.filter { e -> given.toc.none { it === e } }
            assertEquals(listOf(4, 7, 8, 9, 10, 11, 12).map { "Chapter $it" }, added.map { it.title })
            assertEquals(added.size, d.marks.size)
            for (e in added) {
                val n = e.title.substringAfter(' ').toInt()
                val text = at(d, e)
                assertTrue("'${e.title}' stands at '${text.take(30)}'", text.startsWith("Chapter $n", ignoreCase = true) && text.getOrNull("Chapter $n".length)?.isDigit() != true)
            }
            // chapter 8 is the paragraph that is its name, not the "... he said. Chapter 8" before it; chapter 12 is the last
            // "Chapter 12" of the book, not the paragraph that says so in the middle of chapter 8
            assertEquals("Chapter 8", at(d, d.toc.first { it.title == "Chapter 8" }))
            assertEquals("Chapter 12", at(d, d.toc.first { it.title == "Chapter 12" }))
            assertTrue(block(d, d.toc.first { it.title == "Chapter 12" }) > block(d, d.toc.first { it.title == "Chapter 11" }))
            // in reading order
            val places = added.map { e -> d.marks.first { it.id == e.target!!.fragment }.let { Triple(it.chapter, it.block, it.char) } }
            assertEquals(places.sortedWith(compareBy({ it.first }, { it.second }, { it.third })), places)
        }
    }

    @Test fun completingTwiceChangesNothing() {
        val d = Contents.completed(halfTable(true))
        assertSame(d, Contents.completed(d))
    }

    // ------------------------------------------------------------------ what is left alone

    /** The sample books list every chapter they have, numbered ones among them ("CHAPTER I. Down the Rabbit-Hole"): nothing is added, in any format. */
    @Test fun theSampleBooksAreLeftAsTheyAre() {
        val docs = listOf(
            "alice.epub" to Epub.open(TestDocs.file("alice.epub"), true), "alice.epub, the reader's styles" to Epub.open(TestDocs.file("alice.epub"), false),
            "harbour.epub" to Epub.open(TestDocs.file("harbour.epub"), true),
            "alice.mobi" to MobiDoc.open(TestDocs.file("alice.mobi"), true), "alice.azw3" to MobiDoc.open(TestDocs.file("alice.azw3"), true),
            "alice.fb2" to Fb2.open(TestDocs.file("alice.fb2")),
            "alice.html" to Html.document(TestDocs.text("alice.html"), true),
        )
        for ((name, d) in docs) {
            if (!name.endsWith(".html")) assertTrue("$name has contents", d.toc.isNotEmpty())   // the HTML file's headings carry no ids
            assertSame(name, d, Contents.completed(d))
        }
    }

    @Test fun aCompleteTableIsLeftAsItIs() {
        val d = doc(chapters(1, 6), listing(1, 6))
        assertSame(d, Contents.completed(d))
    }

    @Test fun aBookWithoutATableStaysWithoutOne() {
        val d = doc(chapters(1, 6), emptyList())
        assertSame(d, Contents.completed(d))
    }

    /** A table of names lists no numbered entries: nothing says its chapters are missing. */
    @Test fun aTableOfNamesIsLeftAsItIs() {
        val blocks = listOf(p("Prologue", id = "pro")) + chapters(1, 6) + listOf(p("The Storm", id = "storm"), story(1))
        val d = doc(blocks, listOf(entry("Prologue", "pro"), entry("The Storm", "storm")))
        assertSame(d, Contents.completed(d))
    }

    // ------------------------------------------------------------------ what is a start, and what is not

    /** Prose names chapters too. None of these is a start, though chapter 3 is missing from the table and has no line of its own. */
    @Test fun proseThatNamesAChapterIsNotItsStart() {
        val blocks = chapters(1, 2) + listOf(
            p("It will all come out, as Chapter 3 will show, in the end."),
            p("It was a long night. See Chapter 3."),
            p("Chapter 3 was the hardest of them to write."),
            p("He turned the page. Chapter 3."),
            p("chapter 3"),
            p("He read Chapter 3 Verse 4 aloud."),
            p("Chapter 3.2 The method"),
        ) + chapters(4, 4)
        val d = doc(blocks, listing(1, 2) + listing(4, 4))
        assertSame(d, Contents.completed(d))
    }

    /** A name stuck to text counts where its number is the one missing there, and nowhere else. */
    @Test fun aNameStuckToTextCountsOnlyWhereItsNumberIsMissing() {
        val closing = p("The day ended and the boat was still. Chapter 3")
        val opening = p("CHAPTER 5 BUT THE SEA WAS NOT DONE")
        val blocks = chapters(1, 2) + listOf(closing, story(30), story(31)) + chapters(4, 4) +
            listOf(opening, story(50), p("Nobody spoke of it again. Chapter 5"), p("CHAPTER 2 AGAIN HE SAID"), p("And so it ended. Chapter 9")) + chapters(6, 6)
        val d = Contents.completed(doc(blocks, listing(1, 2) + listing(4, 4) + listing(6, 6)))
        assertEquals((1..6).map { "Chapter $it" }, titles(d))
        assertEquals("Chapter 3", at(d, d.toc[2]))
        assertEquals("CHAPTER 5 BUT THE SEA WAS NOT DONE", at(d, d.toc[4]))
        assertEquals(2, d.marks.size)
    }

    /** After the last chapter known, a name stuck to text is taken only when it is the very next number. */
    @Test fun pastTheLastKnownChapterOnlyTheNextNumberCounts() {
        val blocks = chapters(1, 3) + listOf(p("It was over. Chapter 7"), story(1), p("It was over. Chapter 4"), story(2), p("CHAPTER 5 THE END"), story(3))
        val d = Contents.completed(doc(blocks, listing(1, 3)))
        assertEquals((1..5).map { "Chapter $it" }, titles(d))
    }

    /** A contents page printed in the text is names in a row, page numbers between them or not; headings have text between. */
    @Test fun aContentsPagePrintedInTheTextIsNotHeadings() {
        val printed = listOf(p("Contents")) + (1..4).flatMap { listOf(p("Chapter $it"), p("${it * 12}")) }
        val atTheBack = listOf(p("Contents")) + (1..4).map { p("Chapter $it") }
        val d = Contents.completed(doc(printed + chapters(1, 4) + atTheBack, listing(1, 2)))
        assertEquals((1..4).map { "Chapter $it" }, titles(d))
        for (n in 3..4) { val b = block(d, d.toc[n - 1]); assertTrue("chapter $n at block $b", b > printed.size && b < printed.size + 12) }
        // and with no headings in the text at all, the lists are still not taken
        val pictures = (1..4).flatMap { listOf(Block.Image("c$it.png", id = "c$it"), story(it)) }
        val bare = doc(printed + pictures + atTheBack, listing(1, 2))
        assertSame(bare, Contents.completed(bare))
        // a list of links is the same, however short
        val links = doc(listOf(linked("Chapter 3"), story(0)) + chapters(1, 2) + listOf(story(1), linked("Chapter 3"), story(2)), listing(1, 2))
        assertSame(links, Contents.completed(links))
    }

    /** The first heading after a printed contents page is not its last line: the page counts up, and the heading starts again. */
    @Test fun theHeadingAfterAPrintedContentsPageIsAStart() {
        val printed = listOf(p("Contents")) + (1..4).map { p("Chapter $it") }
        val d = Contents.completed(doc(printed + chapters(1, 4), listing(2, 3)))
        assertEquals((1..4).map { "Chapter $it" }, titles(d))
        assertEquals("chapter 1 where its heading is", printed.size, block(d, d.toc[0]))
    }

    /** A contents page can be one line, too. Its first name opens a paragraph and a capital follows it, as a chapter's would. */
    @Test fun aContentsPageOnOneLineIsNotAStart() {
        val d = doc(listOf(p("Chapter 1 Chapter 2 Chapter 3"), Block.Image("one.png"), story(1)) + chapters(2, 3), listing(2, 3))
        assertSame(d, Contents.completed(d))
    }

    /** The notes at the back are headed by chapter; their numbers do not go on rising from the last chapter's. */
    @Test fun theNotesAtTheBackAreNotChapters() {
        val notes = listOf(p("Notes")) + (1..6).flatMap { listOf(p("Chapter $it"), p("1. A note to chapter $it."), p("2. Another.")) }
        val whole = doc(chapters(1, 6) + notes, listing(1, 6))
        assertSame(whole, Contents.completed(whole))
        val d = Contents.completed(doc(chapters(1, 6) + notes, listing(1, 3)))
        assertEquals((1..6).map { "Chapter $it" }, titles(d))
        for (n in 4..6) assertTrue("chapter $n in the story, not the notes", block(d, d.toc[n - 1]) < 18)
    }

    /** A stray name out of order does not stand in the way of the chapters after it, and a name repeated counts where it first stands. */
    @Test fun theNumbersRiseThroughTheBook() {
        val stray = chapters(1, 5) + listOf(p("Chapter 9"), story(1)) + chapters(6, 9)
        val d = Contents.completed(doc(stray, listing(1, 3)))
        assertEquals((1..9).map { "Chapter $it" }, titles(d))
        assertEquals("the last 'Chapter 9', where the chapter is", stray.size - 3, block(d, d.toc[8]))
        // a running head: the chapter's name again at the top of each of its pages
        val heads = chapters(1, 2) + listOf(p("Chapter 3"), story(1), p("Chapter 3"), story(2), p("Chapter 3"), story(3), p("Chapter 4"), story(4), p("Chapter 4"), story(5))
        val h = Contents.completed(doc(heads, listing(1, 2)))
        assertEquals((1..4).map { "Chapter $it" }, titles(h))
        assertEquals(6, block(h, h.toc[2])); assertEquals(12, block(h, h.toc[3]))
    }

    /**
     * The text has to mark the chapters the table lists in the way looked for. Here its headings are written out, and
     * the only "Chapter 7" and "Chapter 8" are in the notes: they are not the chapters the table leaves out.
     */
    @Test fun theTextMustMarkTheListedChaptersTheSameWay() {
        val written = listOf("One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight")
        val story = (1..8).flatMap { listOf(p("Chapter ${written[it - 1]}", id = "c$it"), story(it * 10), story(it * 10 + 1)) }
        val notes = listOf(p("Notes")) + (6..8).flatMap { listOf(p("Chapter $it"), p("1. A note to chapter $it.")) }
        val d = doc(story + notes, listing(1, 6))
        assertSame(d, Contents.completed(d))
    }

    // ------------------------------------------------------------------ how the new entries are written and placed

    @Test fun romanNumeralsAndTheTablesOwnWord() {
        val blocks = chapters(1, 5) { "CHAPTER " + listOf("I", "II", "III", "IV", "V")[it - 1] }
        val d = Contents.completed(doc(blocks, listOf(entry("CHAPTER I. Down the Hole", "c1"), entry("CHAPTER II. The Pool", "c2"))))
        assertEquals(listOf("CHAPTER I. Down the Hole", "CHAPTER II. The Pool", "CHAPTER III", "CHAPTER IV", "CHAPTER V"), titles(d))
        // the word as the table writes it, whatever the text's capitals
        val mixed = Contents.completed(doc(chapters(1, 3) { "CHAPTER $it" }, listing(1, 2)))
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3"), titles(mixed))
        // a Roman numeral stuck to text is never taken: "CHAPTER I" opens many a sentence in capitals
        val stuck = doc(chapters(1, 2) { "CHAPTER " + listOf("I", "II")[it - 1] } + listOf(p("CHAPTER III I CLIMBED ABOARD"), story(1)), listOf(entry("CHAPTER I", "c1"), entry("CHAPTER II", "c2")))
        assertSame(stuck, Contents.completed(stuck))
    }

    /**
     * Parts whose chapters start again at 1. Between two entries of the table the gap can hold the end of one part's
     * count and the start of the next's, and each goes in under its part, nested as the chapters are. Past the table's
     * last chapter a count that starts again is not followed (the notes at the back start again too): the part is
     * added, so the status line names it, and its chapters are not.
     */
    @Test fun chaptersThatStartAgainInEachPart() {
        fun part(n: Int, chapters: Int) = listOf(p("Part $n", id = "p$n")) + (1..chapters).flatMap { listOf(p("Chapter $it", id = "p${n}c$it"), story(n * 100 + it)) }
        val blocks = part(1, 3) + part(2, 3) + part(3, 2)
        val toc = listOf(entry("Part 1", "p1"), entry("Chapter 1", "p1c1", 1), entry("Chapter 2", "p1c2", 1),
            entry("Part 2", "p2"), entry("Chapter 2", "p2c2", 1), entry("Chapter 3", "p2c3", 1))
        val d = Contents.completed(doc(blocks, toc))
        assertEquals(listOf("Part 1", "Chapter 1", "Chapter 2", "Chapter 3", "Part 2", "Chapter 1", "Chapter 2", "Chapter 3", "Part 3"), titles(d))
        assertEquals(listOf(0, 1, 1, 1, 0, 1, 1, 1, 0), d.toc.map { it.depth })
        assertEquals(listOf(5, 8, 14), d.marks.map { it.block })
    }

    /**
     * A new entry goes in beside its own kind, by where it stands in the text. Entries that point nowhere, entries
     * whose id is not in the book (the layout opens those at the start of their file) and entries the table lists out
     * of reading order ("Copyright" last, for a page at the front) keep their places and do not draw it to them.
     */
    @Test fun aNewEntryGoesInBesideItsOwnKind() {
        val front = listOf(p("Copyright", id = "copy"), story(0))
        val blocks = front + chapters(1, 2) + listOf(p("Interlude", id = "inter"), story(1)) + chapters(3, 6)
        val toc = listOf(TocEntry("Cover", null, 0)) + listing(1, 2) + listOf(entry("Interlude", "inter"), entry("Chapter 4", "c4"), entry("Index", "nowhere"), entry("Copyright", "copy"))
        val d = Contents.completed(doc(blocks, toc))
        assertEquals(listOf("Cover", "Chapter 1", "Chapter 2", "Interlude", "Chapter 3", "Chapter 4", "Chapter 5", "Chapter 6", "Index", "Copyright"), titles(d))
        // with none of its kind before it, ahead of the first that stands after it, and after what stands before the two
        val early = Contents.completed(doc(blocks, listOf(entry("Copyright", "copy"), entry("Chapter 2", "c2"), entry("Chapter 4", "c4"))))
        assertEquals(listOf("Copyright", "Chapter 1", "Chapter 2", "Chapter 3", "Chapter 4", "Chapter 5", "Chapter 6"), titles(early))
        // under a chapter with sections of its own, the next chapter goes in after them
        val nested = listOf(entry("Chapter 1", "c1"), entry("Chapter 2", "c2"), TocEntry("A section of it", null, 1), entry("Interlude", "inter", 1), entry("Chapter 4", "c4"))
        assertEquals(listOf("Chapter 1", "Chapter 2", "A section of it", "Interlude", "Chapter 3", "Chapter 4", "Chapter 5", "Chapter 6"), titles(Contents.completed(doc(blocks, nested))))
    }

    /**
     * Opening a book waits for this, so it stays a matter of milliseconds on the largest ones: a serial of three thousand
     * chapters whose table lists the first hundred, and a Bible, whose table numbers sixty-six words (every book's
     * chapters) over thirty thousand paragraphs. The bounds are a hundred times what this takes on a desk; they are
     * there for a slip that makes it grow with the square of the book.
     */
    @Test fun theLargestBooksAreQuick() {
        fun timed(what: String, d: Doc, check: (Doc) -> Unit) {
            Contents.completed(d)   // once to warm the code
            val t0 = System.nanoTime()
            val out = Contents.completed(d)
            val ms = (System.nanoTime() - t0) / 1_000_000
            check(out)
            println("Contents.completed, $what: $ms ms")
            assertTrue("$what took $ms ms", ms < 3_000)
        }
        val serial = (1..3000).flatMap { listOf(p("Chapter $it", id = "c$it"), story(it), story(it + 1), story(it + 2)) }
        timed("a serial of 3000 chapters", doc(serial, listing(1, 100))) { out ->
            assertEquals(3000, out.toc.size); assertEquals("Chapter 3000", out.toc.last().title); assertEquals(2900, out.marks.size)
        }
        val books = (1..66).map { "Book" + ('a' + it % 26) + ('a' + it / 26) }
        val verses = ArrayList<Block>(); val table = ArrayList<TocEntry>()
        for (b in books) for (c in 1..18) {
            verses.add(p("$b $c", id = "$b$c")); table.add(entry("$b $c", "$b$c"))
            for (v in 1..25) verses.add(p("$v And it came to pass in those days that ${books[(c + v) % 66]} went up, verse $v of chapter $c.", id = "$b$c.$v"))
        }
        val bible = doc(verses, table)
        timed("a Bible of ${verses.size} paragraphs", bible) { out -> assertSame(bible, out) }
    }

    /** Whatever the book holds, it opens: a table and a text the completion can make nothing of come back as given. */
    @Test fun aBookAlwaysComesBack() {
        val odd = doc(listOf(p(""), Block.Rule(), Block.PageBreak(), Block.Image("x.png"), p("Chapter"), p("Chapter 99999999999"), p("Chapter 0")),
            listOf(entry("Chapter 1", "nowhere", chapter = 7), TocEntry("Chapter 2", null, 0), entry("Chapter MMMMM", "x"), entry("   ", "x")))
        assertSame(odd, Contents.completed(odd))
    }

    /** Which entries of the contents open a page of their own (the layout's chapter breaks, 2026-10-16). */
    @Test fun theChaptersOfTheContentsOpenPagesTheirSectionsDoNot() {
        fun opens(title: String, depth: Int) = Contents.opensPage(TocEntry(title, Target.Internal(0, "x"), depth))
        for (t in listOf("Chapter 4", "Copyright", "A Note on the Text", "Index")) assertTrue("'$t' at the top", opens(t, 0))
        for (t in listOf("Chapter 4", "CHAPTER IV: The Storm", "chapter iv", "Chapter One", "PART TWO", "Part the Second", "Book III", "Volume 2", "12", "12.", "XII", "XII."))
            assertTrue("'$t' deeper down", opens(t, 1))
        for (t in listOf("A Section", "Part of the Problem", "Book Club", "Introduction", "1.2 Methods", "Chapters and Verses", "2024 in Review"))
            assertFalse("'$t' deeper down", opens(t, 2))
    }

    /**
     * A name found after other text in its paragraph gets a paragraph of its own (2026-10-16), so its chapter can open a
     * page: the paragraph is cut at the space before the name, and every place in the running text is where it was. The
     * runs keep their looks, links and ids, the list marker stays with the first piece, the marks move with their text.
     */
    @Test fun aNameStuckToTextGetsAParagraphOfItsOwn() {
        val bold = RunStyle(bold = true)
        val closing = Block.Paragraph(listOf(Run("The day ended and the "), Run("boat", bold, id = "boat"), Run(" was still. Chapter 3")), BlockStyle(marginTop = 1f, marginBottom = 2f), "end")
        val inside = Block.Paragraph(listOf(Run("CHAPTER 5 THE STORY. ", bold), Run("", id = "x"), Run("CHAPTER 6 MR. ", bold), Run("w0060 w0061")))
        val blocks = chapters(1, 2) + listOf(closing, story(30)) + chapters(4, 4) + listOf(inside, story(60)) + chapters(7, 7)
        val given = doc(blocks, listing(1, 2) + listing(4, 4) + listing(7, 7))
        val d = Contents.completed(given)
        assertEquals((1..7).map { "Chapter $it" }, titles(d))
        // each found name opens its paragraph now
        for (n in listOf(3, 5, 6)) assertEquals("chapter $n", 0, d.marks.first { m -> m.id == d.toc.first { it.title == "Chapter $n" }.target!!.fragment }.char)
        assertEquals("Chapter 3", at(d, d.toc[2])); assertTrue(at(d, d.toc[4]).startsWith("CHAPTER 5 THE STORY.")); assertTrue(at(d, d.toc[5]).startsWith("CHAPTER 6 MR."))
        val out = d.chapters.single().blocks
        assertEquals(blocks.size + 2, out.size)
        val a = out[6] as Block.Paragraph; val b = out[7] as Block.Paragraph
        assertEquals("The day ended and the boat was still.", a.text); assertEquals("Chapter 3", b.text)
        assertEquals("end", a.id); assertEquals(null, b.id)
        assertEquals("boat", a.runs.first { it.text == "boat" }.id); assertTrue(a.runs.first { it.text == "boat" }.style.bold)
        assertEquals(listOf(1f, 0f), listOf(a.style.marginTop, a.style.marginBottom)); assertEquals(listOf(0f, 2f), listOf(b.style.marginTop, b.style.marginBottom))
        // chapter 4's three blocks follow the cut one; chapter 5's paragraph, which chapter 6's name was inside, is next
        assertEquals(listOf("CHAPTER 5 THE STORY.", "CHAPTER 6 MR. w0060 w0061"), listOf((out[12] as Block.Paragraph).text, (out[13] as Block.Paragraph).text))
        assertTrue("the anchor before chapter 6 stands with it", (out[13] as Block.Paragraph).runs.first().id == "x")
        // the running text counts the same characters at the same places: a space became a paragraph's break
        fun running(bs: List<Block>) = bs.filterIsInstance<Block.Paragraph>().joinToString("\n") { it.text }
        assertEquals(running(blocks).length, running(out).length)
        assertEquals(running(blocks).replace(Regex("\\s"), " "), running(out).replace(Regex("\\s"), " "))
        // completing again changes nothing: the names now stand on their own
        assertSame(d, Contents.completed(d))
    }
}
