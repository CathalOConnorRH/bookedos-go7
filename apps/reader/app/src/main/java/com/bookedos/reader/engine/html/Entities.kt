// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.html

/**
 * Character references, from the HTML Living Standard's "character reference state" and the named character
 * reference table of HTML 4.01 section 24 (the Latin-1, symbol and special sets), which is the vocabulary books
 * actually use; anything rarer arrives as a numeric reference. Names are kept as text and expanded once, so the
 * table reads as the specification lists it.
 */
internal object Entities {

    /** Decodes `&name;`, `&#123;` and `&#x7B;` in [text]; an ampersand that starts no reference stays as it is. */
    fun decode(text: String): String {
        var amp = text.indexOf('&')
        if (amp < 0) return text
        val sb = StringBuilder(text.length)
        var from = 0
        while (amp >= 0) {
            sb.append(text, from, amp)
            val consumed = reference(text, amp, sb)
            if (consumed == 0) { sb.append('&'); from = amp + 1 } else from = amp + consumed
            amp = text.indexOf('&', from)
        }
        sb.append(text, from, text.length)
        return sb.toString()
    }

    /** Appends the character for the reference at [at] and returns how many source characters it used; 0 when there is none. */
    private fun reference(text: String, at: Int, out: StringBuilder): Int {
        var i = at + 1
        if (i >= text.length) return 0
        if (text[i] == '#') {
            i++
            val hex = i < text.length && (text[i] == 'x' || text[i] == 'X')
            if (hex) i++
            val start = i
            while (i < text.length && (if (hex) isHex(text[i]) else text[i].isDigit())) i++
            if (i == start || i - start > 8) return 0
            val code = try { text.substring(start, i).toLong(if (hex) 16 else 10) } catch (e: NumberFormatException) { return 0 }
            if (i < text.length && text[i] == ';') i++
            out.appendCodePoint(numeric(code))
            return i - at
        }
        val start = i
        while (i < text.length && i - start < 32 && text[i].isLetterOrDigit()) i++
        if (i == start) return 0
        val full = text.substring(start, i)
        if (i < text.length && text[i] == ';') {
            val code = table[full]
            if (code != null) { out.appendCodePoint(code); return i - at + 1 }
        }
        // without the semicolon only the old Latin-1 names and the markup names are honoured, and as the longest
        // prefix that is one of them (HTML's legacy rule: "&copy2020" is the copyright sign followed by 2020)
        for (length in full.length downTo 2) {
            val name = full.substring(0, length)
            if (name in legacy) { out.appendCodePoint(table.getValue(name)); return start + length - at }
        }
        return 0
    }

    private fun isHex(c: Char) = c.isDigit() || c in 'a'..'f' || c in 'A'..'F'

    /** Numeric references outside Unicode, or in the C1 control range, follow the standard's replacement rules. */
    private fun numeric(code: Long): Int {
        if (code == 0L || code > 0x10FFFF || code in 0xD800L..0xDFFFL) return 0xFFFD
        if (code in 0x80L..0x9FL) return c1[(code - 0x80).toInt()]
        return code.toInt()
    }

    // Windows-1252 positions 0x80..0x9F, which authors mean when they write &#150; for a dash
    private val c1 = intArrayOf(
        0x20AC, 0x81, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, 0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0x8D, 0x017D, 0x8F,
        0x90, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014, 0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0x9D, 0x017E, 0x0178,
    )

    // HTML 4.01 Latin-1 set, in code point order from U+00A0 (non-breaking space) to U+00FF
    private const val LATIN1 = "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 " +
        "acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil " +
        "Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc " +
        "Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml " +
        "eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"

    // HTML 4.01 Greek letters, in code point order from U+0391 (capital alpha); the gap after Rho is U+03A2, unassigned
    private const val GREEK_UPPER = "Alpha Beta Gamma Delta Epsilon Zeta Eta Theta Iota Kappa Lambda Mu Nu Xi Omicron Pi Rho - Sigma Tau Upsilon Phi Chi Psi Omega"
    private const val GREEK_LOWER = "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigmaf sigma tau upsilon phi chi psi omega"

    // the rest, as name=code point (hex) pairs
    private const val OTHERS = "quot=22 amp=26 lt=3C gt=3E apos=27 OElig=152 oelig=153 Scaron=160 scaron=161 Yuml=178 fnof=192 circ=2C6 tilde=2DC " +
        "thetasym=3D1 upsih=3D2 piv=3D6 ensp=2002 emsp=2003 thinsp=2009 zwnj=200C zwj=200D lrm=200E rlm=200F ndash=2013 mdash=2014 " +
        "lsquo=2018 rsquo=2019 sbquo=201A ldquo=201C rdquo=201D bdquo=201E dagger=2020 Dagger=2021 bull=2022 hellip=2026 permil=2030 " +
        "prime=2032 Prime=2033 lsaquo=2039 rsaquo=203A oline=203E frasl=2044 euro=20AC image=2111 weierp=2118 real=211C trade=2122 " +
        "alefsym=2135 larr=2190 uarr=2191 rarr=2192 darr=2193 harr=2194 crarr=21B5 lArr=21D0 uArr=21D1 rArr=21D2 dArr=21D3 hArr=21D4 " +
        "forall=2200 part=2202 exist=2203 empty=2205 nabla=2207 isin=2208 notin=2209 ni=220B prod=220F sum=2211 minus=2212 lowast=2217 " +
        "radic=221A prop=221D infin=221E ang=2220 and=2227 or=2228 cap=2229 cup=222A int=222B there4=2234 sim=223C cong=2245 asymp=2248 " +
        "ne=2260 equiv=2261 le=2264 ge=2265 sub=2282 sup=2283 nsub=2284 sube=2286 supe=2287 oplus=2295 otimes=2297 perp=22A5 sdot=22C5 " +
        "lceil=2308 rceil=2309 lfloor=230A rfloor=230B lang=2329 rang=232A loz=25CA spades=2660 clubs=2663 hearts=2665 diams=2666 " +
        // a few of the newer names that turn up in converted books
        "Tab=9 NewLine=A excl=21 num=23 dollar=24 percnt=25 lpar=28 rpar=29 ast=2A plus=2B comma=2C period=2E sol=2F colon=3A semi=3B " +
        "equals=3D quest=3F commat=40 lsqb=5B bsol=5C rsqb=5D lowbar=5F grave=60 lcub=7B verbar=7C rcub=7D half=BD hyphen=2010 dash=2010 " +
        "horbar=2015 Vert=2016 nldr=2025 emsp13=2004 emsp14=2005 numsp=2007 puncsp=2008 hairsp=200A star=2606 starf=2605 check=2713 cross=2717"

    private val table: Map<String, Int> = HashMap<String, Int>(400).also { map ->
        LATIN1.split(' ').forEachIndexed { i, name -> map[name] = 0xA0 + i }
        GREEK_UPPER.split(' ').forEachIndexed { i, name -> if (name != "-") map[name] = 0x391 + i }
        GREEK_LOWER.split(' ').forEachIndexed { i, name -> map[name] = 0x3B1 + i }
        for (pair in OTHERS.split(' ')) {
            val eq = pair.indexOf('=')
            map[pair.substring(0, eq)] = pair.substring(eq + 1).toInt(16)
        }
    }

    private val legacy: Set<String> = HashSet<String>().also { set ->
        set.addAll(LATIN1.split(' '))
        set.addAll(listOf("amp", "lt", "gt", "quot"))
    }
}
