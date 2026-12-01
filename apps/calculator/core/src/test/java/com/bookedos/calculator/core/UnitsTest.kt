// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.math.BigDecimal
import java.math.MathContext

/**
 * R6: a test per unit against its source value. The expected values are typed here from the sources (NIST SP 811
 * Appendix B.9 and B.8, the UK Weights and Measures Act 1985, SI and IEC prefixes), independently of the registry,
 * which builds its factors from definitions. "=" marks an exact value; "~" a value printed to 7 significant digits.
 */
@RunWith(Parameterized::class)
class UnitSourceTest(private val id: String, private val expected: String) {
    companion object {
        /** one unit in the base unit of its category (m, m², m³, kg, m/s, s, B, Pa, J, W, deg, mL) */
        val SOURCE = mapOf(
            "in" to "=0.0254", "ft" to "=0.3048", "yd" to "=0.9144", "mi" to "=1609.344", "nmi" to "=1852",
            "mm" to "=0.001", "cm" to "=0.01", "m" to "=1", "km" to "=1000",
            "in2" to "=0.00064516", "ft2" to "=0.09290304", "yd2" to "=0.83612736", "acre" to "=4046.8564224",
            "mi2" to "=2589988.110336", "cm2" to "=0.0001", "m2" to "=1", "ha" to "=10000", "km2" to "=1000000",
            "floz_us" to "~2.957353E-05", "pt_us" to "~4.731765E-04", "qt_us" to "~9.463529E-04", "gal_us" to "=0.003785411784",
            "floz_imp" to "~2.841306E-05", "pt_imp" to "=0.00056826125", "qt_imp" to "=0.0011365225", "gal_imp" to "=0.00454609",
            "in3" to "=0.000016387064", "ft3" to "~2.831685E-02", "yd3" to "~7.645549E-01",
            "ml" to "=0.000001", "l" to "=0.001", "m3" to "=1",
            "oz" to "~2.834952E-02", "lb" to "=0.45359237", "ton_us" to "~9.071847E+02", "st" to "=6.35029318",
            "ton_imp" to "~1.016047E+03", "ozt" to "~3.110348E-02", "mg" to "=0.000001", "g" to "=0.001", "kg" to "=1", "t" to "=1000",
            "mph" to "=0.44704", "fps" to "=0.3048", "kn" to "~5.144444E-01", "kmh" to "~2.777778E-01", "ms" to "=1",
            "msec" to "=0.001", "s" to "=1", "min" to "=60", "h" to "=3600", "d" to "=86400", "wk" to "=604800", "yr" to "=31536000",
            "bit" to "=0.125", "B" to "=1", "kB" to "=1000", "MB" to "=1000000", "GB" to "=1000000000", "TB" to "=1000000000000",
            "kbit" to "=125", "Mbit" to "=125000", "Gbit" to "=125000000",
            "KiB" to "=1024", "MiB" to "=1048576", "GiB" to "=1073741824", "TiB" to "=1099511627776",
            "psi" to "~6.894757E+03", "inhg" to "~3.386389E+03", "atm" to "=101325", "mmhg" to "~1.333224E+02",
            "bar" to "=100000", "kpa" to "=1000", "hpa" to "=100", "pa" to "=1",
            "btu" to "~1.055056E+03", "ftlbf" to "~1.355818E+00", "kcal" to "=4184", "cal" to "=4.184", "j" to "=1",
            "kj" to "=1000", "wh" to "=3600", "kwh" to "=3600000",
            "hp" to "~7.456999E+02", "btuh" to "~2.930711E-01", "w" to "=1", "kw" to "=1000", "ps" to "~7.354988E+02",
            "deg" to "=1", "rad" to "~5.729578E+01", "grad" to "=0.9", "arcmin" to "~1.666667E-02", "arcsec" to "~2.777778E-04", "turn" to "=360",
            "cup_us" to "~2.365882E+02", "tbsp_us" to "~1.478676E+01", "tsp_us" to "~4.928922E+00", "floz_cook" to "~2.957353E+01",
            "cup_metric" to "=250", "ml_cook" to "=1", "l_cook" to "=1000",
        )

        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun units(): List<Array<Any>> = UnitConversions.all
            .filter { it.category != Category.TEMPERATURE && it.category != Category.FUEL }
            .map { arrayOf(it.id as Any, (SOURCE[it.id] ?: "missing") as Any) }
    }

    @Test fun matchesItsSource() {
        val u = UnitConversions.unit(id)
        val base = UnitConversions.all.first { it.category == u.category && it.transform == Transform.Linear(Rational.ONE) }
        val got = UnitConversions.convert(BigDecimal.ONE, u, base).v
        when (expected[0]) {
            '=' -> assertEquals(id, 0, got.compareTo(BigDecimal(expected.substring(1))))
            '~' -> assertEquals(id, 0, got.round(MathContext(7)).compareTo(BigDecimal(expected.substring(1))))
            else -> throw AssertionError("$id has no source value in the test table")
        }
    }
}

/** Temperature (affine) and fuel economy (reciprocal) against their sources, and the registry's rules. */
class UnitsTest {
    private fun conv(x: String, from: String, to: String) = UnitConversions.convert(BigDecimal(x), UnitConversions.unit(from), UnitConversions.unit(to))
    private fun same(expected: String, n: Num) = assertEquals(expected, 0, n.v.compareTo(BigDecimal(expected)))

    @Test fun temperatureAgainstNist() {
        same("0", conv("32", "f", "c")); assertTrue(conv("32", "f", "c").exact)
        same("100", conv("212", "f", "c"))
        same("-40", conv("-40", "f", "c"))
        same("37", conv("98.6", "f", "c"))
        same("-459.67", conv("0", "k", "f"))
        same("273.15", conv("0", "c", "k"))
        same("68", conv("20", "c", "f"))
    }

    @Test fun belowAbsoluteZeroIsRefused() {
        val m = try { conv("-500", "f", "c"); "" } catch (e: CalcError) { e.message }
        assertEquals(UnitConversions.BELOW_ABSOLUTE_ZERO, m)
    }

    @Test fun fuelEconomyUsesR6Constants() {
        assertEquals("235.214583", conv("1", "mpg_us", "l100").v.round(MathContext(9)).toPlainString())
        assertEquals("282.480936", conv("1", "mpg_imp", "l100").v.round(MathContext(9)).toPlainString())
        assertEquals("9.40858333", conv("25", "mpg_us", "l100").v.round(MathContext(9)).toPlainString())
        same("25", conv("4", "l100", "kml"))
        // imperial to US mpg: the gallon ratio 3.785411784 / 4.54609
        assertEquals("0.832674185", conv("1", "mpg_imp", "mpg_us").v.round(MathContext(9)).toPlainString())
    }

    @Test fun zeroFuelEconomyIsRefused() {
        val m = try { conv("0", "mpg_us", "l100"); "" } catch (e: CalcError) { e.message }
        assertEquals(UnitConversions.ZERO_FUEL, m)
        val k = try { conv("0", "l100", "mpg_us"); "" } catch (e: CalcError) { e.message }
        assertEquals(UnitConversions.ZERO_FUEL, k)
    }

    @Test fun exactWhereTheDefinitionsAre() {
        assertTrue(conv("1", "mi", "km").exact); same("1.609344", conv("1", "mi", "km"))
        assertTrue(conv("1", "gal_us", "l").exact); same("3.785411784", conv("1", "gal_us", "l"))
        assertTrue(conv("90", "deg", "grad").exact); same("100", conv("90", "deg", "grad"))
        assertFalse("through pi", conv("180", "deg", "rad").exact)
        assertEquals("3.141592653589793238462643383279503", conv("180", "deg", "rad").v.toPlainString())
        assertFalse("1/3 does not terminate", conv("1", "ft", "yd").exact)
    }

    @Test fun usAndImperialGallonsAreSeparate() {
        assertNotEquals(UnitConversions.unit("gal_us").transform, UnitConversions.unit("gal_imp").transform)
        same("1.20094992550485", conv("1", "gal_imp", "gal_us").v.round(MathContext(15)).let { Num(it, false) })
    }

    @Test fun decimalAndBinaryDataAreSeparate() {
        same("1.024", conv("1", "KiB", "kB"))
        assertEquals(Region.DECIMAL, UnitConversions.unit("MB").region)
        assertEquals(Region.BINARY, UnitConversions.unit("MiB").region)
    }

    @Test fun everyCategoryIsFilledAndImperialComesFirst() {
        for (c in Category.values()) {
            val us = UnitConversions.units(c)
            assertTrue(c.title, us.size >= 3)
            val firstMetric = us.indexOfFirst { it.region == Region.METRIC }
            val lastImperial = us.indexOfLast { it.region == Region.US || it.region == Region.IMPERIAL || it.region == Region.US_IMPERIAL }
            if (firstMetric >= 0 && lastImperial >= 0) assertTrue(c.title, lastImperial < firstMetric)
        }
    }

    @Test fun cookingIsUsCustomaryAndMetricVolumesOnly() {
        for (u in UnitConversions.units(Category.COOKING)) assertTrue(u.id, u.region == Region.US || u.region == Region.METRIC)
        assertTrue(UnitConversions.units(Category.COOKING).none { it.name.contains("gram") || it.name.contains("ounce") && !it.name.contains("fluid") })
        same("250", conv("1", "cup_metric", "ml_cook"))
    }

    @Test fun everyUnitHasASourceAndAName() {
        for (u in UnitConversions.all) {
            assertTrue(u.id, u.name.isNotBlank() && u.source.isNotBlank() && u.symbol.isNotBlank())
            assertFalse(u.id, u.source.contains('\u2014'))
        }
        // every registry unit is in the source table or covered here (temperature and fuel above)
        val tested = UnitSourceTest.SOURCE.keys + setOf("f", "c", "k", "mpg_us", "mpg_imp", "kml", "l100")
        assertEquals(emptySet<String>(), UnitConversions.all.map { it.id }.toSet() - tested)
    }
}
