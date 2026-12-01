// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import java.time.OffsetDateTime

/** api.weather.gov, the US National Weather Service: active alerts for a point (US places only). */
object Nws {
    const val BASE = "https://api.weather.gov"

    fun pointsUrl(lat: Double, lon: Double) = "$BASE/points/${Policy.coord(lat)},${Policy.coord(lon)}"
    fun alertsUrl(lat: Double, lon: Double) = "$BASE/alerts/active?point=${Policy.coord(lat)},${Policy.coord(lon)}"

    data class Alert(
        val id: String, val event: String, val headline: String, val severity: String,
        val effective: Long?, val expires: Long?, val ends: Long?, val description: String, val instruction: String,
        val area: String, val sender: String,
    ) {
        /** When it stops applying: its end when given, else when the message expires. */
        val until: Long? get() = ends ?: expires

        fun activeAt(now: Long): Boolean = until?.let { now < it } ?: true
    }

    /**
     * The alerts of a GeoJSON FeatureCollection, most severe first. A body that is not a collection throws: a failed
     * check is never read as "no alerts".
     */
    fun parseAlerts(text: String): List<Alert> {
        val o = Json.obj(text)
        val features = o.listOrNull("features") ?: throw ForecastError("not an alert list")
        return features.mapNotNull { f ->
            @Suppress("UNCHECKED_CAST") val p = (f as? Map<String, Any?>)?.objOrNull("properties") ?: return@mapNotNull null
            if (p.str("status")?.let { it != "Actual" } == true) return@mapNotNull null
            if (p.str("messageType") == "Cancel") return@mapNotNull null
            val event = p.str("event") ?: return@mapNotNull null
            Alert(p.str("id") ?: event, event, p.str("headline") ?: event, p.str("severity") ?: "Unknown",
                time(p.str("effective") ?: p.str("onset")), time(p.str("expires")), time(p.str("ends")),
                p.str("description") ?: "", p.str("instruction") ?: "", p.str("areaDesc") ?: "", p.str("senderName") ?: "")
        }.distinctBy { it.id }.sortedBy { SEVERITY.indexOf(it.severity).let { i -> if (i < 0) SEVERITY.size else i } }
    }

    private val SEVERITY = listOf("Extreme", "Severe", "Moderate", "Minor", "Unknown")

    /** True when /points knows the place (a US forecast office covers it). */
    fun parsePoints(text: String): Boolean {
        val o = Json.obj(text)
        return o.objOrNull("properties")?.str("gridId") != null || o.objOrNull("properties")?.str("forecast") != null
    }

    private fun time(s: String?): Long? = s?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
}

/** ipapi.co/json/: a town guessed from the internet address, only on the person's tap. The address itself is not kept. */
object IpApi {
    const val URL = "https://ipapi.co/json/"

    data class Guess(val city: String, val region: String, val countryCode: String, val country: String,
                     val lat: Double, val lon: Double, val zone: String?) {
        /** "Springfield, Ohio, US. Use it?" */
        val question: String get() = listOf(city, region, countryCode).filter { it.isNotEmpty() }.joinToString(", ") + ". Use it?"
    }

    /** The guess, or null when the service failed or gave no usable town (an error answer, coordinates out of range). */
    fun parse(text: String): Guess? {
        val o = runCatching { Json.obj(text) }.getOrNull() ?: return null
        if (o["error"] == true) return null
        val lat = o.num("latitude") ?: return null
        val lon = o.num("longitude") ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return null
        val city = o.str("city") ?: return null
        return Guess(city, o.str("region") ?: "", o.str("country_code") ?: o.str("country") ?: "",
            o.str("country_name") ?: "", lat, lon, o.str("timezone"))
    }
}
