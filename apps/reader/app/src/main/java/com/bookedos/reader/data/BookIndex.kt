// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.data

/**
 * Ask about the book, offline (2026-10-25: "Shape 2"): an index of the book's people and places, built from the
 * pages' text, that answers a question with the book's own words. No model, no network, nothing invented: "who is X"
 * shows where X first appears and the sentences about X so far; "what happened with X" the sentences about X in order;
 * anything else a search for sentences with those words. Only pages at or before the reader's own page are shown, so an
 * answer never runs ahead of the reader; how much lies ahead is said as a count.
 *
 * Names are found without a dictionary: a capitalised word inside a sentence, or at its start when the same word is
 * capitalised inside some other sentence; runs of them make a name ("Richard Parker"); a title in front belongs to it
 * ("Mr. Kumar"). A one-word name that is part of a longer one ("Parker") counts for the longer one unless it is a part of
 * several. Pure Kotlin, so it is unit-tested as it is.
 */
class BookIndex internal constructor(val pages: Int, val entities: List<Entity>, private val sentences: List<Sentence>) {
    class Sentence(val page: Int, val text: String)
    class Mention(val page: Int, val text: String)
    class Entity(val name: String, val aliases: Set<String>, val mentions: List<Mention>) {
        val count: Int get() = mentions.size
        val first: Mention get() = mentions.first()
    }
    enum class Kind { WHO, WHAT, FIND }
    /** [intro]: the first mention, when it is not ahead of the reader. [ahead]: mentions past the reader's page, not shown. */
    class Answer(val kind: Kind, val terms: List<String>, val entity: Entity?, val intro: Mention?, val mentions: List<Mention>, val ahead: Int)

    /** The people and places of the book, most mentioned first. */
    fun people(): List<Entity> = entities

    fun ask(question: String, upTo: Int): Answer {
        val (kind, terms) = parse(question)
        if (terms.isEmpty()) return Answer(kind, terms, null, null, emptyList(), 0)
        val e = match(terms)
        if (e != null) {
            val before = e.mentions.filter { it.page <= upTo }
            val ahead = e.mentions.size - before.size
            val intro = before.firstOrNull()
            val rest = when (kind) {
                Kind.WHO -> before.drop(1).takeLast(WHO_MENTIONS)
                else -> before.takeLast(WHAT_MENTIONS)
            }
            return Answer(if (kind == Kind.FIND) Kind.WHAT else kind, terms, e, intro, rest, ahead)
        }
        val hits = sentences.filter { s -> val t = s.text.lowercase(); terms.all { t.contains(it) } }
        val before = hits.filter { it.page <= upTo }
        return Answer(kind, terms, null, null, before.takeLast(FIND_MENTIONS).map { Mention(it.page, it.text) }, hits.size - before.size)
    }

    /** The entity every term names: a term matches a word of the name or an alias by its start (three letters and more). */
    private fun match(terms: List<String>): Entity? = entities.filter { e ->
        val words = (e.name.split(' ') + e.aliases).map { it.lowercase().trim { c -> !c.isLetterOrDigit() } }
        terms.all { t -> words.any { w -> w == t || (t.length >= 3 && w.startsWith(t)) || (w.length >= 3 && t.startsWith(w)) } }
    }.maxByOrNull { it.count }

    companion object {
        const val WHO_MENTIONS = 6
        const val WHAT_MENTIONS = 12
        const val FIND_MENTIONS = 20
        private const val MAX_ENTITIES = 300

        private val SENTENCE_END = Regex("(?<=[.!?…][\"”’')]?)\\s+|\\n+")
        private val WORD = Regex("[\\p{L}][\\p{L}'’\\-]*\\.?")
        private val SPACE = Regex("\\s+")
        /** A title's period is no sentence end ("Mr. Kumar had taught Pi"): dropped before the split. */
        private val ABBREV = Regex("\\b(Mr|Mrs|Ms|Dr|St|Prof|Sr|Jr|Capt|Lt|Col|Gen|Rev|Fr|Mt)\\.")
        private val TITLES = setOf("mr", "mrs", "ms", "dr", "sir", "lady", "lord", "miss", "st", "saint", "captain", "father", "mother", "aunt", "uncle", "professor", "king", "queen", "prince", "princess")
        private val STOP = setOf("the", "a", "an", "and", "but", "or", "nor", "so", "yet", "i", "it", "he", "she", "they", "we", "you", "me", "him", "her", "us",
            "them", "his", "hers", "my", "our", "their", "your", "its", "this", "that", "these", "those", "there", "here", "then", "than", "when", "where", "what",
            "who", "whom", "whose", "why", "how", "yes", "no", "not", "as", "at", "in", "on", "of", "to", "for", "with", "from", "by", "if", "oh", "ah", "well",
            "now", "one", "two", "three", "all", "any", "some", "every", "each", "both", "such", "only", "just", "very", "also", "still", "even", "again", "once",
            "chapter", "part", "book", "page", "end", "beginning", "contents", "prologue", "epilogue", "note", "notes", "copyright", "author", "introduction",
            "god", "lord", "o", "ok", "yes", "hello", "goodbye", "thank", "thanks", "please", "sorry", "indeed", "perhaps", "maybe", "today", "tomorrow",
            "yesterday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "january", "february", "march", "april", "may", "june",
            "july", "august", "september", "october", "november", "december", "mr", "mrs", "ms", "dr", "sir", "miss", "madam", "sire", "ma'am", "don't", "didn't",
            "i'm", "i'll", "i've", "i'd", "it's", "he's", "she's", "that's", "there's", "what's", "let's", "we're", "they're", "you're", "isn't", "wasn't", "can't",
            "won't", "couldn't", "wouldn't", "shouldn't", "do", "does", "did", "is", "was", "are", "were", "be", "been", "being", "have", "has", "had", "will",
            "would", "could", "should", "can", "may", "might", "must", "shall", "go", "went", "come", "came", "get", "got", "say", "said", "see", "saw", "know",
            "knew", "think", "thought", "look", "looked", "like", "want", "take", "took", "give", "gave", "make", "made", "tell", "told", "ask", "asked", "yet")
        private val QUESTION = listOf(
            Regex("^(who|whom)\\s+(is|was|are|were|'s|s)\\s+", RegexOption.IGNORE_CASE) to Kind.WHO,
            Regex("^who('s|s)?\\s+", RegexOption.IGNORE_CASE) to Kind.WHO,
            Regex("^(tell me about|describe|explain)\\s+", RegexOption.IGNORE_CASE) to Kind.WHO,
            Regex("^what\\s+(is|was|are|were|'s|s)\\s+", RegexOption.IGNORE_CASE) to Kind.WHO,
            Regex("^what\\s+(happened|happens|happen|became|becomes)\\s+(to|with|at|in|about|of|on)\\s+", RegexOption.IGNORE_CASE) to Kind.WHAT,
            Regex("^what\\s+(happened|happens|happen)\\s+", RegexOption.IGNORE_CASE) to Kind.WHAT,
            Regex("^(where|when|why|how)\\s+(is|was|are|were|did|does|do|has|have|had|will|would|could|can)\\s+", RegexOption.IGNORE_CASE) to Kind.WHAT,
            Regex("^(what|which)\\s+(did|does|do|has|have|had|will|would|could|can)\\s+", RegexOption.IGNORE_CASE) to Kind.WHAT)
        private val ASK_STOP = STOP + setOf("about", "happen", "happened", "happens", "become", "became", "becomes", "story", "later", "next", "before", "after", "far", "exactly", "really", "anyway")

        /** The question's kind and its terms (lower case, stop words out). Pure, for the tests. */
        fun parse(question: String): Pair<Kind, List<String>> {
            var q = question.trim().trimEnd('?', '.', '!', ' ')
            var kind = Kind.FIND
            for ((re, k) in QUESTION) { val m = re.find(q); if (m != null) { q = q.substring(m.range.last + 1); kind = k; break } }
            val terms = WORD.findAll(q.lowercase()).map { it.value.trim { c -> !c.isLetterOrDigit() } }.filter { it.length >= 2 && it !in ASK_STOP }.toList()
            return kind to terms
        }

        /** The index of a book from its pages' texts, in reading order. */
        fun build(pages: List<String>): BookIndex {
            val sentences = ArrayList<Sentence>()
            for ((p, text) in pages.withIndex()) for (s in text.replace(ABBREV, "$1").split(SENTENCE_END)) {
                val t = s.replace(SPACE, " ").trim()
                if (t.length >= 8 && t.any { it.isLetter() }) sentences += Sentence(p, t)
            }
            // pass 1: which words are capitalised inside a sentence (not as its first word)
            val inside = HashMap<String, Int>()
            for (s in sentences) { var first = true; for (m in WORD.findAll(s.text)) { val w = m.value; if (!first && isName(w)) inside[key(w)] = (inside[key(w)] ?: 0) + 1; first = false } }
            // pass 2: runs of name words, a title in front kept; a first word counts only when it is capitalised inside elsewhere
            val mentions = LinkedHashMap<String, ArrayList<Mention>>()
            for (s in sentences) {
                val words = WORD.findAll(s.text).map { it.value }.toList()
                var i = 0
                while (i < words.size) {
                    val w = words[i]
                    val ok = isName(w) && (i > 0 || (inside[key(w)] ?: 0) > 0) || (isTitle(w) && i + 1 < words.size && isName(words[i + 1]))
                    if (!ok) { i++; continue }
                    val run = ArrayList<String>()
                    if (isTitle(w)) { run += w.trimEnd('.'); i++ }
                    while (i < words.size && isName(words[i]) && (i > 0 || (inside[key(words[i])] ?: 0) > 0)) { run += words[i].trimEnd('.'); i++ }
                    if (run.isEmpty() || run.all { isTitle(it) }) continue
                    val name = run.joinToString(" ")
                    mentions.getOrPut(name) { ArrayList() }.let { l -> if (l.isEmpty() || l.last().text != s.text || l.last().page != s.page) l += Mention(s.page, s.text) }
                }
            }
            // a one-word name that is a part of exactly one longer name is that name (Parker: Richard Parker); its mentions go there
            val parts = HashMap<String, MutableSet<String>>()
            for (name in mentions.keys) { val ws = name.split(' '); if (ws.size > 1) for (w in ws) if (!isTitle(w) && w.length >= 3) parts.getOrPut(key(w)) { HashSet() } += name }
            val merged = LinkedHashMap<String, ArrayList<Mention>>(); val aliases = HashMap<String, MutableSet<String>>()
            for ((name, list) in mentions) {
                val ws = name.split(' ')
                val owner = if (ws.size == 1) parts[key(name)]?.singleOrNull() else null
                if (owner != null && owner in mentions) { merged.getOrPut(owner) { ArrayList() }.addAll(list); aliases.getOrPut(owner) { HashSet() } += name }
                else merged.getOrPut(name) { ArrayList() }.addAll(list)
            }
            val entities = merged.entries
                .filter { it.value.size >= 2 || it.key.contains(' ') }   // a name of two words is a name on one mention; a lone word needs two
                .map { (name, list) -> Entity(name, aliases[name] ?: emptySet(), list.sortedWith(compareBy({ it.page }, { 0 })).distinctBy { it.page to it.text }) }
                .sortedByDescending { it.count }
                .take(MAX_ENTITIES)
            return BookIndex(pages.size, entities, sentences)
        }

        private fun key(w: String) = w.trimEnd('.').lowercase()
        private fun isTitle(w: String) = key(w) in TITLES && w.first().isUpperCase()
        private fun isName(w: String): Boolean {
            val t = w.trimEnd('.')
            if (t.length < 2 || !t.first().isUpperCase() || t.drop(1).all { it.isUpperCase() && it.isLetter() } && t.length > 2) return false
            if (!t.drop(1).any { it.isLowerCase() }) return false
            return key(t) !in STOP && key(t) !in TITLES
        }
    }
}
