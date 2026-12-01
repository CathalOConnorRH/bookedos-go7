// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Paragraphs a converter cut at the printed book's page turns are joined again, every place in the text kept (2026-10-16). */
class PrintBreaksTest {
    private val prose = "He looked up, as if he had been waiting for me to notice him all along, and I wondered how I had not heard him at all. Suddenly I was hit hard"
    private fun p(text: String, id: String? = null, style: BlockStyle = BlockStyle.BODY) = Block.Paragraph(listOf(Run(text)), style, id)
    private fun doc(blocks: List<Block>, marks: List<Mark> = emptyList()) = Doc(listOf(Chapter("c.xhtml", blocks)), Meta(), emptyList(), marks = marks)
    private fun running(d: Doc) = d.chapters.single().blocks.filterIsInstance<Block.Paragraph>().joinToString("\n") { it.text }

    @Test fun aSentenceCutAtAPrintPageIsOneParagraphAgain() {
        val cont = Block.Paragraph(listOf(Run("", id = "p169"), Run("across the face. I cried out.")))
        val given = doc(listOf(p(prose, id = "a"), cont, p("Next paragraph.")), listOf(Mark("m", 0, 1, 7), Mark("n", 0, 2, 0)))
        val d = PrintBreaks.joined(given)
        val blocks = d.chapters.single().blocks
        assertEquals(2, blocks.size)
        assertEquals("$prose across the face. I cried out.", (blocks[0] as Block.Paragraph).text)
        assertEquals("a", blocks[0].id)
        // the running text counts the same characters at the same places: the paragraph's break became a space
        assertEquals(running(given).length, running(d).length)
        assertEquals(running(given).replace('\n', ' '), running(d).replace('\n', ' '))
        // the anchor at the joint keeps its place, and the marks move with their text
        val ids = (blocks[0] as Block.Paragraph).runs; var at = 0; var p169 = -1
        for (r in ids) { if (r.id == "p169") p169 = at; at += r.text.length }
        assertEquals(prose.length + 1, p169)
        assertEquals(listOf(0 to prose.length + 1 + 7, 1 to 0), d.marks.map { it.block to it.char })
    }

    @Test fun realParagraphsVerseAndHeadingsStayApart() {
        val blocks = listOf(
            p("$prose."), p("and so it begins again, after a full stop"),           // the first ended its sentence
            p(prose), p("Across the face, with a capital"),                       // the next opens with a capital
            p("a short line of verse"), p("and the line under it"),               // too short to be prose cut by a page
            p(prose), p("chapter title", style = BlockStyle(heading = 2)),       // a heading
        )
        val d = doc(blocks)
        assertSame(d, PrintBreaks.joined(d))
        // and a paragraph a contents entry points at starts its chapter, small letter or not
        val listed = Doc(listOf(Chapter("c.xhtml", listOf(p(prose), p("w4000 w4001", id = "c4")))), Meta(), listOf(TocEntry("Chapter 4", Target.Internal(0, "c4"), 0)))
        assertSame(listed, PrintBreaks.joined(listed))
        val marked = doc(listOf(p(prose), p("w4000 w4001")), listOf(Mark("m", 0, 1, 0)))
        assertSame(marked, PrintBreaks.joined(marked))
    }
}
