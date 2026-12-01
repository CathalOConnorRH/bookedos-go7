// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

/**
 * A place: a town found by search, or "Here" (a town guessed from the internet address and confirmed by the person,
 * always marked Approximate). Its id comes from its rounded coordinates, so the same town is never kept twice.
 */
data class Place(
    val id: String, val name: String, val region: String, val country: String, val countryCode: String,
    val lat: Double, val lon: Double, val zone: String? = null, val here: Boolean = false,
) {
    val us: Boolean get() = countryCode.equals("US", ignoreCase = true)

    /** "Ohio, United States"; Here: "Approximate". */
    val subtitle: String get() = if (here) "Approximate" else listOf(region, country).filter { it.isNotEmpty() }.joinToString(", ")

    fun toMap(): Map<String, Any?> = linkedMapOf("id" to id, "name" to name, "region" to region, "country" to country,
        "cc" to countryCode, "lat" to lat, "lon" to lon, "zone" to zone, "here" to here)

    companion object {
        const val HERE_ID = "here"

        fun idFor(lat: Double, lon: Double) = "p:${Policy.coord(lat)},${Policy.coord(lon)}"

        fun of(f: OpenMeteo.Found) = Place(idFor(f.lat, f.lon), f.name, f.region, f.country, f.countryCode, f.lat, f.lon, f.zone)

        fun here(g: IpApi.Guess) = Place(HERE_ID, g.city, g.region, g.country, g.countryCode, g.lat, g.lon, g.zone, here = true)

        fun fromMap(m: Map<String, Any?>): Place? {
            val id = m.str("id") ?: return null; val name = m.str("name") ?: return null
            val lat = m.num("lat") ?: return null; val lon = m.num("lon") ?: return null
            return Place(id, name, m.str("region") ?: "", m.str("country") ?: "", m.str("cc") ?: "", lat, lon, m.str("zone"), m["here"] == true)
        }
    }
}

/** Which place a widget shows: a fixed one, or whichever is the default ([placeId] null). */
data class WidgetBinding(val widgetId: Int, val placeId: String?)

/**
 * The saved places: "Here" first when there is one, then the saved towns in the person's order; up to 10 in all.
 * Every change returns a new list (nothing is changed in place).
 */
data class PlaceList(val places: List<Place> = emptyList(), val defaultId: String? = null) {
    enum class Added { ADDED, ALREADY_THERE, FULL }

    val default: Place? get() = places.firstOrNull { it.id == defaultId } ?: places.firstOrNull()
    val here: Place? get() = places.firstOrNull { it.here }
    val isEmpty: Boolean get() = places.isEmpty()

    operator fun get(id: String?): Place? = places.firstOrNull { it.id == id }

    /** [p] at the end; the first place becomes the default. */
    fun add(p: Place): Pair<PlaceList, Added> {
        if (places.any { it.id == p.id }) return this to Added.ALREADY_THERE
        if (places.size >= Policy.MAX_PLACES) return this to Added.FULL
        val list = places + p
        return PlaceList(list, defaultId ?: p.id) to Added.ADDED
    }

    /** A confirmed guess becomes Here (first in the list), replacing the earlier Here. */
    fun setHere(p: Place): Pair<PlaceList, Added> {
        val rest = places.filter { !it.here }
        if (rest.size >= Policy.MAX_PLACES) return this to Added.FULL
        val h = p.copy(id = Place.HERE_ID, here = true)
        return PlaceList(listOf(h) + rest, defaultId ?: h.id) to Added.ADDED
    }

    fun makeDefault(id: String): PlaceList = if (this[id] != null) copy(defaultId = id) else this

    /** Saved places move among themselves; Here stays first. */
    fun moveUp(id: String): PlaceList = move(id, -1)
    fun moveDown(id: String): PlaceList = move(id, 1)

    fun canMoveUp(id: String): Boolean = move(id, -1) != this
    fun canMoveDown(id: String): Boolean = move(id, 1) != this

    private fun move(id: String, by: Int): PlaceList {
        val i = places.indexOfFirst { it.id == id }
        if (i < 0 || places[i].here) return this
        val j = i + by
        if (j !in places.indices || places[j].here) return this
        val l = places.toMutableList(); val t = l[i]; l[i] = l[j]; l[j] = t
        return copy(places = l)
    }

    /** Without [id]; the default passes to the first place left. */
    fun remove(id: String): PlaceList {
        val l = places.filter { it.id != id }
        val d = if (defaultId == id || l.none { it.id == defaultId }) l.firstOrNull()?.id else defaultId
        return PlaceList(l, d)
    }

    /** The place a widget shows now; null when its fixed place was removed (it then says "Choose a place"). */
    fun resolve(b: WidgetBinding): Place? = if (b.placeId == null) default else this[b.placeId]

    /** The widgets that lose their place when [id] goes: fixed to it, or following the default when nothing would be left. */
    fun affected(id: String, bindings: Collection<WidgetBinding>): List<WidgetBinding> {
        val after = remove(id)
        return bindings.filter { b -> b.placeId == id || (b.placeId == null && resolve(b)?.id == id && after.resolve(b) == null) }
    }

    fun encode(): String = Json.write(linkedMapOf("default" to defaultId, "places" to places.map { it.toMap() }))

    companion object {
        fun decode(text: String?): PlaceList {
            if (text.isNullOrBlank()) return PlaceList()
            val o = runCatching { Json.obj(text) }.getOrNull() ?: return PlaceList()
            @Suppress("UNCHECKED_CAST")
            val l = (o.listOrNull("places") ?: emptyList()).mapNotNull { (it as? Map<String, Any?>)?.let(Place::fromMap) }
                .distinctBy { it.id }.take(Policy.MAX_PLACES)
            val here = l.filter { it.here }.take(1)
            val ordered = here + l.filter { !it.here }
            val d = o.str("default")?.takeIf { id -> ordered.any { it.id == id } } ?: ordered.firstOrNull()?.id
            return PlaceList(ordered, d)
        }

        fun encodeBindings(b: Collection<WidgetBinding>): String =
            Json.write(b.map { linkedMapOf("w" to it.widgetId, "p" to it.placeId) })

        fun decodeBindings(text: String?): List<WidgetBinding> {
            if (text.isNullOrBlank()) return emptyList()
            @Suppress("UNCHECKED_CAST")
            return (runCatching { Json.parse(text) }.getOrNull() as? List<Any?> ?: return emptyList()).mapNotNull {
                val m = it as? Map<String, Any?> ?: return@mapNotNull null
                WidgetBinding(m.num("w")?.toInt() ?: return@mapNotNull null, m.str("p"))
            }.distinctBy { it.widgetId }
        }
    }
}

/**
 * A search for a place (agreed file, point G): no country selector. A five digit number is tried as a US ZIP code
 * first, then anywhere; anything else is searched by name. Results name their region and country.
 */
object Search {
    private val ZIP = Regex("^\\s*(\\d{5})(?:[-\\s]?\\d{4})?\\s*$")

    /**
     * The five digit ZIP code in [q], also from a ZIP+4 ("14850-1234", "148501234", 2026-11-18): the forecast and the
     * search work by the ZIP code; the last four digits name a block of addresses, which no free service places.
     */
    fun zip5(q: String): String? = ZIP.find(q)?.groupValues?.get(1)

    fun isZip(q: String): Boolean = zip5(q) != null

    /** The requests to try in order; the first with results wins. */
    fun urls(q: String): List<String> = zip5(q)?.let { z -> listOf(OpenMeteo.geocodeUrl(z, "US"), OpenMeteo.geocodeUrl(z)) }
        ?: listOf(OpenMeteo.geocodeUrl(q))

    /** A query worth sending: two characters at least (a ZIP code or a town's start). */
    fun usable(q: String): Boolean = q.trim().length >= 2
}

/**
 * The smaller towns round a ZIP code (2026-11-18: "if they put in a regular zip code they can select the smaller
 * sub town"): US places of 500 people or more (GeoNames cities500, built in as assets/us_towns.tsv by
 * tools/weather/make_towns.py), offline, by distance from the ZIP code's own place.
 */
object Towns {
    /**
     * A place on the map: [kind] 1 is a named neighborhood inside a city, 0 a town, village or hamlet. [post]: it has its
     * own ZIP code, so it is a place people name (a village such as Etna, New York) even where no population is given.
     */
    data class Town(val name: String, val state: String, val lat: Double, val lon: Double, val population: Long, val kind: Int = 0, val post: Boolean = false) {
        /** A town people know: counted people or a post office of its own. Named first on the map and in the list. */
        val known: Boolean get() = population > 0 || post
    }

    fun parse(text: String): List<Town> {
        val states = HashMap<String, String>()
        return text.lineSequence().filter { it.isNotEmpty() && it[0] != '#' }.mapNotNull { l ->
            val f = l.split('\t'); if (f.size < 5) return@mapNotNull null
            Town(f[0], states.getOrPut(f[1]) { f[1] }, f[2].toDoubleOrNull() ?: return@mapNotNull null, f[3].toDoubleOrNull() ?: return@mapNotNull null,
                f[4].toLongOrNull() ?: 0, f.getOrNull(5)?.toIntOrNull() ?: 0, f.getOrNull(6) == "1")
        }.toList()
    }

    /** Kilometres between two points (haversine). */
    fun km(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val r = 6371.0; val dLat = Math.toRadians(bLat - aLat); val dLon = Math.toRadians(bLon - aLon)
        val h = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(aLat)) * Math.cos(Math.toRadians(bLat)) * Math.sin(dLon / 2).let { it * it }
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(h)))
    }

    /** Towns within [radiusKm] of a point, nearest first, leaving out [except] (the ZIP code's own place). */
    fun near(all: List<Town>, lat: Double, lon: Double, except: String, radiusKm: Double = 16.0, limit: Int = 8): List<Pair<Town, Double>> =
        all.asSequence().map { it to km(lat, lon, it.lat, it.lon) }.filter { (t, d) -> d <= radiusKm && !t.name.equals(except, ignoreCase = true) }
            .sortedBy { it.second }.take(limit).toList()
}
