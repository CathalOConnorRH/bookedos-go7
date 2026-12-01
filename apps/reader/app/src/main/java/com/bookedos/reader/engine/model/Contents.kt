// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.model

import com.bookedos.reader.engine.epub.ZipPaths

/**
 * The contents list, completed from the text where the book's own stops short.
 *
 * A converter can leave a book half a table. The owner's Life of Pi lists "Chapter 1" to "Chapter 50" (and not 47) while
 * the text runs on to "Chapter 100", and everything that reads the contents was wrong past chapter 50: the status line
 * said "Chapter 50" on a page of chapter 92, "time left in chapter" counted to the end of the book, and the Contents
 * sheet had no entry to open (2026-10-01).
 *
 * Only what the table itself shows to be missing is added. Where it lists numbered entries ("Chapter 50", "Part 2",
 * "CHAPTER IV: The Storm"), the text is searched for the same word with the numbers it leaves out. A table of names
 * stays as it is, a book without a table stays without one, and the file's own entries are never moved or renamed.
 *
 * A start in the text is:
 *  - a paragraph that is the name and nothing else ("Chapter 92", "CHAPTER 92.", "Chapter XCII"): not a link, and not
 *    one of three or more such paragraphs in a row, which is a contents page printed in the text;
 *  - the name stuck to other text, as a converter leaves a heading that got no line of its own: closing a paragraph
 *    after a full stop ("... the night eating. Chapter 47"), opening one ("CHAPTER 51 BUT THAT FIRST TIME ...") or
 *    inside one after a full stop ("CHAPTER 97 THE STORY. CHAPTER 98 MR. ..."). Prose names chapters too ("as Chapter
 *    12 showed"), so a name stuck to text counts only where exactly that number is missing between the starts known
 *    before and after it, and only written in figures.
 * The numbers must rise through the book between the entries the table has, so a stray name is not taken for a start
 * (the notes at the back headed "Chapter 3", a running head repeated down a chapter). And the text has to mark the
 * chapters the table does list in this way, or what was found is something else.
 *
 * Numbers in figures and Roman numerals; names written out ("Chapter Fifty-One") are not read. Plain Kotlin on the
 * model, so it serves every reflowable format and runs in the JVM tests.
 *
 * A name found stuck to text is given a paragraph of its own ([cut]), so the chapter can open a page as every other
 * chapter does (2026-10-16): the paragraph is cut at the space before the name, and nothing else of the text changes.
 */
object Contents {

    /** [doc] with the entries its contents leave out; [doc] itself when none are, or when anything goes wrong: the book must open. */
    fun completed(doc: Doc): Doc = try { complete(doc) } catch (_: Exception) { doc }

    /**
     * Whether contents entry [e] starts a chapter that opens a page of its own (the layout's chapter breaks): an entry at
     * the top of the contents, or one deeper down that is named as a chapter, a part or a book ("Chapter 4", "PART TWO",
     * "Book III") or is a bare number ("12", "XII."), as the chapters under a novel's parts are. The sections of a
     * non-fiction chapter, deeper in its contents under names of their own, stay on the page of their chapter.
     */
    fun opensPage(e: TocEntry): Boolean {
        if (e.depth <= 0) return true
        val t = e.title.trim()
        return CHAPTER_NAME.containsMatchIn(t) || BARE_NUMBER.matches(t)
    }

    private class Place(val chapter: Int, val block: Int, val char: Int) : Comparable<Place> {
        override fun compareTo(other: Place): Int =
            if (chapter != other.chapter) chapter.compareTo(other.chapter) else if (block != other.block) block.compareTo(other.block) else char.compareTo(other.char)
    }

    /** A numbered name: the [word] as written ("Chapter"), the [number], and the number as [written] ("92", "XCII"). */
    private class Name(val word: String, val number: Int, val written: String) { val key = word.lowercase() }

    /** A name in the text that may be a start. [stuck]: to other text, not a paragraph of its own. */
    private class Found(val name: Name, val place: Place, val stuck: Boolean)

    /** A start of one series: the table's own ([found] null) or one taken from the text. */
    private class Start(val place: Place, val number: Int, val found: Found?)

    private fun complete(doc: Doc): Doc {
        val names = doc.toc.map { name(it.title) }
        val words = names.mapNotNullTo(LinkedHashSet()) { it?.key }
        if (words.isEmpty()) return doc
        val found = scan(doc, words)
        if (found.isEmpty()) return doc
        val ids = ids(doc)
        val places = doc.toc.map { e -> e.target?.let { place(it, ids) } }
        val added = ArrayList<Found>()
        for (word in words) {
            val listed = doc.toc.indices.filter { names[it]?.key == word && places[it] != null }.map { Start(places[it]!!, names[it]!!.number, null) }.sortedBy { it.place }
            added += missing(listed, found[word] ?: continue)
        }
        if (added.isEmpty()) return doc

        // Each goes in beside its own kind: after the entry of its series that stands last before it in the text (and
        // after what is nested under that one, and any entry that stands between the two), or, with none before it,
        // ahead of the first that stands after it. It is written and nested as that neighbour is. Entries of other
        // kinds are not used to find the place: a table can end with "Copyright" for a page at the front of the book.
        val toc = ArrayList(doc.toc); val at = ArrayList(places); val of = ArrayList(names)
        val marks = ArrayList(doc.marks)
        for (f in added.sortedBy { it.place }) {
            var before = -1; var behind = -1
            for (i in toc.indices) {
                val p = at[i] ?: continue
                if (of[i]?.key != f.name.key) continue
                if (p <= f.place) { if (before < 0 || p >= at[before]!!) before = i } else if (behind < 0 || p < at[behind]!!) behind = i
            }
            val like = if (before >= 0) before else behind
            var j: Int
            if (before >= 0) {
                j = before + 1
                while (j < toc.size && toc[j].depth > toc[before].depth) j++
                while (j < toc.size && at[j].let { it != null && it >= at[before]!! && it <= f.place }) j++
            } else {
                j = behind
                while (j > 0 && at[j - 1].let { it != null && it >= f.place && it <= at[behind]!! }) j--
            }
            val word = of[like]!!.word; val depth = toc[like].depth
            val id = MARK + f.place.block + "." + f.place.char
            marks.add(Mark(id, f.place.chapter, f.place.block, f.place.char))
            toc.add(j, TocEntry("$word ${f.name.written}", Target.Internal(f.place.chapter, id), depth))
            at.add(j, f.place); of.add(j, Name(word, f.name.number, f.name.written))
        }
        val (chapters, placed) = cut(doc.chapters, marks)
        return Doc(chapters, doc.meta, toc, doc.resources, placed)
    }

    /**
     * The paragraphs that hold a found name after other text are cut there (2026-10-16: chapters 47, 63, 75 and
     * 98 of his Life of Pi still began mid-page once every other chapter opened a page, their names stuck to the end of
     * the paragraph before, or to chapter 97's two words). The cut is made at the space before the name: that space
     * becomes the paragraph's break, one character for one in the running text the layout counts, so every place in it
     * (a page's token, a highlight's, the reading place) stays where it was. Where no space stands before the name, or
     * only blank text, the paragraph stays as it is. The marks move with their text: to the start of the new paragraph,
     * and the blocks after a cut count on.
     */
    private fun cut(chapters: List<Chapter>, marks: List<Mark>): Pair<List<Chapter>, List<Mark>> {
        val cuts = HashMap<Int, java.util.TreeMap<Int, java.util.TreeSet<Int>>>()   // chapter -> block -> where names start
        for (m in marks) {
            if (m.char <= 0) continue
            val text = (chapters.getOrNull(m.chapter)?.blocks?.getOrNull(m.block) as? Block.Paragraph)?.text ?: continue
            if (m.char > text.length || !text[m.char - 1].isWhitespace() || text.substring(0, m.char - 1).isBlank()) continue
            cuts.getOrPut(m.chapter) { java.util.TreeMap() }.getOrPut(m.block) { java.util.TreeSet() }.add(m.char)
        }
        if (cuts.isEmpty()) return chapters to marks
        val out = chapters.mapIndexed { ci, ch ->
            val here = cuts[ci] ?: return@mapIndexed ch
            val blocks = ArrayList<Block>(ch.blocks.size + here.values.sumOf { it.size })
            for ((bi, b) in ch.blocks.withIndex()) { val at = here[bi]; if (at == null) blocks.add(b) else blocks.addAll(pieces(b as Block.Paragraph, at.toList())) }
            Chapter(ch.href, blocks)
        }
        val moved = marks.map { m ->
            val here = cuts[m.chapter] ?: return@map m
            val before = here.headMap(m.block, false).values.sumOf { it.size }   // the paragraphs added above this block
            val own = here[m.block]?.headSet(m.char, true)                       // the cuts in its own paragraph at or before it
            Mark(m.id, m.chapter, m.block + before + (own?.size ?: 0), m.char - (own?.lastOrNull() ?: 0))
        }
        return out to moved
    }

    /**
     * [p] cut where each of [at] starts (ascending), the space before each dropped: the pieces keep the runs' looks, links
     * and ids (an id with the first character of its run, an anchor of no text at the place it stands). The first piece
     * keeps the paragraph's own id, its top margin and its list marker, the last its bottom margin.
     */
    private fun pieces(p: Block.Paragraph, at: List<Int>): List<Block.Paragraph> {
        val bounds = ArrayList<IntArray>()   // [from, to) of each piece in the paragraph's text
        var from = 0
        for (c in at) { bounds.add(intArrayOf(from, c - 1)); from = c }
        bounds.add(intArrayOf(from, p.text.length))
        val given = HashSet<Run>()   // runs whose id a piece has taken
        return bounds.mapIndexed { k, (a, b) ->
            val runs = ArrayList<Run>()
            var pos = 0
            for (r in p.runs) {
                val s = pos; val e = pos + r.text.length; pos = e
                if (r.text.isEmpty()) { if (s in a..b && given.add(r)) runs.add(r); continue }
                val from2 = maxOf(s, a); val to2 = minOf(e, b)
                if (from2 >= to2) continue
                val id = if (r.id != null && given.add(r)) r.id else null
                runs.add(Run(r.text.substring(from2 - s, to2 - s), r.style, r.link, id))
            }
            val first = k == 0; val last = k == bounds.size - 1
            val style = p.style.copy(marginTop = if (first) p.style.marginTop else 0f, marginBottom = if (last) p.style.marginBottom else 0f,
                bullet = if (first) p.style.bullet else null)
            Block.Paragraph(runs, style, if (first) p.id else null)
        }
    }

    /** The starts of one series that the table leaves out: [listed] are the table's own, [text] every name found, both in reading order. */
    private fun missing(listed: List<Start>, text: List<Found>): List<Found> {
        if (listed.isEmpty()) return emptyList()
        /** the last listed start at or before [p], or -1 */
        fun before(p: Place): Int { var lo = 0; var hi = listed.size; while (lo < hi) { val mid = (lo + hi) ushr 1; if (listed[mid].place <= p) lo = mid + 1 else hi = mid }; return lo - 1 }

        // the text marks the chapters the table lists: half of them at least have their name between the entries either side
        val marked = HashSet<Int>()
        for (f in text) { val k = before(f.place); for (i in k..k + 1) if (listed.getOrNull(i)?.number == f.name.number) marked.add(i) }
        if (marked.size * 2 < listed.size) return emptyList()

        // names on a line of their own, between each two listed starts: those the numbers either side leave room for, and
        // of those the longest run that rises. Where the numbering starts again (a part's own chapter 1) the gap can hold
        // the end of the one count and the start of the next.
        val taken = ArrayList<Found>()
        val alone = text.filter { !it.stuck }
        var i = 0
        while (i < alone.size) {
            val k = before(alone[i].place)
            var j = i; while (j < alone.size && before(alone[j].place) == k) j++
            val gap = alone.subList(i, j)
            val lo = listed.getOrNull(k)?.number; val hi = listed.getOrNull(k + 1)?.number
            taken += rising(gap.filter { lo != null && it.name.number > lo && (hi == null || hi <= lo || it.name.number < hi) })
            taken += rising(gap.filter { hi != null && it.name.number < hi && (lo == null || hi <= lo) })
            i = j
        }

        // names stuck to text, in reading order: only the number that is missing where it stands
        val starts = (listed + taken.map { Start(it.place, it.name.number, it) }).sortedBy { it.place }.toMutableList()
        for (f in text) {
            if (!f.stuck) continue
            var k = -1
            for (s in starts.indices) if (starts[s].place <= f.place) k = s else break
            val prev = starts.getOrNull(k)?.number; val next = starts.getOrNull(k + 1)?.number
            val n = f.name.number
            val fits = when {
                prev == null -> next != null && n == next - 1
                next == null || next <= prev -> n == prev + 1 || (next != null && n == next - 1)
                else -> n > prev && n < next
            }
            if (fits) { starts.add(k + 1, Start(f.place, n, f)); taken.add(f) }
        }
        return taken
    }

    /**
     * The longest run of [c] whose numbers rise, the earliest such: a stray name out of order drops out, and a name
     * repeated (a running head) counts once, where it first stands.
     */
    private fun rising(c: List<Found>): List<Found> {
        val n = c.size
        if (n < 2) return c
        val best = IntArray(n)   // the longest rising run that starts at i
        for (i in n - 1 downTo 0) {
            var b = 0
            for (j in i + 1 until n) if (c[j].name.number > c[i].name.number && best[j] > b) b = best[j]
            best[i] = b + 1
        }
        val out = ArrayList<Found>()
        var want = best.max(); var last = Int.MIN_VALUE
        for (i in 0 until n) if (best[i] == want && c[i].name.number > last) { out.add(c[i]); last = c[i].name.number; want-- }
        return out
    }

    // ------------------------------------------------------------------ the text

    /** Every name of [words] in the text that could be a start, in reading order, by word. */
    private fun scan(doc: Doc, words: Set<String>): Map<String, List<Found>> {
        val re = Regex("(?<![\\p{L}\\p{N}])((?iu:" + words.joinToString("|") { Regex.escape(it) } + "))[\\s\\u00A0]+" + NUMBER + "(?![\\p{L}\\p{N}])")
        val list = words.toTypedArray(); val firsts = words.map { it[0] }.distinct().joinToString("")
        val out = HashMap<String, ArrayList<Found>>()
        fun keep(f: Found) { out.getOrPut(f.name.key) { ArrayList() }.add(f) }
        for ((ci, ch) in doc.chapters.withIndex()) {
            // paragraphs in a row that are a name and nothing else (null: one that cannot be a start, a link say), and the
            // number of the last of them
            var row = ArrayList<Found?>(); var rowNumber: Int? = null
            fun endRow() { if (row.size < LIST) for (f in row) if (f != null) keep(f); row = ArrayList(); rowNumber = null }
            for ((bi, b) in ch.blocks.withIndex()) {
                if (b !is Block.Paragraph) { endRow(); continue }
                if (b.style.hidden) continue
                val text = b.text
                if (text.none { it.isLetter() }) continue   // empty, or the page number between two lines of a printed contents page
                val ms = if (names(text, list, firsts)) re.findAll(text).toList() else emptyList()
                val whole = ms.singleOrNull()?.takeIf { m -> text.substring(0, m.range.first).isBlank() && text.substring(m.range.last + 1).trim().let { it.isEmpty() || it == "." || it == ":" } }
                if (whole != null) {
                    // a printed contents page counts up; the name that does not is the first heading after it
                    val n = value(whole.groupValues[2]); val last = rowNumber
                    if (n != null && last != null && n <= last) endRow()
                    row.add(found(b, text, whole, ci, bi, stuck = false)); rowNumber = n
                    continue
                }
                endRow()
                if (ms.size >= LIST) continue   // a contents page on one line
                for (m in ms) {
                    if (!m.groupValues[2][0].isDigit()) continue   // "Chapter I" opens many a sentence
                    val before = text.substring(0, m.range.first); val after = text.substring(m.range.last + 1)
                    val opens = before.isBlank()
                    if (!opens && before.trimEnd().last() !in SENTENCE_END) continue
                    if (if (after.isBlank()) opens else !startsText(after)) continue
                    found(b, text, m, ci, bi, stuck = true)?.let { keep(it) }
                }
            }
            endRow()
        }
        return out
    }

    /**
     * Whether a word of [text] starts with one of [words] ([firsts]: their first letters), a quick look before the
     * pattern is tried: one pass over the text however many words the table numbers (a Bible's lists sixty-six).
     */
    private fun names(text: String, words: Array<String>, firsts: String): Boolean {
        var inWord = false
        for (i in text.indices) {
            val c = text[i]
            val wordChar = c.isLetterOrDigit()
            if (wordChar && !inWord && firsts.indexOf(c.lowercaseChar()) >= 0) for (w in words) if (text.regionMatches(i, w, 0, w.length, ignoreCase = true)) return true
            inWord = wordChar
        }
        return false
    }

    private fun found(p: Block.Paragraph, text: String, m: MatchResult, chapter: Int, block: Int, stuck: Boolean): Found? {
        val at = m.range.first
        if (text[at].isLowerCase()) return null   // "chapter 12" is a mention; a heading has its capital
        val n = value(m.groupValues[2]) ?: return null
        var from = 0
        for (r in p.runs) {
            if (at < from + r.text.length) { if (r.link != null) return null; break }   // a line of a linked contents page
            from += r.text.length
        }
        return Found(Name(m.groupValues[1], n, m.groupValues[2]), Place(chapter, block, at), stuck)
    }

    /** What follows a name stuck to text reads as the start of text: a capital or an opening mark, after any stop, colon or dash. */
    private fun startsText(after: String): Boolean {
        val c = after.firstOrNull { !(it.isWhitespace() || it == '\u00A0' || it in ".:-\u2013\u2014") } ?: return false
        return if (c.isLetter()) !c.isLowerCase() else c in OPENING
    }

    // ------------------------------------------------------------------ the table

    /** A title that opens with a word and a number: "Chapter 12", "CHAPTER IV. The Storm", "Part 2: Away". */
    private fun name(title: String): Name? {
        val m = TITLE.find(title) ?: return null
        return Name(m.groupValues[1], value(m.groupValues[2]) ?: return null, m.groupValues[2])
    }

    private fun value(s: String): Int? {
        if (s[0].isDigit()) return s.toIntOrNull()
        if (!ROMAN.matches(s)) return null
        var v = 0
        for (i in s.indices) { val c = roman(s[i]); v += if (i + 1 < s.length && roman(s[i + 1]) > c) -c else c }
        return v
    }

    private fun roman(c: Char) = when (c) { 'I' -> 1; 'V' -> 5; 'X' -> 10; 'L' -> 50; 'C' -> 100; 'D' -> 500; else -> 1000 }

    /** Where every element id sits, as the layout reads them: "chapter#id", the last of a repeated id winning. */
    private fun ids(doc: Doc): Map<String, Place> {
        val out = HashMap<String, Place>()
        for ((ci, ch) in doc.chapters.withIndex()) for ((bi, b) in ch.blocks.withIndex()) {
            b.id?.let { out["$ci#$it"] = Place(ci, bi, 0) }
            if (b is Block.Paragraph) { var at = 0; for (r in b.runs) { r.id?.let { out["$ci#$it"] = Place(ci, bi, at) }; at += r.text.length } }
        }
        for (m in doc.marks) out["${m.chapter}#${m.id}"] = Place(m.chapter, m.block, m.char)
        return out
    }

    /** Where a contents entry points, as the layout finds it: its element, else the start of its file. */
    private fun place(t: Target.Internal, ids: Map<String, Place>): Place {
        val f = t.fragment ?: return Place(t.chapter, 0, 0)
        return ids["${t.chapter}#$f"] ?: ids["${t.chapter}#${ZipPaths.percentDecode(f)}"] ?: Place(t.chapter, 0, 0)
    }

    /** a title naming a chapter, a part or a book by its number, in figures, numerals or words */
    private val CHAPTER_NAME = Regex("^(?iu:chapter|part|book|volume)[\\s\\u00A0]+(?:\\d{1,4}|(?i:[ivxlcdm]{1,12})(?![\\p{L}])|" +
        "(?iu:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|" +
        "thirty|forty|fifty|sixty|seventy|eighty|ninety|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|last|the)(?![\\p{L}]))")
    /** a title that is a chapter's number alone: "12", "12.", "XII" */
    private val BARE_NUMBER = Regex("(?:\\d{1,3}|[IVXLCDM]{1,8})\\.?")

    /** names in a row that make a printed contents page, not headings */
    private const val LIST = 3
    /** what a mark's id starts with: a character no id in a file can hold, so one never names an element */
    private const val MARK = "\u0000"
    private const val NUMBER = "(\\d{1,4}|[IVXLCDM]{1,12})"
    private val TITLE = Regex("^[\\s\\u00A0]*(\\p{L}[\\p{L}\\p{M}]*)[\\s\\u00A0]+$NUMBER(?![\\p{L}\\p{N}])")
    private val ROMAN = Regex("M{0,3}(?:CM|CD|D?C{0,3})(?:XC|XL|L?X{0,3})(?:IX|IV|V?I{0,3})")
    private const val SENTENCE_END = ".!?\u2026\"\u201D\u2019')]\u00BB"
    private const val OPENING = "\"\u201C\u2018'([\u00AB\u00BF\u00A1"
}
