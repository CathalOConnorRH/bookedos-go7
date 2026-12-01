// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.dict

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Offline lookups in StarDict dictionaries the user drops in a folder (Settings > Dictionary folder).
 *
 * A StarDict set is three files: name.ifo (metadata), name.idx (sorted word list with offsets) and
 * name.dict or name.dict.dz (the definitions; .dz is dictzip, gzip with a random-access header). The
 * index is read once per dictionary and kept as its own bytes with the start of each word (GCIDE's is
 * 3.3 MB; as 200,000 strings it was several times that); a lookup is a binary search over those bytes,
 * then a read of just the definition's bytes from the file ([DictZip] for a .dz: one or two chunks
 * inflated, never the whole file).
 *
 * Only what is needed to read the common free dictionaries (Wiktionary, GCIDE, WordNet exports):
 * 32-bit offsets, "m", "t", "h" or "x" typed entries shown as plain text with tags stripped.
 */
class Dictionary(context: Context) {

    /**
     * The application, whichever screen the lookup is made from: a folder the person picked is read through documents that
     * keep the context they were made with, and the dictionaries are kept for the life of the process, so a screen's would
     * stay in memory with all its views (audit of 2026-10-09).
     */
    private val context: Context = context.applicationContext

    class Entry(val dictName: String, val word: String, val definition: String)

    /**
     * One dictionary: its index as read ([idx], every word ended by a zero byte and followed by its offset and size,
     * 32-bit big-endian) with where each word starts ([starts]), and its definitions file, read in place.
     */
    private class Dict(val name: String, val idx: ByteArray, val starts: IntArray, val dictFile: DocumentFile, val compressed: Boolean) {
        /** The .dz's chunk table, read from its header on the first lookup; [plainGzip] when it has none. */
        @Volatile var zip: DictZip? = null
        @Volatile var plainGzip = false
    }

    companion object {
        private val cache = HashMap<String, List<Dict>>()
        fun forget() = synchronized(Dictionary::class.java) { cache.clear() }

        /** Wiktionary's definition API: the senses for a word, HTML stripped, as one entry. Needs the network. */
        fun online(word: String): List<Entry> {
            val url = "https://en.wiktionary.org/api/rest_v1/page/definition/" + java.net.URLEncoder.encode(word.lowercase(), "UTF-8")
            val c = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 12000; setRequestProperty("User-Agent", "BookedReader/0.2 (e-ink reader)"); setRequestProperty("Accept", "application/json") }
            try {
                if (c.responseCode == 404) return emptyList()
                if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
                val json = org.json.JSONObject(c.inputStream.bufferedReader().readText())
                val en = json.optJSONArray("en") ?: return emptyList()
                val sb = StringBuilder()
                for (i in 0 until en.length()) {
                    val pos = en.getJSONObject(i)
                    sb.append(pos.optString("partOfSpeech")).append('\n')
                    val defs = pos.optJSONArray("definitions") ?: continue
                    var n = 0
                    for (j in 0 until defs.length()) {
                        val d = strip(defs.getJSONObject(j).optString("definition")); if (d.isBlank()) continue
                        n++; sb.append("  ").append(n).append(". ").append(d).append('\n')
                    }
                    sb.append('\n')
                }
                return if (sb.isBlank()) emptyList() else listOf(Entry("Wiktionary", word, sb.toString().trim()))
            } finally { c.disconnect() }
        }
        /**
         * Why a word has no definition to show, as the person can act on it: [hasLocal] is whether a dictionary is on
         * the device, [unreachable] whether the online dictionary could not be asked (no connection).
         */
        fun notFound(hasLocal: Boolean, unreachable: Boolean): String = when {
            hasLocal && unreachable -> "Not in the dictionaries on this device. With Wi-Fi, Wiktionary is asked too."
            unreachable -> "No dictionary on this device, and Wiktionary could not be reached. Download a dictionary to look words up offline."
            else -> "Not found."
        }

        // sendsTo's patterns, compiled once: it runs on every entry shown, and its line filter ran once per line of the entry
        private val ARTICLE_BREAK = Regex("\\n\\s*\\n")
        private val SOURCE_NOTE = Regex("^\\[[^\\]]*\\]$")
        private val SEE_ONLY = Regex("^See (?:also )?\\{([^}]+)\\}[^{}]*$")
        private val ACCENT_MARK = Regex("\\[\\W?([A-Za-z])\\]")

        private fun strip(html: String): String = android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_COMPACT).toString().replace(Regex("\\s+"), " ").trim()

        /** Dictionaries the app offers for download: free to redistribute, in StarDict form, from the StarDict project's mirror. */
        class Offer(val key: String, val name: String, val about: String, val url: String, val bytes: Long)
        val OFFERS = listOf(
            Offer("gcide", "GNU Collaborative Dictionary", "Webster's 1913 revised and extended by GNU. The broadest free English dictionary.", "http://download.huzheng.org/dict.org/stardict-dictd_www.dict.org_gcide-2.4.2.tar.bz2", 35473859),
            Offer("web1913", "Webster's 1913", "The classic unabridged Webster, public domain.", "http://download.huzheng.org/dict.org/stardict-dictd-web1913-2.4.2.tar.bz2", 28773233),
            Offer("wordnet", "WordNet 3.0", "Princeton's lexical database: concise senses and synonyms.", "http://download.huzheng.org/dict.org/stardict-dictd_www.dict.org_wn-2.4.2.tar.bz2", 10682037),
            Offer("moby", "Moby Thesaurus", "Synonyms, public domain.", "http://download.huzheng.org/dict.org/stardict-dictd-moby-thesaurus-2.4.2.tar.bz2", 11080082),
            Offer("foldoc", "FOLDOC", "Free On-line Dictionary of Computing.", "http://download.huzheng.org/dict.org/stardict-dictd_www.dict.org_foldoc-2.4.2.tar.bz2", 2333922),
            Offer("jargon", "The Jargon File", "Hacker slang, 4.4.7.", "http://download.huzheng.org/dict.org/stardict-dictd-jargon-2.4.2.tar.bz2", 668512),
            Offer("easton", "Easton's Bible Dictionary", "1897, public domain.", "http://download.huzheng.org/dict.org/stardict-dictd-easton-2.4.2.tar.bz2", 1041934),
            Offer("devils", "The Devil's Dictionary", "Ambrose Bierce, 1911.", "http://download.huzheng.org/dict.org/stardict-dictd_www.dict.org_devils-2.4.2.tar.bz2", 177420),
        )
        fun installDir(ctx: Context, key: String) = java.io.File(java.io.File(ctx.filesDir, "dict"), key)
        fun installed(ctx: Context, key: String) = installDir(ctx, key).listFiles()?.any { it.name.endsWith(".ifo") } == true
        /** Where a download is unpacked until it is whole: outside files/dict, so no lookup ever reads half a dictionary. */
        private fun partDir(ctx: Context, key: String) = java.io.File(java.io.File(ctx.filesDir, "dict.part"), key)

        /**
         * A download under way: bytes so far and the whole (0 while unknown). Kept here, not by the screen that started
         * it: a Dictionaries screen closed and opened again during a download offered Get again, and a second download
         * wrote into the same file as the first.
         */
        class Progress(@Volatile var done: Long, @Volatile var total: Long)
        private val running = HashMap<String, Progress>()
        /** Why the last download of each dictionary stopped, until a Dictionaries screen has said so. */
        private val failures = HashMap<String, String>()

        /** The download of [key] under way, or null. */
        fun progress(key: String): Progress? = synchronized(running) { running[key] }
        fun anyInstalling(): Boolean = synchronized(running) { running.isNotEmpty() }
        /** Why the last download of [key] stopped, once: the screen that shows it takes it. */
        fun takeFailure(key: String): String? = synchronized(running) { failures.remove(key) }

        /**
         * Downloads and unpacks [o] on a thread of its own, unless it is already coming; false then. The download belongs
         * to the app, not to a screen: leaving the Dictionaries screen does not stop it, and opening it again shows it.
         */
        fun startInstall(ctx: Context, o: Offer): Boolean {
            val app = ctx.applicationContext
            val p = synchronized(running) {
                if (running.containsKey(o.key)) return false
                failures.remove(o.key)
                Progress(0L, o.bytes).also { running[o.key] = it }
            }
            Thread {
                val err = try { install(app, o) { done, total -> p.done = done; if (total > 0) p.total = total }; null }
                          catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                synchronized(running) { running.remove(o.key); if (err != null) failures[o.key] = err }
            }.start()
            return true
        }

        /**
         * Downloads a StarDict tarball and unpacks its .ifo, .idx and .dict(.dz) files into files/dict/<key>. It is unpacked
         * aside first and put in place only when all three are there, so a download that stops (the network, a full
         * disk) leaves nothing that counts as installed; the tarball goes in every case.
         */
        fun install(ctx: Context, o: Offer, progress: (Long, Long) -> Unit) {
            val dir = installDir(ctx, o.key)
            val part = partDir(ctx, o.key)
            val tmp = java.io.File(ctx.cacheDir, "${o.key}.tar.bz2")
            try {
                part.deleteRecursively(); part.mkdirs()
                val c = (java.net.URL(o.url).openConnection() as java.net.HttpURLConnection).apply { connectTimeout = 15000; readTimeout = 60000; setRequestProperty("User-Agent", "BookedReader/0.2") }
                try {
                    if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
                    val total = c.contentLengthLong
                    c.inputStream.use { i -> java.io.FileOutputStream(tmp).use { out -> val buf = ByteArray(64 * 1024); var n: Int; var done = 0L; while (i.read(buf).also { n = it } > 0) { out.write(buf, 0, n); done += n; progress(done, total) } } }
                } finally { c.disconnect() }
                unpack(tmp, part)
                if (!whole(part)) throw java.io.IOException("the archive held no dictionary files")
                synchronized(Dictionary::class.java) {
                    dir.deleteRecursively(); dir.parentFile?.mkdirs()
                    if (!part.renameTo(dir)) throw java.io.IOException("could not be put in place")
                    cache.clear()
                }
            } finally { tmp.delete(); part.deleteRecursively() }
        }

        /** The dictionary files in a StarDict tarball ([tar], bzip2), into [dir]. */
        internal fun unpack(tar: java.io.File, dir: java.io.File) {
            java.io.FileInputStream(tar).buffered().use { fin ->
                org.apache.commons.compress.archivers.tar.TarArchiveInputStream(org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(fin)).use { t ->
                    var e = t.nextEntry
                    while (e != null) {
                        val name = e.name.substringAfterLast('/')
                        if (!e.isDirectory && (name.endsWith(".ifo") || name.endsWith(".idx") || name.endsWith(".dict") || name.endsWith(".dict.dz") || name.endsWith(".syn"))) {
                            java.io.FileOutputStream(java.io.File(dir, name)).use { out -> t.copyTo(out) }
                        }
                        e = t.nextEntry
                    }
                }
            }
        }

        /** [dir] holds a dictionary that can be looked up in: an .ifo with its .idx and its .dict or .dict.dz. */
        internal fun whole(dir: java.io.File): Boolean {
            val names = dir.list()?.toSet() ?: return false
            return names.filter { it.endsWith(".ifo") }.any { ifo ->
                val base = ifo.removeSuffix(".ifo")
                "$base.idx" in names && ("$base.dict" in names || "$base.dict.dz" in names)
            }
        }

        fun remove(ctx: Context, key: String) { synchronized(Dictionary::class.java) { installDir(ctx, key).deleteRecursively(); cache.clear() } }

        /**
         * What a download cut short by the process ending left behind: the files it had unpacked (files/dict.part, which the
         * system does not clear) and its tarball (cache). Cleared when no download is under way; one that is keeps its own.
         * Under the lock a download is registered with, so none can start between the look and the clearing (audit of 2026-10-09).
         */
        fun clearLeftovers(ctx: Context) {
            synchronized(running) {
                if (running.isNotEmpty()) return
                java.io.File(ctx.filesDir, "dict.part").deleteRecursively()
                for (o in OFFERS) java.io.File(ctx.cacheDir, "${o.key}.tar.bz2").delete()
            }
        }
    }

    fun available(dirUri: String): Boolean = dirUri.isNotBlank() && load(dirUri).isNotEmpty()

    private fun load(dirUri: String): List<Dict> = synchronized(Dictionary::class.java) {
        cache[dirUri]?.let { return it }
        val out = ArrayList<Dict>()
        try {
            // a folder the user picked (a tree URI) or one the app downloaded into (a plain path)
            val dir = if (dirUri.startsWith("/")) DocumentFile.fromFile(java.io.File(dirUri)) else DocumentFile.fromTreeUri(context, Uri.parse(dirUri))
            val files = dir?.listFiles()?.filter { it.isFile } ?: emptyList()
            for (ifo in files.filter { it.name?.endsWith(".ifo") == true }) {
                val base = ifo.name!!.removeSuffix(".ifo")
                val idx = files.firstOrNull { it.name == "$base.idx" } ?: continue
                val dict = files.firstOrNull { it.name == "$base.dict" } ?: files.firstOrNull { it.name == "$base.dict.dz" } ?: continue
                val info = read(ifo).toString(Charsets.UTF_8)
                val name = Regex("bookname=(.*)").find(info)?.groupValues?.get(1)?.trim() ?: base
                if (Regex("idxoffsetbits=64").containsMatchIn(info)) continue   // 64-bit indexes are rare; not handled
                // one index too big for the heap is left out, not the app with it
                val bytes = try { read(idx) } catch (_: OutOfMemoryError) { continue }
                out.add(Dict(name, bytes, wordStarts(bytes), dict, dict.name!!.endsWith(".dz")))
            }
        } catch (_: Exception) {}
        cache[dirUri] = out
        return out
    }

    /** Exact word first, then a case-insensitive match, then the nearest prefix. */
    /** Every dictionary the app has: the downloaded ones under files/dict, then the user's own folder. */
    fun sources(userDir: String): List<String> {
        val out = ArrayList<String>()
        java.io.File(context.filesDir, "dict").listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { out.add(it.absolutePath) }
        if (userDir.isNotBlank()) out.add(userDir)
        return out
    }
    fun lookupAll(userDir: String, word: String): List<Entry> = sources(userDir).flatMap { try { lookup(it, word) } catch (_: Exception) { emptyList() } }

    /**
     * The StarDict GCIDE index is case-sensitive and not every key is an article of its own: "Elephant"
     * is the elephant article, while "elephant" points at the pachyderm article that merely mentions
     * it (and "priest" at Presbyter, "religion" at Ghost dance). So every spelling is tried, and the
     * ones whose article is actually headed by this word are what get shown, the capitalised main
     * article first; a pointer entry is shown only when no article of the word's own exists.
     */
    fun lookup(dirUri: String, word: String): List<Entry> {
        val w = word.trim().trim('.', ',', ';', ':', '!', '?', '"', '\'', '(', ')', '[', ']')
        if (w.isEmpty()) return emptyList()
        val out = ArrayList<Entry>()
        // the word as printed, then the plain forms it may be an inflection of ("weighs": weigh), nearest first: the
        // first one a dictionary has is that dictionary's answer, so every word of a page is found without a connection
        val forms = Inflect.candidates(w)
        for (d in load(dirUri)) {
            for (f in forms) {
                val spellings = listOf(f.replaceFirstChar { it.uppercase() }, f, f.lowercase(), f.uppercase()).distinct()
                val hits = ArrayList<Pair<String, String>>()
                for (c in spellings) { val i = find(d, c) ?: continue; val def = definition(d, i) ?: continue; hits.add(word(d, i) to def) }
                if (hits.isEmpty()) continue
                val own = hits.filter { headword(it.second).equals(f, ignoreCase = true) }
                for ((k, def) in if (own.isNotEmpty()) own else hits.take(1)) {
                    // an entry that only sends the reader on ("Colour: see Color") is followed, once: with no
                    // connection and no way to tap the word it names, the pointer alone is no answer
                    val on = sendsTo(def)?.let { t -> listOf(t, t.replaceFirstChar { it.uppercase() }, t.lowercase()).distinct().firstNotNullOfOrNull { c -> find(d, c)?.let { i -> definition(d, i)?.let { word(d, i) to it } } } }
                    if (on != null && sendsTo(on.second) == null) out.add(Entry(d.name, on.first, on.second)) else out.add(Entry(d.name, k, def))
                }
                break
            }
        }
        return out
    }

    /**
     * An entry that only sends the reader on ("Colour, n. See {Color}. [Brit.]"; "Reinforce, v. t. See {Reënforce}"):
     * the word it sends to, as the index spells it; null when the entry says anything of its own. The dictionary's
     * accent marks (Re["e]nforce) are not in its index, the plain letter is.
     */
    internal fun sendsTo(def: String): String? {
        var target: String? = null
        val articles = def.split(ARTICLE_BREAK).filter { it.isNotBlank() }
        for (a in articles) {
            // the head line, then what it says, less the source notes on lines of their own ("[1913 Webster]")
            val body = a.trim().lines().drop(1).map { it.trim() }.filterNot { it.matches(SOURCE_NOTE) }.joinToString(" ").trim()
            val t = SEE_ONLY.matchEntire(body)?.groupValues?.get(1) ?: return null
            if (target != null && target != t) return null
            target = t
        }
        return target?.replace(ACCENT_MARK, "$1")?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Some dictionary is on the device (downloaded, or in the person's own folder) and can be looked up in. */
    fun any(userDir: String): Boolean = sources(userDir).any { try { load(it).isNotEmpty() } catch (_: Exception) { false } }

    /** The word an article is about: the start of its first line, before the syllabified form or the comma. */
    private fun headword(def: String): String =
        def.lineSequence().firstOrNull()?.substringBefore('\\')?.substringBefore(',')?.substringBefore(" (")?.trim() ?: ""


    private fun find(d: Dict, w: String): Int? {
        val key = w.toByteArray(Charsets.UTF_8)
        var lo = 0; var hi = d.starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = compareStar(d.idx, d.starts[mid], key)
            if (c == 0) return mid
            if (c < 0) lo = mid + 1 else hi = mid - 1
        }
        return null
    }

    /** The word at [i] in [d]'s index, as text. */
    private fun word(d: Dict, i: Int): String { val s = d.starts[i]; return String(d.idx, s, wordEnd(d.idx, s) - s, Charsets.UTF_8) }

    private fun definition(d: Dict, i: Int): String? {
        val e = wordEnd(d.idx, d.starts[i])
        val off = be32(d.idx, e + 1).toLong() and 0xFFFFFFFFL; val n = be32(d.idx, e + 5)
        if (n <= 0) return null
        val bytes = try { bytesAt(d, off, n) } catch (_: Exception) { return null } ?: return null
        val text = String(bytes, Charsets.UTF_8)
        // strip the light markup the common dictionaries use, keep line breaks
        return text.replace(Regex("<br ?/?>", RegexOption.IGNORE_CASE), "\n").replace(Regex("<[^>]+>"), "")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").trim()
    }

    /** [n] bytes of [d]'s definitions at [off], read in place; null when the file is shorter. */
    private fun bytesAt(d: Dict, off: Long, n: Int): ByteArray? {
        if (!d.plainGzip) try {
            positional(d.dictFile).use { src ->
                if (!d.compressed) return src.readFully(off, n)
                val z = d.zip ?: DictZip.open(src)?.also { d.zip = it }
                if (z != null) return z.read(src, off, n)
                d.plainGzip = true
            }
        } catch (_: java.io.IOException) {
            // a document the storage framework hands over as a pipe cannot be read at a position: read it as a stream
        }
        return streamedAt(d, off, n)
    }

    /**
     * The definition read as a stream from the start of the file: a .dz without the random-access header (plain gzip,
     * which a dictzip also is), or a file that cannot be read at a position. Inflated up to the definition and keeping
     * nothing but the definition: slow for a big file, never heavy.
     */
    private fun streamedAt(d: Dict, off: Long, n: Int): ByteArray? =
        context.contentResolver.openInputStream(d.dictFile.uri)?.use { raw ->
            val s = if (d.compressed) GZIPInputStream(raw.buffered(64 * 1024), 64 * 1024) else raw.buffered(64 * 1024)
            s.use { g ->
                var left = off
                while (left > 0) { val k = g.skip(left); if (k <= 0) return null; left -= k }
                val out = ByteArray(n); var got = 0
                while (got < n) { val r = g.read(out, got, n - got); if (r < 0) return null; got += r }
                out
            }
        }

    /** [f] opened for reads at a position: a plain file directly, a document from the user's folder by its descriptor. */
    private fun positional(f: DocumentFile): Positional {
        val uri = f.uri
        if (uri.scheme == "file") return FilePositional(java.io.File(uri.path!!))
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw java.io.IOException("could not be opened")
        return ChannelPositional(java.io.FileInputStream(pfd.fileDescriptor).channel, pfd)
    }

    private fun read(f: DocumentFile): ByteArray = context.contentResolver.openInputStream(f.uri)!!.use { readAll(it) }
    private fun readAll(i: InputStream): ByteArray { val o = ByteArrayOutputStream(); i.copyTo(o, 64 * 1024); return o.toByteArray() }
    private fun be32(b: ByteArray, p: Int) = ((b[p].toInt() and 255) shl 24) or ((b[p + 1].toInt() and 255) shl 16) or ((b[p + 2].toInt() and 255) shl 8) or (b[p + 3].toInt() and 255)
}

/** Where each word starts in a StarDict index: a word, a zero byte, then 8 bytes of offset and size. */
internal fun wordStarts(idx: ByteArray): IntArray {
    var starts = IntArray(1024); var n = 0
    var i = 0
    while (i < idx.size) {
        var j = i; while (j < idx.size && idx[j] != 0.toByte()) j++
        if (j + 8 >= idx.size) break
        if (n == starts.size) starts = starts.copyOf(n * 2)
        starts[n++] = i
        i = j + 9
    }
    return starts.copyOf(n)
}

/** Where the word starting at [start] ends: its zero byte. */
internal fun wordEnd(idx: ByteArray, start: Int): Int { var j = start; while (idx[j] != 0.toByte()) j++; return j }

/**
 * StarDict's order (stardict_strcmp): g_ascii_strcasecmp, bytes compared with only ASCII letters folded, then strcmp,
 * bytes as they are; both unsigned. The word at [start] in [idx] against [key] (UTF-8). Comparing the bytes, as the
 * index was sorted, rather than Kotlin strings lower-cased in full Unicode, which could put an accented headword on the
 * wrong side of the search.
 */
internal fun compareStar(idx: ByteArray, start: Int, key: ByteArray): Int {
    fun fold(c: Int) = if (c in 'A'.code..'Z'.code) c + 32 else c
    var i = start; var j = 0
    while (true) {
        val a = idx[i].toInt() and 0xFF; val b = if (j < key.size) key[j].toInt() and 0xFF else 0
        val d = fold(a) - fold(b)
        if (d != 0) return d
        if (a == 0) break
        i++; j++
    }
    i = start; j = 0
    while (true) {
        val a = idx[i].toInt() and 0xFF; val b = if (j < key.size) key[j].toInt() and 0xFF else 0
        if (a != b) return a - b
        if (a == 0) return 0
        i++; j++
    }
}
