// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.model

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The world-clock cities: every zone the platform knows by a city name ("America/Los_Angeles" is Los Angeles,
 * in America). The zone database is the one the system itself keeps its time by, so an entry here is always a
 * place the device can tell the time in, and daylight saving comes with it.
 */
object Cities {

    data class City(val zone: String, val name: String, val region: String, val population: Long = 0)

    /**
     * A world clock as it is kept in the store: the city's own name and region with its zone, "Philadelphia|America/
     * New_York|Pennsylvania, United States". Clocks added before 2026-11-18 are a bare zone id and read as before.
     */
    data class Entry(val name: String, val zone: String, val region: String) {
        val key: String get() = "$name|$zone|$region"
    }

    fun entry(stored: String): Entry {
        val f = stored.split('|')
        return if (f.size >= 3) Entry(f[0], f[1], f[2]) else Entry(nameOf(stored), stored, regionOf(stored))
    }

    fun entry(c: City): Entry = Entry(c.name, c.zone, c.region)

    /**
     * Every city of 15,000 people or more (GeoNames cities15000, CC BY 4.0, built in as assets/cities.tsv by
     * tools/clock/make_cities.py), largest first, each with its state or province and country (2026-11-17: a typed city
     * such as Philadelphia could not be found before). Read once, on the first search.
     */
    @Volatile private var places: List<City>? = null
    /** Per city, its name and ascii name as words, " new york new york ", so a match is one contains(" " + typed). */
    @Volatile private var keys: List<String> = emptyList()
    @Volatile private var asciiNames: List<String> = emptyList()

    fun places(ctx: android.content.Context): List<City> = places ?: synchronized(this) {
        places ?: runCatching { ctx.assets.open("cities.tsv").bufferedReader().use { parse(it.readText()) } }
            .getOrElse { emptyList() }.also { places = it }
    }

    /** Reads cities.tsv: name, ascii name, region, country code, zone, population. */
    fun parse(text: String): List<City> {
        val out = ArrayList<City>(36000); val ascii = ArrayList<String>(36000); val key = ArrayList<String>(36000)
        val countries = HashMap<String, String>()
        for (line in text.lineSequence()) {
            if (line.isEmpty() || line[0] == '#') continue
            val f = line.split('\t')
            if (f.size < 6) continue
            val country = countries.getOrPut(f[3]) { java.util.Locale("", f[3]).getDisplayCountry(java.util.Locale.US).ifEmpty { f[3] } }
            out += City(f[4], f[0], listOf(f[2], country).filter { it.isNotEmpty() }.distinct().joinToString(", "), f[5].toLongOrNull() ?: 0)
            ascii += f[1].lowercase()
            key += " " + (wordsOf(f[0]) + wordsOf(f[1])).joinToString(" ") + " "
        }
        asciiNames = ascii; keys = key
        return out
    }

    /**
     * Cities for what is typed: "phil", "scranton", "springfield, ohio", "paris fr". The name has to start with
     * the text before a comma (or start one of its words); anything after the comma, or a last word that is not part
     * of the name, has to start a word of the state or country. The exact name first, then names that start with it,
     * then the largest. Falls back to the time zone cities if the list cannot be read.
     */
    fun searchPlaces(ctx: android.content.Context, query: String, limit: Int = 6): List<City> {
        val all = places(ctx)
        if (all.isEmpty()) return search(query, limit)
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val (namePart, regionPart) = if (',' in q) q.substringBefore(',').trim() to q.substringAfter(',').trim() else q to ""
        fun words(s: String) = wordsOf(s)
        fun nameMatch(c: City, i: Int, n: String): Boolean =
            (keys.getOrNull(i) ?: " ${c.name.lowercase()} ").contains(" " + words(n).joinToString(" "))
        fun regionMatch(c: City, r: String) = r.isEmpty() || words(r).all { w -> words(c.region).any { it.startsWith(w) } || (w.length in 2..3 && c.region.lowercase().split(", ").any { part -> abbrev(part) == w }) }
        val hits = ArrayList<Pair<City, Int>>()
        for ((i, c) in all.withIndex()) {
            if (nameMatch(c, i, namePart) && regionMatch(c, regionPart)) { hits += c to i; continue }
            // "scranton pa", "paris france": the last word may be the region
            if (regionPart.isEmpty() && ' ' in namePart) {
                val head = namePart.substringBeforeLast(' ').trim(); val tail = namePart.substringAfterLast(' ')
                if (nameMatch(c, i, head) && regionMatch(c, tail)) hits += c to i
            }
        }
        fun exact(c: City, i: Int) = c.name.lowercase() == namePart || asciiNames.getOrNull(i) == namePart
        fun starts(c: City, i: Int) = c.name.lowercase().startsWith(namePart) || (asciiNames.getOrNull(i) ?: "").startsWith(namePart)
        return hits.sortedWith(compareBy<Pair<City, Int>>({ !exact(it.first, it.second) }, { !starts(it.first, it.second) }, { -it.first.population }))
            .map { it.first }.distinctBy { it.name + "|" + it.region }.take(limit)
    }

    private fun wordsOf(s: String) = s.lowercase().split(' ', ',', '-', '.', '\'', '(', ')').filter { it.isNotEmpty() }

    /** "Pennsylvania" is "pa", "New South Wales" "nsw": US states by their postal code, others by initials. */
    private val US_STATES = mapOf("alabama" to "al", "alaska" to "ak", "arizona" to "az", "arkansas" to "ar", "california" to "ca",
        "colorado" to "co", "connecticut" to "ct", "delaware" to "de", "florida" to "fl", "georgia" to "ga", "hawaii" to "hi",
        "idaho" to "id", "illinois" to "il", "indiana" to "in", "iowa" to "ia", "kansas" to "ks", "kentucky" to "ky",
        "louisiana" to "la", "maine" to "me", "maryland" to "md", "massachusetts" to "ma", "michigan" to "mi",
        "minnesota" to "mn", "mississippi" to "ms", "missouri" to "mo", "montana" to "mt", "nebraska" to "ne", "nevada" to "nv",
        "new hampshire" to "nh", "new jersey" to "nj", "new mexico" to "nm", "new york" to "ny", "north carolina" to "nc",
        "north dakota" to "nd", "ohio" to "oh", "oklahoma" to "ok", "oregon" to "or", "pennsylvania" to "pa",
        "rhode island" to "ri", "south carolina" to "sc", "south dakota" to "sd", "tennessee" to "tn", "texas" to "tx",
        "utah" to "ut", "vermont" to "vt", "virginia" to "va", "washington" to "wa", "west virginia" to "wv",
        "wisconsin" to "wi", "wyoming" to "wy", "district of columbia" to "dc", "washington, d.c." to "dc",
        "united states" to "us", "united kingdom" to "uk")
    private fun abbrev(part: String): String = US_STATES[part] ?: part.split(' ').filter { it.isNotEmpty() }.joinToString("") { it.take(1) }

    private val REGIONS = setOf("Africa", "America", "Antarctica", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific")

    val all: List<City> by lazy {
        ZoneId.getAvailableZoneIds().asSequence()
            .filter { id -> id.substringBefore('/') in REGIONS && '/' in id }
            // old aliases kept in the zone database as abbreviations ("Australia/ACT", "Australia/NSW") are not cities
            .filterNot { id -> nameOf(id).let { n -> n.length <= 4 && n == n.uppercase() } }
            .map { id -> City(id, nameOf(id), regionOf(id)) }
            .distinctBy { it.name + "|" + it.region }
            .sortedBy { it.name }
            .toList()
    }

    /** "America/Argentina/Buenos_Aires" reads "Buenos Aires". */
    fun nameOf(zone: String): String = zone.substringAfterLast('/').replace('_', ' ')

    /** "America/Argentina/Buenos_Aires" is in "Argentina, America". */
    fun regionOf(zone: String): String = zone.split('/').dropLast(1).reversed().joinToString(", ") { it.replace('_', ' ') }

    /** Cities whose name or region starts a word with [query], names that start with it first. */
    fun search(query: String, limit: Int = 80): List<City> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return all.take(limit)
        fun wordStart(s: String) = s.lowercase().split(' ', ',', '-').any { it.startsWith(q) }
        return all.filter { wordStart(it.name) || wordStart(it.region) || it.name.lowercase().startsWith(q) }
            .sortedWith(compareBy({ !it.name.lowercase().startsWith(q) }, { it.name }))
            .take(limit)
    }

    /** The same, short, for a world clock's row: "+7 h", "-5 h 30 min", "Same time". */
    fun offsetShort(zone: String, now: Instant, here: ZoneId = ZoneId.systemDefault()): String {
        val diff = ZoneId.of(zone).rules.getOffset(now).totalSeconds - here.rules.getOffset(now).totalSeconds
        if (diff == 0) return "Same time"
        val m = kotlin.math.abs(diff) / 60
        val words = listOfNotNull((m / 60).takeIf { it > 0 }?.let { "$it h" }, (m % 60).takeIf { it > 0 }?.let { "$it min" }).joinToString(" ")
        return (if (diff > 0) "+" else "-") + words
    }

    /** How far [zone] is from here right now, in words: "3 h ahead", "5 h 30 min behind", "Same time". */
    fun offsetText(zone: String, now: Instant, here: ZoneId = ZoneId.systemDefault()): String {
        val there: ZoneOffset = ZoneId.of(zone).rules.getOffset(now)
        val mine: ZoneOffset = here.rules.getOffset(now)
        val diff = there.totalSeconds - mine.totalSeconds
        if (diff == 0) return "Same time"
        val m = kotlin.math.abs(diff) / 60
        val words = listOfNotNull((m / 60).takeIf { it > 0 }?.let { "$it h" }, (m % 60).takeIf { it > 0 }?.let { "$it min" }).joinToString(" ")
        return words + if (diff > 0) " ahead" else " behind"
    }
}
