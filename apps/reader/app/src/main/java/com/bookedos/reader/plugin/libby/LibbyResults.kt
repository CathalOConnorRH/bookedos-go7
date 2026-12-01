// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

/**
 * Results from one library or from several at once (2026-09-23: "search all libraries tied to your account so
 * they don't need to be clicked and search through each library"). A title's id is the same at every library (seen
 * live: the same ids, ISBNs and formats at poudre and lapl, and poudre's ids answered at lapl as the same titles), so
 * each title shows once, with what each library that has it has of it.
 */

/**
 * One library's part in the results: the library of the card [cardId], the last page it sent ([page], null when it sent
 * none) and, when it could not be searched, why ([failed], a sentence). A library that failed is not asked again, for
 * More or for live numbers, until the next search.
 */
data class Source(val cardId: String, val page: SearchPage?, val failed: String? = null) {
    val hasMore: Boolean get() = failed == null && page?.hasMore == true
}

/** A title in the results ([id]), and what each library that has it has of it: card id to that library's hit. */
data class Entry(val id: String, val at: Map<String, Hit>) {
    /** The title's record: the same at every library, only the numbers differ. */
    val info: TitleInfo get() = at.values.first().info
}

/**
 * The results showing: a search for [query], or with none a list (of [subject], else the one the filters make: newly
 * added, most popular, available now), asked with [filters] in the libraries of [sources] (card order), each title once
 * in [entries], in the order the libraries ranked them, taking turns. [lead] names what was tapped for a list
 * ([BY_AVAILABLE] or [BY_SORT]), so its heading says it first. [at]: when their numbers were last read.
 */
data class Found(
    val query: String, val subject: Subject?, val lead: String, val filters: SearchFilters,
    val sources: List<Source>, val entries: List<Entry>, val at: Long,
) {
    val cardIds: List<String> get() = sources.map { it.cardId }
    /** From more than one library: each row then says where. */
    val several: Boolean get() = sources.size > 1
    /** Some library has another page. */
    val hasMore: Boolean get() = sources.any { it.hasMore }
    /** Where each library's paging stands: pages that come for More are added only while this has not moved. */
    val pages: List<Int?> get() = sources.map { it.page?.page }

    /** The same search or list, asked the same way of the same libraries. */
    fun sameAsk(o: Found) = query == o.query && subject == o.subject && filters == o.filters && cardIds == o.cardIds

    fun entry(id: String): Entry? = entries.firstOrNull { it.id == id }

    /** [h] in place of what the library of [cardId] had of the same title (only there: another library's numbers stay its own). */
    fun with(cardId: String, h: Hit): Found =
        copy(entries = entries.map { e -> if (e.id == h.info.id && cardId in e.at) Entry(e.id, e.at + (cardId to h)) else e })

    /** [live] (title id to what the library of [cardId] has now) in place of what its search said. */
    fun withLive(cardId: String, live: Map<String, Availability>): Found = copy(entries = entries.map { e ->
        val h = e.at[cardId]; val a = live[e.id]
        if (h != null && a != null) Entry(e.id, e.at + (cardId to h.with(a))) else e
    })

    /**
     * [e] in place of the same title, as its libraries were just asked (only these results' libraries); one that no
     * library has now is left as it was.
     */
    fun with(e: Entry): Found {
        val at = e.at.filterKeys { it in cardIds }
        return if (at.isEmpty()) this else copy(entries = entries.map { if (it.id == e.id) Entry(e.id, at) else it })
    }

    /** Only the libraries of cards still on the shelf ([cards]) and their titles; null when none is left. */
    fun keeping(cards: Set<String>): Found? {
        if (cardIds.all { it in cards }) return this
        val left = sources.filter { it.cardId in cards }
        if (left.isEmpty()) return null
        return copy(sources = left, entries = entries.mapNotNull { e -> e.at.filterKeys { it in cards }.takeIf { it.isNotEmpty() }?.let { Entry(e.id, it) } })
    }

    /** The pages More brought (card id to its page), merged as a search's are: a known title gains the library. */
    fun plus(pages: List<Pair<String, SearchPage>>): Found = copy(
        sources = sources.map { s -> pages.firstOrNull { it.first == s.cardId }?.let { s.copy(page = it.second) } ?: s },
        entries = merge(entries, pages.map { it.first to it.second.hits }),
    )

    companion object {
        /** [lead]: the list is "Available now". */
        const val BY_AVAILABLE = "available"
        /** [lead]: the list is its order ("Newly added", "Most popular"). */
        const val BY_SORT = "sort"

        /**
         * [pages] (card id to that library's hits, in card order) added to [known]: the libraries take turns by rank (the
         * first of each, then the second of each), so no library's list buries another's; a title already there gains
         * that library's hit, and keeps the one it had from the same library (it may have been read live since).
         */
        fun merge(known: List<Entry>, pages: List<Pair<String, List<Hit>>>): List<Entry> {
            val out = LinkedHashMap<String, LinkedHashMap<String, Hit>>()
            for (e in known) out[e.id] = LinkedHashMap(e.at)
            val longest = pages.maxOfOrNull { it.second.size } ?: 0
            for (rank in 0 until longest) for ((card, hits) in pages) {
                val h = hits.getOrNull(rank) ?: continue
                if (h.info.id.isBlank()) continue
                out.getOrPut(h.info.id) { LinkedHashMap() }.putIfAbsent(card, h)
            }
            return out.map { (id, at) -> Entry(id, at) }
        }
    }
}

/** Where a title in the results is to be had: [card]'s library, and what it has of it. */
data class Pick(val card: Card, val hit: Hit)

/** Which library a title found in several is best had from. */
object Soonest {
    /**
     * Where [e] can be had soonest among [cards] (in their order, the first winning a tie): a copy now at a card with
     * room for a loan (an ordinary copy before a Lucky Day one); else the shortest line at a card that can place a hold
     * and has room for one (a known wait before an unknown one, then fewer waiting per copy); else a copy at a full
     * card, or a line at one, whose Borrow or Hold then says the limit; else a library that has it, whose words say why
     * nothing can be done. [room] says whether a card has room for a loan (true) or a hold (false). Null when none of
     * [cards] has it.
     */
    fun pick(e: Entry, cards: List<Card>, room: (Card, Boolean) -> Boolean): Pick? {
        val there = cards.mapNotNull { c -> e.at[c.id]?.let { Pick(c, it) } }
        if (there.isEmpty()) return null
        fun line(p: Pick) = !p.hit.borrowable && p.hit.isHoldable && p.card.canPlaceHolds
        val shortest = compareBy<Pick>({ if (it.hit.waitDays > 0) 0 else 1 }, { it.hit.waitDays }, { it.hit.holdsCount.toDouble() / it.hit.ownedCopies.coerceAtLeast(1) })
        return there.firstOrNull { it.hit.isAvailable && room(it.card, true) }
            ?: there.firstOrNull { it.hit.luckyDay && room(it.card, true) }
            ?: there.filter { line(it) && room(it.card, false) }.minWithOrNull(shortest)
            ?: there.firstOrNull { it.hit.borrowable }
            ?: there.filter { line(it) }.minWithOrNull(shortest)
            ?: there.firstOrNull { !it.hit.notOwned }
            ?: there.first()
    }
}
