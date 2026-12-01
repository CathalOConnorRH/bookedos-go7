// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.dict.DictZip
import com.bookedos.reader.dict.Dictionary
import com.bookedos.reader.dict.FilePositional
import com.bookedos.reader.dict.Inflect
import com.bookedos.reader.dict.Positional
import com.bookedos.reader.ui.DictionariesActivity
import com.bookedos.reader.ui.PanelClean
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * StarDict dictionaries read in place, and downloads that belong to the app rather than to a screen. The files are made
 * here the way dictzip and the StarDict tools make them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DictionaryTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private var server: LocalHttp? = null

    @Before fun setUp() { Dictionary.forget(); PanelClean.reset(); PanelClean.sink = { _, _, _ -> }; ShadowToast.reset() }
    @After fun tearDown() { PanelClean.sink = null; server?.close(); File(ctx.filesDir, "dict").deleteRecursively() }

    // ------------------------------------------------------------------ making dictionaries

    /** [text] as dictzip does it: chunks of [chunk] bytes, each flushed to stand alone, sizes in the header's RA field. */
    private fun dictzip(text: ByteArray, chunk: Int, name: String? = "test.dict"): ByteArray {
        val body = ByteArrayOutputStream(); val sizes = ArrayList<Int>()
        val d = Deflater(9, true); val buf = ByteArray(chunk * 2 + 64)
        var off = 0
        while (off < text.size) {
            val n = minOf(chunk, text.size - off)
            d.setInput(text, off, n); off += n
            val last = off >= text.size
            var written = 0
            if (last) { d.finish(); while (!d.finished()) { val k = d.deflate(buf); body.write(buf, 0, k); written += k } }
            else while (true) { val k = d.deflate(buf, 0, buf.size, Deflater.FULL_FLUSH); body.write(buf, 0, k); written += k; if (k < buf.size) break }
            sizes.add(written)
        }
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
        fun u32(v: Long) { u16((v and 0xFFFF).toInt()); u16(((v shr 16) and 0xFFFF).toInt()) }
        out.write(0x1f); out.write(0x8b); out.write(8); out.write(4 or (if (name != null) 8 else 0)); u32(0); out.write(2); out.write(3)
        val ra = 6 + sizes.size * 2
        u16(4 + ra); out.write('R'.code); out.write('A'.code); u16(ra); u16(1); u16(chunk); u16(sizes.size); sizes.forEach { u16(it) }
        if (name != null) { out.write(name.toByteArray()); out.write(0) }
        out.write(body.toByteArray())
        u32(CRC32().apply { update(text) }.value); u32(text.size.toLong())
        return out.toByteArray()
    }

    /** StarDict's own order for the index: ASCII letters folded, then byte by byte. */
    private val starOrder = Comparator<String> { a, b ->
        val x = a.toByteArray(); val y = b.toByteArray()
        fun fold(c: Int) = if (c in 'A'.code..'Z'.code) c + 32 else c
        for (i in 0 until minOf(x.size, y.size)) { val d = fold(x[i].toInt() and 0xFF) - fold(y[i].toInt() and 0xFF); if (d != 0) return@Comparator d }
        if (x.size != y.size) return@Comparator x.size - y.size
        for (i in x.indices) { val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF); if (d != 0) return@Comparator d }
        0
    }

    /** A StarDict set in [dir]: .ifo, .idx and the definitions as [how] ("dz", "dict" or "gz", plain gzip). */
    private fun stardict(dir: File, entries: Map<String, String>, how: String = "dz", chunk: Int = 64): Map<String, String> {
        dir.mkdirs()
        val text = ByteArrayOutputStream(); val idx = ByteArrayOutputStream()
        for (w in entries.keys.sortedWith(starOrder)) {
            val def = entries.getValue(w).toByteArray()
            val off = text.size(); text.write(def)
            idx.write(w.toByteArray()); idx.write(0)
            for (v in listOf(off, def.size)) for (s in listOf(24, 16, 8, 0)) idx.write((v shr s) and 0xFF)
        }
        File(dir, "test.ifo").writeText("StarDict's dict ifo file\nversion=2.4.2\nwordcount=${entries.size}\nidxfilesize=${idx.size()}\nbookname=Test Dictionary\nsametypesequence=m\n")
        File(dir, "test.idx").writeBytes(idx.toByteArray())
        val bytes = text.toByteArray()
        when (how) {
            "dz" -> File(dir, "test.dict.dz").writeBytes(dictzip(bytes, chunk))
            "gz" -> File(dir, "test.dict.dz").outputStream().use { o -> GZIPOutputStream(o).use { it.write(bytes) } }
            else -> File(dir, "test.dict").writeBytes(bytes)
        }
        return entries
    }

    /** Definitions long enough to cross the 64-byte chunks, and the case pairs GCIDE has. */
    private val words = linkedMapOf(
        "Elephant" to "Elephant, n. A mammal of the order Proboscidea, the largest land animal now living, with a trunk and tusks.",
        "elephant" to "pachyderm, a thick-skinned animal (see Elephant)",
        "apple" to "apple, n. The fleshy pome of a tree of the rose family.",
        "Zo\u00f6logy" to "Zo\u00f6logy, n. The science of animals.",
        // StarDict folds only ASCII letters, so "\u00c9zigue" (C3 89) sorts before "\u00e9cart" (C3 A9); lower-cased in
        // full, as the lookup used to compare, the two swap places, and a binary search can walk past one of them
        "\u00c9zigue" to "\u00c9zigue, n. A card game.",
        "\u00e9cart" to "\u00e9cart, n. A gap.",
        "zebra" to "zebra, n. A striped African equine.",
    ).let { m -> m + (1..40).associate { "word$it" to "word$it, n. Entry number $it, padded out to run across a chunk or two of text." } }

    // ------------------------------------------------------------------ reading in place

    @Test fun aDefinitionIsReadFromOnlyTheChunksItLiesIn() {
        val text = (1..200).joinToString("") { "line $it of the dictionary text\n" }.toByteArray()
        val f = File(ctx.cacheDir, "t.dict.dz").apply { writeBytes(dictzip(text, 64)) }
        assertArrayEquals("still ordinary gzip as a whole", text, GZIPInputStream(f.inputStream()).use { it.readBytes() })
        val read = ArrayList<Pair<Long, Int>>()
        val src = object : Positional {
            val inner = FilePositional(f)
            override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int { read.add(pos to len); return inner.read(pos, buf, off, len) }
            override fun close() = inner.close()
        }
        src.use {
            val z = DictZip.open(it)!!
            assertEquals(64, z.chunkLength); assertEquals((text.size + 63) / 64, z.chunks)
            read.clear()
            for ((off, n) in listOf(0L to 10, 60L to 10, 1000L to 64, 1000L to 200, text.size - 7L to 7)) {
                assertArrayEquals("$off+$n", text.copyOfRange(off.toInt(), off.toInt() + n), z.read(it, off, n))
            }
            // 60..70 crosses one boundary: two chunks; 1000..1200 lies in four; never the whole file
            val packed = f.length()
            assertTrue("read ${read.sumOf { r -> r.second }} of $packed bytes", read.sumOf { r -> r.second } < packed / 2)
        }
    }

    @Test fun lookupsInADictzipAPlainDictAndAPlainGzip() {
        for (how in listOf("dz", "dict", "gz")) {
            Dictionary.forget()
            val dir = File(ctx.filesDir, "dict/t-$how").apply { deleteRecursively() }
            stardict(dir, words, how)
            val d = Dictionary(ctx)
            // the article headed by the word (the capitalised one) rather than the lower-case pointer
            val hit = d.lookup(dir.absolutePath, "elephant")
            assertEquals(how, listOf("Elephant"), hit.map { it.word })
            assertTrue(how, hit[0].definition.startsWith("Elephant, n. A mammal"))
            assertEquals(how, words["word37"], d.lookup(dir.absolutePath, "word37").single().definition)
            assertEquals(how, "Zo\u00f6logy, n. The science of animals.", d.lookup(dir.absolutePath, "zo\u00f6logy").single().definition)
            assertEquals(how, "\u00e9cart, n. A gap.", d.lookup(dir.absolutePath, "\u00e9cart").single().definition)
            assertEquals(how, "\u00c9zigue, n. A card game.", d.lookup(dir.absolutePath, "\u00c9zigue").single().definition)
            assertTrue(how, d.lookup(dir.absolutePath, "unicorn").isEmpty())
        }
    }

    // ------------------------------------------------------------------ words as a page prints them

    /**
     * The owner, 2026-10-02: "ensure downloaded dictionaries actually work fully offline". On the Go 7 with no connection
     * "mighty" answered from the downloaded dictionary and "weighs" did not: a dictionary has the plain form only, and
     * the lookup tried the word as printed, then the online dictionary. The plain forms are tried now, nearest first.
     */
    @Test fun aWordAsPrintedIsFoundUnderItsPlainForm() {
        val dir = File(ctx.filesDir, "dict/forms").apply { deleteRecursively() }
        stardict(dir, mapOf(
            "Weigh" to "Weigh, v. t. To bear up; to raise.", "Predator" to "Predator, n. One that preys.", "Carry" to "Carry, v. t. To convey.",
            "Hide" to "Hide, v. t. To conceal.", "Hid" to "Hid, imp. & p. p. of Hide.", "Stop" to "Stop, v. t. To close.", "Run" to "Run, v. i. To move swiftly.",
            "Box" to "Box, n. A case.", "Wolf" to "Wolf, n. A wild dog.", "Knife" to "Knife, n. A blade.", "Happy" to "Happy, a. Glad.", "Big" to "Big, a. Large.",
            "Heavy" to "Heavy, a. Weighty.", "Dim" to "Dim, a. Not bright.", "Trainer" to "Trainer, n. One who trains.", "Lion" to "Lion, n. A large cat.",
            "Go" to "Go, v. i. To move.", "Child" to "Child, n. A son or a daughter.", "Cover" to "Cover, v. t. To overspread.", "Impress" to "Impress, v. t. To press.",
            "Tube" to "Tube, n. A hollow cylinder.", "Glasses" to "Glasses, n. pl. Spectacles.", "Glass" to "Glass, n. A hard brittle substance.",
            "Simple" to "Simple, a. Single.", "Dark" to "Dark, a. Without light.", "Ad hoc" to "Ad hoc, For this case alone.", "Ad" to "Ad, prep. To.",
        ))
        val d = Dictionary(ctx)
        fun head(w: String) = d.lookup(dir.absolutePath, w).map { it.word }
        for ((printed, plain) in listOf(
            "weighs" to "Weigh", "predators" to "Predator", "carried" to "Carry", "carries" to "Carry", "stopped" to "Stop", "running" to "Run",
            "boxes" to "Box", "wolves" to "Wolf", "knives" to "Knife", "happier" to "Happy", "happiest" to "Happy", "biggest" to "Big",
            "heavily" to "Heavy", "dimly" to "Dim", "trainer\u2019s" to "Trainer", "trainer's" to "Trainer", "lions'" to "Lion", "Lions" to "Lion",
            "went" to "Go", "children" to "Child", "impressed" to "Impress", "tubes" to "Tube", "simply" to "Simple", "darkness" to "Dark",
            "paper-covered" to "Cover", "hides" to "Hide",
        )) assertEquals(printed, listOf(plain), head(printed))
        // hid-ing lost a silent e: Hide, not the Hid that is also a word
        assertEquals(listOf("Hide"), head("hiding"))
        // a printed form that is a headword of its own is that entry, not its stem's
        assertEquals(listOf("Hid"), head("hid"))
        assertEquals(listOf("Glasses"), head("glasses"))
        // a phrase whole, when the dictionary has it; else by its first word
        assertEquals(listOf("Ad hoc"), head("ad hoc"))
        assertEquals(listOf("Weigh"), head("weighs heavily"))
        assertTrue("a word no form of which is there is still not found", head("unicorns").isEmpty())
        assertTrue("there is a dictionary to look in", d.any(""))
    }

    /**
     * An entry that only sends the reader on is followed (seen in the downloaded GCIDE on the Go 7, 2026-10-02:
     * "Colour, n. See {Color}. [Brit.]", "Reinforce, v. t. See {Re["e]nforce}"): with no connection, and no way to tap
     * the word it names, the pointer alone was no answer. An entry with words of its own is shown as it is.
     */
    @Test fun anEntryThatOnlyPointsElsewhereIsFollowed() {
        val dir = File(ctx.filesDir, "dict/pointers").apply { deleteRecursively() }
        stardict(dir, mapOf(
            "Colour" to "Colour \\Col\"our\\, n.\n   See {Color}. [Brit.]\n   [1913 Webster]\n",
            "Color" to "Color \\Col\"or\\, n.\n   A property of light.\n   [1913 Webster]\n",
            "Reinforce" to "Reinforce \\Re`in*force\"\\ (-f?rs\"), v. t.\n   See {Re[\"e]nforce}, v. t.\n   [1913 Webster]\n\n\nReinforce \\Re`in*force\"\\, n.\n   See {Re[\"e]nforce}, n.\n   [1913 Webster]\n",
            "Reenforce" to "Reenforce \\Re`[\"e]n*force\"\\, v. t.\n   To strengthen with new force.\n   [1913 Webster]\n",
            "Hid" to "Hid \\Hid\\,\n   imp. & p. p. of {Hide}. See {Hidden}.\n   [1913 Webster]\n",
            "Lost" to "Lost \\Lost\\, a.\n   See {Nowhere}.\n   [1913 Webster]\n",
            "Favor" to "Favor \\Fa\"vor\\, n.\n   Kind regard.\n", "Realize" to "Realize \\Re\"al*ize\\, v. t.\n   To make real.\n",
            "Organization" to "Organization, n.\n   The act of organizing.\n", "Center" to "Center, n.\n   A point equally distant from the extremities.\n",
        ))
        val d = Dictionary(ctx)
        fun first(w: String) = d.lookup(dir.absolutePath, w).single()
        assertEquals("Color", first("colour").word); assertTrue(first("colour").definition.contains("A property of light"))
        assertEquals("the plural, then the pointer", "Color", first("colours").word)
        assertEquals("the accent marks are not in the index", "Reenforce", first("reinforces").word)
        assertTrue("words of its own: shown as it is", first("hid").definition.contains("imp. & p. p. of"))
        assertEquals("a pointer to a word the dictionary has not is shown as it is", "Lost", first("lost").word)
        // one spelling in the book, the other in the dictionary
        for ((printed, has) in listOf("favour" to "Favor", "favoured" to "Favor", "realise" to "Realize", "realised" to "Realize", "organisation" to "Organization", "centre" to "Center", "centres" to "Center"))
            assertEquals(printed, has, first(printed).word)
        assertEquals("Color", d.sendsTo("Colour, n.\n   See {Color}. [Brit.]\n   [1913 Webster]"))
        assertNull(d.sendsTo("Hid,\n   imp. & p. p. of {Hide}. See {Hidden}."))
        assertNull("two different words to go to", d.sendsTo("A, n.\n   See {B}.\n\n\nA, v.\n   See {C}."))
    }

    /** The word itself first, then nearer forms before farther ones, none twice. */
    @Test fun thePlainFormsOfAPrintedWord() {
        fun c(w: String) = com.bookedos.reader.dict.Inflect.candidates(w)
        assertEquals("weighs", c("weighs").first())
        assertTrue(c("weighs").toString(), "weigh" in c("weighs"))
        assertTrue("the silent e before the bare stem: ${c("hoping")}", c("hoping").indexOf("hope") < c("hoping").indexOf("hop"))
        assertTrue("a doubled consonant undone: ${c("hopping")}", "hop" in c("hopping"))
        assertTrue(c("women").toString(), "woman" in c("women"))
        assertTrue(c("ties").toString(), "tie" in c("ties"))
        assertTrue(c("analyses").toString(), "analysis" in c("analyses"))
        assertEquals("nothing twice", c("carried").size, c("carried").toSet().size)
        assertEquals(listOf("glass"), c("glass"))
        assertTrue(c("").isEmpty())
    }

    /**
     * Audit 2026-10-09: a plural or past form whose stem is only two letters (toes, bees, ties, owed) offered the bare stem
     * ("to", "be", "ti", "ow") before the stem with its silent e ("toe", "bee", "tie", "owe"), and the first form a
     * dictionary has is its answer: "toes" was answered with "To, prep.". A stem that short takes its e first, as a stem
     * that plainly lost one (hid, mak) already did. And the -ying forms of a one-letter stem (dying, lying, tying) had no
     * -ie form at all, so "dying" went to "Dye".
     */
    @Test fun aVeryShortStemTakesItsSilentEBeforeTheBareStem() {
        fun c(w: String) = Inflect.candidates(w)
        assertTrue(c("toes").toString(), c("toes").indexOf("toe") in 1 until c("toes").indexOf("to"))
        assertTrue(c("dying").toString(), "die" in c("dying") && c("dying").indexOf("die") < c("dying").indexOf("dye"))
        val dir = File(ctx.filesDir, "dict/short").apply { deleteRecursively() }
        stardict(dir, mapOf(
            "To" to "To, prep. Toward.", "Toe" to "Toe, n. A digit of the foot.", "Be" to "Be, v. i. To exist.", "Bee" to "Bee, n. An insect.",
            "Ti" to "Ti, n. A symbol.", "Tie" to "Tie, v. t. To bind.", "Li" to "Li, n. A Chinese measure.", "Lie" to "Lie, v. i. To recline.",
            "Pi" to "Pi, n. A Greek letter.", "Pie" to "Pie, n. A pastry.", "Ho" to "Ho, interj. A call.", "Hoe" to "Hoe, n. A tool.",
            "Ow" to "Ow, interj. A cry of pain.", "Owe" to "Owe, v. t. To be indebted.", "Dy" to "Dy, n. A symbol.", "Dye" to "Dye, n. A colour.",
            "Die" to "Die, v. i. To cease to live.", "Go" to "Go, v. i. To move.", "Do" to "Do, v. t. To perform.",
        ))
        val d = Dictionary(ctx)
        fun head(w: String) = d.lookup(dir.absolutePath, w).map { it.word }
        for ((printed, plain) in listOf("toes" to "Toe", "bees" to "Bee", "ties" to "Tie", "lies" to "Lie", "pies" to "Pie", "hoes" to "Hoe",
            "owed" to "Owe", "owing" to "Owe", "dyed" to "Dye", "toed" to "Toe", "tied" to "Tie", "dying" to "Die", "lying" to "Lie", "tying" to "Tie"))
            assertEquals(printed, listOf(plain), head(printed))
        // the short words themselves, and the forms whose stem is the word, are as they were
        for ((printed, plain) in listOf("to" to "To", "be" to "Be", "toe" to "Toe", "going" to "Go", "doing" to "Do", "does" to "Do"))
            assertEquals(printed, listOf(plain), head(printed))
    }

    /**
     * Audit 2026-10-09: a dictionary in a folder the person picked is read through documents that keep the context they were
     * made with, and the dictionaries are kept for the life of the process: made with a screen, the first screen to look a
     * word up stayed in memory with all its views. The lookup holds the application.
     */
    @Test fun theCachedDictionariesDoNotHoldAScreen() {
        val screen = Robolectric.buildActivity(DictionariesActivity::class.java).create().get()
        val held = Dictionary::class.java.getDeclaredField("context").apply { isAccessible = true }.get(Dictionary(screen))
        assertTrue("the application, not the screen", held === screen.applicationContext && held !== screen)
    }

    /**
     * Audit 2026-10-09: a download cut short by the process ending left its unpacked files (files/dict.part, which the
     * system does not clear) and its tarball until the same dictionary was fetched again. They go when the Dictionaries
     * screen opens and no download is under way; one that is keeps its own.
     */
    @Test fun whatACutShortDownloadLeftBehindGoesWhenNoneIsUnderWay() {
        val part = File(ctx.filesDir, "dict.part/gcide").apply { mkdirs() }.also { File(it, "test.dict.dz").writeText("half") }
        val tar = File(ctx.cacheDir, "gcide.tar.bz2").apply { writeText("half") }
        val s = LocalHttp().also { server = it }
        s.serve("/devils", "application/x-bzip2") { tarball(set()) }
        s.held["/devils"] = CountDownLatch(1)
        assertTrue(Dictionary.startInstall(ctx, offer("/devils")))
        Dictionary.clearLeftovers(ctx)
        assertTrue("a download under way: its files are not leftovers", part.exists() && tar.exists())
        s.held["/devils"]!!.countDown()
        until { Dictionary.progress("devils") == null }
        Robolectric.buildActivity(DictionariesActivity::class.java).setup()
        assertFalse("the screen cleared them", File(ctx.filesDir, "dict.part").exists() || tar.exists())
        assertTrue("and the dictionary that came stays", Dictionary.installed(ctx, "devils"))
    }

    /** With nothing to show, the words say what the person can do, and do not send them to download what they have. */
    @Test fun whyAWordHasNoDefinition() {
        assertEquals("Not found.", Dictionary.notFound(hasLocal = true, unreachable = false))
        assertEquals("Not found.", Dictionary.notFound(hasLocal = false, unreachable = false))
        val have = Dictionary.notFound(hasLocal = true, unreachable = true)
        assertTrue(have, have.startsWith("Not in the dictionaries on this device") && !have.contains("Download"))
        val none = Dictionary.notFound(hasLocal = false, unreachable = true)
        assertTrue(none, none.contains("Download a dictionary"))
        for (m in listOf(have, none)) assertFalse(m, m.contains("\u2014") || m.contains("\u2013"))
    }

    @Test fun lookupAllReadsEveryDownloadedDictionary() {
        stardict(File(ctx.filesDir, "dict/one"), mapOf("apple" to "apple, the first", "pear" to "pear, n."))
        stardict(File(ctx.filesDir, "dict/two"), mapOf("apple" to "apple, the second"), how = "dict")
        val all = Dictionary(ctx).lookupAll("", "apple")
        assertEquals(listOf("apple, the first", "apple, the second"), all.map { it.definition })
    }

    // ------------------------------------------------------------------ downloads

    private fun tarball(files: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bo ->
        TarArchiveOutputStream(BZip2CompressorOutputStream(bo)).use { t ->
            for ((name, b) in files) { t.putArchiveEntry(TarArchiveEntry("stardict-test-2.4.2/$name").apply { size = b.size.toLong() }); t.write(b); t.closeArchiveEntry() }
        }
    }.toByteArray()

    private fun set(): Map<String, ByteArray> {
        val dir = File(ctx.cacheDir, "set").apply { deleteRecursively() }
        stardict(dir, mapOf("apple" to "apple, n. A fruit."))
        return dir.listFiles()!!.associate { it.name to it.readBytes() }
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) { idle(10); Thread.sleep(5) }
        assertTrue("timed out", done())
    }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }

    /** Devil's Dictionary, as offered, but fetched from the test's server. */
    private fun offer(path: String) = Dictionary.Companion.Offer("devils", "The Devil's Dictionary", "", server!!.base + path, 3_000_000)

    @Test fun aDownloadIsTheAppsNotTheScreens() {
        val s = LocalHttp().also { server = it }
        s.serve("/devils", "application/x-bzip2") { tarball(set()) }
        s.held["/devils"] = CountDownLatch(1)
        assertTrue(Dictionary.startInstall(ctx, offer("/devils")))
        assertFalse("a second Get while it comes writes nothing", Dictionary.startInstall(ctx, offer("/devils")))
        assertNotNull(Dictionary.progress("devils"))
        // the Dictionaries screen, left and opened again during the download: the row still shows it coming
        val ctl = Robolectric.buildActivity(DictionariesActivity::class.java).setup()
        val a = ctl.get()
        assertTrue(texts(a).toString(), "Downloading\u2026" in texts(a))
        val line = all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Downloading\u2026" }
        // only that line moves, once a second, from the download's own count
        Dictionary.progress("devils")!!.done = 1_500_000
        idle(1_000)
        assertEquals("Downloading 1 of 3 MB", line.text.toString())
        assertTrue("the same row, not the list built again", line.isAttachedToWindow)
        s.held["/devils"]!!.countDown()
        until { Dictionary.progress("devils") == null }
        idle(1_000)
        assertTrue(Dictionary.installed(ctx, "devils"))
        assertTrue("built again once it ended: ${texts(a)}", "Remove" in texts(a))
        assertEquals("apple, n. A fruit.", Dictionary(ctx).lookupAll("", "apple").single().definition)
        assertFalse("the tarball is gone", File(ctx.cacheDir, "devils.tar.bz2").exists())
        assertFalse(File(ctx.filesDir, "dict.part/devils").exists())
    }

    @Test fun aDownloadThatStopsLeavesNothingBehindAndSaysWhy() {
        val s = LocalHttp().also { server = it }
        // an archive with no definitions file: the index alone used to count as installed, and found nothing
        s.serve("/half", "application/x-bzip2") { tarball(set().filterKeys { !it.startsWith("test.dict") }) }
        s.serve("/broken", "application/x-bzip2") { "not an archive".toByteArray() }
        for (path in listOf("/half", "/broken")) {
            assertTrue(Dictionary.startInstall(ctx, offer(path)))
            until { Dictionary.progress("devils") == null }
            assertFalse(path, Dictionary.installed(ctx, "devils"))
            assertFalse(path, File(ctx.filesDir, "dict/devils").exists())
            assertFalse(path, File(ctx.filesDir, "dict.part/devils").exists())
            assertFalse(path, File(ctx.cacheDir, "devils.tar.bz2").exists())
            assertTrue(path, Dictionary(ctx).lookupAll("", "apple").isEmpty())
            if (path == "/half") assertEquals("the archive held no dictionary files", Dictionary.takeFailure("devils"))
        }
        // the screen opened afterwards says why the last one stopped, once
        Robolectric.buildActivity(DictionariesActivity::class.java).setup()
        assertTrue(ShadowToast.getTextOfLatestToast().toString(), ShadowToast.getTextOfLatestToast().startsWith("Could not add The Devil's Dictionary: "))
        assertNull(Dictionary.takeFailure("devils"))
    }
}
