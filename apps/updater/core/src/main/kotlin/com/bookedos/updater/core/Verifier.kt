// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Checks signatures: ECDSA P-256 over SHA-256 of the exact bytes, DER encoded, through the platform's own
 * java.security. A key is named by its fingerprint, the SHA-256 of its SubjectPublicKeyInfo (DER), in lowercase hex.
 * [open] tries only the key an envelope names and says which key signed it, so the caller can hold the signer to its
 * role (a root key for the key list, an active release key for a feed).
 */
class Verifier(keys: List<PublicKey>) {
    private val byFingerprint: Map<String, PublicKey> = keys.associateBy { fingerprint(it) }

    val fingerprints: Set<String> get() = byFingerprint.keys

    /** The fingerprint of the key that signed [bytes], or null when none of these keys did. */
    fun signer(bytes: ByteArray, signature: ByteArray): String? = byFingerprint.entries.firstOrNull { verify(it.value, bytes, signature) }?.key

    fun verifies(bytes: ByteArray, signature: ByteArray): Boolean = signer(bytes, signature) != null

    /** Checks [e]'s signature with the key it names, which must be one of these. Returns that key's fingerprint. */
    fun open(e: Envelope): String {
        val k = byFingerprint[e.key] ?: throw SecurityException("signed by a key this device does not trust")
        if (!verify(k, e.signed, e.sig)) throw SecurityException("the signature does not verify")
        return e.key
    }

    companion object {
        fun fingerprint(k: PublicKey): String = Bytes.sha256Hex(k.encoded)

        private fun verify(k: PublicKey, bytes: ByteArray, signature: ByteArray): Boolean = try {
            val s = Signature.getInstance("SHA256withECDSA")
            s.initVerify(k)
            s.update(bytes)
            s.verify(signature)
        } catch (_: Exception) {
            false     // a signature that is not valid DER, or a key of another kind: not verified by this key
        }

        /** A public key from PEM text ("BEGIN PUBLIC KEY") or raw DER (SubjectPublicKeyInfo). Only EC keys. */
        fun publicKey(data: ByteArray): PublicKey {
            val text = String(data, Charsets.ISO_8859_1)
            val der = if (text.contains("-----BEGIN PUBLIC KEY-----")) {
                val body = text.substringAfter("-----BEGIN PUBLIC KEY-----").substringBefore("-----END PUBLIC KEY-----")
                Base64.getMimeDecoder().decode(body)
            } else data
            return KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        }
    }
}

/**
 * The one file a feed or a key list travels in, so a promotion can never leave a mismatched pair:
 * {"envelope":1, "key":"<fingerprint>", "signed":"<base64 of the exact bytes>", "sig":"<base64 DER ECDSA>"}.
 * The signature is checked over the decoded bytes, and only then are those bytes parsed.
 */
class Envelope(val key: String, val signed: ByteArray, val sig: ByteArray) {
    companion object {
        const val VERSION = 1L
        /** The largest envelope a device reads (the release tool refuses a feed above 900 KiB). */
        const val MAX = 1L shl 20

        fun parse(bytes: ByteArray): Envelope {
            if (bytes.size > MAX) throw JsonException("envelope: too large")
            val f = Fields.of(Json.parse(String(bytes, Charsets.UTF_8)), "envelope")
            if (f.long("envelope") != VERSION) throw JsonException("envelope: version ${f.long("envelope")} is not understood")
            val key = f.string("key")
            if (!Bytes.isSha256Hex(key)) throw JsonException("envelope: key must be a fingerprint (64 lowercase hex digits)")
            val d = Base64.getDecoder()
            val signed = try { d.decode(f.string("signed")) } catch (_: IllegalArgumentException) { throw JsonException("envelope: signed is not base64") }
            val sig = try { d.decode(f.string("sig")) } catch (_: IllegalArgumentException) { throw JsonException("envelope: sig is not base64") }
            if (sig.isEmpty() || sig.size > 160) throw JsonException("envelope: sig has a wrong size")
            return Envelope(key, signed, sig)
        }
    }
}
