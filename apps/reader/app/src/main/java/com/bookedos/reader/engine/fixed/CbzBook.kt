// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.fixed

import android.graphics.Bitmap
import android.graphics.RectF
import com.bookedos.reader.engine.Book
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * A comic book archive: a zip (read with java.util.zip.ZipFile; the format as PKWARE's APPNOTE describes it, entries
 * by name with directories as names ending in "/") of pictures, one page per picture, in the natural order of the
 * entry names. Directories and entries without a picture's extension are skipped. Sizes come from the picture
 * headers alone (Pictures.size), so opening a 300-page archive decodes no pixels.
 */
class CbzBook(file: File) : FixedBook(file) {

    private val lock = Any()
    private val zip: ZipFile
    private val entries: List<ZipEntry>
    private val sizes: Array<Pictures.Size?>

    init {
        // Names are UTF-8 by the format's flag or by custom, but 7-Zip and Explorer write them in the DOS code page, which
        // strict UTF-8 refuses (as the archive opens, or on some runtimes as it is listed). The names only order the
        // pages, so such an archive is read in that code page, the format's own default, rather than turned away.
        val (z, all) = try { listed(file, Charsets.UTF_8) } catch (e: UnreadableBook) { try { listed(file, DOS) } catch (_: UnreadableBook) { throw e } }
        zip = z
        entries = all.filter { !it.isDirectory && Pictures.isPicture(it.name) }.sortedWith(compareBy(NaturalOrder) { it.name })
        if (entries.isEmpty()) { try { zip.close() } catch (_: Exception) {}; throw UnreadableBook("${file.name} has no pictures in it") }
        sizes = arrayOfNulls(entries.size)
    }

    override val pageCount: Int get() = entries.size

    private fun open(i: Int): InputStream? = try { zip.getInputStream(entries[i]) } catch (_: Exception) { null }

    /** A picture that does not decode is given a 600 x 800 sheet, shown white, so the book still turns past it. */
    private fun sizeOf(i: Int): Pictures.Size = sizes[i] ?: (Pictures.size { open(i) } ?: Pictures.Size(600, 800)).also { sizes[i] = it }

    override fun pageSize(page: Int): RectF = synchronized(lock) { val s = sizeOf(clamp(page)); RectF(0f, 0f, s.width.toFloat(), s.height.toFloat()) }

    override fun render(page: Int, scale: Float, clip: RectF?, abort: Book.Abort?): Bitmap = synchronized(lock) {
        val i = clamp(page); val s = sizeOf(i)
        // the decode cannot be stopped midway; an abort that arrives first skips it (Pictures.render checks twice)
        abort?.bind { }
        try { Pictures.render({ open(i) }, s, Frame.of(s.width.toFloat(), s.height.toFloat(), scale, clip), abort) }
        finally { abort?.bind(null) }
    }

    override fun contentBox(page: Int): RectF? = synchronized(lock) { val i = clamp(page); Pictures.contentBox({ open(i) }, sizeOf(i)) }

    override fun close() = synchronized(lock) { try { zip.close() } catch (_: Exception) {} }

    /** The picture entries in page order, for the tests. */
    internal fun names(): List<String> = entries.map { it.name }

    private companion object {
        /** IBM437, the code page APPNOTE gives names written without the UTF-8 flag; Latin-1 where a runtime lacks it (it reads any bytes). */
        val DOS: Charset = try { Charset.forName("IBM437") } catch (_: Exception) { Charsets.ISO_8859_1 }

        /** The archive opened with its names read in [names], and its entries; a fault in the words the reader shows. */
        fun listed(file: File, names: Charset): Pair<ZipFile, List<ZipEntry>> {
            val z = try { ZipFile(file, names) } catch (e: Exception) { throw UnreadableBook("${file.name} is not a zip archive", e) }
            return try { z to z.entries().toList() } catch (e: Exception) { try { z.close() } catch (_: Exception) {}; throw UnreadableBook("${file.name}: its zip directory cannot be read", e) }
        }
    }
}

/**
 * Names in the order a person numbers them: runs of digits compare as numbers ("page2" before "page10"), letters
 * compare without case, and everything else compares as characters. Equal under those rules, the plain string order
 * decides, so the sort is stable across runs.
 */
internal object NaturalOrder : Comparator<String> {
    private fun digit(c: Char) = c in '0'..'9'

    override fun compare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            if (digit(a[i]) && digit(b[j])) {
                val ia = i; while (i < a.length && digit(a[i])) i++
                val jb = j; while (j < b.length && digit(b[j])) j++
                val na = a.substring(ia, i).trimStart('0'); val nb = b.substring(jb, j).trimStart('0')
                // the number with more digits (leading zeros aside) is the larger; same length, digit by digit
                val c = if (na.length != nb.length) na.length - nb.length else na.compareTo(nb)
                if (c != 0) return c
            } else {
                val c = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                if (c != 0) return c
                i++; j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }
}
