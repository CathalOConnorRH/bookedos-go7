// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64

/**
 * Signed key lists and feeds made in the tests, the way the release tool makes them (the tool's own output is checked
 * against the same code in ReleaseFixtureTest): envelopes, key roles, serials, times.
 */
object Kit {
    const val STABLE = "go7-lineage-stable"
    const val BETA = "go7-lineage-beta"
    const val BASE = "lineage-1.0.1"
    val NOW: Long = Instant.parse("2026-11-21T00:00:00Z").toEpochMilli()
    val IDENTITY = Version("1.0.1", 2026111901, BASE, "Go7", "go7", "lineage", "go7-lineage")
    val CHANNEL = Channel("https://ota.bookedos.dev/v2", listOf(STABLE, BETA), STABLE)

    fun pair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun sign(bytes: ByteArray, kp: KeyPair): ByteArray = Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(bytes); sign() }

    fun envelope(doc: Map<String, Any?>, kp: KeyPair): ByteArray = envelopeOf(Json.write(doc).toByteArray(), kp)

    fun envelopeOf(signed: ByteArray, kp: KeyPair): ByteArray {
        val b = Base64.getEncoder()
        return Json.write(linkedMapOf("envelope" to 1L, "key" to Verifier.fingerprint(kp.public), "signed" to b.encodeToString(signed), "sig" to b.encodeToString(sign(signed, kp)))).toByteArray()
    }

    fun keyDoc(serial: Long, active: List<Pair<String, KeyPair>>, retired: List<KeyPair> = emptyList(), expires: String? = null): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>("schema" to 1L, "kind" to "keys", "serial" to serial, "issued" to "2026-11-20T00:00:00Z")
        if (expires != null) m["expires"] = expires
        m["release_keys"] = active.map { (id, kp) -> linkedMapOf("id" to id, "key" to Base64.getEncoder().encodeToString(kp.public.encoded)) }
        m["retired"] = retired.map { Verifier.fingerprint(it.public) }
        return m
    }

    fun feed(
        name: String, serial: Long, releases: List<Map<String, Any?>>, deviceId: String = "go7", variant: String = "lineage",
        issued: String = "2026-11-20T00:00:00Z", expires: String = "2027-01-04T00:00:00Z", extra: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> = linkedMapOf<String, Any?>(
        "schema" to 2L, "feed" to name, "device_id" to deviceId, "variant" to variant, "serial" to serial,
        "issued" to issued, "expires" to expires, "releases" to releases,
    ).apply { putAll(extra) }

    fun patch(build: Long, name: String, payload: ByteArray, base: String = BASE, notes: String = "Fixes for $name."): Map<String, Any?> = linkedMapOf(
        "kind" to "patch", "name" to name, "build" to build, "base" to base, "payload" to "releases/$build/bundle.zip",
        "size" to payload.size.toLong(), "sha256" to Bytes.sha256Hex(payload), "date" to "2026-11-20", "notes" to notes,
        "notes_path" to "releases/$build/notes.md",
    )

    fun system(build: Long, name: String, zst: ByteArray, unpackedSize: Long, unpackedSha: String): Map<String, Any?> = linkedMapOf(
        "kind" to "system", "name" to name, "build" to build, "base" to "lineage-$name", "payload" to "releases/$build/system.img.zst",
        "size" to zst.size.toLong(), "sha256" to Bytes.sha256Hex(zst), "date" to "2026-11-20", "notes" to "A new system.",
        "compression" to "zstd", "unpacked_size" to unpackedSize, "unpacked_sha256" to unpackedSha,
    )

    /** version.json text for [v] (schema 2). */
    fun versionText(v: Version): String = Json.write(v.map())

    /** A patch bundle whose version.json is [v] carried forward, with one tool file of [content]. */
    fun bundle(file: File, v: Version, content: String): ByteArray {
        val entries = listOf(
            T.Entry("/system/bin/sample-tool", "replace", content.toByteArray(), mode = "0755"),
            T.Entry(Version.PATH, "replace", versionText(v).toByteArray()),
        )
        T.bundle(file, v.build, v.base, entries)
        return file.readBytes()
    }

    /** A key set: root, two release keys, and the first key list (root-signed, release-1 active). */
    class Keys {
        val root = pair()
        val rel1 = pair()
        val rel2 = pair()
        val first: ByteArray = envelope(keyDoc(1, listOf("release-1" to rel1)), root)
        val roots get() = listOf(root.public)
    }
}
