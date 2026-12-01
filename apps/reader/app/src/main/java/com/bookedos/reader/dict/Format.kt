// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.dict

/**
 * Turns a raw dictionary entry into blocks a screen can set like a printed dictionary.
 *
 * The free StarDict sets (GCIDE, Webster 1913, WordNet) are the dictd text layout: a headword line
 * at column 0 with the syllabified form in backslashes, the part of speech, an etymology in square
 * brackets that can run over several lines; then senses as "   1. text" with continuation lines
 * indented deeper, sub-senses as "(a)", quotations indented deeper still with a "--Author"
 * attribution, "Note:" and "Syn:" paragraphs, phrase entries in braces, and "[1913 Webster]" source
 * tags on lines of their own. Special letters are written as escapes like [=a] and [ae].
 *
 * Wiktionary's online answer is simpler: a part of speech on a line of its own, then "  1. sense".
 */
object Format {

    sealed class Block {
        /** A homograph starts: the headword(s) with syllable dots, and the grammar ("noun · Zoology"). */
        class Head(val words: String, val grammar: String) : Block()
        /** A sense. [level] 1 is "1.", 2 is "(a)"; [label] is empty for an unnumbered definition. */
        class Sense(val level: Int, val label: String, val text: String) : Block()
        /** A quotation illustrating the sense above it, with who wrote it. */
        class Quote(val text: String, val source: String, val level: Int) : Block()
        /** "Note", "Synonyms", "Usage": a labelled paragraph under the senses. */
        class Note(val label: String, val text: String) : Block()
        /** A phrase built on the headword ("Tiger beetle"), with its own definition. */
        class Phrase(val name: String, val text: String) : Block()
    }

    fun parse(raw: String, word: String): List<Block> {
        val out = ArrayList<Block>()
        val lines = raw.replace("\r", "").split('\n')
        var i = 0
        // the paragraph being gathered
        var kind = 0                       // 0 none, 1 sense, 2 quote, 3 note, 4 phrase
        var level = 1; var label = ""; var textIndent = 3
        var baseIndent = 3                 // where the last sense's text started: a quotation sits well to the right of it
        val sb = StringBuilder()
        fun flush() {
            if (kind == 0) return
            val t = tidy(sb.toString())
            if (t.isNotEmpty()) when (kind) {
                1 -> out.add(Block.Sense(level, label, expandLabels(t)))
                2 -> { val m = Regex("\\s*--\\s*(.+?)\\s*$").find(t); out.add(Block.Quote(quotes(if (m != null) t.substring(0, m.range.first) else t), m?.groupValues?.get(1) ?: "", level)) }
                3 -> out.add(Block.Note(label, expandLabels(t)))
                4 -> out.add(Block.Phrase(label, expandLabels(t)))
            }
            kind = 0; sb.setLength(0)
        }
        fun start(k: Int, lv: Int, lb: String, ti: Int, first: String) { flush(); kind = k; level = lv; label = lb; textIndent = ti; if (k != 2) baseIndent = ti; sb.append(first) }
        while (i < lines.size) {
            val line = lines[i].trimEnd(); i++
            val s = line.trim()
            if (s.isEmpty()) { flush(); continue }
            val indent = line.length - line.trimStart().length
            if (isSourceTag(s)) continue
            if (kind == 2 && indent < textIndent) flush()
            if (indent == 0) {
                flush()
                if (!s.contains('\\') && !s.contains(',') && s.length < 32 && s.all { it.isLetter() || it == ' ' }) {
                    // Wiktionary: a part of speech on its own line
                    out.add(Block.Head(word, s.lowercase())); continue
                }
                // dictd: gather the header while its etymology bracket is open, or the next line begins one
                val h = StringBuilder(s)
                while (i < lines.size) {
                    val next = lines[i].trim()
                    val open = depth(h.toString()) > 0
                    val starts = next.startsWith("[") || Regex("^\\([A-Z][^)]{0,30}\\)\\.?$").matches(next)
                    if (next.isEmpty() || !(open || starts) || isSourceTag(next)) break
                    h.append(' ').append(next); i++
                }
                out.add(header(h.toString(), word))
                continue
            }
            var m: MatchResult? = Regex("^(\\d+)\\. (.*)").find(s)
            if (m != null && indent <= 6) { start(1, 1, m.groupValues[1] + ".", indent + m.groupValues[1].length + 2, m.groupValues[2]); continue }
            m = Regex("^\\(([a-z])\\) (.*)").find(s)
            if (m != null && kind != 2 && indent <= 10) { start(1, 2, "(" + m.groupValues[1] + ")", indent + 4, m.groupValues[2]); continue }
            m = Regex("^(Note|Syn|Usage|Ant)\\.?: ?(.*)").find(s)
            if (m != null && indent <= 6) { start(3, 1, when (m.groupValues[1]) { "Syn" -> "Synonyms"; "Ant" -> "Antonyms"; else -> m.groupValues[1] }, indent + m.groupValues[1].length + 2, m.groupValues[2]); continue }
            m = Regex("^\\{([^}]+)\\}[,.]?\\s*(.*)").find(s)
            if (m != null && indent <= 3) { start(4, 1, unescape(m.groupValues[1]), indent + 3, m.groupValues[2]); continue }
            if (kind != 2 && indent >= baseIndent + 5) { start(2, level, "", indent, s); continue }
            if (kind == 0) { start(1, 1, "", indent, s); continue }
            sb.append(' ').append(s)
        }
        flush()
        return out
    }

    // ------------------------------------------------------------------ the header line

    private fun header(raw: String, word: String): Block.Head {
        var h = unescape(raw)
        val forms = Regex("\\\\([^\\\\]+)\\\\").findAll(h).map { syllables(it.groupValues[1]) }.filter { it.isNotEmpty() }.toList()
        var rest = if (forms.isNotEmpty()) h.substring(Regex("\\\\([^\\\\]+)\\\\").findAll(h).last().range.last + 1) else h
        val words = if (forms.isNotEmpty()) forms.distinct().joinToString(", ") else h.substringBefore(',').substringBefore(" (").substringBefore(" [").trim().ifEmpty { word }
        if (forms.isEmpty()) rest = h.substring(words.length.coerceAtMost(h.length))
        // etymology and inflected forms in brackets, pronunciations in parentheses
        rest = rest.replace(Regex("\\[[^\\]]*\\]"), " ")
        var field = ""
        rest = Regex("\\(([A-Z][^)]{0,28})\\)").replace(rest) { field = fieldName(it.groupValues[1]); " " }
        rest = rest.replace(Regex("\\([^)]*\\)"), " ")
        rest = rest.replace("{", "").replace("}", "").replace(Regex("\\s+"), " ").trim().trim(',', ';', ' ')
        var grammar = grammar(rest)
        if (field.isNotEmpty()) grammar = if (grammar.isEmpty()) field else "$grammar · $field"
        return Block.Head(words, grammar)
    }

    /** `Ti"ger` -> Ti·ger: the stress and syllable marks become one dot each. */
    private fun syllables(s: String): String =
        s.replace(Regex("[\"`*]"), "·").replace("·-", "-").replace("-·", "-").trim('·').replace(Regex("·+"), "·")

    private val POS = listOf(
        "v. t." to "transitive verb", "v. i." to "intransitive verb", "p. p." to "past participle", "p. pr." to "present participle",
        "vb. n." to "verbal noun", "prop. n." to "proper noun", "n. pl." to "plural noun", "n. sing." to "singular noun",
        "n." to "noun", "v." to "verb", "adj." to "adjective", "a." to "adjective", "adv." to "adverb", "pl." to "plural", "sing." to "singular",
        "imp." to "past tense", "prep." to "preposition", "conj." to "conjunction", "interj." to "interjection", "pron." to "pronoun",
        "superl." to "superlative", "compar." to "comparative", "fem." to "feminine", "masc." to "masculine", "pref." to "prefix", "suff." to "suffix",
    )
    private fun grammar(s: String): String {
        if (s.isEmpty()) return ""
        var g = s
        for ((abbr, full) in POS) g = g.replace(Regex("(?<![A-Za-z])" + Regex.escape(abbr) + "(?![A-Za-z])"), full)
        g = g.replace(Regex("\\s*;\\s*"), " · ").replace(" & ", " and ").replace(Regex("\\s+"), " ").trim().trimEnd('.')
        return g
    }

    private val FIELDS = mapOf(
        "Zoöl" to "Zoology", "Zool" to "Zoology", "Bot" to "Botany", "Naut" to "Nautical", "Math" to "Mathematics", "Med" to "Medicine", "Mus" to "Music",
        "Anat" to "Anatomy", "Chem" to "Chemistry", "Arch" to "Architecture", "Astron" to "Astronomy", "Mil" to "Military", "Eccl" to "Ecclesiastical",
        "Geol" to "Geology", "Gram" to "Grammar", "Print" to "Printing", "Physiol" to "Physiology", "Mech" to "Mechanics", "Engin" to "Engineering",
        "Elec" to "Electricity", "Min" to "Mineralogy", "Fort" to "Fortification", "Her" to "Heraldry", "Philos" to "Philosophy", "Theol" to "Theology",
        "Ornith" to "Ornithology", "Entom" to "Entomology", "Surg" to "Surgery", "Paint" to "Painting", "Sculp" to "Sculpture", "Rhet" to "Rhetoric",
        "Metaph" to "Metaphysics", "Biol" to "Biology", "Phys" to "Physics", "Geom" to "Geometry", "Alg" to "Algebra", "Com" to "Commerce",
        "Manuf" to "Manufacturing", "Agric" to "Agriculture", "Hort" to "Horticulture", "Myth" to "Mythology", "Antiq" to "Antiquities",
        "Pathol" to "Pathology", "Pharm" to "Pharmacy", "Photog" to "Photography", "Script" to "Scripture", "Bib" to "Bible", "Anc" to "Ancient",
        "Rom" to "Roman", "Gr" to "Greek", "Eng" to "English", "Mach" to "Machinery", "Carp" to "Carpentry", "Masonry" to "Masonry", "Zoögeog" to "Zoogeography",
    )
    private fun fieldName(s: String): String {
        val parts = s.split(Regex("\\s*[&,]\\s*")).map { p -> val k = p.trim().trimEnd('.'); FIELDS[k] ?: k }
        return parts.joinToString(", ")
    }

    // ------------------------------------------------------------------ text

    private fun isSourceTag(s: String): Boolean =
        Regex("^\\[(\\d{4} |WordNet|PJC|Webster|GG|RDH|AS|\\+)[^\\]]*\\]$").matches(s)

    private fun depth(s: String): Int {
        val t = s.replace(Regex("\\[[^\\[\\]\\s]{1,10}\\]"), "")
        return t.count { it == '[' } - t.count { it == ']' }
    }

    /** Joins a gathered paragraph: escapes, tags, spacing, the dashes dictd uses for asides. */
    private fun tidy(s: String): String {
        var t = unescape(s)
        t = t.replace(Regex("\\s*\\[(\\d{4} |WordNet|PJC|Webster|GG|RDH|\\+)[^\\]]*\\]"), "")
        t = t.replace(Regex("\\s*;\\s*--\\s*"), "; ").replace(Regex("\\s+--\\s+"), ", ")
        t = t.replace("``", "\u201C").replace("''", "\u201D")
        t = t.replace(Regex("\\s+"), " ").trim()
        return t
    }

    private fun quotes(s: String): String = s.replace("``", "“").replace("''", "”").replace(Regex("^\"(.*)\"$"), "“$1”").trim()

    private val LABELS = listOf(
        "[Obs.]" to "[Obsolete]", "[R.]" to "[Rare]", "[Colloq.]" to "[Colloquial]", "[Colloq. U. S.]" to "[Colloquial, U.S.]", "[Prov. Eng.]" to "[Provincial English]",
        "[Scot.]" to "[Scottish]", "[U. S.]" to "[U.S.]", "[Poetic.]" to "[Poetic]", "[Archaic.]" to "[Archaic]", "[Slang.]" to "[Slang]", "[Cant.]" to "[Cant]",
        "Fig.:" to "Figuratively:", "(Fig.)" to "(Figurative)", "Specif.:" to "Specifically:", "i. e.," to "that is,", "e. g.," to "for example,",
    )
    private fun expandLabels(s: String): String {
        var t = s
        for ((a, b) in LABELS) t = t.replace(a, b)
        // a field label opening the sense, "(Zoöl.) Any member..."
        t = Regex("^\\(([A-Z][A-Za-zö. ]{1,16})\\),?(\\s+|$)").replace(t) { "(" + fieldName(it.groupValues[1]) + ")" + (if (it.groupValues[2].isEmpty()) "" else " ") }
        return t
    }

    private val MARKS = mapOf(
        '=' to "̄", '"' to "̈", '`' to "̀", '\'' to "́", '^' to "̂", '~' to "̃", ',' to "̧", '*' to "̊",
    )
    private val NAMED = mapOf(
        "ae" to "æ", "AE" to "Æ", "oe" to "œ", "OE" to "Œ", "amac" to "ā", "emac" to "ē", "imac" to "ī", "omac" to "ō", "umac" to "ū", "ymac" to "ȳ",
        "oomac" to "oo", "oo" to "oo", "root" to "√", "deg" to "°", "sect" to "§", "para" to "¶", "pound" to "£", "hand" to "☞", "dagger" to "†",
        "cross" to "†", "ddagger" to "‡", "prime" to "′", "dprime" to "″", "min" to "′", "sec" to "″", "frac12" to "½", "frac13" to "⅓", "frac14" to "¼",
        "frac34" to "¾", "frac23" to "⅔", "frac15" to "⅕", "frac18" to "⅛", "times" to "×", "div" to "÷", "pm" to "±", "eth" to "ð", "edh" to "ð",
        "thorn" to "þ", "yogh" to "ȝ", "ng" to "ŋ", "th" to "th", "dh" to "th", "zh" to "zh", "sh" to "sh", "ch" to "ch", "nsm" to "n", "asl" to "a",
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "zeta" to "ζ", "eta" to "η", "theta" to "θ", "iota" to "ι",
        "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "omicron" to "ο", "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ",
        "upsilon" to "υ", "phi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω", "Alpha" to "Α", "Delta" to "Δ", "Omega" to "Ω", "Pi" to "Π", "Sigma" to "Σ",
    )

    /** GCIDE's letter escapes: [=a] is ā, ["o] is ö, [a^] is ă, [ae] is æ, [root] is √, and so on. */
    fun unescape(s: String): String = Regex("\\[([^\\[\\]\\s]{1,10})\\]").replace(s) { m ->
        val c = m.groupValues[1]
        NAMED[c] ?: when {
            c.length == 2 && MARKS.containsKey(c[0]) && c[1].isLetter() -> java.text.Normalizer.normalize(c[1] + MARKS[c[0]]!!, java.text.Normalizer.Form.NFC)
            c.length == 2 && c[0].isLetter() && c[1] == '^' -> java.text.Normalizer.normalize(c[0] + "̆", java.text.Normalizer.Form.NFC)
            c.length == 3 && c.endsWith("cr") && c[0].isLetter() -> c[0].toString()
            c.length <= 3 && c.all { it.isLetter() } -> c
            else -> m.value
        }
    }
}
