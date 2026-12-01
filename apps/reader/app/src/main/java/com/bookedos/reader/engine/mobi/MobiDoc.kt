// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import com.bookedos.reader.engine.css.Css
import com.bookedos.reader.engine.css.Stylesheet
import com.bookedos.reader.engine.html.Html
import com.bookedos.reader.engine.model.Chapter
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Target
import com.bookedos.reader.engine.model.TocEntry
import java.io.File

/**
 * A MOBI / AZW3 file as a Doc: the HTML the format reader rebuilt, through the shared HTML parser, with the
 * reader's metadata, pictures and contents. The format's own page marks (<mbp:pagebreak/>, between KF8 files and
 * inside KF7 text) are left in the HTML: the parser makes them page breaks the layout honours, with the
 * publisher's styles on or off, since they are the book's structure rather than its styling.
 */
object MobiDoc {

    fun open(file: File, publisherStyles: Boolean): Doc = of(Mobi.open(file), publisherStyles)

    fun of(m: MobiBook, publisherStyles: Boolean): Doc {
        val root = Html.parse(m.html)
        val css = if (publisherStyles) Html.headStyles(root).mapNotNull { (it as? Html.HeadStyle.Inline)?.css }
            .fold(Stylesheet.EMPTY) { acc, text -> acc + Css.parse(text) } else null
        val blocks = Html.blocks(root, css, publisherStyles,
            hrefResolver = { href ->
                when {
                    href.startsWith("#") -> Target.Internal(0, href.substring(1))
                    Html.hasScheme(href) -> Target.External(href)
                    else -> null
                }
            })
        val toc = m.toc.map { (title, id) -> TocEntry(title, Target.Internal(0, id), 0) }
        return Doc(listOf(Chapter("", blocks)), m.meta, toc, m.resources)
    }
}
