// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * The ECB's daily euro reference rates (eurofxref-daily.xml) to a validated [RateSnapshot].
 *
 * Read by our own small XML reader, not a platform parser, so it behaves the same on the Mac and on the device and can
 * do nothing a feed should not ask for: a DOCTYPE, an ENTITY, CDATA or a processing instruction rejects the document,
 * and only the five predefined entities and numeric character references are understood. The whole document must be
 * strict UTF-8 under [MAX_BYTES].
 *
 * Validation: one dated Cube (yyyy-mm-dd, not after today in Frankfurt), each currency three capital letters, never EUR
 * and never twice, each rate a plain positive decimal. Anything else rejects the whole snapshot, so a saved one is
 * only ever replaced by another complete, valid one.
 */
object EcbParser {
    const val MAX_BYTES = 1 shl 20
    const val MAX_ELEMENTS = 2000
    const val MAX_DEPTH = 16
    const val MAX_CURRENCIES = 200

    class Invalid(message: String) : Exception(message)

    private val RATE = Regex("^[0-9]{1,9}(\\.[0-9]{1,12})?$")
    private val CODE = Regex("^[A-Z]{3}$")
    private val DATE = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")

    fun parse(bytes: ByteArray, today: LocalDate, fetchedAtMillis: Long): RateSnapshot {
        val days = parseDays(bytes, today, fetchedAtMillis)
        if (days.size > 1) throw Invalid("More than one rate date in the feed")
        return days.single()
    }

    /**
     * Every dated set in a feed: one in the daily file, about 64 in the 90-day file (2026-11-18: updates fetch that one, so
     * the Currency chart has its 90 days). Each set is checked as the daily one always was. Newest last.
     */
    fun parseDays(bytes: ByteArray, today: LocalDate, fetchedAtMillis: Long): List<RateSnapshot> {
        if (bytes.size > MAX_BYTES) throw Invalid("Feed too large")
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) { throw Invalid("Feed is not UTF-8") }
        val root = XmlReader(text).document()
        if (root.local != "Envelope") throw Invalid("Not an ECB rates feed")

        val dated = ArrayList<XmlReader.Element>()
        root.walk { if (it.local == "Cube" && it.attrs.containsKey("time")) dated += it }
        if (dated.isEmpty()) throw Invalid("No rate date in the feed")
        val out = ArrayList<RateSnapshot>()
        val seen = HashSet<LocalDate>()
        for (day in dated) {
            val time = day.attrs.getValue("time")
            if (!DATE.matches(time)) throw Invalid("Bad rate date: $time")
            val date = try { LocalDate.parse(time) } catch (_: DateTimeParseException) { throw Invalid("Bad rate date: $time") }
            if (date.isAfter(today)) throw Invalid("Rate date is in the future: $time")
            if (!seen.add(date)) throw Invalid("$time listed twice")
            val rates = LinkedHashMap<String, BigDecimal>()
            for (c in day.children) {
                if (c.local != "Cube") throw Invalid("Unexpected element: ${c.name}")
                val code = c.attrs["currency"] ?: throw Invalid("A rate has no currency")
                val rate = c.attrs["rate"] ?: throw Invalid("No rate for $code")
                if (!CODE.matches(code)) throw Invalid("Bad currency code: $code")
                if (code == "EUR") throw Invalid("EUR listed against itself")
                if (rates.containsKey(code)) throw Invalid("$code listed twice")
                if (!RATE.matches(rate)) throw Invalid("Bad rate for $code: $rate")
                val v = BigDecimal(rate)
                if (v.signum() <= 0) throw Invalid("Rate for $code is not above 0")
                rates[code] = v
            }
            if (rates.isEmpty()) throw Invalid("No rates in the feed")
            if (rates.size > MAX_CURRENCIES) throw Invalid("Too many currencies")
            out += RateSnapshot(date, rates, fetchedAtMillis, "ECB")
        }
        return out.sortedBy { it.date }
    }

    /** A minimal, strict XML reader: elements, attributes, text and comments; nothing that can reach outside. */
    internal class XmlReader(private val s: String) {
        class Element(val name: String, val attrs: Map<String, String>) {
            val children = ArrayList<Element>()
            val local: String get() = name.substringAfter(':')
            fun walk(f: (Element) -> kotlin.Unit) { f(this); children.forEach { it.walk(f) } }
        }

        private var i = 0
        private var count = 0

        fun document(): Element {
            if (s.startsWith("\uFEFF")) i = 1
            if (s.startsWith("<?xml", i)) {
                val end = s.indexOf("?>", i)
                if (end < 0) throw Invalid("Malformed XML declaration")
                val decl = s.substring(i, end)
                val enc = Regex("encoding\\s*=\\s*['\"]([^'\"]+)['\"]").find(decl)?.groupValues?.get(1)
                if (enc != null && !enc.equals("UTF-8", ignoreCase = true)) throw Invalid("Feed is not UTF-8")
                i = end + 2
            }
            misc()
            if (i >= s.length || s[i] != '<') throw Invalid("Malformed XML: no root element")
            val root = element(0)
            misc()
            if (i < s.length) throw Invalid("Malformed XML: content after the root element")
            return root
        }

        /** Whitespace and comments between elements; a DOCTYPE or a processing instruction rejects the feed. */
        private fun misc() {
            while (i < s.length) {
                when {
                    s[i].isWhitespace() -> i++
                    s.startsWith("<!--", i) -> comment()
                    s.startsWith("<!", i) -> forbidden()
                    s.startsWith("<?", i) -> throw Invalid("Processing instructions are not allowed")
                    else -> return
                }
            }
        }

        private fun forbidden(): Nothing {
            if (s.startsWith("<!DOCTYPE", i)) throw Invalid("DTDs are not allowed")
            if (s.startsWith("<!ENTITY", i)) throw Invalid("Entities are not allowed")
            if (s.startsWith("<![CDATA[", i)) throw Invalid("CDATA is not allowed")
            throw Invalid("Malformed XML")
        }

        private fun comment() {
            val end = s.indexOf("-->", i + 4)
            if (end < 0) throw Invalid("Malformed XML: open comment")
            i = end + 3
        }

        private fun nameAt(): String {
            val start = i
            if (i >= s.length || !(s[i].isLetter() || s[i] == '_' || s[i] == ':')) throw Invalid("Malformed XML: bad name")
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] in "_:.-")) i++
            return s.substring(start, i)
        }

        private fun skipSpace() { while (i < s.length && s[i].isWhitespace()) i++ }

        private fun element(depth: Int): Element {
            if (depth >= MAX_DEPTH) throw Invalid("Malformed XML: too deep")
            if (++count > MAX_ELEMENTS) throw Invalid("Feed too large")
            i++ // '<'
            val name = nameAt()
            val attrs = LinkedHashMap<String, String>()
            while (true) {
                skipSpace()
                if (i >= s.length) throw Invalid("Malformed XML: open tag")
                if (s.startsWith("/>", i)) { i += 2; return Element(name, attrs) }
                if (s[i] == '>') { i++; break }
                val an = nameAt()
                skipSpace()
                if (i >= s.length || s[i] != '=') throw Invalid("Malformed XML: attribute $an")
                i++; skipSpace()
                if (i >= s.length || (s[i] != '"' && s[i] != '\'')) throw Invalid("Malformed XML: attribute $an")
                val q = s[i++]
                val end = s.indexOf(q, i)
                if (end < 0) throw Invalid("Malformed XML: attribute $an")
                val raw = s.substring(i, end)
                if (raw.contains('<')) throw Invalid("Malformed XML: attribute $an")
                if (attrs.containsKey(an)) throw Invalid("Malformed XML: attribute $an twice")
                attrs[an] = unescape(raw)
                i = end + 1
            }
            val el = Element(name, attrs)
            while (true) {
                if (i >= s.length) throw Invalid("Malformed XML: $name not closed")
                when {
                    s.startsWith("</", i) -> {
                        i += 2
                        val close = nameAt()
                        skipSpace()
                        if (close != name || i >= s.length || s[i] != '>') throw Invalid("Malformed XML: $name closed as $close")
                        i++
                        return el
                    }
                    s.startsWith("<!--", i) -> comment()
                    s.startsWith("<!", i) -> forbidden()
                    s.startsWith("<?", i) -> throw Invalid("Processing instructions are not allowed")
                    s[i] == '<' -> el.children += element(depth + 1)
                    else -> {
                        val end = s.indexOf('<', i).let { if (it < 0) s.length else it }
                        unescape(s.substring(i, end))          // text is not used, but its entities are checked
                        i = end
                    }
                }
            }
        }

        private fun codePoint(cp: Int?, ref: String): Int =
            if (cp != null && cp in 1..0x10FFFF && cp !in 0xD800..0xDFFF) cp else throw Invalid("Malformed XML: &$ref;")

        private fun unescape(raw: String): String {
            if (!raw.contains('&')) return raw
            val sb = StringBuilder()
            var k = 0
            while (k < raw.length) {
                val c = raw[k]
                if (c != '&') { sb.append(c); k++; continue }
                val semi = raw.indexOf(';', k)
                if (semi < 0 || semi - k > 10) throw Invalid("Malformed XML: bare &")
                val ref = raw.substring(k + 1, semi)
                when {
                    ref == "amp" -> sb.append('&'); ref == "lt" -> sb.append('<'); ref == "gt" -> sb.append('>')
                    ref == "quot" -> sb.append('"'); ref == "apos" -> sb.append('\'')
                    ref.startsWith("#x") -> sb.appendCodePoint(codePoint(ref.substring(2).toIntOrNull(16), ref))
                    ref.startsWith("#") -> sb.appendCodePoint(codePoint(ref.substring(1).toIntOrNull(), ref))
                    else -> throw Invalid("Entities are not allowed: &$ref;")
                }
                k = semi + 1
            }
            return sb.toString()
        }
    }
}
