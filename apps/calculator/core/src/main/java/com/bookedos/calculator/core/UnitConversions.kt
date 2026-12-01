// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal

enum class Category(val title: String) {
    LENGTH("Length"), AREA("Area"), VOLUME("Volume"), MASS("Mass"), TEMPERATURE("Temperature"), SPEED("Speed"),
    TIME("Time"), DATA("Data"), PRESSURE("Pressure"), ENERGY("Energy"), POWER("Power"), FUEL("Fuel economy"),
    ANGLE("Angle"), COOKING("Cooking"),
}

enum class Region(val label: String) {
    US("US"), IMPERIAL("Imperial"), US_IMPERIAL("US and imperial"), METRIC("Metric"),
    DECIMAL("Decimal"), BINARY("Binary"), OTHER(""),
}

/** How a unit maps to its category's base unit. */
sealed class Transform {
    /** base = x * factor */
    data class Linear(val factor: Rational) : Transform()
    /** base = (x + offset) * factor (temperature) */
    data class Affine(val factor: Rational, val offset: Rational) : Transform()
    /** base = k / x (fuel economy: L/100 km from miles per gallon); 0 is rejected */
    data class Reciprocal(val k: Rational) : Transform()
}

/**
 * One unit of the registry: its full name, symbol, region, the source of its value and its transform. [approx] marks
 * a factor that is not exact (the radian's, through pi).
 */
data class Unit(
    val id: String, val name: String, val symbol: String, val category: Category, val region: Region,
    val source: String, val transform: Transform, val approx: Boolean = false,
) {
    fun toBase(x: Rational): Rational = when (val t = transform) {
        is Transform.Linear -> x * t.factor
        is Transform.Affine -> (x + t.offset) * t.factor
        is Transform.Reciprocal -> { if (x.signum() == 0) throw CalcError(UnitConversions.ZERO_FUEL); t.k / x }
    }

    fun fromBase(b: Rational): Rational = when (val t = transform) {
        is Transform.Linear -> b / t.factor
        is Transform.Affine -> b / t.factor - t.offset
        is Transform.Reciprocal -> { if (b.signum() == 0) throw CalcError(UnitConversions.ZERO_FUEL); t.k / b }
    }
}

/**
 * The finite unit registry (plan section 8, R6). Values from NIST SP 811 (2008) Appendix B, built here from their
 * exact definitions (1 in = 2.54 cm, 1 lb = 0.45359237 kg, 1 US gal = 231 in³, 1 imperial gal = 4.54609 L, standard
 * gravity 9.80665 m/s²), so the tests check each against NIST's printed value. Imperial and US units come first in
 * every category. Cooking is US customary and metric volumes only; volume to weight needs a density and is not
 * offered.
 */
object UnitConversions {
    const val ZERO_FUEL = "Fuel economy can't be 0"
    const val BELOW_ABSOLUTE_ZERO = "Below absolute zero"

    private fun r(s: String) = Rational.of(s)
    private fun lin(f: Rational) = Transform.Linear(f)

    // exact definitions the factors are built from
    private val IN = r("0.0254")
    private val FT = IN * r("12")
    private val YD = FT * r("3")
    private val MI = FT * r("5280")
    private val GAL_US = IN * IN * IN * r("231")
    private val GAL_IMP = r("0.00454609")
    private val LB = r("0.45359237")
    private val G0 = r("9.80665")
    private val LBF = LB * G0
    private val BTU = r("1055.05585262")
    private val FTLBF = FT * LBF
    private val MMHG = r("13.5951") * G0              // conventional millimetre of mercury, in Pa
    /** pi to 62 places: the radian is the one unit whose factor is not exact. */
    private val PI = r("3.14159265358979323846264338327950288419716939937510582097494459")
    private const val NIST = "NIST SP 811 B.9"

    val all: List<Unit> = listOf(
        // length, base metre
        Unit("in", "inch", "in", Category.LENGTH, Region.US_IMPERIAL, "$NIST: 1 in = 0.0254 m, exact", lin(IN)),
        Unit("ft", "foot", "ft", Category.LENGTH, Region.US_IMPERIAL, "$NIST: 12 in", lin(FT)),
        Unit("yd", "yard", "yd", Category.LENGTH, Region.US_IMPERIAL, "$NIST: 3 ft", lin(YD)),
        Unit("mi", "mile", "mi", Category.LENGTH, Region.US_IMPERIAL, "$NIST: 5,280 ft", lin(MI)),
        Unit("nmi", "nautical mile", "nmi", Category.LENGTH, Region.OTHER, "$NIST: 1,852 m, exact", lin(r("1852"))),
        Unit("mm", "millimeter", "mm", Category.LENGTH, Region.METRIC, "SI", lin(r("0.001"))),
        Unit("cm", "centimeter", "cm", Category.LENGTH, Region.METRIC, "SI", lin(r("0.01"))),
        Unit("m", "meter", "m", Category.LENGTH, Region.METRIC, "SI base unit", lin(Rational.ONE)),
        Unit("km", "kilometer", "km", Category.LENGTH, Region.METRIC, "SI", lin(r("1000"))),
        // area, base square metre
        Unit("in2", "square inch", "in²", Category.AREA, Region.US_IMPERIAL, "$NIST: (0.0254 m)²", lin(IN * IN)),
        Unit("ft2", "square foot", "ft²", Category.AREA, Region.US_IMPERIAL, NIST, lin(FT * FT)),
        Unit("yd2", "square yard", "yd²", Category.AREA, Region.US_IMPERIAL, NIST, lin(YD * YD)),
        Unit("acre", "acre", "ac", Category.AREA, Region.US_IMPERIAL,
            "43,560 ft² on the international foot (NIST: the US survey foot was retired at the end of 2022)", lin(FT * FT * r("43560"))),
        Unit("mi2", "square mile", "mi²", Category.AREA, Region.US_IMPERIAL, NIST, lin(MI * MI)),
        Unit("cm2", "square centimeter", "cm²", Category.AREA, Region.METRIC, "SI", lin(r("0.0001"))),
        Unit("m2", "square meter", "m²", Category.AREA, Region.METRIC, "SI", lin(Rational.ONE)),
        Unit("ha", "hectare", "ha", Category.AREA, Region.METRIC, "$NIST: 1E+04 m²", lin(r("10000"))),
        Unit("km2", "square kilometer", "km²", Category.AREA, Region.METRIC, "SI", lin(r("1000000"))),
        // volume, base cubic metre
        Unit("floz_us", "US fluid ounce", "fl oz", Category.VOLUME, Region.US, "$NIST: 1/128 US gal", lin(GAL_US / r("128"))),
        Unit("pt_us", "US pint", "pt", Category.VOLUME, Region.US, "$NIST: 1/8 US gal", lin(GAL_US / r("8"))),
        Unit("qt_us", "US quart", "qt", Category.VOLUME, Region.US, "$NIST: 1/4 US gal", lin(GAL_US / r("4"))),
        Unit("gal_us", "US gallon", "gal", Category.VOLUME, Region.US, "$NIST: 231 in³", lin(GAL_US)),
        Unit("floz_imp", "imperial fluid ounce", "fl oz", Category.VOLUME, Region.IMPERIAL, "$NIST: 1/160 imperial gal", lin(GAL_IMP / r("160"))),
        Unit("pt_imp", "imperial pint", "pt", Category.VOLUME, Region.IMPERIAL, "UK Weights and Measures Act 1985: 1/8 gal", lin(GAL_IMP / r("8"))),
        Unit("qt_imp", "imperial quart", "qt", Category.VOLUME, Region.IMPERIAL, "UK Weights and Measures Act 1985: 1/4 gal", lin(GAL_IMP / r("4"))),
        Unit("gal_imp", "imperial gallon", "gal", Category.VOLUME, Region.IMPERIAL, "$NIST: 4.54609 L, exact", lin(GAL_IMP)),
        Unit("in3", "cubic inch", "in³", Category.VOLUME, Region.US_IMPERIAL, NIST, lin(IN * IN * IN)),
        Unit("ft3", "cubic foot", "ft³", Category.VOLUME, Region.US_IMPERIAL, NIST, lin(FT * FT * FT)),
        Unit("yd3", "cubic yard", "yd³", Category.VOLUME, Region.US_IMPERIAL, NIST, lin(YD * YD * YD)),
        Unit("ml", "milliliter", "mL", Category.VOLUME, Region.METRIC, "SI", lin(r("0.000001"))),
        Unit("l", "liter", "L", Category.VOLUME, Region.METRIC, "$NIST: 1E-03 m³", lin(r("0.001"))),
        Unit("m3", "cubic meter", "m³", Category.VOLUME, Region.METRIC, "SI", lin(Rational.ONE)),
        // mass, base kilogram
        Unit("oz", "ounce", "oz", Category.MASS, Region.US_IMPERIAL, "$NIST: 1/16 lb (avoirdupois)", lin(LB / r("16"))),
        Unit("lb", "pound", "lb", Category.MASS, Region.US_IMPERIAL, "$NIST: 0.45359237 kg, exact", lin(LB)),
        Unit("ton_us", "US ton (short)", "ton", Category.MASS, Region.US, "$NIST: 2,000 lb", lin(LB * r("2000"))),
        Unit("st", "stone", "st", Category.MASS, Region.IMPERIAL, "UK Weights and Measures Act 1985: 14 lb", lin(LB * r("14"))),
        Unit("ton_imp", "imperial ton (long)", "ton", Category.MASS, Region.IMPERIAL, "$NIST: 2,240 lb", lin(LB * r("2240"))),
        Unit("ozt", "troy ounce", "oz t", Category.MASS, Region.US_IMPERIAL, "$NIST: 31.1034768 g, exact", lin(r("0.0311034768"))),
        Unit("mg", "milligram", "mg", Category.MASS, Region.METRIC, "SI", lin(r("0.000001"))),
        Unit("g", "gram", "g", Category.MASS, Region.METRIC, "SI", lin(r("0.001"))),
        Unit("kg", "kilogram", "kg", Category.MASS, Region.METRIC, "SI base unit", lin(Rational.ONE)),
        Unit("t", "metric ton", "t", Category.MASS, Region.METRIC, "$NIST: 1E+03 kg", lin(r("1000"))),
        // temperature, base kelvin
        Unit("f", "degree Fahrenheit", "°F", Category.TEMPERATURE, Region.US, "$NIST: T/K = (t/°F + 459.67)/1.8",
            Transform.Affine(Rational.of(5, 9), r("459.67"))),
        Unit("c", "degree Celsius", "°C", Category.TEMPERATURE, Region.METRIC, "$NIST: T/K = t/°C + 273.15",
            Transform.Affine(Rational.ONE, r("273.15"))),
        Unit("k", "kelvin", "K", Category.TEMPERATURE, Region.METRIC, "SI base unit", lin(Rational.ONE)),
        // speed, base metre per second
        Unit("mph", "mile per hour", "mph", Category.SPEED, Region.US_IMPERIAL, "$NIST: 0.44704 m/s, exact", lin(MI / r("3600"))),
        Unit("fps", "foot per second", "ft/s", Category.SPEED, Region.US_IMPERIAL, "$NIST: 0.3048 m/s", lin(FT)),
        Unit("kn", "knot", "kn", Category.SPEED, Region.OTHER, "$NIST: 1,852 m/h", lin(r("1852") / r("3600"))),
        Unit("kmh", "kilometer per hour", "km/h", Category.SPEED, Region.METRIC, "SI", lin(r("1000") / r("3600"))),
        Unit("ms", "meter per second", "m/s", Category.SPEED, Region.METRIC, "SI", lin(Rational.ONE)),
        // time, base second
        Unit("msec", "millisecond", "ms", Category.TIME, Region.OTHER, "SI", lin(r("0.001"))),
        Unit("s", "second", "s", Category.TIME, Region.OTHER, "SI base unit", lin(Rational.ONE)),
        Unit("min", "minute", "min", Category.TIME, Region.OTHER, "$NIST: 60 s", lin(r("60"))),
        Unit("h", "hour", "h", Category.TIME, Region.OTHER, "$NIST: 3,600 s", lin(r("3600"))),
        Unit("d", "day", "d", Category.TIME, Region.OTHER, "$NIST: 86,400 s", lin(r("86400"))),
        Unit("wk", "week", "wk", Category.TIME, Region.OTHER, "7 days", lin(r("604800"))),
        Unit("yr", "year (365 days)", "yr", Category.TIME, Region.OTHER, "$NIST: 3.1536E+07 s", lin(r("31536000"))),
        // data, base byte; decimal (SI prefixes) and binary (IEC 80000-13) kept apart
        Unit("bit", "bit", "bit", Category.DATA, Region.OTHER, "IEC 80000-13: 1/8 byte", lin(Rational.of(1, 8))),
        Unit("B", "byte", "B", Category.DATA, Region.OTHER, "IEC 80000-13: 8 bits", lin(Rational.ONE)),
        Unit("kB", "kilobyte", "kB", Category.DATA, Region.DECIMAL, "SI prefix: 1,000 B", lin(r("1000"))),
        Unit("MB", "megabyte", "MB", Category.DATA, Region.DECIMAL, "SI prefix: 1E+06 B", lin(r("1000000"))),
        Unit("GB", "gigabyte", "GB", Category.DATA, Region.DECIMAL, "SI prefix: 1E+09 B", lin(r("1000000000"))),
        Unit("TB", "terabyte", "TB", Category.DATA, Region.DECIMAL, "SI prefix: 1E+12 B", lin(r("1000000000000"))),
        Unit("kbit", "kilobit", "kbit", Category.DATA, Region.DECIMAL, "SI prefix: 1,000 bits", lin(r("125"))),
        Unit("Mbit", "megabit", "Mbit", Category.DATA, Region.DECIMAL, "SI prefix: 1E+06 bits", lin(r("125000"))),
        Unit("Gbit", "gigabit", "Gbit", Category.DATA, Region.DECIMAL, "SI prefix: 1E+09 bits", lin(r("125000000"))),
        Unit("KiB", "kibibyte", "KiB", Category.DATA, Region.BINARY, "IEC 80000-13: 1,024 B", lin(r("1024"))),
        Unit("MiB", "mebibyte", "MiB", Category.DATA, Region.BINARY, "IEC 80000-13: 1,024 KiB", lin(r("1048576"))),
        Unit("GiB", "gibibyte", "GiB", Category.DATA, Region.BINARY, "IEC 80000-13: 1,024 MiB", lin(r("1073741824"))),
        Unit("TiB", "tebibyte", "TiB", Category.DATA, Region.BINARY, "IEC 80000-13: 1,024 GiB", lin(r("1099511627776"))),
        // pressure, base pascal
        Unit("psi", "pound per square inch", "psi", Category.PRESSURE, Region.US_IMPERIAL, "$NIST: lbf/in²", lin(LBF / (IN * IN))),
        Unit("inhg", "inch of mercury", "inHg", Category.PRESSURE, Region.US_IMPERIAL, "$NIST: conventional, 25.4 mmHg", lin(MMHG * r("25.4"))),
        Unit("atm", "standard atmosphere", "atm", Category.PRESSURE, Region.OTHER, "$NIST: 101,325 Pa, exact", lin(r("101325"))),
        Unit("mmhg", "millimeter of mercury", "mmHg", Category.PRESSURE, Region.METRIC, "$NIST: conventional, 13.5951 g/cm³ x g", lin(MMHG)),
        Unit("bar", "bar", "bar", Category.PRESSURE, Region.METRIC, "$NIST: 1E+05 Pa", lin(r("100000"))),
        Unit("kpa", "kilopascal", "kPa", Category.PRESSURE, Region.METRIC, "SI", lin(r("1000"))),
        Unit("hpa", "hectopascal (millibar)", "hPa", Category.PRESSURE, Region.METRIC, "SI", lin(r("100"))),
        Unit("pa", "pascal", "Pa", Category.PRESSURE, Region.METRIC, "SI", lin(Rational.ONE)),
        // energy, base joule
        Unit("btu", "British thermal unit", "BTU", Category.ENERGY, Region.US_IMPERIAL, "$NIST: BTU (IT), 1,055.05585262 J", lin(BTU)),
        Unit("ftlbf", "foot pound-force", "ft·lbf", Category.ENERGY, Region.US_IMPERIAL, NIST, lin(FTLBF)),
        Unit("kcal", "food Calorie (kcal)", "Cal", Category.ENERGY, Region.OTHER, "$NIST: kilocalorie (thermochemical), 4,184 J", lin(r("4184"))),
        Unit("cal", "calorie", "cal", Category.ENERGY, Region.OTHER, "$NIST: calorie (thermochemical), 4.184 J", lin(r("4.184"))),
        Unit("j", "joule", "J", Category.ENERGY, Region.METRIC, "SI", lin(Rational.ONE)),
        Unit("kj", "kilojoule", "kJ", Category.ENERGY, Region.METRIC, "SI", lin(r("1000"))),
        Unit("wh", "watt hour", "Wh", Category.ENERGY, Region.METRIC, "$NIST: 3,600 J", lin(r("3600"))),
        Unit("kwh", "kilowatt hour", "kWh", Category.ENERGY, Region.METRIC, "$NIST: 3.6E+06 J", lin(r("3600000"))),
        // power, base watt
        Unit("hp", "horsepower", "hp", Category.POWER, Region.US_IMPERIAL, "$NIST: 550 ft·lbf/s", lin(FTLBF * r("550"))),
        Unit("btuh", "BTU per hour", "BTU/h", Category.POWER, Region.US_IMPERIAL, NIST, lin(BTU / r("3600"))),
        Unit("w", "watt", "W", Category.POWER, Region.METRIC, "SI", lin(Rational.ONE)),
        Unit("kw", "kilowatt", "kW", Category.POWER, Region.METRIC, "SI", lin(r("1000"))),
        Unit("ps", "metric horsepower", "PS", Category.POWER, Region.METRIC, "$NIST: 75 kgf·m/s", lin(G0 * r("75"))),
        // fuel economy, base litres per 100 km; miles per gallon and km/L are reciprocal
        Unit("mpg_us", "miles per US gallon", "mpg", Category.FUEL, Region.US,
            "L/100 km = 235.214583 / mpg (R6), from the US gallon and the mile", Transform.Reciprocal(r("100") * GAL_US * r("1000") / (MI / r("1000")))),
        Unit("mpg_imp", "miles per imperial gallon", "mpg", Category.FUEL, Region.IMPERIAL,
            "L/100 km = 282.480936 / mpg (R6), from the imperial gallon and the mile", Transform.Reciprocal(r("100") * GAL_IMP * r("1000") / (MI / r("1000")))),
        Unit("kml", "kilometers per liter", "km/L", Category.FUEL, Region.METRIC, "L/100 km = 100 / (km/L)", Transform.Reciprocal(r("100"))),
        Unit("l100", "liters per 100 km", "L/100 km", Category.FUEL, Region.METRIC, "the base of this category", lin(Rational.ONE)),
        // angle, base degree
        Unit("deg", "degree", "°", Category.ANGLE, Region.OTHER, "$NIST: pi/180 rad", lin(Rational.ONE)),
        Unit("rad", "radian", "rad", Category.ANGLE, Region.OTHER, "SI: 180/pi degrees", lin(r("180") / PI), approx = true),
        Unit("grad", "gradian", "gon", Category.ANGLE, Region.OTHER, "$NIST: 0.9 degree", lin(r("0.9"))),
        Unit("arcmin", "arcminute", "′", Category.ANGLE, Region.OTHER, "$NIST: 1/60 degree", lin(Rational.of(1, 60))),
        Unit("arcsec", "arcsecond", "″", Category.ANGLE, Region.OTHER, "$NIST: 1/3600 degree", lin(Rational.of(1, 3600))),
        Unit("turn", "turn", "turn", Category.ANGLE, Region.OTHER, "360 degrees", lin(r("360"))),
        // cooking, base millilitre: US customary and metric volumes only
        Unit("cup_us", "US cup", "cup", Category.COOKING, Region.US, "$NIST: 1/16 US gal", lin(GAL_US * r("1000000") / r("16"))),
        Unit("tbsp_us", "US tablespoon", "tbsp", Category.COOKING, Region.US, "$NIST: 1/2 US fl oz", lin(GAL_US * r("1000000") / r("256"))),
        Unit("tsp_us", "US teaspoon", "tsp", Category.COOKING, Region.US, "$NIST: 1/6 US fl oz", lin(GAL_US * r("1000000") / r("768"))),
        Unit("floz_cook", "US fluid ounce", "fl oz", Category.COOKING, Region.US, "$NIST: 1/128 US gal", lin(GAL_US * r("1000000") / r("128"))),
        Unit("cup_metric", "metric cup", "cup", Category.COOKING, Region.METRIC, "250 mL", lin(r("250"))),
        Unit("ml_cook", "milliliter", "mL", Category.COOKING, Region.METRIC, "SI", lin(Rational.ONE)),
        Unit("l_cook", "liter", "L", Category.COOKING, Region.METRIC, "SI", lin(r("1000"))),
    )

    private val byId: Map<String, Unit> = all.associateBy { it.id }.also { require(it.size == all.size) { "duplicate unit id" } }

    fun unit(id: String): Unit = byId[id] ?: throw IllegalArgumentException("no unit $id")

    fun units(c: Category): List<Unit> = all.filter { it.category == c }

    /** [x] in [from] as [to]. Exact when every step is; approximate through pi or a non-terminating fraction. */
    fun convert(x: BigDecimal, from: Unit, to: Unit): Num {
        require(from.category == to.category) { "different categories" }
        if (from == to) return DecimalMath.normalize(x, true)
        val base = from.toBase(Rational.of(x))
        if (from.category == Category.TEMPERATURE && base.signum() < 0) throw CalcError(BELOW_ABSOLUTE_ZERO)
        val out = to.fromBase(base)
        return out.toNum(exact = !from.approx && !to.approx)
    }
}
