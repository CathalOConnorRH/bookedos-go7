// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.dict

/**
 * The words a dictionary may have for a word as a book prints it.
 *
 * A dictionary's index is its headwords ("weigh", "predator", "carry", "hide"); a page says "weighs", "predators",
 * "carried", "hiding", "the trainer's". Looked up as printed, most words of running text are not there, and the
 * lookup used to go on to the online dictionary: with no connection that failed, though the word's own entry was on
 * the device all along (found on the Go 7, 2026-10-02: "mighty" answered, "weighs" did not).
 *
 * [candidates] gives the word itself first, then the plainer forms English spelling allows for it, nearest first:
 * each rule takes an ending off and puts back what the spelling dropped (hid-ing: hide; carr-ied: carry; stop-ped:
 * stop). The rules do not know which results are words: the dictionary does, and the first one it has is shown. The
 * forms no rule reaches (went, children, better) are listed.
 */
object Inflect {

    /** Forms that follow no spelling rule, each with its plain form (verbs, plurals, comparisons). */
    private val irregular: Map<String, String> = (
        "am be are be is be was be were be been be being be has have had have having have does do did do done do doing do " +
        "goes go went go gone go said say made make took take taken take came come saw see seen see knew know known know " +
        "got get gotten get gave give given give found find thought think told tell became become left leave felt feel " +
        "brought bring began begin begun begin kept keep held hold wrote write written write stood stand heard hear " +
        "meant mean met meet ran run paid pay sat sit spoke speak spoken speak lain lie led lead grew grow grown grow " +
        "lost lose fell fall fallen fall sent send built build understood understand drew draw drawn draw broke break " +
        "broken break spent spend rose rise risen rise drove drive driven drive bought buy wore wear worn wear chose choose " +
        "chosen choose sought seek threw throw thrown throw caught catch dealt deal won win forgot forget forgotten forget " +
        "sold sell fought fight flew fly flown fly slept sleep taught teach ate eat eaten eat sang sing sung sing swam swim " +
        "swum swim drank drink drunk drink shook shake shaken shake hung hang struck strike stole steal stolen steal tore tear " +
        "torn tear woke wake woken wake blew blow blown blow froze freeze frozen freeze hid hide hidden hide bit bite bitten bite " +
        "rode ride ridden ride shot shoot crept creep wept weep swept sweep bent bend lent lend fed feed fled flee bled bleed " +
        "bred breed sped speed slid slide dug dig stuck stick stung sting swung swing flung fling clung cling wrung wring " +
        "sprang spring sprung spring shrank shrink shrunk shrink sank sink sunk sink strove strive striven strive wove weave " +
        "woven weave bore bear borne bear swore swear sworn swear forgave forgive forgiven forgive forbade forbid forbidden forbid " +
        "arose arise arisen arise awoke awake awoken awake beaten beat bound bind wound wind ground grind shone shine lit light " +
        "knelt kneel dwelt dwell leapt leap dreamt dream burnt burn learnt learn spelt spell spilt spill spoilt spoil laid lay " +
        "trod tread trodden tread slew slay slain slay smote smite smitten smite begot beget begotten beget strode stride " +
        "men man women woman children child feet foot teeth tooth geese goose mice mouse lice louse oxen ox people person " +
        "brethren brother dice die pence penny data datum criteria criterion phenomena phenomenon indices index matrices matrix " +
        "vertices vertex analyses analysis crises crisis theses thesis oases oasis hypotheses hypothesis parentheses parenthesis " +
        "cacti cactus fungi fungus nuclei nucleus radii radius alumni alumnus stimuli stimulus foci focus larvae larva " +
        "formulae formula antennae antenna vertebrae vertebra bacteria bacterium media medium strata stratum memoranda memorandum " +
        "better good best good worse bad worst bad farther far farthest far further far furthest far elder old eldest old"
        ).split(' ').chunked(2).associate { it[0] to it[1] }

    private fun vowel(c: Char) = c in "aeiou"

    /** A doubled consonant at the end, which the ending doubled (stopp, runn, bigg): one of the two taken off. */
    private fun undoubled(s: String): String? =
        if (s.length >= 3 && s[s.length - 1] == s[s.length - 2] && !vowel(s.last())) s.dropLast(1) else null

    /**
     * One vowel then one consonant at the end (hid, mak, hop): such a stem lost a silent e to the ending, or the
     * consonant would have been doubled (hop-ping), so its form with the e back is the nearer one.
     */
    private fun lostAnE(s: String): Boolean =
        s.length >= 2 && !vowel(s.last()) && s.last() !in "wxy" && vowel(s[s.length - 2]) && (s.length < 3 || !vowel(s[s.length - 3]))

    /**
     * [word] as printed, then the plain forms it may be an inflection of, nearest first, none twice. A phrase is tried
     * whole, then by its first word; a hyphenated word whole, then by its parts.
     */
    fun candidates(word: String): List<String> {
        val out = LinkedHashSet<String>()
        val w = word.trim()
        if (w.isEmpty()) return emptyList()
        out.add(w)
        if (w.any { it.isWhitespace() }) { out.addAll(candidates(w.split(Regex("\\s+")).first().trim { !it.isLetterOrDigit() })); return out.toList() }
        // the possessive's ending, typed either way: the trainer's, the lions'
        val bare = w.replace('’', '\'').let { if (it.endsWith("'s") || it.endsWith("'S")) it.dropLast(2) else it.trimEnd('\'') }
        if (bare.isNotEmpty()) out.add(bare)
        val low = bare.lowercase()
        irregular[low]?.let { out.add(it) }
        forms(low, out)
        if ('-' in low) for (part in low.split('-').filter { it.length > 1 }) { out.add(part); irregular[part]?.let { out.add(it) }; forms(part, out) }
        return out.toList()
    }

    /**
     * What each ending of [w] may have been put on, in English spelling: added to [out]. In a rule, "" is the stem as
     * it stands, "~" the stem with its doubled consonant undone, "?" the stem and the stem with a silent e back, the
     * nearer of the two first ([lostAnE]; a stem of two letters or fewer takes its e first, since toes is toe and not to,
     * bees bee and not be, owed owe and not ow); anything else is put back onto the stem.
     */
    private fun forms(w: String, out: MutableSet<String>) {
        fun stem(ending: String, vararg back: String, min: Int = 2) {
            if (!w.endsWith(ending) || w.length - ending.length < min) return
            val s = w.dropLast(ending.length)
            for (b in back) when (b) {
                "~" -> undoubled(s)?.let { out.add(it) }
                "?" -> if (lostAnE(s) || s.length <= 2) { out.add(s + "e"); out.add(s) } else { out.add(s); out.add(s + "e") }
                else -> out.add(s + b)
            }
        }
        // plurals, and a verb's third person
        stem("ies", "y", "ie")
        stem("ves", "f", "fe")
        stem("men", "man")
        stem("es", "?", "is")
        if (!w.endsWith("ss") && !w.endsWith("us") && !w.endsWith("is")) stem("s", "")
        // the past, and the participles
        stem("ied", "y", "ie")
        stem("ed", "?", "~")
        stem("ying", "ie", min = 1)         // d-ying, l-ying, t-ying, v-ying
        stem("ing", "?", "~")
        stem("en", "?", "~", min = 3)
        // more and most
        stem("ier", "y"); stem("iest", "y")
        stem("er", "?", "~", min = 3)
        stem("est", "?", "~", min = 3)
        // how, and the quality of being so
        stem("ily", "y")
        stem("bly", "ble")
        stem("ically", "ic", "ical")
        stem("ly", "", "le", "l", "e", min = 3)
        stem("iness", "y")
        stem("ness", "", min = 3)
        // the other side of the Atlantic: a dictionary of one spelling, a book of the other (favour, realise, centre)
        for (e in listOf("our", "ours", "oured", "ouring")) stem(e, "or", min = 3)
        for (e in listOf("ise", "ises", "ised", "ising")) stem(e, "ize", min = 3)
        stem("isation", "ization", min = 3); stem("isations", "ization", min = 3)
        for (e in listOf("yse", "yses", "ysed", "ysing")) stem(e, "yze", min = 3)
        stem("tre", "ter"); stem("tres", "ter")
        stem("ence", "ense", min = 3)
        stem("ogue", "og", min = 3)
    }
}
