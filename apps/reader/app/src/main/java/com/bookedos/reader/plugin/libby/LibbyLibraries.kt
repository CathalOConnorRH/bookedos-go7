// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import org.json.JSONArray
import org.json.JSONObject

/**
 * Adding a library to Libby from this reader, with its card number and PIN (2026-09-24: "repeating the process of
 * needing to use another device would become annoying"). What Libby's own sign-in asks for, learned from its web app's
 * requests and seen live on 2026-09-24 for Riverside (websiteId 443), Lakeside (114) and State Community
 * Colleges (110621): docs/plugin-research-api.md, "Signing a card in".
 */

/**
 * A library found by name, city or ZIP code in Libby's library search: [websiteId] is what signing in names, [key] the
 * library's catalog name there ("poudreriver"), [place] where its first branch is ("Fort Collins, CO").
 */
data class LibraryHit(val websiteId: String, val name: String, val key: String, val place: String)

/**
 * One way to sign in at a library. A library that shares Libby with others (Lakeside: Hillview, Fairview, Brookfield and
 * more) has one per member library, each with its own card system ([ils]).
 *
 * [local]: a card number (or whatever [userLabel] names) and, when [pinLabel] is not null, a PIN, typed here and sent to
 * Libby, which checks them with the library. Otherwise ([external]) the library signs its readers in on a page of its
 * own, opened here for them to use.
 */
data class SignInForm(
    val ils: String, val type: String, val name: String,
    val userLabel: String, val userHint: String,
    val pinLabel: String?, val pinHelp: String,
    val alwaysCaptcha: Boolean = false,
) {
    val local: Boolean get() = type == LOCAL
    val external: Boolean get() = type == EXTERNAL
    companion object { const val LOCAL = "Local"; const val EXTERNAL = "External" }
}

/**
 * A library's ways to sign in ([forms], only those this reader offers), and the key of the check Libby may ask a person
 * to pass first ([captchaKey], "" when it names none). [others]: ways it has that are not offered here (a card made
 * from a phone number, a library that has moved), so an empty list can say why.
 */
data class SignInForms(val websiteId: String, val forms: List<SignInForm>, val captchaKey: String, val others: List<String> = emptyList())

object LibraryJson {

    /**
     * Libby's library search ({ branches: [ { city, regionCode, systems: [ { websiteId, name, fulfillmentId } ] } ] }):
     * each library once, in the order of its first branch, where that branch is.
     */
    fun hits(body: String): List<LibraryHit> {
        val out = LinkedHashMap<String, LibraryHit>()
        for (b in objects(JSONObject(body).optJSONArray("branches"))) {
            val place = listOf(b.optString("city"), b.optString("regionCode")).map { it.trim() }.filter { it.isNotEmpty() && it != "null" }.joinToString(", ")
            for (s in objects(b.optJSONArray("systems"))) {
                val id = s.opt("websiteId")?.toString().orEmpty().trim()
                val name = s.optString("name").trim()
                if (id.isEmpty() || id == "null" || name.isEmpty() || id in out) continue
                out[id] = LibraryHit(id, name, s.optString("fulfillmentId"), place)
            }
        }
        return out.values.toList()
    }

    /**
     * A library's sign-in forms (GET auth/forms/{websiteId}): { forms: [ { type, ilsName, displayName, local: { username:
     * { enabled, key, label }, password: { enabled, key, label } }, pinHelpUrl, alwaysRequireCaptcha } ], captcha: { key } }.
     * A local form whose card-number field is off is left out (there would be nothing to type), and so are the ways to
     * get a new card and a library's ghost form.
     */
    fun forms(websiteId: String, body: String): SignInForms {
        val o = JSONObject(body)
        val forms = ArrayList<SignInForm>(); val others = ArrayList<String>()
        for (f in objects(o.optJSONArray("forms"))) {
            val type = f.optString("type")
            val ils = f.optString("ilsName").trim()
            val name = f.optString("displayName").trim().ifBlank { ils }
            // a visitor's form belongs to another library (the card's home), and a ghost form is Libby's own
            val visitor = if (f.isNull("visitorHomeWebsiteId")) "" else f.optString("visitorHomeWebsiteId").trim()
            val offered = ils.isNotEmpty() && !f.optBoolean("isGhost", false) && visitor.isEmpty()
            when {
                !offered -> {}
                type == SignInForm.LOCAL -> {
                    val user = f.optJSONObject("local")?.optJSONObject("username")
                    val pin = f.optJSONObject("local")?.optJSONObject("password")
                    if (user != null && !user.optBoolean("enabled", true)) continue
                    forms += SignInForm(
                        ils, type, name,
                        userLabel = label(user, "card-number"), userHint = hint(user, "card-number"),
                        pinLabel = if (pin?.optBoolean("enabled", false) == true) label(pin, "pin") else null,
                        pinHelp = url(f.optString("pinHelpUrl")),
                        alwaysCaptcha = f.optBoolean("alwaysRequireCaptcha", false),
                    )
                }
                type == SignInForm.EXTERNAL -> forms += SignInForm(ils, type, name, "", "", null, "", f.optBoolean("alwaysRequireCaptcha", false))
                else -> others += type
            }
        }
        return SignInForms(websiteId, forms, o.optJSONObject("captcha")?.optString("key").orEmpty(), others)
    }

    /**
     * A sign-in field's name, in this reader's words: the library's own label when it gives one (in sentence case, many
     * are written in capitals), else the field's key ("CardNumber", "PhoneLast4Digits"), else [fallback].
     */
    fun label(field: JSONObject?, fallback: String): String {
        val own = field?.optString("label")?.trim().orEmpty().takeIf { it.isNotEmpty() && it != "null" }
        if (own != null) return sentence(own)
        val key = dashed(field?.optString("key")?.trim().orEmpty().takeIf { it.isNotEmpty() && it != "null" } ?: fallback)
        return LABELS[key] ?: when {
            key.startsWith("birthdate") -> "Date of birth"
            else -> key.replace('-', ' ').replaceFirstChar { it.uppercase() }
        }
    }

    /** A line under a field, when its key needs one: where the number is, or the form a date takes. */
    fun hint(field: JSONObject?, fallback: String): String {
        val key = dashed(field?.optString("key")?.trim().orEmpty().takeIf { it.isNotEmpty() && it != "null" } ?: fallback)
        return when {
            key in setOf("card-number", "library-card", "barcode") -> "Printed on the card, often beneath its barcode."
            key == "library-card-or-username" -> "No username yet? Try the card's number instead."
            key.startsWith("birthdate-") -> "As " + key.removePrefix("birthdate-").uppercase()
            else -> ""
        }
    }

    /** "CardNumber" as "card-number", "PhoneLast4Digits" as "phone-last-4-digits", as Libby names its fields. */
    fun dashed(key: String): String =
        key.replace(Regex("(?<=[a-z])(?=[A-Z0-9])|(?<=[0-9])(?=[A-Za-z])|(?<=[A-Z])(?=[A-Z][a-z])"), "-").replace('_', '-').lowercase()

    /** A label written in capitals as a sentence, the short words that are always capitals kept so ("PIN", "ID"). */
    fun sentence(s: String): String {
        if (s.any { it.isLowerCase() }) return s
        val lower = s.lowercase().replaceFirstChar { it.uppercase() }
        return lower.replace(Regex("\\b(pin|id|zip)\\b", RegexOption.IGNORE_CASE)) { it.value.uppercase() }
    }

    /** A help link as an https address, or "" (an http one is taken as https: the library's own site either way). */
    private fun url(u: String): String {
        val t = u.trim()
        return when {
            t.startsWith("https://") -> t
            t.startsWith("http://") -> "https://" + t.removePrefix("http://")
            else -> ""
        }
    }

    /** The fields this reader names in its own words, by the key Libby gives them. */
    private val LABELS = mapOf(
        "card-number" to "Card number", "library-card" to "Card number", "barcode" to "Card number",
        "library-card-or-username" to "Card number or username", "username" to "Username", "login" to "Login",
        "user-id" to "User ID", "id-number" to "ID number", "student-id" to "Student ID", "email-address" to "Email address",
        "pin" to "PIN", "password" to "Password", "pin-or-password" to "PIN or password",
        "phone-last-4-digits" to "Last 4 digits of your phone number", "phone-number" to "Phone number",
        "phone-number-or-password" to "Phone number or password", "last-name" to "Last name", "first-name" to "First name",
    )

    private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}
