// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class JsonTest {
    @Test fun readsEveryKindOfValue() {
        val v = Json.parse("""{"s":"x","i":42,"n":-7,"d":1.5,"e":2e3,"t":true,"f":false,"z":null,"a":[1,"two",[]],"o":{}}""")
            as Map<*, *>
        assertEquals("x", v["s"])
        assertEquals(42L, v["i"])
        assertEquals(-7L, v["n"])
        assertEquals(1.5, v["d"])
        assertEquals(2000.0, v["e"])
        assertEquals(true, v["t"])
        assertEquals(false, v["f"])
        assertNull(v["z"])
        assertEquals(listOf(1L, "two", emptyList<Any>()), v["a"])
        assertEquals(emptyMap<String, Any>(), v["o"])
        assertEquals(listOf("s", "i", "n", "d", "e", "t", "f", "z", "a", "o"), v.keys.toList())
    }

    @Test fun readsStringEscapesAndSurrogatePairs() {
        val s = Json.parse("\"a\\\"b\\\\c\\/d\\n\\t\\u00e9\\ud83d\\ude00\"") as String
        assertEquals("a\"b\\c/d\n\t\u00e9\uD83D\uDE00", s)
        assertEquals(0x1F600, s.codePointAt(s.length - 2))
    }

    @Test fun forgivesTrailingCommasBomAndRawControls() {
        val v = Json.parse("\uFEFF { \"a\": [1, 2, ], \"b\": \"line\nbreak\", } ") as Map<*, *>
        assertEquals(listOf(1L, 2L), v["a"])
        assertEquals("line\nbreak", v["b"])
    }

    @Test fun rejectsBrokenJson() {
        for (bad in listOf("", "{", "{\"a\" 1}", "[1 2]", "\"open", "{\"a\":tru}", "01x", "{} {}", "\"\\x\"", "[.5]")) {
            try {
                Json.parse(bad)
                fail("accepted: $bad")
            } catch (_: JsonException) {
            }
        }
    }

    @Test fun keepsBigNumbersAsDoubles() {
        assertEquals(1.0E20, Json.parse("100000000000000000000"))
        assertEquals(9007199254740993L, Json.parse("9007199254740993"))
    }
}
