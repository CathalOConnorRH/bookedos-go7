// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class JsonTest {
    @Test
    fun readsValues() {
        val v = Json.parse(""" {"a": 1, "b": [true, false, null, -7], "c": "x\n\u00e9\ud83d\ude00\"\\", "d": {}} """) as Map<*, *>
        assertEquals(1L, v["a"])
        assertEquals(listOf(true, false, null, -7L), v["b"])
        assertEquals("x\n\u00e9\uD83D\uDE00\"\\", v["c"])
        assertEquals(emptyMap<String, Any?>(), v["d"])
    }

    @Test
    fun refusesWhatASignedFileMustNotHold() {
        for (bad in listOf(
            """{"a":1,"a":2}""",          // a key twice
            """{"a":1.5}""", """{"a":1e3}""", """{"a":01}""", """{"a":-}""",
            """{"a":1} x""", """{"a":1,}""", """[1,]""", """{"a"}""", """{a:1}""",
            "{\"a\":\"x\ny\"}",          // a raw line break inside a string
            """{"a":"\q"}""", """{"a":"\u12"}""", """{"a":"x""", "", "nul", """{"a":99999999999999999999}""",
            "[".repeat(40) + "]".repeat(40),
        )) assertThrows(bad, JsonException::class.java) { Json.parse(bad) }
    }
}

class JsonWriteTest {
    @org.junit.Test
    fun whatIsWrittenReadsBackTheSame() {
        val v = linkedMapOf(
            "text" to "quote \" slash \\ line\nbreak tab\t café \u0001", "n" to 42L, "neg" to -7L, "yes" to true, "no" to false, "nothing" to null,
            "list" to listOf(1L, "two", listOf<Any?>(), linkedMapOf<String, Any?>()), "map" to linkedMapOf("k" to "v"),
        )
        val text = Json.write(v)
        org.junit.Assert.assertEquals(v, Json.parse(text))
        org.junit.Assert.assertFalse(text.contains('\n'))
        org.junit.Assert.assertEquals("{\"a\":1}", Json.write(mapOf("a" to 1)))
        org.junit.Assert.assertThrows(JsonException::class.java) { Json.write(mapOf("a" to 1.5)) }
    }
}
