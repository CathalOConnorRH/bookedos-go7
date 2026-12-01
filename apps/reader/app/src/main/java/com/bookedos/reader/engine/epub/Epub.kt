// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.epub

import com.bookedos.reader.engine.css.Css
import com.bookedos.reader.engine.css.Stylesheet
import com.bookedos.reader.engine.html.Html
import com.bookedos.reader.engine.model.Chapter
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Target
import java.io.File
import java.util.zip.ZipFile

/**
 * Opens an EPUB into the document model. The container is a zip (OCF 3.x section 4) whose META-INF/container.xml
 * names the package document; the package's spine is the reading order; each spine item is XHTML parsed by the
 * engine's own markup parser under the stylesheets it links (EPUB Content Documents 3.x, section 2.2), when the
 * reader wants the publisher's styles at all. Everything a chapter refers to (images) is read later through
 * [ZipResources] by href relative to the package document.
 */
object Epub {

    /** Throws [EngineException] with a message fit for the screen when the file is not a usable EPUB. */
    fun open(file: File, publisherStyles: Boolean): Doc {
        if (!file.isFile) throw EngineException("not an EPUB: the file is missing")
        val zip = try { ZipFile(file) } catch (e: Exception) { throw EngineException("not an EPUB: not a zip archive, or a damaged one") }
        try {
            return read(zip, file, publisherStyles)
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            // a broken package must never take the app down; the message still says what went wrong
            throw EngineException("could not read this EPUB: " + (e.message ?: e.javaClass.simpleName))
        } finally {
            zip.close()
        }
    }

    private fun read(zip: ZipFile, file: File, publisherStyles: Boolean): Doc {
        val entries = ZipEntries(zip)
        val container = entries.text("META-INF/container.xml") ?: throw EngineException("not an EPUB: no container.xml")
        val opfPath = Opf.pathFromContainer(container) ?: throw EngineException("not an EPUB: container.xml names no package file")
        val opfText = entries.text(opfPath) ?: throw EngineException("not an EPUB: the package file $opfPath is missing")
        val opf = Opf.parse(opfText, opfPath)
        if (opf.spine.isEmpty()) throw EngineException("not an EPUB: the package has no reading order (empty spine)")

        val index = HashMap<String, Int>()
        val folded = HashMap<String, Int>()
        opf.spine.forEachIndexed { i, item -> index.putIfAbsent(item.path, i); folded.putIfAbsent(item.path.lowercase(), i) }
        val chapterAt: (String) -> Int? = { path -> index[path] ?: folded[path.lowercase()] }

        val sheets = HashMap<String, Stylesheet>()   // the same CSS file is linked from every chapter: parse it once
        val chapters = opf.spine.mapIndexed { i, item ->
            val root = Html.parse(entries.text(item.path) ?: "")
            var sheet = Stylesheet.EMPTY
            if (publisherStyles) for (s in Html.headStyles(root)) sheet += when (s) {
                is Html.HeadStyle.Inline -> Css.parse(s.css)
                is Html.HeadStyle.Linked -> if (Html.hasScheme(s.href)) Stylesheet.EMPTY else {
                    val path = ZipPaths.resolve(item.path, s.href)
                    sheets.getOrPut(path) { entries.text(path)?.let { Css.parse(it) } ?: Stylesheet.EMPTY }
                }
            }
            val blocks = Html.blocks(root, sheet, publisherStyles,
                hrefResolver = { href -> link(href, item.path, i, chapterAt) },
                srcResolver = { src -> ZipPaths.relative(opf.dir, ZipPaths.resolve(item.path, src)) })
            Chapter(item.path, blocks)
        }

        var toc = opf.navPath?.let { path -> entries.text(path)?.let { Toc.fromNav(it, path, chapterAt) } } ?: emptyList()
        if (toc.isEmpty()) toc = opf.ncxPath?.let { path -> entries.text(path)?.let { Toc.fromNcx(it, path, chapterAt) } } ?: emptyList()

        val cover = opf.coverPath?.let { entries.bytes(it) }
        return Doc(chapters, Meta(opf.title, opf.author, cover), toc, ZipResources(file, opf.dir))
    }

    /** Where an `a href` in the chapter at [fromPath] (spine position [chapter]) leads; null when it leads nowhere we can show. */
    private fun link(href: String, fromPath: String, chapter: Int, chapterAt: (String) -> Int?): Target? {
        val h = href.trim()
        if (h.isEmpty()) return null
        if (h.startsWith("#")) return Target.Internal(chapter, h.substring(1).takeIf { it.isNotEmpty() })
        if (Html.hasScheme(h)) return Target.External(h)
        return Toc.target(h, fromPath, chapterAt)
    }
}
