// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** The schema 2 feed, the envelope, the key list and the v2 identity: tolerant of what is new, strict about what is needed. */
class FeedTest {
    private val sha = "ab".repeat(32)

    private fun release(kind: String = "patch", build: Long = 2026112001, base: String = Kit.BASE, extra: String = "") =
        """{"kind":"$kind","name":"1.0.$build","build":$build,"base":"$base","payload":"releases/$build/bundle.zip","size":10,"sha256":"$sha","date":"2026-11-20","notes":"Fixes the light."$extra}"""

    private fun feed(vararg releases: String, serial: Long = 3, extra: String = "", times: String = """"issued":"2026-11-20T00:00:00Z","expires":"2027-01-04T00:00:00Z"""") =
        """{"schema":2,"feed":"go7-lineage-stable","device_id":"go7","variant":"lineage","serial":$serial,$times,"releases":[${releases.joinToString(",")}]$extra}""".toByteArray()

    private val system = release("system", 2026120101, "lineage-1.1.0", ""","compression":"zstd","unpacked_size":2831155200,"unpacked_sha256":"$sha"""")

    @Test
    fun parsesAndIgnoresFieldsItDoesNotKnow() {
        val f = Feed.parse(feed(release(extra = ""","min_build":2026111901,"future_field":{"a":[1,2]}"""), system, extra = ""","signed_by_tool":"2.1""""))
        assertEquals("go7-lineage-stable", f.feed); assertEquals("go7", f.deviceId); assertEquals("lineage", f.variant); assertEquals(3, f.serial)
        assertEquals(2, f.releases.size)
        val p = f.releases[0]
        assertEquals(Kind.PATCH, p.kind); assertEquals(2026111901L, p.minBuild); assertTrue(p.supported)
        val s = f.releases[1]
        assertEquals(Kind.SYSTEM, s.kind); assertEquals("zstd", s.compression); assertEquals(2831155200L, s.unpackedSize); assertTrue(s.supported)
    }

    @Test
    fun refusesWhatItNeedsWhenMissingMalformedOrUnsafe() {
        val good = release()
        val bad = listOf(
            good.replace("\"build\":2026112001", "\"build\":0"),
            good.replace("releases/2026112001/bundle.zip", "../../etc/passwd"),
            good.replace("releases/2026112001/bundle.zip", "/abs/bundle.zip"),
            good.replace("releases/2026112001/bundle.zip", "https://elsewhere.example/b.zip"),
            good.replace("releases/2026112001/bundle.zip", "releases/./x"),
            good.replace(sha, sha.uppercase()),
            good.replace(sha, "abc"),
            good.replace("2026-11-20", "Nov 20"),
            good.replace("Fixes the light.", " "),
            good.replace("\"size\":10", "\"size\":0"),
            good.replace("\"notes\":\"Fixes the light.\"", "\"notes\":5"),
            good.replace(",\"name\":\"1.0.2026112001\"", ""),
            release(extra = ""","min_build":2026112001"""),
            release(extra = ""","notes_path":"../notes.md""""),
            release("system", extra = ""","compression":"zstd""""),                                    // no unpacked size and hash
            release("system", extra = ""","compression":"zstd","unpacked_size":1000,"unpacked_sha256":"$sha""""), // not whole sectors
        )
        for (b in bad) assertThrows(b, JsonException::class.java) { Feed.parse(feed(b)) }
        assertThrows(JsonException::class.java) { Feed.parse(feed(good, good)) }                                 // a build twice
        assertThrows(JsonException::class.java) { Feed.parse(feed(good, serial = 0)) }
        assertThrows(JsonException::class.java) { Feed.parse(feed(good).toString(Charsets.UTF_8).replace("\"schema\":2", "\"schema\":1").toByteArray()) }
        assertThrows(JsonException::class.java) { Feed.parse(feed(good).toString(Charsets.UTF_8).replace("\"device_id\":\"go7\",", "").toByteArray()) }
        assertThrows(JsonException::class.java) { Feed.parse(feed(good, extra = ""","serial":4""")) }           // a key given twice
        for (times in listOf(""""issued":"2026-11-20","expires":"2027-01-04T00:00:00Z"""",
                             """"issued":"2026-11-20T00:00:00Z","expires":"2026-11-19T00:00:00Z"""",              // expires before issued
                             """"issued":"2026-11-20T00:00:00Z","expires":"2027-06-01T00:00:00Z"""",              // over 90 days
                             """"issued":"2026-11-20T00:00:00Z"""")) {
            assertThrows(times, JsonException::class.java) { Feed.parse(feed(good, times = times)) }
        }
    }

    @Test
    fun anUnknownKindOrCompressionIsReadButNeverOffered() {
        val f = Feed.parse(feed(
            release("firmware", 2026112101), release("modules", 2026112102),
            release("system", 2026112103, extra = ""","compression":"xz9""""), release("system", 2026112104),
            release(build = 2026112105, extra = ""","compression":"zstd""""), release(build = 2026112001),
        ))
        assertEquals(Kind.UNKNOWN, f.releases[0].kind)
        assertEquals(listOf(false, false, false, false, false, true), f.releases.map { it.supported })
        assertEquals(2026112001L, Selector.pick(Installed(2026111901, Kit.BASE, "Go7", hasSpare = true), f)?.build)
    }

    @Test
    fun selectorPicksTheNewestTheDeviceCanTake() {
        val f = Feed.parse(feed(
            release(build = 2026112001), release(build = 2026112003), release(build = 2026112002),
            release(build = 2026112005, base = "lineage-1.0.9"),                                // a patch for another base
            system, release(build = 2026112009, extra = ""","min_build":2026112003"""),
        ))
        val on = Installed(2026111901, Kit.BASE, "Go7")
        assertEquals(2026112003L, Selector.pick(on, f)?.build)                                 // no spare: no system; min_build holds 9 back
        assertEquals(2026120101L, Selector.pick(on.copy(hasSpare = true), f)?.build)
        assertEquals(2026112009L, Selector.pick(on.copy(build = 2026112003), f)?.build)
        assertNull(Selector.pick(on.copy(build = 2026112009), f))                              // up to date
        assertNull(Selector.pick(on.copy(build = 2027010101, hasSpare = true), f))            // never down
    }

    @Test
    fun envelopeAndSigner() {
        val k = Kit.pair(); val other = Kit.pair()
        val bytes = feed(release())
        val env = Envelope.parse(Kit.envelopeOf(bytes, k))
        assertEquals(Verifier.fingerprint(k.public), Verifier(listOf(other.public, k.public)).open(env))
        assertEquals(Verifier.fingerprint(k.public), Verifier(listOf(other.public, k.public)).signer(env.signed, env.sig))
        assertThrows(SecurityException::class.java) { Verifier(listOf(other.public)).open(env) }
        // the envelope names its key: another trusted key is not tried for it
        val renamed = Envelope(Verifier.fingerprint(other.public), env.signed, env.sig)
        assertThrows(SecurityException::class.java) { Verifier(listOf(other.public, k.public)).open(renamed) }
        val changed = Envelope(env.key, env.signed.clone().also { it[10] = (it[10] + 1).toByte() }, env.sig)
        assertThrows(SecurityException::class.java) { Verifier(listOf(k.public)).open(changed) }
        val b = Base64.getEncoder()
        for (text in listOf(
            """{"envelope":2,"key":"${env.key}","signed":"${b.encodeToString(bytes)}","sig":"${b.encodeToString(env.sig)}"}""",
            """{"envelope":1,"key":"ABC","signed":"${b.encodeToString(bytes)}","sig":"${b.encodeToString(env.sig)}"}""",
            """{"envelope":1,"key":"${env.key}","signed":"not base64!","sig":"${b.encodeToString(env.sig)}"}""",
            """{"envelope":1,"key":"${env.key}","signed":"${b.encodeToString(bytes)}"}""",
            """{"envelope":1,"key":"${env.key}","key":"${env.key}","signed":"${b.encodeToString(bytes)}","sig":"${b.encodeToString(env.sig)}"}""",
        )) assertThrows(text.take(60), JsonException::class.java) { Envelope.parse(text.toByteArray()) }
        assertThrows(JsonException::class.java) { Envelope.parse(ByteArray((Envelope.MAX + 1).toInt()) { ' '.code.toByte() }) }
    }

    @Test
    fun keyList() {
        val a = Kit.pair(); val b = Kit.pair()
        val doc = KeyDoc.parse(Json.write(Kit.keyDoc(4, listOf("release-1" to a, "release-2" to b))).toByteArray())
        assertEquals(4, doc.serial); assertEquals(listOf("release-1", "release-2"), doc.active.map { it.id })
        assertEquals(setOf(Verifier.fingerprint(a.public), Verifier.fingerprint(b.public)), doc.feedVerifier().fingerprints)
        for (bad in listOf(
            Kit.keyDoc(1, emptyList()),
            Kit.keyDoc(1, listOf("release-1" to a), retired = listOf(a)),
            Kit.keyDoc(1, listOf("release-1" to a, "release-1" to b)),
            Kit.keyDoc(1, listOf("release-1" to a)) + ("kind" to "feed"),
            Kit.keyDoc(0, listOf("release-1" to a)),
            Kit.keyDoc(1, listOf("release-1" to a)) + ("release_keys" to listOf(mapOf("id" to "release-1", "key" to Base64.getEncoder().encodeToString(a.public.encoded), "fingerprint" to "0".repeat(64)))),
        )) assertThrows(bad.toString().take(80), JsonException::class.java) { KeyDoc.parse(Json.write(bad).toByteArray()) }
    }

    @Test
    fun theV2Identity() {
        val v = Version.parse(Kit.versionText(Kit.IDENTITY))
        assertEquals(Kit.IDENTITY, v); assertTrue(v.v2)
        assertEquals(v, Version.parse(Json.write(v.map())))
        val old = Version.parse("""{"name":"1.0.0","build":2026111802,"base":"lineage-1.0.0","device":"Go7"}""")
        assertFalse(old.v2); assertNull(old.deviceId)
        assertEquals(setOf("name", "build", "base", "device"), old.map().keys)
        assertThrows(JsonException::class.java) { Version.parse("""{"schema":2,"name":"1.0.1","build":1,"base":"b","device":"Go7","device_id":"go7","variant":"lineage"}""") }
        assertThrows(JsonException::class.java) { Version.parse("""{"schema":2,"name":"1.0.1","build":1,"base":"b","device":"Go7","device_id":"Go 7","variant":"lineage","channel_family":"go7-lineage"}""") }
        assertEquals(v, Version.parse(Kit.versionText(Kit.IDENTITY).replace("}", ""","later":true}""")))
    }

    @Test
    fun channels() {
        val baked = Channel.parse(Json.parse("""{"schema":2,"url":"https://ota.bookedos.dev/v2","feeds":["go7-lineage-stable","go7-lineage-beta"],"default":"go7-lineage-stable"}""") as Map<String, Any?>)!!
        assertEquals(Kit.CHANNEL, baked)
        assertEquals("https://ota.bookedos.dev/v2/keys.json", baked.keysUrl())
        assertEquals("https://ota.bookedos.dev/v2/go7/lineage/go7-lineage-beta.json", baked.feedUrl(Kit.IDENTITY, Kit.BETA))
        assertEquals(Kit.BETA, baked.pick(Kit.BETA)); assertEquals(Kit.STABLE, baked.pick("go7-lineage-anything")); assertEquals(Kit.STABLE, baked.pick(null))
        assertTrue(baked.fits(Kit.IDENTITY))
        assertFalse(baked.fits(Kit.IDENTITY.copy(channelFamily = "go7-google")))
        assertEquals(baked, Channel.fromStatus(baked.map()))
        // the development override: any address this device allows, a test key; without feeds it follows the image's
        val dev = Channel.parse(Json.parse("""{"schema":2,"url":"http://127.0.0.1:8765/v2","key":"PEM"}""") as Map<String, Any?>, dev = true, fallback = baked)!!
        assertEquals(listOf(Kit.STABLE, Kit.BETA), dev.feeds); assertTrue(dev.dev); assertEquals("PEM", dev.key)
        for (bad in listOf("""{"url":"https://x.example/v2","feeds":["a-b"],"default":"a-b"}""",                     // no schema (a v1 file)
                           """{"schema":2,"url":"http://example.com/v2","feeds":["a-b"],"default":"a-b"}""",          // plain http elsewhere
                           """{"schema":2,"url":"https://x.example/v2","feeds":["a-b"],"default":"c-d"}""",
                           """{"schema":2,"url":"https://x.example/v2","feeds":["A B"],"default":"A B"}""",
                           """{"schema":2,"url":"https://x.example/v2","feeds":[],"default":"a"}"""))
            assertNull(bad, Channel.parse(Json.parse(bad) as Map<String, Any?>))
    }

    @Test
    fun rootedDebuggingIsReadFromThePersistentSetting() {
        assertTrue(DevSwitch.rootedDebuggingOn("mode=2\nadb_root=1\nlight=3\n"))
        assertFalse(DevSwitch.rootedDebuggingOn("adb_root=0\n"))
        assertFalse(DevSwitch.rootedDebuggingOn("adb_root=-1\n"))                   // "leave adbd alone" is not "on"
        assertFalse(DevSwitch.rootedDebuggingOn("mode=2\n"))                        // fail closed: no key
        assertFalse(DevSwitch.rootedDebuggingOn(null))                              // fail closed: no file
        assertFalse(DevSwitch.rootedDebuggingOn("adb_root=1\nadb_root=0\n"))        // the last line wins, as in the daemon
    }
}
