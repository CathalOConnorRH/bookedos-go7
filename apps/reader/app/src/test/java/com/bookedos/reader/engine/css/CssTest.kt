// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.css

import com.bookedos.reader.engine.model.Align
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The CSS subset parser and its cascade. */
class CssTest {

    private fun ref(tag: String, id: String? = null, vararg classes: String) = ElementRef(tag, id, classes.toSet())

    private fun resolve(css: String, element: ElementRef, vararg ancestors: ElementRef, inline: String? = null) =
        Css.parse(css).resolve(element, ancestors.toList(), inline)

    @Test fun `rules parse with comments, comma lists and stray braces`() {
        val sheet = Css.parse("/* c */ p, h1 { color: red; text-align: center } } .x { font-weight: bold; }")
        assertEquals(2, sheet.rules.size)
        assertEquals("center", sheet.resolve(ref("h1"), emptyList())["text-align"])
        assertEquals("bold", sheet.resolve(ref("span", null, "x"), emptyList())["font-weight"])
    }

    @Test fun `element class and id selectors match what they name`() {
        val css = "p { text-align: left } .c { text-align: center } #i { text-align: right }"
        assertEquals("left", resolve(css, ref("p"))["text-align"])
        assertEquals("center", resolve(css, ref("div", null, "c"))["text-align"])
        assertEquals("right", resolve(css, ref("div", "i"))["text-align"])
        assertNull(resolve(css, ref("div"))["text-align"])
        assertNull(resolve(css, ref("div", null, "cc"))["text-align"])
    }

    @Test fun `specificity has id beat class beat element, whatever the order`() {
        val css = "#i { font-size: 3em } .c { font-size: 2em } p { font-size: 1em } p.c { font-size: 4em }"
        assertEquals("3em", resolve(css, ref("p", "i", "c"))["font-size"])
        assertEquals("4em", resolve(css, ref("p", null, "c"))["font-size"])
        assertEquals("2em", resolve(css, ref("div", null, "c"))["font-size"])
        assertEquals("1em", resolve(css, ref("p"))["font-size"])
    }

    @Test fun `at equal specificity the later rule wins`() {
        assertEquals("right", resolve("p { text-align: left } p { text-align: right }", ref("p"))["text-align"])
        assertEquals("b", resolve(".x { font-family: a } .y { font-family: b }", ref("p", null, "x", "y"))["font-family"])
    }

    @Test fun `important beats specificity and inline style, inline beats the sheet otherwise`() {
        val css = "p { font-weight: bold !important } #i { font-weight: normal } p { font-style: italic }"
        val declared = resolve(css, ref("p", "i"), inline = "font-weight: 300; font-style: normal")
        assertEquals("bold", declared["font-weight"])
        assertEquals("normal", declared["font-style"])
    }

    @Test fun `descendant and child combinators`() {
        val css = "div p { text-indent: 1em } ul > li { text-indent: 2em } body div.x span { text-indent: 3em }"
        assertEquals("1em", resolve(css, ref("p"), ref("section"), ref("div"))["text-indent"])
        assertNull(resolve(css, ref("p"), ref("section"))["text-indent"])
        assertEquals("2em", resolve(css, ref("li"), ref("ul"))["text-indent"])
        assertNull(resolve(css, ref("li"), ref("ol"), ref("ul"))["text-indent"])
        assertEquals("3em", resolve(css, ref("span"), ref("p"), ref("div", null, "x"), ref("div"), ref("body"))["text-indent"])
    }

    @Test fun `universal selector, and pseudo-classes and attribute selectors never match`() {
        val css = "* { text-align: center } a:hover { text-align: right } a[href] { text-align: left } p::first-letter { text-align: right }"
        assertEquals("center", resolve(css, ref("a"))["text-align"])
        assertEquals("center", resolve(css, ref("p"))["text-align"])
    }

    @Test fun `at-rules are skipped whole and imports ignored`() {
        val css = "@charset \"utf-8\"; @import url(other.css); @font-face { font-family: X; src: url(x.ttf) } @media screen { p { text-align: right } } p { text-align: left }"
        val sheet = Css.parse(css)
        assertEquals(1, sheet.rules.size)
        assertEquals("left", sheet.resolve(ref("p"), emptyList())["text-align"])
    }

    @Test fun `malformed css never throws and keeps what it can`() {
        val junk = listOf("p { text-align: center", "{ }", "p { : ; }", "p { font-size }", "@media { p {", "}}}}", "p { font-size: 2em; }} q { x: y", "", "p{text-align:center}q{", "p { font-size: \"unterminated }")
        for (j in junk) Css.parse(j)
        assertEquals("center", Css.parse("p { text-align: center").resolve(ref("p"), emptyList())["text-align"])
        assertEquals("2em", Css.parse("p { font-size: 2em; }} q { x: y").resolve(ref("p"), emptyList())["font-size"])
    }

    @Test fun `font-size in em, percent, px, pt and keywords becomes an em multiple`() {
        assertEquals(1.5f, Values.fontSize("1.5em", 1f)!!, 0.001f)
        assertEquals(1.35f, Values.fontSize("150%", 0.9f)!!, 0.001f)
        assertEquals(1.75f, Values.fontSize("175%", 1f)!!, 0.001f)
        assertEquals(0.5f, Values.fontSize("8px", 1f)!!, 0.001f)
        assertEquals(1f, Values.fontSize("12pt", 2f)!!, 0.001f)
        assertEquals(1.125f, Values.fontSize("large", 1f)!!, 0.001f)
        assertEquals(1.5f, Values.fontSize("x-large", 1f)!!, 0.001f)
        assertEquals(0.8125f, Values.fontSize("small", 1f)!!, 0.001f)
        assertEquals(1f, Values.fontSize("medium", 3f)!!, 0.001f)
        assertEquals(1f / 1.2f, Values.fontSize("smaller", 1f)!!, 0.001f)
        assertEquals(1.2f, Values.fontSize("larger", 1f)!!, 0.001f)
        assertNull(Values.fontSize("huge", 1f))
        assertNull(Values.fontSize("0", 1f))
    }

    @Test fun `lengths for indent and margins`() {
        assertEquals(1f, Values.length("1em", 1f, 30f)!!, 0.001f)
        assertEquals(0.9f, Values.length("1em", 0.9f, 30f)!!, 0.001f)
        assertEquals(3f, Values.length("10%", 1f, 30f)!!, 0.001f)
        assertEquals(2f, Values.length("32px", 1f, 30f)!!, 0.001f)
        assertEquals(0f, Values.length("0", 1f, 30f)!!, 0.001f)
        assertEquals(0f, Values.length("auto", 1f, 30f)!!, 0.001f)
        assertNull(Values.length("thick", 1f, 30f))
    }

    @Test fun `font-weight font-style text-align and font-family values`() {
        assertEquals(true, Values.bold("bold", false)); assertEquals(true, Values.bold("700", false)); assertEquals(false, Values.bold("400", true))
        assertEquals(false, Values.bold("normal", true)); assertEquals(true, Values.bold("bolder", false)); assertNull(Values.bold("heavy", false))
        assertEquals(true, Values.italic("italic")); assertEquals(true, Values.italic("oblique")); assertEquals(false, Values.italic("normal"))
        assertEquals(Align.JUSTIFY, Values.align("justify")); assertEquals(Align.START, Values.align("left")); assertEquals(Align.END, Values.align("right")); assertNull(Values.align("middle"))
        assertEquals("Source Serif 4", Values.family("\"Source Serif 4\", Georgia, serif"))
        assertEquals("Georgia", Values.family("Georgia,serif"))
        assertNull(Values.family("inherit"))
    }

    @Test fun `margin shorthand expands to top and bottom, break-before maps to page-break-before`() {
        val d = resolve("p { margin: 1em auto 2em } q { margin: 3em } r { break-before: page }", ref("p"))
        assertEquals("1em", d["margin-top"]); assertEquals("2em", d["margin-bottom"])
        val q = resolve("q { margin: 3em }", ref("q"))
        assertEquals("3em", q["margin-top"]); assertEquals("3em", q["margin-bottom"])
        assertEquals("always", resolve("r { break-before: page }", ref("r"))["page-break-before"])
    }

    @Test fun `two margin values are vertical then horizontal, three are top, horizontal and bottom`() {
        val two = resolve("p { margin: 0 3em }", ref("p"))
        assertEquals("0", two["margin-top"]); assertEquals("0", two["margin-bottom"])
        val other = resolve("p { margin: 1em 0 }", ref("p"))
        assertEquals("1em", other["margin-top"]); assertEquals("1em", other["margin-bottom"])
        val three = resolve("p { margin: 1em 2em 3em }", ref("p"))
        assertEquals("1em", three["margin-top"]); assertEquals("3em", three["margin-bottom"])
        val four = resolve("p { margin: 1em 2em 3em 4em }", ref("p"))
        assertEquals("1em", four["margin-top"]); assertEquals("3em", four["margin-bottom"])
    }

    @Test fun `comment and cdata markers around a sheet do not swallow its first rule`() {
        assertEquals("center", Css.parse("<!--\np.a { text-align: center }\n-->").resolve(ref("p", null, "a"), emptyList())["text-align"])
        assertEquals("center", Css.parse("<![CDATA[\np.a { text-align: center }\n]]>").resolve(ref("p", null, "a"), emptyList())["text-align"])
        assertEquals("right", Css.parse("<!-- p { text-align: left } --> <!-- q { text-align: right } -->").resolve(ref("q"), emptyList())["text-align"])
    }

    @Test fun `display none and text decoration reach the declared map, and sheets add up in order`() {
        val a = Css.parse("p { display: none } .u { text-decoration: underline }")
        val b = Css.parse("p { display: block }")
        val both = a + b
        assertEquals("block", both.resolve(ref("p"), emptyList())["display"])
        assertEquals("none", (b + a).resolve(ref("p"), emptyList())["display"])
        assertEquals("underline", both.resolve(ref("span", null, "u"), emptyList())["text-decoration"])
        assertTrue(Stylesheet.EMPTY.resolve(ref("p"), emptyList()).isEmpty())
        assertFalse(Stylesheet.EMPTY.resolve(ref("p"), emptyList(), "display: none").isEmpty())
    }
}
