// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * What Libby sends, read into plain classes. Written from the field lists open clients document (docs/
 * plugin-research-api.md), leniently: a field that moved or went missing gives a default, never a crash, since the
 * service changes without notice.
 */

/**
 * A library card on the account. [libraryKey] is what the catalog is searched by (Libby's "advantageKey"). The limits
 * are 0 when the card does not say: a limit of 0 is none known, and nothing is held back for it. The counts are Libby's
 * own, and null when the card does not say: only then are its titles on the shelf counted instead.
 */
data class Card(
    val id: String, val libraryKey: String, val libraryName: String, val cardName: String,
    val loanLimit: Int, val holdLimit: Int, val loanCount: Int?, val holdCount: Int?,
    /**
     * The lending period the card prefers, per kind as the card names them (ebooks under "book"), unit and all: read
     * with [LibbyJson.periods], as a title's own periods are.
     */
    val lendingPeriods: Map<String, Period>,
    /** Libby lets this card place holds ("canPlaceHolds"). True when it does not say: Libby then decides, after asking. */
    val canPlaceHolds: Boolean = true,
    /**
     * What signing in to the card again needs (Libraries, Sign in again): the library's website id (library.websiteId),
     * the library system it signed in with (ilsName, one of several at a library that shares Libby with others) and the
     * card number or username it was signed in with ("username"), all as the sync sends them. Blank when it does not.
     */
    val websiteId: String = "", val ilsName: String = "", val username: String = "",
) {
    /** The name to show: the library, or the card's own name when the library has none. */
    val name: String get() = libraryName.ifBlank { cardName.ifBlank { libraryKey } }
    /**
     * The card's preferred lending period for [kind] ("ebook" finds the card's "book"), or null when it names none.
     * Only a fallback: the title's own periods ([LibbyApi.periods]) come first, and with neither the borrow leaves the
     * period to Libby.
     */
    fun period(kind: String): Period? = lendingPeriods[kind] ?: lendingPeriods["book"]
}

/** A lending period in Libby's own words: [n] [unit], as in 14 "days". */
data class Period(val n: Int, val unit: String)

/**
 * The lending periods Libby offers for one title: [options] in its own order, and [preferred], the one it picks when
 * asked nothing (its preference, else the last option), which is one of the options. Empty when Libby names none.
 */
data class Periods(val options: List<Period>, val preferred: Period?) {
    companion object {
        val NONE = Periods(emptyList(), null)
        /** A single period with nothing to choose between: the card's preference, when the title names none. */
        fun one(p: Period) = Periods(listOf(p), p)
    }
}

/**
 * One way a title comes: "ebook-epub-open" and so on. [lockedIn]: the loan has been taken in this format and stays in it.
 * [fileSize]: bytes, 0 when Libby does not say (it often does not for Kindle and Kobo).
 */
data class Format(val id: String, val name: String, val lockedIn: Boolean = false, val fileSize: Long = 0L) {
    /** A file this reader can open: only the formats without DRM. */
    val downloadable: Boolean get() = id in DOWNLOADABLE
    companion object {
        val DOWNLOADABLE = listOf("ebook-epub-open", "ebook-pdf-open")
        /** Libby's own web reader: what LibbyReadActivity opens a protected loan in. */
        const val WEB_READER = "ebook-overdrive"
    }
}

/**
 * What every title has, whether it is a loan, a hold or a search hit. [formatLocked]: a loan already taken in one format
 * (sent to a Kindle, downloaded as Adobe EPUB), which Libby then keeps it in.
 *
 * The rest is what the details show, as far as the record carries it: a search hit and the catalog's own record carry
 * all of it, a loan or hold from the sync less, and never the description. [seriesOrder] is Libby's reading order as it
 * writes it ("2", or "1-3" for a collection); [year] the year it was published; [stars] 0 when unrated; [owned] null
 * when the record does not say; [releaseDate] when a title not out yet ([preRelease]) comes, as "2026-11-04", or "".
 */
data class TitleInfo(
    val id: String, val title: String, val author: String, val coverUrl: String, val kind: String, val formats: List<Format>,
    val formatLocked: Boolean = false,
    val subtitle: String = "", val series: String = "", val seriesOrder: String = "", val year: String = "",
    val stars: Double = 0.0, val starCount: Int = 0, val subjects: List<String> = emptyList(), val languages: List<String> = emptyList(),
    val publisher: String = "", val isbn: String = "", val description: String = "",
    val owned: Boolean? = null, val preRelease: Boolean = false, val releaseDate: String = "",
) {
    /**
     * The format to download, DRM-free EPUB before PDF, or null when there is none. A loan locked to one format can only
     * come in that one: if it is not DRM-free, nothing downloads here.
     */
    val downloadFormat: Format? get() {
        val locked = formats.firstOrNull { it.lockedIn }
        if (locked != null || formatLocked) return locked?.takeIf { it.downloadable }
        return Format.DOWNLOADABLE.firstNotNullOfOrNull { f -> formats.firstOrNull { it.id == f } }
    }
    val isEbook: Boolean get() = kind == "ebook" || kind.isEmpty()

    /**
     * Readable in this app through Libby's own reader (LibbyReadActivity): an ebook Libby offers in its web reader, and
     * not locked to another format (a loan sent to Kindle stays there).
     */
    val readable: Boolean get() {
        if (!isEbook || formats.none { it.id == Format.WEB_READER }) return false
        val locked = formats.firstOrNull { it.lockedIn }
        return locked == null && !formatLocked || locked?.id == Format.WEB_READER
    }

    /**
     * This record with its blanks filled from [more], a fuller record of the same title (the catalog's). Its formats and
     * locks stay its own: they are the loan's, which the catalog does not know.
     */
    fun fill(more: TitleInfo): TitleInfo = copy(
        title = title.ifBlank { more.title }, author = author.ifBlank { more.author }, coverUrl = coverUrl.ifBlank { more.coverUrl },
        kind = kind.ifBlank { more.kind }, subtitle = subtitle.ifBlank { more.subtitle },
        series = series.ifBlank { more.series }, seriesOrder = if (series.isBlank()) more.seriesOrder else seriesOrder,
        year = year.ifBlank { more.year }, stars = if (stars > 0) stars else more.stars, starCount = if (starCount > 0) starCount else more.starCount,
        subjects = subjects.ifEmpty { more.subjects }, languages = languages.ifEmpty { more.languages }, publisher = publisher.ifBlank { more.publisher },
        isbn = isbn.ifBlank { more.isbn }, description = description.ifBlank { more.description }, owned = owned ?: more.owned,
        preRelease = preRelease || more.preRelease, releaseDate = releaseDate.ifBlank { more.releaseDate },
    )
}

/**
 * A loan. [renewableOn]: when Libby starts taking a renewal (its "renewableOn", in the last days before the loan is
 * due); 0 when the sync does not say, and then no renewal is offered.
 */
data class Loan(val info: TitleInfo, val cardId: String, val expires: Long, val renewableOn: Long = 0L) {
    /** Libby takes a renewal [now]: its window has opened and the loan has not ended. */
    fun renewable(now: Long): Boolean = renewableOn > 0 && now >= renewableOn && expires > now
}

data class Hold(
    val info: TitleInfo, val cardId: String, val isAvailable: Boolean, val position: Int, val holdsCount: Int,
    val ownedCopies: Int, val waitDays: Int, val suspended: Boolean, val luckyDay: Boolean,
)

/**
 * [loansSynced] and [holdsSynced]: per card id, how far Libby got with that card's loans (or holds) in this sync (its
 * "summary"; "done" when they are all here). Null when the sync sent no summary.
 */
data class Shelf(
    val cards: List<Card>, val loans: List<Loan>, val holds: List<Hold>,
    val loansSynced: Map<String, String>? = null, val holdsSynced: Map<String, String>? = null,
) {
    fun card(id: String): Card? = cards.firstOrNull { it.id == id }
    fun loan(titleId: String): Loan? = loans.firstOrNull { it.info.id == titleId }
    fun hold(titleId: String): Hold? = holds.firstOrNull { it.info.id == titleId }
    /**
     * [cardId]'s loans are all in this sync, so one missing from it has ended. A summary that does not say "done" for
     * the card is a partial sync, where a missing loan says nothing. No summary at all: taken as whole, as before.
     */
    fun loansComplete(cardId: String): Boolean = loansSynced == null || loansSynced[cardId] == "done"
    /** The same for [cardId]'s holds: one missing from a partial sync may still be there. */
    fun holdsComplete(cardId: String): Boolean = holdsSynced == null || holdsSynced[cardId] == "done"
    companion object { val EMPTY = Shelf(emptyList(), emptyList(), emptyList()) }
}

/**
 * What a library has of a title right now, as its catalog's live answer gives it (thunder's media/availability). A
 * search carries the same numbers, but as they were when it ran.
 */
data class Availability(
    val id: String, val isAvailable: Boolean, val availableCopies: Int, val ownedCopies: Int, val luckyDayCopies: Int,
    val holdsCount: Int, val waitDays: Int, val isHoldable: Boolean,
    /** The library's own word on owning it ("isOwned"); null when it does not say. */
    val owned: Boolean? = null,
)

/**
 * A title found in a library's catalog, with what that library has of it. [luckyDayCopies]: copies set aside to skip
 * the line (Libby's "Lucky Day"). [isHoldable] false when Libby does not say: a hold is only offered when it does.
 */
data class Hit(
    val info: TitleInfo, val isAvailable: Boolean, val isHoldable: Boolean, val ownedCopies: Int, val availableCopies: Int,
    val holdsCount: Int, val waitDays: Int, val luckyDayCopies: Int,
) {
    val luckyDay: Boolean get() = luckyDayCopies > 0
    /** Can be borrowed now: a copy on the shelf, or a Lucky Day (skip the line) copy. */
    val borrowable: Boolean get() = isAvailable || luckyDay
    /**
     * The library does not have it: by Libby's own word when it sends one (a title it owns may have no copies yet, and
     * still takes holds), else no copies; never a title that can be borrowed or is not out yet.
     */
    val notOwned: Boolean get() = !borrowable && !info.preRelease && (info.owned == false || info.owned == null && ownedCopies == 0)
    /** This hit with the library's live numbers in place of the search's. */
    fun with(a: Availability): Hit = copy(isAvailable = a.isAvailable, isHoldable = a.isHoldable, ownedCopies = a.ownedCopies,
        availableCopies = a.availableCopies, holdsCount = a.holdsCount, waitDays = a.waitDays, luckyDayCopies = a.luckyDayCopies,
        info = if (a.owned != null) info.copy(owned = a.owned) else info)
}

/**
 * How a search is narrowed and ordered: [availableOnly] to titles on the shelf now, and [sort] is Libby's word for the
 * order. Kept with each page, so a search's later pages are asked for the way its first one was, whatever the filters say
 * by then. Every ebook is searched alike, however Libby lends it (2026-09-24: no DRM filter).
 */
data class SearchFilters(val availableOnly: Boolean = false, val sort: String = RELEVANCE) {
    /** The next order in [SORTS], for the one Sort pill; after one it does not offer, as after relevance (what the pill shows then). */
    fun nextSort(): SearchFilters = copy(sort = SORTS[(SORTS.indexOf(sort).coerceAtLeast(0) + 1) % SORTS.size])
    companion object {
        const val RELEVANCE = "relevance"
        /** The orders offered: the best match, the library's newest, its most borrowed (all checked live, docs/plugin-research-api.md). */
        val SORTS = listOf(RELEVANCE, "newlyadded", "mostpopular")
    }
}

/**
 * One of OverDrive's subjects ("Romance"), and how many titles a library has in it ([count]). The id and name are the
 * same at every library (seen live at poudre and lapl), so one library's subject can be asked of another.
 */
data class Subject(val id: String, val name: String, val count: Int = 0) {
    companion object {
        /** Several libraries' subjects as one list: each id once, its counts added up, the largest first. */
        fun merge(lists: List<List<Subject>>): List<Subject> {
            val out = LinkedHashMap<String, Subject>()
            for (s in lists.flatten()) out[s.id] = out[s.id]?.let { it.copy(count = it.count + s.count) } ?: s
            return out.values.sortedWith(compareByDescending<Subject> { it.count }.thenBy { it.name.lowercase() })
        }
    }
}

/**
 * One page of a search. [next]: whether Libby's links name a page after this one (null when it sent no links, and the
 * count decides). No more after a page that came back empty, whatever else it says.
 */
data class SearchPage(
    val hits: List<Hit>, val total: Int, val page: Int, val perPage: Int, val next: Boolean? = null, val filters: SearchFilters = SearchFilters(),
) {
    val hasMore: Boolean get() = hits.isNotEmpty() && (next ?: (page * perPage < total))
}

object LibbyJson {

    fun shelf(body: String): Shelf {
        val o = JSONObject(body)
        // { cardId: { cards, loans, holds } }, each "done" when complete; a bare word per card is taken for both
        val sum = o.optJSONObject("summary")
        fun synced(part: String) = sum?.let { sm -> sm.keys().asSequence().associateWith { id -> sm.optJSONObject(id)?.let { str(it, part) } ?: sm.optString(id) } }
        return Shelf(
            list(o.optJSONArray("cards")).map { card(it) },
            list(o.optJSONArray("loans")).map { loan(it) },
            list(o.optJSONArray("holds")).map { h ->
                Hold(info(h), str(h, "cardId"), h.optBoolean("isAvailable"), h.optInt("holdListPosition"), h.optInt("holdsCount"),
                    h.optInt("ownedCopies"), h.optInt("estimatedWaitDays"), h.optBoolean("suspensionFlag"), h.optInt("luckyDayAvailableCopies") > 0)
            },
            synced("loans"), synced("holds"),
        )
    }

    fun loan(o: JSONObject): Loan = Loan(info(o), str(o, "cardId"), expiry(str(o, "expireDate", "expires")), startOf(str(o, "renewableOn")))

    /**
     * The loan a borrow sends back (the loan record, as the sync has it; one under "loan" is taken too), or null when
     * the answer is not one. It is the title [asked] for on [cardId], whatever id the answer names; its blanks are filled
     * from [asked], and its formats are [asked]'s when it names none (a loan just made is locked to none).
     */
    fun lent(body: String, asked: TitleInfo, cardId: String): Loan? {
        val o = try { JSONObject(body) } catch (_: Exception) { return null }
        val rec = o.optJSONObject("loan") ?: o
        if (str(rec, "id", "titleId", "reserveId", "expireDate", "expires").isBlank()) return null
        val l = loan(rec)
        val info = l.info.fill(asked).copy(id = asked.id).let { if (it.formats.isEmpty()) it.copy(formats = asked.formats) else it }
        return Loan(info, l.cardId.ifBlank { cardId }, l.expires, l.renewableOn)
    }

    /** Where a hold just placed stands in line, from the hold Libby sends back (one under "hold" too); null when it does not say. */
    fun lineFrom(body: String): Int? {
        val o = try { JSONObject(body) } catch (_: Exception) { return null }
        return (o.optJSONObject("hold") ?: o).optInt("holdListPosition", 0).takeIf { it > 0 }
    }

    /**
     * A title's lending periods, or a card's for one kind ({ options: [[7, "days"], ...], preference: [14, "days"] }:
     * the shape libby-archiver captured from Libby's web app, and seen live before a borrow): the options in Libby's
     * order, each once, and the preference, else the last option. A preference the options leave out is put among them
     * by its length, so it can still be chosen and shows where it belongs.
     */
    fun periods(o: JSONObject): Periods {
        fun pair(a: JSONArray?): Period? {
            val n = a?.optInt(0, 0) ?: 0; val unit = a?.optString(1, "").orEmpty().trim()
            return if (n > 0 && unit.isNotBlank()) Period(n, unit) else null
        }
        val a = o.optJSONArray("options")
        val options = (0 until (a?.length() ?: 0)).mapNotNull { pair(a!!.optJSONArray(it)) }.distinct().toMutableList()
        val pref = pair(o.optJSONArray("preference"))
        if (pref != null && pref !in options) {
            val at = options.indexOfFirst { days(it) > days(pref) }
            if (at < 0) options += pref else options.add(at, pref)
        }
        return Periods(options, pref ?: options.lastOrNull())
    }

    /** The period Libby picks for a title: [periods]' preferred one; null when it names none. */
    fun period(o: JSONObject): Period? = periods(o).preferred

    /** A period's rough length in days, only for putting it in order; a unit this does not know counts as days. */
    private fun days(p: Period): Int = p.n * when (p.unit.lowercase().removeSuffix("s")) { "week" -> 7; "month" -> 30; else -> 1 }

    /**
     * A card. Its limits and counts are read by name inside "limits" and "counts" ("loan", or "loans"), and only where
     * a name is there (has(), not optInt's 0) does the card-level field ("loanLimit") give way to it. Seen live
     * (2026-09-23, the owner's two cards): limits {"hold": 5, "book": 10, "audiobook": 10, "loan": 10}, counts {"hold": 0,
     * "loan": 1}. Any other shape reads as a limit of 0, none known, and nothing is held back; a count in any other
     * shape, or none, is null (not said), never 0, which would read as an empty card.
     */
    fun card(c: JSONObject): Card {
        val lib = c.optJSONObject("library")
        val limits = c.optJSONObject("limits"); val counts = c.optJSONObject("counts")
        // each kind's { options, preference } is the shape of a title's periods, so it is read the same way
        val lending = c.optJSONObject("lendingPeriods")
        val preferred = HashMap<String, Period>()
        lending?.keys()?.forEach { kind -> lending.optJSONObject(kind)?.let { periods(it).preferred }?.let { preferred[kind] = it } }
        return Card(
            id = str(c, "cardId", "id"),
            libraryKey = str(c, "advantageKey"),
            libraryName = lib?.let { str(it, "name") } ?: str(c, "libraryName"),
            cardName = str(c, "cardName", "name"),
            loanLimit = count(limits, c, "loan", "loanLimit"),
            holdLimit = count(limits, c, "hold", "holdLimit"),
            loanCount = number(counts, c, "loan", "loanCount"),
            holdCount = number(counts, c, "hold", "holdCount"),
            lendingPeriods = preferred,
            canPlaceHolds = c.optBoolean("canPlaceHolds", true),
            websiteId = lib?.let { str(it, "websiteId") }.orEmpty(),
            ilsName = str(c, "ilsName"),
            username = str(c, "username"),
        )
    }

    /** [name] (or its plural) in [inner] when it is there, else [flat] on the card itself; 0 when neither is a number. */
    private fun count(inner: JSONObject?, card: JSONObject, name: String, flat: String): Int = number(inner, card, name, flat) ?: 0

    /** As [count], but null when neither is a number of 0 or more. */
    private fun number(inner: JSONObject?, card: JSONObject, name: String, flat: String): Int? {
        val key = listOf(name, name + "s").firstOrNull { inner?.has(it) == true && !inner.isNull(it) }
        return (if (key != null) inner!!.optInt(key, -1) else card.optInt(flat, -1)).takeIf { it >= 0 }
    }

    /**
     * A title from any of Libby's records: a loan, a hold, a search hit or the catalog's own record. The id falls back to
     * the reserve id; the year is read from the date as Libby writes it ("03/31/2020"), else from the ISO one.
     */
    fun info(o: JSONObject): TitleInfo {
        val formats = list(o.optJSONArray("formats"))
        val series = o.optJSONObject("detailedSeries")
        return TitleInfo(
            id = str(o, "id", "titleId", "reserveId"),
            title = str(o, "title", "sortTitle"),
            author = str(o, "firstCreatorName").ifBlank { o.optJSONArray("creators")?.optJSONObject(0)?.let { str(it, "name") } ?: "" },
            coverUrl = cover(o.optJSONObject("covers")),
            kind = o.optJSONObject("type")?.let { str(it, "id") } ?: "",
            formats = formats.map { Format(str(it, "id"), str(it, "name"), it.optBoolean("isLockedIn"), it.optLong("fileSize", 0L).coerceAtLeast(0L)) },
            formatLocked = o.optBoolean("isFormatLockedIn"),
            subtitle = str(o, "subtitle"),
            series = series?.let { str(it, "seriesName") }?.ifBlank { null } ?: str(o, "series"),
            seriesOrder = series?.let { str(it, "readingOrder") } ?: "",
            year = year(str(o, "publishDateText")) ?: year(str(o, "publishDate")) ?: "",
            stars = o.optDouble("starRating", 0.0).takeIf { it.isFinite() && it > 0 } ?: 0.0,
            starCount = o.optInt("starRatingCount").coerceAtLeast(0),
            subjects = names(o.optJSONArray("subjects")),
            languages = names(o.optJSONArray("languages")),
            publisher = listOf("publisher", "publisherAccount").firstNotNullOfOrNull { k -> o.optJSONObject(k)?.let { str(it, "name") }?.ifBlank { null } } ?: "",
            isbn = isbn(formats),
            description = plain(str(o, "description")),
            owned = if (o.has("isOwned") && !o.isNull("isOwned")) o.optBoolean("isOwned") else null,
            preRelease = o.optBoolean("isPreReleaseTitle"),
            releaseDate = str(o, "estimatedReleaseDate").take(10).takeIf { DATE.matches(it) } ?: "",
        )
    }

    /** A search hit: the title and what the library has of it. A hold is offered only where Libby says one is taken. */
    fun hit(h: JSONObject): Hit = Hit(info(h), h.optBoolean("isAvailable"), h.optBoolean("isHoldable"), h.optInt("ownedCopies"),
        h.optInt("availableCopies"), h.optInt("holdsCount"), h.optInt("estimatedWaitDays"), h.optInt("luckyDayAvailableCopies").coerceAtLeast(0))

    /**
     * One page of a library's catalog (thunder's libraries/{key}/media), searched with [filters]. Its links name the next
     * page while there is one ("next"); the last page's links leave it out (both seen live, 2026-09-23).
     */
    fun searchPage(body: String, page: Int, perPage: Int, filters: SearchFilters = SearchFilters()): SearchPage {
        val o = JSONObject(body)
        val hits = list(o.optJSONArray("items")).map { hit(it) }
        val next = o.optJSONObject("links")?.let { it.has("next") && !it.isNull("next") }
        return SearchPage(hits, o.optInt("totalItems", hits.size), page, perPage, next, filters)
    }

    /**
     * A library's subjects, from a catalog page's facets ({ facets: { subjects: { items: [{ id: "77", name: "Romance",
     * totalItems: 4961 }] } } }, seen live), in the catalog's order; none when the page has no such facet.
     */
    fun subjects(body: String): List<Subject> =
        list(JSONObject(body).optJSONObject("facets")?.optJSONObject("subjects")?.optJSONArray("items"))
            .map { Subject(str(it, "id"), str(it, "name").trim(), it.optInt("totalItems").coerceAtLeast(0)) }
            .filter { it.id.isNotBlank() && it.name.isNotBlank() }.distinctBy { it.id }

    /**
     * The catalog's live numbers (thunder's media/availability), keyed by title id. Read in the one shape seen live on
     * 2026-09-23: { items: [...] } with an entry for each title asked about, its id as text, and a null entry for a
     * title the library does not own, which is skipped. Each entry is filed under the id it carries itself, never by
     * its place in the list. Any other shape reads as no answer (a body that is not an object throws; the caller takes
     * that as none).
     */
    fun availability(body: String): Map<String, Availability> {
        val byId = LinkedHashMap<String, Availability>()
        for (a in list(JSONObject(body).optJSONArray("items"))) {
            val id = str(a, "id")
            if (id.isBlank()) continue
            val owned = if (a.has("isOwned") && !a.isNull("isOwned")) a.optBoolean("isOwned") else null
            byId[id] = Availability(id, a.optBoolean("isAvailable"), a.optInt("availableCopies"), a.optInt("ownedCopies"),
                a.optInt("luckyDayAvailableCopies").coerceAtLeast(0), a.optInt("holdsCount"), a.optInt("estimatedWaitDays"),
                a.optBoolean("isHoldable"), owned)
        }
        return byId
    }

    /**
     * Libby's HTML (a description) as plain text: paragraphs and line breaks kept as new lines, every tag dropped, the
     * character references read ("&amp;", "&#8217;"), and runs of spaces closed up.
     */
    fun plain(html: String): String {
        if (html.isBlank()) return ""
        val broken = html.replace(Regex("(?i)<br\\s*/?>"), "\n").replace(Regex("(?i)</?(p|div|li|ul|ol|h[1-6]|blockquote)\\b[^>]*>"), "\n")
        val text = unescape(broken.replace(Regex("<[^>]*>"), ""))
        return text.lines().joinToString("\n") { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /** Character references, read in one pass (so "&amp;lt;" stays "&lt;"); a name this does not know is left as written. */
    private fun unescape(s: String): String = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});").replace(s) { m ->
        val r = m.groupValues[1]
        val code = when {
            r.startsWith("#x") || r.startsWith("#X") -> r.drop(2).toIntOrNull(16)
            r.startsWith("#") -> r.drop(1).toIntOrNull()
            else -> NAMED[r]
        }
        if (code != null && Character.isValidCodePoint(code) && code != 0) String(Character.toChars(code)) else m.value
    }

    private val NAMED = mapOf("amp" to 38, "lt" to 60, "gt" to 62, "quot" to 34, "apos" to 39, "nbsp" to 160, "rsquo" to 8217, "lsquo" to 8216,
        "rdquo" to 8221, "ldquo" to 8220, "ndash" to 8211, "mdash" to 8212, "hellip" to 8230, "eacute" to 233, "copy" to 169)
    private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")

    /** The year in a date as Libby writes it, "03/31/2020" or "2020-03-31T00:00:00Z"; null when there is none. */
    private fun year(s: String): String? = Regex("(?<!\\d)(1[5-9]|20)\\d\\d(?!\\d)").find(s)?.value

    /** The ISBN, from a DRM-free format when one names it, else the first format that does. */
    private fun isbn(formats: List<JSONObject>): String {
        for (f in formats.sortedBy { if (str(it, "id") in Format.DOWNLOADABLE) 0 else 1 }) {
            str(f, "isbn").takeIf { it.isNotBlank() }?.let { return it }
            list(f.optJSONArray("identifiers")).firstOrNull { str(it, "type").equals("ISBN", true) }?.let { str(it, "value") }?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return ""
    }

    /** The names in a list of { id, name } (subjects, languages). */
    private fun names(a: JSONArray?): List<String> = list(a).map { str(it, "name") }.filter { it.isNotBlank() }.distinct()

    /** The widest of the medium covers, 300 wide when there is one: enough for a shelf thumbnail, small to fetch. */
    private fun cover(c: JSONObject?): String {
        if (c == null) return ""
        for (k in listOf("cover300Wide", "cover510Wide", "cover150Wide")) c.optJSONObject(k)?.let { str(it, "href") }?.takeIf { it.isNotBlank() }?.let { return it }
        return ""
    }

    /**
     * A loan's end: an ISO instant, or a date alone, which runs to the end of that day where the reader is. 0 when
     * there is none or it will not parse.
     */
    fun expiry(s: String, zone: ZoneId = ZoneId.systemDefault()): Long {
        if (s.isBlank()) return 0L
        return try { Instant.parse(s).toEpochMilli() } catch (_: Exception) {
            try { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() } catch (_: Exception) {
                try { LocalDate.parse(s.take(10)).atTime(LocalTime.MAX).atZone(zone).toInstant().toEpochMilli() } catch (_: Exception) { 0L }
            }
        }
    }

    /**
     * When something starts (a loan's renewableOn): an ISO instant, or a date alone, which starts at the beginning of
     * that day where the reader is (not its end, as a loan's [expiry] does). 0 when there is none or it will not parse.
     * Not seen live yet (no renewal has been asked of Libby by this reader), so every shape is taken.
     */
    fun startOf(s: String, zone: ZoneId = ZoneId.systemDefault()): Long {
        val t = s.trim()
        if (t.isEmpty()) return 0L
        t.toLongOrNull()?.let { n -> return if (n <= 0) 0L else if (n < 100_000_000_000L) n * 1000 else n }     // epoch seconds or ms
        return try { Instant.parse(t).toEpochMilli() } catch (_: Exception) {
            try { java.time.OffsetDateTime.parse(t).toInstant().toEpochMilli() } catch (_: Exception) {
                try { java.time.LocalDateTime.parse(t).atZone(zone).toInstant().toEpochMilli() } catch (_: Exception) {
                    try { LocalDate.parse(t.take(10)).atStartOfDay(zone).toInstant().toEpochMilli() } catch (_: Exception) { 0L }
                }
            }
        }
    }

    /** The first of [keys] present as text (numbers too: ids come as either). */
    private fun str(o: JSONObject, vararg keys: String): String {
        for (k in keys) if (o.has(k) && !o.isNull(k)) return o.opt(k).toString()
        return ""
    }

    private fun list(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}
