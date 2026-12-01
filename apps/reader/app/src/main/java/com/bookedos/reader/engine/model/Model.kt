// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.model

/**
 * The document model every format parser produces and the paginator consumes. Our own, from first principles: a
 * book is chapters of blocks, a block is a paragraph of styled runs, an image, a rule or a page break. Styles are
 * already resolved by the parser (the cascade is the parser's job), in the units the layout needs: em multiples of
 * the reader's type size, so one layout code path serves every format.
 *
 * Nothing here touches Android; it is plain Kotlin so the parsers and their tests run on the JVM alone.
 */

/** Title and author as the file states them (blank when it does not), and the cover picture's bytes when there is one. */
class Meta(val title: String = "", val author: String = "", val cover: ByteArray? = null)

/** Where a link or a contents entry points: a chapter and an optional element id in it, or the outside world. */
sealed class Target {
    class Internal(val chapter: Int, val fragment: String?) : Target()
    class External(val url: String) : Target()
}

class TocEntry(val title: String, val target: Target.Internal?, val depth: Int)

/** Bytes a chapter refers to by relative path (images, mostly). A format without any gives [NONE]. */
fun interface Resources {
    fun read(href: String): ByteArray?
    companion object { val NONE = Resources { null } }
}

/**
 * A place in the text that has no element id of its own: character [char] of the text of block [block] in chapter
 * [chapter], named [id] so a contents entry can point at it (Target.Internal(chapter, id)). No parser makes these: they
 * are the chapter starts the reader finds in the text when the book's own contents leave them out ([Contents]).
 */
class Mark(val id: String, val chapter: Int, val block: Int, val char: Int)

class Doc(val chapters: List<Chapter>, val meta: Meta, val toc: List<TocEntry>, val resources: Resources = Resources.NONE,
          val marks: List<Mark> = emptyList())

/** [href] is the chapter's own path inside the book (what links and the contents refer to); "" for single-file formats. */
class Chapter(val href: String, val blocks: List<Block>)

enum class Align { START, CENTER, END, JUSTIFY }

/**
 * The look of a block, resolved. Sizes in em (1 = the reader's type size). [heading] is 0 for body text, 1..6 for
 * headings (the layout gives them their size and weight unless [runs] carry their own). [pre] keeps whitespace and
 * uses the monospace face. [bullet] is drawn before a list item ("•", "1.", ...). [quote] indents both sides.
 */
data class BlockStyle(
    val align: Align? = null,          // null: the reader's own choice (Typography.align, or the book's default)
    val indent: Float = 0f,            // first-line indent, em
    val marginTop: Float = 0f,         // em, before the block
    val marginBottom: Float = 0f,      // em, after the block (the reader's paragraph spacing applies when 0 and heading == 0)
    val heading: Int = 0,
    val pre: Boolean = false,
    val bullet: String? = null,
    val quote: Boolean = false,
    val pageBreakBefore: Boolean = false,
    val hidden: Boolean = false,       // display: none, kept so ids on it still resolve
) { companion object { val BODY = BlockStyle() } }

/** The look of a run of text, resolved. [size] is an em multiple of the reader's type size; [family] a CSS family name or null for the reader's. */
data class RunStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val mono: Boolean = false,
    val size: Float = 1f,
    val superscript: Boolean = false,
    val subscript: Boolean = false,
    val smallCaps: Boolean = false,
    val family: String? = null,
) { companion object { val PLAIN = RunStyle() } }

/** A stretch of text in one style. [id] is the element id an anchor may point at (the first run of the element carries it). */
class Run(val text: String, val style: RunStyle = RunStyle.PLAIN, val link: Target? = null, val id: String? = null)

sealed class Block {
    abstract val id: String?

    class Paragraph(val runs: List<Run>, val style: BlockStyle = BlockStyle.BODY, override val id: String? = null) : Block() {
        val text: String get() = runs.joinToString("") { it.text }
    }

    /** [href] is resolved through [Doc.resources]; [width]/[height] are the source's own hints in px when known, else 0. */
    class Image(val href: String, val alt: String = "", val width: Int = 0, val height: Int = 0, override val id: String? = null,
                val style: BlockStyle = BlockStyle.BODY) : Block()

    class Rule(override val id: String? = null) : Block()

    class PageBreak(override val id: String? = null) : Block()
}
