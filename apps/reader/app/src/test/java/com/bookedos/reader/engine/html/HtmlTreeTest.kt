// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.html

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tolerant parser: books are rarely well-formed, and the tree must still come out right. */
class HtmlTreeTest {

    private fun body(html: String): Element = Html.parse(html).first("body") ?: Html.parse(html)

    private fun outline(e: Element): String = e.elements.joinToString(" ") { child ->
        if (child.elements.isEmpty()) child.name else child.name + "(" + outline(child) + ")"
    }

    @Test fun `an unclosed paragraph ends when the next block starts`() {
        val b = body("<body><p>one<p>two<div>three</div>four</body>")
        assertEquals("p p div", outline(b))
        assertEquals("one", b.elements[0].text())
        assertEquals("two", b.elements[1].text())
    }

    @Test fun `void elements never swallow what follows them`() {
        val b = body("<body><p>a<br>b<img src=x.png>c<hr>d</p></body>")
        val p = b.elements[0]
        assertEquals("br img", outline(p))
        assertEquals("a bc", p.text())   // text() reads like textContent, with a br as a space
        // hr is a block: it closed the paragraph, and "d" landed after it in the body
        assertEquals("p(br img) hr", outline(b))
        assertEquals("d", (b.children.last() as Text).text)
    }

    @Test fun `list items close each other and a stray end tag is ignored`() {
        val b = body("<body><ul><li>one<li>two</li></ul></i><p>x</p></body>")
        assertEquals("ul(li li) p", outline(b))
    }

    @Test fun `table cells close each other`() {
        val b = body("<body><table><tr><td>a<td>b<tr><td>c</table></body>")
        assertEquals("table(tr(td td) tr(td))", outline(b))
    }

    @Test fun `entities decode named numeric and hexadecimal, and a bare ampersand stays`() {
        val b = body("<body><p>Tom &amp; Jerry &lt;3 &#169; &#xA9; &eacute; &nbsp;x &copy2020 fish&chips &unknown; &#150;</p></body>")
        val t = (b.elements[0].children[0] as Text).text
        assertEquals("Tom & Jerry <3 © © é  x ©2020 fish&chips &unknown; –", t)
    }

    @Test fun `entities decode inside attribute values`() {
        val b = body("<body><a href=\"?a=1&amp;b=2\" title='it&#39;s'>x</a></body>")
        assertEquals("?a=1&b=2", b.elements[0].attr("href"))
        assertEquals("it's", b.elements[0].attr("title"))
    }

    @Test fun `comments doctype processing instructions and cdata`() {
        val root = Html.parse("<?xml version=\"1.0\"?><!DOCTYPE html><!-- a <p>comment</p> --><html><body><p>a<![CDATA[ <b>raw</b> ]]>z</p></body></html>")
        val p = root.first("p")!!
        assertEquals(1, p.children.size)
        assertEquals("a <b>raw</b> z", (p.children[0] as Text).text)
    }

    @Test fun `script and style bodies are raw text, not markup`() {
        val root = Html.parse("<html><head><style>p > b { color: red }</style><script>if (a < b) document.write('<p>no</p>')</script></head><body><p>yes</p></body></html>")
        assertEquals(1, root.all("p").size)
        assertEquals("p > b { color: red }", (root.first("style")!!.children[0] as Text).text)
        assertTrue((root.first("script")!!.children[0] as Text).text.contains("<p>no</p>"))
    }

    @Test fun `attributes come quoted unquoted or bare, names fold to lower case, the first duplicate wins`() {
        val e = body("<body><P CLASS=\"a b\" data-x=1 hidden ID='k' id='dup'>t</P></body>").elements[0]
        assertEquals("p", e.name)
        assertEquals(setOf("a", "b"), e.classes)
        assertEquals("1", e.attr("data-x"))
        assertEquals("", e.attr("hidden"))
        assertEquals("k", e.id)
    }

    @Test fun `self-closing anchors stay empty and a lone less-than is text`() {
        val h = body("<body><h2><a id=\"chap01\"/>CHAPTER I.<br/>Down the Rabbit-Hole</h2><p>1 < 2</p></body>")
        val h2 = h.elements[0]
        assertEquals("a br", outline(h2))
        assertEquals("CHAPTER I. Down the Rabbit-Hole", h2.text())
        assertEquals("1 < 2", h.elements[1].text())
    }

    @Test fun `nested inline elements close in order and an inline end tag cannot reach across a block`() {
        val b = body("<body><p><b>bold <i>both</i> bold</b> plain</p><div><i>x<p>y</i>z</p></div></body>")
        val p = b.elements[0]
        assertEquals("b(i)", outline(p))
        assertEquals("bold both bold plain", p.text())
        val div = b.elements[1]
        assertEquals("i(p)", outline(div))   // the stray </i> inside the p was ignored, so the p kept its place
    }

    @Test fun `input that stops inside a tag or a comment does not throw`() {
        assertNotNull(Html.parse("<p>text <b class=\"x"))
        assertNotNull(Html.parse("<p>a<!-- never closed"))
        assertNotNull(Html.parse("<title>never closed<p>still a paragraph</p>").first("p"))
        assertNotNull(Html.parse(""))
        assertNull(Html.parse("plain text only").first("p"))
    }

    @Test fun `a br with its own end tag is one element, a lone br end tag is a break`() {
        val p = body("<body><p>a<br></br>b</br>c</p></body>").elements[0]
        assertEquals("br br", outline(p))
    }

    @Test fun `a start tag that does not belong in the head closes it`() {
        val root = Html.parse("<html><head><title>T</title><meta charset=\"utf-8\"><style>p {}</style><body><p>x</p></body></html>")
        val html = root.first("html")!!
        assertEquals("head(title meta style) body(p)", outline(html))
    }

    @Test fun `any heading end tag closes the open heading`() {
        assertEquals("h2 p", outline(body("<body><h2>Title</h3><p>Body</p></body>")))
    }

    @Test fun `an abrupt empty comment ends at its own bracket`() {
        assertEquals("abc", Html.parse("<p>a<!-->b<!--->c</p>").first("p")!!.text())
    }

    @Test fun `namespaced names are matched by their local part`() {
        val root = Html.parse("<package><metadata><dc:title>T</dc:title><dc:creator>C</dc:creator></metadata></package>")
        assertEquals("T", root.first("title")?.text())
        assertEquals("T", root.first("dc:title")?.text())
        assertEquals("C", root.first("creator")?.text())
        assertEquals("title", root.first("dc:title")?.local)
    }
}
