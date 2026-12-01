// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import org.junit.Assert.assertTrue
import org.junit.Test

/** A real Open-Meteo answer for Springfield (2026-11-18), as the app asks for it. */
class RealAnswerTest {
    @Test fun parsesARealForecast() {
        val text = javaClass.getResource("/real-forecast-springfield.json")!!.readText()
        val f = OpenMeteo.parseForecast(text)
        assertTrue(f.toString().length > 10)
    }
}
