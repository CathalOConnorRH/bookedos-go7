// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import kotlin.math.roundToInt

/** Weather codes (WMO 4677, as Open-Meteo gives them) in plain words, and which line drawing shows them. */
object Wmo {
    /** The icon ids the app draws (24 unit line drawings, WeatherIcons.kt in the app). */
    enum class Icon { CLEAR_DAY, CLEAR_NIGHT, PARTLY_DAY, PARTLY_NIGHT, OVERCAST, FOG, DRIZZLE, RAIN, HEAVY_RAIN, SNOW, SLEET, THUNDER, WIND, LOCATION, NONE }

    fun words(code: Int?): String = when (code) {
        0 -> "Clear"
        1 -> "Mostly clear"
        2 -> "Partly cloudy"
        3 -> "Cloudy"
        45 -> "Fog"
        48 -> "Freezing fog"
        51 -> "Light drizzle"
        53 -> "Drizzle"
        55 -> "Heavy drizzle"
        56 -> "Light freezing drizzle"
        57 -> "Freezing drizzle"
        61 -> "Light rain"
        63 -> "Rain"
        65 -> "Heavy rain"
        66 -> "Light freezing rain"
        67 -> "Freezing rain"
        71 -> "Light snow"
        73 -> "Snow"
        75 -> "Heavy snow"
        77 -> "Snow grains"
        80 -> "Light showers"
        81 -> "Showers"
        82 -> "Heavy showers"
        85 -> "Snow showers"
        86 -> "Heavy snow showers"
        95 -> "Thunderstorm"
        96 -> "Thunderstorm, hail"
        99 -> "Thunderstorm, heavy hail"
        null -> "Not available"
        else -> "Not available"
    }

    /**
     * The drawing for [code]; clear and partly cloudy have a night form ([day] false). Overcast (3) is its own drawing,
     * not the partly cloudy one; an unknown code draws nothing ([Icon.NONE]): never a cloud that was not forecast.
     */
    fun icon(code: Int?, day: Boolean = true): Icon = when (code) {
        0, 1 -> if (day) Icon.CLEAR_DAY else Icon.CLEAR_NIGHT
        2 -> if (day) Icon.PARTLY_DAY else Icon.PARTLY_NIGHT
        3 -> Icon.OVERCAST
        45, 48 -> Icon.FOG
        51, 53, 55 -> Icon.DRIZZLE
        56, 57, 66, 67, 77 -> Icon.SLEET
        61, 63, 80, 81 -> Icon.RAIN
        65, 82 -> Icon.HEAVY_RAIN
        71, 73, 75, 85, 86 -> Icon.SNOW
        95, 96, 99 -> Icon.THUNDER
        else -> Icon.NONE
    }
}

/**
 * The person's units. US by default (°F, mph, inches, inHg, miles); Metric (°C, km/h, mm, hPa, km); Custom is any other
 * mix. Values arrive in base units (°C, km/h, mm, cm of snow, hPa, metres) and are turned here.
 */
data class Units(val temp: Temp = Temp.F, val wind: Wind = Wind.MPH, val rain: Rain = Rain.IN, val pressure: Pressure = Pressure.INHG) {
    enum class Temp(val label: String) { F("°F"), C("°C") }
    enum class Wind(val label: String) { MPH("mph"), KMH("km/h") }
    enum class Rain(val label: String) { IN("in"), MM("mm") }
    enum class Pressure(val label: String) { INHG("inHg"), HPA("hPa") }

    /** "US", "Metric" or "Custom". */
    val preset: String get() = when (this) { US -> "US"; METRIC -> "Metric"; else -> "Custom" }

    fun encode(): String = "${temp.name},${wind.name},${rain.name},${pressure.name}"

    // ------------------------------------------------------------------ numbers

    fun degrees(c: Double?): Int? = c?.let { (if (temp == Temp.F) it * 9 / 5 + 32 else it).roundToInt().let { r -> if (r == 0) 0 else r } }

    /** "29°" (the unit shown once on the page, as weather apps do). Missing: "--". */
    fun t(c: Double?): String = degrees(c)?.let { "$it°" } ?: "--"

    /** "29°F". */
    fun tFull(c: Double?): String = degrees(c)?.let { "$it${temp.label}" } ?: "Not available"

    fun speed(kmh: Double?): Int? = kmh?.let { (if (wind == Wind.MPH) it / 1.609344 else it).roundToInt() }

    /** "NW 12 mph", "Calm" under 1. */
    fun wind(kmh: Double?, fromDeg: Double?): String {
        val s = speed(kmh) ?: return "Not available"
        if (s < 1) return "Calm"
        return listOfNotNull(compass(fromDeg), "$s ${wind.label}").joinToString(" ")
    }

    /** "Gusts 25 mph", or "" when there are none worth saying. */
    fun gusts(kmh: Double?, sustained: Double?): String {
        val g = speed(kmh) ?: return ""
        val s = speed(sustained) ?: 0
        return if (g >= s + 5) "Gusts $g ${wind.label}" else ""
    }

    /** Rain in inches with two decimals ("0.25 in"), or whole millimetres ("6 mm"); nothing is "0 in". */
    fun rain(mm: Double?): String {
        val v = mm ?: return "Not available"
        return if (rain == Rain.IN) "%.2f in".format(v / 25.4) else if (v < 10 && v != Math.rint(v)) "%.1f mm".format(v) else "${v.roundToInt()} mm"
    }

    /** Snow from centimetres: "2.5 in" or "6 cm". */
    fun snow(cm: Double?): String {
        val v = cm ?: return "Not available"
        return if (rain == Rain.IN) "%.1f in".format(v / 2.54) else "%.1f cm".format(v)
    }

    /** "29.90 inHg" or "1013 hPa": the unit always said (an inch of pressure is not an inch of rain). */
    fun pressure(hpa: Double?): String {
        val v = hpa ?: return "Not available"
        return if (pressure == Pressure.INHG) "%.2f inHg".format(v / 33.8639) else "${v.roundToInt()} hPa"
    }

    /**
     * A day's total rain and melted snow, for the day sheet: "None" only for a known zero, "Less than 0.01 in" for a
     * trace, "Not available" when the provider gave nothing (never a zero for a missing value).
     */
    fun rainAmount(mm: Double?): String {
        val v = mm ?: return "Not available"
        return when {
            v <= 0.0 -> "None"
            rain == Rain.IN && v < 0.254 -> "Less than 0.01 in"
            rain == Rain.MM && v < 0.1 -> "Less than 0.1 mm"
            else -> rain(v)
        }
    }

    /** A day's snowfall depth, worded as [rainAmount]: "None", "Less than 0.1 in", "2.5 in", "Not available". */
    fun snowAmount(cm: Double?): String {
        val v = cm ?: return "Not available"
        return when {
            v <= 0.0 -> "None"
            rain == Rain.IN && v < 0.254 -> "Less than 0.1 in"
            rain == Rain.MM && v < 0.1 -> "Less than 0.1 cm"
            else -> snow(v)
        }
    }

    /** Visibility from metres: miles with mph, kilometres with km/h. */
    fun visibility(m: Double?): String {
        val v = m ?: return "Not available"
        return if (wind == Wind.MPH) { val mi = v / 1609.344; if (mi >= 10) "10+ mi" else if (mi < 3) "%.1f mi".format(mi) else "${mi.roundToInt()} mi" }
        else { val km = v / 1000; if (km >= 20) "20+ km" else if (km < 5) "%.1f km".format(km) else "${km.roundToInt()} km" }
    }

    companion object {
        val US = Units()
        val METRIC = Units(Temp.C, Wind.KMH, Rain.MM, Pressure.HPA)

        fun decode(s: String?): Units {
            val p = s?.split(',') ?: return US
            return runCatching { Units(Temp.valueOf(p[0]), Wind.valueOf(p[1]), Rain.valueOf(p[2]), Pressure.valueOf(p[3])) }.getOrDefault(US)
        }

        fun percent(p: Double?): String = p?.let { "${it.roundToInt()}%" } ?: "--"

        /** Wind comes from: "NW". */
        fun compass(deg: Double?): String? {
            val d = deg ?: return null
            val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
            return names[(((d % 360 + 360) % 360 + 22.5) / 45).toInt() % 8]
        }

        /** "3 Moderate" (UV index in plain words). */
        fun uv(u: Double?): String {
            val v = u?.roundToInt() ?: return "Not available"
            val w = when { v <= 2 -> "Low"; v <= 5 -> "Moderate"; v <= 7 -> "High"; v <= 10 -> "Very high"; else -> "Extreme" }
            return "$v $w"
        }

        /** "42 Good" (US AQI bands). */
        fun aqi(v: Int?): String {
            val a = v ?: return "Not available"
            val w = when { a <= 50 -> "Good"; a <= 100 -> "Moderate"; a <= 150 -> "Unhealthy for some"; a <= 200 -> "Unhealthy"; a <= 300 -> "Very unhealthy"; else -> "Hazardous" }
            return "$a $w"
        }
    }
}
