// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.css

/**
 * A parsed stylesheet and the cascade over it. Written from the W3C CSS 2.1 recommendation, section 6 (assigning
 * property values, cascading and inheritance): for each property the winning declaration is the one with the
 * highest importance, then specificity, then the latest in source order. Inheritance is the caller's business
 * (the element walker knows its parents); this class only answers "what does the sheet declare for this element".
 *
 * The element the caller asks about is described by [ElementRef] (tag, id, classes) plus its chain of ancestors,
 * so the cascade never depends on any particular tree type.
 */

/** What a selector sees of an element. [classes] are the space-separated class attribute tokens. */
class ElementRef(tag: String, val id: String?, val classes: Set<String>) {
    val tag: String = tag.lowercase()
}

/** One `property: value` pair, with the `!important` flag stripped off the value. */
class Declaration(val property: String, val value: String, val important: Boolean)

/** A selector list with its declaration block; [order] is the rule's position in the sheet, for source-order ties. */
class Rule(val selectors: List<Selector>, val declarations: List<Declaration>, val order: Int)

class Stylesheet(val rules: List<Rule>) {

    /**
     * The declared value of every property that applies to [element], after the cascade. [ancestors] runs from
     * the parent outward (nearest first). [inline] is the element's own `style` attribute: it sits above any
     * selector's specificity but below the sheet's `!important` declarations, as CSS 2.1 section 6.4.3 orders it.
     */
    fun resolve(element: ElementRef, ancestors: List<ElementRef>, inline: String? = null): Map<String, String> {
        val chain = ArrayList<ElementRef>(ancestors.size + 1)
        chain.add(element); chain.addAll(ancestors)
        val winners = HashMap<String, Winner>()
        for (rule in rules) {
            var best = -1
            for (s in rule.selectors) if (s.specificity > best && s.matches(chain)) best = s.specificity
            if (best < 0) continue
            for (d in rule.declarations) offer(winners, d, best, rule.order)
        }
        if (!inline.isNullOrBlank()) {
            for (d in Css.declarations(inline)) offer(winners, d, INLINE_SPECIFICITY, Int.MAX_VALUE)
        }
        return winners.mapValues { it.value.value }
    }

    private fun offer(winners: HashMap<String, Winner>, d: Declaration, specificity: Int, order: Int) {
        val had = winners[d.property]
        if (had == null || had.losesTo(d.important, specificity, order)) winners[d.property] = Winner(d.value, d.important, specificity, order)
    }

    /** This sheet followed by [other]: later rules win ties, as if the two texts were one file. */
    operator fun plus(other: Stylesheet): Stylesheet {
        if (other.rules.isEmpty()) return this
        if (rules.isEmpty()) return other
        val shifted = other.rules.map { Rule(it.selectors, it.declarations, it.order + rules.size) }
        return Stylesheet(rules + shifted)
    }

    private class Winner(val value: String, val important: Boolean, val specificity: Int, val order: Int) {
        fun losesTo(important: Boolean, specificity: Int, order: Int): Boolean {
            if (this.important != important) return important
            if (this.specificity != specificity) return specificity > this.specificity
            return order >= this.order
        }
    }

    companion object {
        val EMPTY = Stylesheet(emptyList())
        /** Above any count of id selectors a real sheet could carry. */
        const val INLINE_SPECIFICITY = 1_000_000
    }
}
