// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fb2

import com.bookedos.reader.engine.model.Chapter
import com.bookedos.reader.engine.model.Doc
import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Resources
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader
import java.nio.charset.Charset
import java.util.Base64
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/**
 * FictionBook 2 (FB2), read from its public schema (FictionBook 2.x XSD, namespace http://www.gribuser.ru/xml/fictionbook/2.0):
 * one XML file. <description><title-info> carries book-title, author (first-name, middle-name, last-name, nickname)
 * and coverpage (an image l:href="#id"). One or more <body> elements hold nested <section>s of <title>, <epigraph>,
 * <p>, <poem> (stanza, v), <subtitle>, <cite>, <empty-line>, <image>; inline text is strong, emphasis, strikethrough,
 * sup, sub, code, a (l:href) and style. Pictures are <binary id content-type> elements of base64 after the bodies,
 * referred to by "#id". Read with the platform's SAX parser (javax.xml.parsers), so a large book streams.
 *
 * Malformed input never throws: the XML read before the fault is kept, and a file that is not XML at all becomes a
 * book with one empty chapter, which the reader shows as one blank page.
 */
object Fb2 {

    fun open(file: File): Doc = file.inputStream().buffered().use { open(it) }

    fun open(input: InputStream): Doc {
        val h = Handler()
        try {
            val f = SAXParserFactory.newInstance()
            // not namespace-aware on purpose: an FB2 file that uses l:href without declaring the prefix (they exist)
            // would stop the parse at its first picture; names are read by their local part instead (Handler)
            f.isNamespaceAware = false
            // a book file must reach neither the network nor the file system: no external entities, no DTD fetches
            for (feature in listOf("http://xml.org/sax/features/external-general-entities",
                                   "http://xml.org/sax/features/external-parameter-entities",
                                   "http://apache.org/xml/features/nonvalidating/load-external-dtd"))
                try { f.setFeature(feature, false) } catch (_: Exception) {}
            f.newSAXParser().parse(InputSource(reader(input)), h)
        } catch (_: Exception) { /* the blocks read before the fault stand */ }
        return h.doc()
    }

    /**
     * The file as characters, decoded here rather than by the parser: Android's parser reads a byte stream in the
     * encoding it is handed (UTF-8 when none is) and lets that override the file's own declaration, so a windows-1251
     * book would stop at its first Cyrillic letter. A byte-order mark decides first, then the encoding the XML
     * declaration names, then UTF-8, XML's default. A byte the encoding cannot read becomes U+FFFD instead of ending
     * the book there.
     */
    private fun reader(input: InputStream): Reader {
        val bytes = if (input.markSupported()) input else BufferedInputStream(input)
        bytes.mark(HEAD)
        val head = ByteArray(HEAD)
        var n = 0
        while (n < HEAD) { val r = bytes.read(head, n, HEAD - n); if (r < 0) break; n += r }
        bytes.reset()
        fun startsWith(vararg b: Int) = n >= b.size && b.indices.all { head[it] == b[it].toByte() }
        val (charset, bom) = when {
            startsWith(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
            startsWith(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
            startsWith(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
            else -> {
                val declared = DECLARED.find(String(head, 0, n, Charsets.ISO_8859_1))?.groupValues?.get(1)
                (declared?.let { try { Charset.forName(it) } catch (_: IllegalArgumentException) { null } } ?: Charsets.UTF_8) to 0
            }
        }
        repeat(bom) { bytes.read() }
        return InputStreamReader(bytes, charset)
    }

    /** How much of the file the encoding is looked for in: the byte-order mark and the XML declaration come first. */
    private const val HEAD = 1024
    private val DECLARED = Regex("""^<\?xml\s[^>]*?\bencoding\s*=\s*["']([A-Za-z][A-Za-z0-9._-]*)["']""")

    /** The FB2 attribute for links and pictures: l:href in the xlink namespace, or a bare href from a careless writer. */
    internal fun href(attrs: Attributes): String? {
        var i = 0
        while (i < attrs.length) {
            val q = attrs.getQName(i); val l = attrs.getLocalName(i)
            if (l == "href" || q == "href" || q.endsWith(":href")) return attrs.getValue(i)
            i++
        }
        return null
    }

    private class Handler : DefaultHandler() {
        private val stack = ArrayList<String>()
        private val meta = MetaCollector()
        private val body = BodyBuilder()
        private val binaries = HashMap<String, ByteArray>()
        private var binaryId: String? = null
        private val binaryText = StringBuilder()

        private fun inBody() = "body" in stack
        private fun inTitleInfo() = "title-info" in stack

        /** Entities are never fetched: an empty document stands in for whatever the file asks for. */
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = InputSource(StringReader(""))

        override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
            val name = localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty().substringAfter(':')
            stack.add(name)
            when {
                name == "binary" -> { binaryId = attrs.getValue("id"); binaryText.setLength(0) }
                inBody() -> body.start(name, attrs.getValue("id"), href(attrs), attrs.getValue("alt"))
                inTitleInfo() -> meta.start(name, stack, href(attrs))
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty().substringAfter(':')
            when {
                name == "binary" -> { binaryId?.let { id -> decode(binaryText)?.let { binaries[id] = it } }; binaryId = null; binaryText.setLength(0) }
                inBody() -> body.end(name)
                inTitleInfo() -> meta.end(name, stack)
            }
            if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            when {
                binaryId != null -> binaryText.append(ch, start, length)
                inBody() -> body.text(ch, start, length)
                inTitleInfo() -> meta.text(ch, start, length, stack)
            }
        }

        /** The MIME decoder skips line breaks and anything outside the alphabet, which is how binaries are written. */
        private fun decode(text: CharSequence): ByteArray? = try { Base64.getMimeDecoder().decode(text.toString()) } catch (_: Exception) { null }

        fun doc(): Doc {
            body.finish()
            val cover = meta.coverHref?.let { binaries[it.removePrefix("#")] }
            val resources = Resources { href -> binaries[href.removePrefix("#")] }
            return Doc(listOf(Chapter("", body.blocks)), Meta(meta.title(), meta.author(), cover), body.toc, resources)
        }
    }

    /** book-title, the authors (each first middle last, or the nickname) and the cover picture's href from title-info. */
    private class MetaCollector {
        private val title = StringBuilder()
        private val authors = ArrayList<Array<StringBuilder>>()
        var coverHref: String? = null; private set
        private var authorOpen = false

        private fun parent(stack: List<String>) = stack.getOrNull(stack.size - 2)

        fun start(name: String, stack: List<String>, href: String?) {
            when (name) {
                "author" -> if (parent(stack) == "title-info") { authors.add(Array(4) { StringBuilder() }); authorOpen = true }
                "image" -> if ("coverpage" in stack && coverHref == null) coverHref = href
            }
        }

        fun end(name: String, stack: List<String>) { if (name == "author") authorOpen = false }

        fun text(ch: CharArray, start: Int, length: Int, stack: List<String>) {
            val name = stack.lastOrNull() ?: return
            if (name == "book-title" && parent(stack) == "title-info") { title.append(ch, start, length); return }
            if (!authorOpen || parent(stack) != "author") return
            val slot = when (name) { "first-name" -> 0; "middle-name" -> 1; "last-name" -> 2; "nickname" -> 3; else -> return }
            authors.last()[slot].append(ch, start, length)
        }

        fun title(): String = clean(title)

        fun author(): String = authors.map { parts ->
            val named = (0..2).map { clean(parts[it]) }.filter { it.isNotEmpty() }.joinToString(" ")
            named.ifEmpty { clean(parts[3]) }
        }.filter { it.isNotEmpty() }.joinToString(", ")

        private fun clean(sb: CharSequence) = sb.toString().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }
}
