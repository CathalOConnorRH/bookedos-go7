// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Base64

/**
 * Libby's services, as a reading app sees them:
 *  - sentry.libbyapp.com, the account: linking this reader, the shelf (cards, loans, holds), holds, loans, downloads.
 *    Every call carries the linked identity as a bearer token.
 *  - thunder.api.overdrive.com, the catalog: a library's titles and what it has of each. Public, no account.
 *
 * Unofficial: Libby publishes no API for reading apps. The calls follow what open clients document (docs/
 * plugin-research-api.md) and what was then seen live; none of their code is used. The paths, headers, field names and
 * fixed values that Libby checks are kept as the service expects them, and docs/provenance.md says where each was
 * learned. One request at a time, only when asked; a "whoa" (slow down) stops everything with a message rather than a
 * retry.
 *
 * Linking, as Libby does it now: this reader asks for a setup code and shows it, the person types it on a device
 * already signed in (Libby, Menu, Copy To Another Device, Enter Setup Code), and this reader then collects the account.
 *
 * Each call is noted in the log as method, path, status and Libby's word for the outcome, with the word from the service
 * behind it when there is one (tag "Libby"): never a token, a code, a query or a body, so the log says where a link
 * stopped without holding anything that opens the account. The catalog's calls are noted the same way, with its own
 * word ("BadRequest"), and never the search words.
 */
class LibbyApi(
    private val http: Http, private val store: LibbyStore,
    private val log: (String) -> Unit = { android.util.Log.i("Libby", it) },
    private val now: () -> Long = System::currentTimeMillis,
) {

    /**
     * A refusal or failure, with a sentence for the person ([message]), Libby's own word for it ([result]) if any, and
     * the word of the service behind Libby ([upstream], "TitleNoLongerAvailable") when it passed one on.
     */
    open class LibbyError(val code: Int, val result: String, message: String, val upstream: String = "") : Exception(message)

    // ------------------------------------------------------------------ linking

    /**
     * A setup code to show, the identity it belongs to, and when it stops working. The identity is renewed while the
     * link is collected, so the code carries the latest one to the next Check.
     */
    class LinkCode(val code: String, identity: String, val expiresAt: Long) {
        var identity: String = identity
            internal set
        /** "1234 5678", as Libby prints it. */
        val shown: String get() = if (code.length == 8) code.substring(0, 4) + " " + code.substring(4) else code
    }

    sealed interface LinkState {
        /** Not typed in yet. */
        object Waiting : LinkState
        /** Too late: a new code is needed. */
        object Expired : LinkState
        class Linked(val shelf: Shelf) : LinkState
    }

    fun startLink(): LinkCode {
        val anon = mint(null)
        val r = sentry("GET", "/chip/clone/code?code=&role=pointer", identity = anon, keep = null)
        val code = JSONObject(r).optString("code")
        if (code.isBlank()) throw LibbyError(0, "", "Libby did not give a setup code. Try again in a minute.")
        return LinkCode(code, anon, now() + CODE_LIFE_MS)
    }

    /**
     * After the code has been typed in: collect the account onto this reader, or say it has not been yet.
     *
     * Libby is asked even once the minute is up: the code may have been typed in time and Check tapped later, and only
     * Libby knows. A lost chip on the way (Libby answering "missing_chip", which a fresh identity meets on the clone)
     * gets a renewed identity and one more try, as every other call does. The account is only kept once Libby sends at
     * least one library card for it: a link without one is an empty device, not the account.
     */
    fun checkLink(c: LinkCode): LinkState {
        val keep: (String) -> Unit = { c.identity = it }
        val renewAny: (String) -> String = { mint(it) }         // a new link may name its chip afresh; nothing to guard yet
        val poll = try {
            JSONObject(sentry("GET", "/chip/clone/code?code=${enc(c.code)}&role=pointer", identity = c.identity, keep = keep, renewWith = renewAny))
        } catch (e: LibbyError) {
            // a refusal after the minute is the code running out; a failure on Libby's side (5xx) says nothing either way
            if (now() > c.expiresAt && e.result != "whoa" && e.code in 400..499) return LinkState.Expired else throw linking(e)
        }
        val blessing = poll.optString("blessing")
        if (poll.optString("result") != "fulfilled" || blessing.isBlank())
            return if (now() > c.expiresAt || poll.optString("result") == "expired") LinkState.Expired else LinkState.Waiting
        try {
            sentry("POST", "/chip/clone", JSONObject().put("blessing", blessing).toString(), identity = c.identity, keep = keep, renewWith = renewAny)
            c.identity = mint(c.identity)                    // the account's own identity now: the old one still reads as empty
        } catch (e: LibbyError) { throw linking(e) }
        // a code can be used over a link (Import from another device, from Libraries): the link it replaces is kept aside,
        // with its shelf, and put back if the new one turns out to hold nothing, rather than leave the reader unlinked
        val before = store.identity; val saved = store.saved(); val lostBefore = store.lost
        val another = before.isNotEmpty() && shortChip(before) != shortChip(c.identity)
        // put back as it was, a link Libby had lost still reading as lost
        fun undo() { if (before.isEmpty()) store.unlink() else { store.identity = before; store.restore(saved); if (lostBefore) store.lose(before) } }
        store.identity = c.identity
        // another account's link: nothing of the old one (its shelf, results, records) may show under it, even when the
        // new shelf does not come at once (review R7); what the tab holds in memory goes once the link is kept, so an
        // import that is undone leaves it as it was (review 2, S10)
        if (another) store.dropShelf()
        fun kept(s: Shelf): LinkState { if (another) LibbyPlugin.forget(); return LinkState.Linked(s) }
        val shelf = try { sync() } catch (e: LibbyError) {
            if (e.code != 401 && e.result != "missing_chip") return kept(Shelf.EMPTY)   // linked; the shelf comes on Refresh
            undo(); throw linking(e)
        } catch (_: java.io.IOException) { return kept(Shelf.EMPTY) }
        if (shelf.cards.isEmpty()) { undo(); throw LibbyError(0, "no_cards", NO_CARDS) }
        return kept(shelf)
    }

    /** A refusal while linking, said as such: the "link it in Settings" sentence would send someone to where they are. */
    private fun linking(e: LibbyError): LibbyError =
        if (e.code == 401 || e.result == "missing_chip") LibbyError(e.code, e.result, LINK_REFUSED) else e

    // ------------------------------------------------------------------ libraries and cards

    /**
     * Libraries by name, city or ZIP code, from Libby's own library search (locate.libbyapp.com): public, no account.
     * Noted in the log as the catalog's calls are, without the words searched for.
     */
    fun findLibraries(query: String): List<LibraryHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val r = http.send(Http.Request("GET", "$LOCATE/autocomplete/" + enc(q).replace("+", "%20"), mapOf("Accept" to "application/json"), null))
        log("GET /autocomplete ${r.code}")
        if (r.code == 429 || result(r) == "whoa") {
            store.slowUntil = now() + SLOW_MS
            throw LibbyError(r.code, "whoa", "Libby's library search asked this reader to slow down. Try again in a few minutes.")
        }
        if (r.code !in 200..299) throw LibbyError(r.code, "", "Libby's library search is not answering properly right now (HTTP ${r.code}). Try again later.")
        return try { LibraryJson.hits(r.body) } catch (_: Exception) { throw LibbyError(r.code, "", "Libby's library search sent an answer this reader could not read.") }
    }

    /**
     * A card being signed in, and the identity that goes with it: the account's own while this reader is linked (the card
     * joins the account, on every device linked to it), else one made for it ([fresh]), kept as the account's only once
     * a card is in. Nothing typed is kept here: the card number and PIN go in the one request that signs the card in.
     */
    class SignIn internal constructor(identity: String, val fresh: Boolean) {
        var identity: String = identity
            internal set
    }

    fun beginSignIn(): SignIn =
        if (store.linked && !store.expired) { refreshIfOld(); SignIn(store.identity, fresh = false) } else SignIn(mint(null), fresh = true)

    /** How [websiteId]'s library signs its readers in: its card systems and what each asks for. */
    fun signInForms(s: SignIn, websiteId: String): SignInForms {
        val body = try { sentry("GET", "/auth/forms/${enc(websiteId)}", identity = s.identity, keep = keeper(s), renewWith = renewer(s)) }
            catch (e: LibbyError) { throw if (e.code in 400..499 && e.result !in setOf("whoa", "client_upgrade_required")) LibbyError(e.code, e.result, FORMS_FAILED, e.upstream) else e }
        return try { LibraryJson.forms(websiteId, body) } catch (_: Exception) { throw LibbyError(0, "", FORMS_FAILED) }
    }

    /** Libby wants a person to pass its check before it signs this card in ([key]: the check's, from the library's forms). */
    class CaptchaNeeded(val key: String) : LibbyError(401, "captcha_required", "Libby wants to check that a person is signing in.")

    /** A card signed in: the card ([card], null when the shelf did not come to show it) and the shelf now. */
    class Added(val card: Card?, val shelf: Shelf)

    /**
     * Sign [form]'s card in with [username] and, when the form asks for one, [pin]: the request Libby's own sign-in
     * sends (ils, username, password, and the check's answer when Libby asked for one: [captcha]). Libby checks them with
     * the library and answers with the account's cards. The identity is then made again, so it carries the card (one
     * made before it does not, and Libby will not open a loan with it), and the shelf fetched.
     *
     * Refusals: [CaptchaNeeded]; the library not answering; the card or PIN not accepted, with what the library said
     * when it said something. Neither the number nor the PIN is logged or kept.
     */
    fun signIn(s: SignIn, forms: SignInForms, form: SignInForm, username: String, pin: String, captcha: String? = null): Added {
        val before = if (s.fresh) emptySet() else store.shelf().cards.mapTo(HashSet()) { it.id }
        val body = JSONObject().put("ils", form.ils).put("username", username.trim())
        if (form.pinLabel != null) body.put("password", pin)
        if (!captcha.isNullOrBlank()) body.put("captcha", captcha)
        val r = signInCall("/auth/link/${enc(forms.websiteId)}", body.toString(), s)
        if (r.code !in 200..299) throw signInRefused(r, forms.captchaKey, form)
        return signedIn(s, r.body, before)
    }

    /**
     * A library that signs its readers in on its own page ([SignInForm.external]): once they have, Libby sends them back
     * to [SIGN_IN_RETURN] with a [continuation], which is sent on to Libby as its own app does, to finish. Only a path
     * under /auth/ is sent, and only to Libby's account service, whatever the page came back with.
     */
    fun completeExternal(s: SignIn, continuation: String): Added {
        val path = continuationPath(continuation) ?: throw LibbyError(0, "", "The library's sign-in did not come back the way Libby's does. Try again.")
        val before = if (s.fresh) emptySet() else store.shelf().cards.mapTo(HashSet()) { it.id }
        val r = signInCall(path, null, s)
        if (r.code !in 200..299) throw signInRefused(r, "", null)
        return signedIn(s, r.body, before)
    }

    /** Name [cardId] [name] in Libby, as its Rename Card does. The shelf is the caller's to fetch after. */
    fun renameCard(cardId: String, name: String) { sentry("PUT", "/card/${enc(cardId)}?card_name=${enc(name.trim())}") }

    /**
     * Take [cardId] off the Libby account, as Libby's Remove Card does: on every device linked to it. The library card
     * itself is untouched, and can be signed in again. The shelf is the caller's to fetch after.
     */
    fun removeCard(cardId: String) { sentry("DELETE", "/card/${enc(cardId)}"); store.confirmed(cardId) }

    /** A sign-in's request, with a lost chip renewed once and the request sent again, as every other call does. */
    private fun signInCall(path: String, json: String?, s: SignIn): Http.Response {
        var r = sentryRaw("POST", path, json, s.identity)
        if (r.code == 403 && result(r) == "missing_chip") {
            val next = renewer(s)(s.identity)
            keeper(s)(next)
            r = sentryRaw("POST", path, json, next)
        }
        return r
    }

    private fun keeper(s: SignIn): (String) -> Unit = { next -> val was = s.identity; s.identity = next; if (!s.fresh) store.swapIdentity(was, next) }
    private fun renewer(s: SignIn): (String) -> String = if (s.fresh) { id -> mint(id) } else { id -> renew(id) }

    /** A sign-in turned down, in words; [form] null for a library's own page. */
    private fun signInRefused(r: Http.Response, captchaKey: String, form: SignInForm?): LibbyError {
        val res = result(r)
        return when {
            res == "captcha_required" -> CaptchaNeeded(captchaKey)
            // Libby's own word for the library not answering, whatever the status it comes with
            res == "communication_failure" -> LibbyError(r.code, res, NO_LIBRARY)
            res == "whoa" || res == "client_upgrade_required" || r.code >= 500 -> error(r)
            res == "missing_chip" -> LibbyError(r.code, res, "Libby lost track of this reader for a moment. Try again.")
            form == null -> LibbyError(r.code, res, "Libby did not finish signing in with the library. Try again.", upstream(r))
            else -> {
                val said = librarySaid(r)
                val what = if (form.pinLabel != null) "The library did not accept that card and PIN. Check both and try again."
                    else "The library did not accept that card. Check it and try again."
                LibbyError(r.code, res.ifBlank { "not_accepted" }, what + if (said.isNotEmpty()) " It said: \"$said\"" else "", upstream(r))
            }
        }
    }

    /**
     * What the library said about a card it did not accept (Libby passes it on as "userExplanation"), as plain text
     * and short: for the person signing in, never for the log.
     */
    private fun librarySaid(r: Http.Response): String = try {
        val up = JSONObject(r.body).optJSONObject("upstream")
        val raw = up?.optString("userExplanation").orEmpty()
        raw.replace(Regex("(?i)<br\\s*/?>|</?(p|div|li)[^>]*>"), " ").replace(Regex("<[^>]*>"), "").replace(Regex("\\s+"), " ").trim().let { if (it.length > 240) it.take(237).trimEnd() + "..." else it }
    } catch (_: Exception) { "" }

    /**
     * After Libby has taken a card: the card just signed in (the one signed in last, else one [before] did not have),
     * the old copy of a card signed in again taken off (see below), the identity made again with the card in it, and
     * the shelf.
     *
     * Libby merges a card signed in again into a new one, and names the old one in the new one's "mergedCardIds"; its
     * own app then removes the old one from the account, and so does this reader, only for a card Libby names so and
     * still lists, so the library does not show twice.
     */
    private fun signedIn(s: SignIn, body: String, before: Set<String>): Added {
        val cards = try { JSONObject(body).optJSONArray("cards") } catch (_: Exception) { null }
        val list = if (cards == null) emptyList() else (0 until cards.length()).mapNotNull { cards.optJSONObject(it) }
        // the card signed in last, as Libby's app picks it; with no dates, one this reader did not have, else the last
        val newest = list.filter { it.optString("authorizeDate").isNotBlank() }.maxByOrNull { it.optString("authorizeDate") }
            ?: list.firstOrNull { it.optString("cardId").let { id -> id.isNotBlank() && id !in before } } ?: list.lastOrNull()
        val id = newest?.optString("cardId").orEmpty()
        val listed = list.mapTo(HashSet()) { it.optString("cardId") }
        newest?.optJSONArray("mergedCardIds")?.let { merged ->
            for (i in 0 until merged.length()) {
                val old = merged.optString(i)
                if (old.isNotBlank() && old != id && old in listed)
                    sentry("DELETE", "/card/${enc(old)}", identity = s.identity, keep = keeper(s), renewWith = renewer(s))
            }
        }
        val next = mint(s.identity)
        if (shortChip(next) != shortChip(s.identity)) {
            if (!s.fresh) store.lose(s.identity)
            throw LibbyError(401, "chip_changed", if (s.fresh) "Libby did not keep this sign-in. Try again." else RELINK)
        }
        val was = s.identity
        s.identity = next
        // a fresh sign-in's identity becomes the account's; the account's own, renewed, only if it is still the one kept
        if (s.fresh) {
            // over a link that ran out: that account's shelf is not this one's, and must not show under it if the sync
            // below fails (review 2, S9), as an import over a link does (review R7)
            val old = store.identity
            store.identity = next
            if (old.isNotEmpty() && shortChip(old) != shortChip(next)) { store.dropShelf(); LibbyPlugin.forget() }
        } else store.swapIdentity(was, next)
        if (id.isNotBlank()) store.confirmed(id)
        val shelf = try { sync() } catch (e: LibbyError) {
            if (s.fresh && (e.code == 401 || e.result == "missing_chip")) { store.unlink(); throw LibbyError(e.code, e.result, "Libby did not keep this sign-in. Try again.") }
            return Added(null, store.shelf())
        } catch (_: java.io.IOException) { return Added(null, store.shelf()) }
        if (s.fresh && shelf.cards.isEmpty()) { store.unlink(); throw LibbyError(0, "no_cards", "Libby signed in but sent no library card back. Try again in a minute.") }
        return Added(shelf.card(id), shelf)
    }

    // ------------------------------------------------------------------ the shelf

    /** Cards, loans and holds, kept for the tab to show straight away next time. */
    fun sync(): Shelf {
        refreshIfOld()
        val asked = store.identity
        val body = sentry("GET", "/chip/sync")
        val o = JSONObject(body)
        if (o.optString("result") != "synchronized") throw LibbyError(0, o.optString("result"), "Libby did not send your shelf. Try Refresh.")
        // another account linked while this was out (Import from another device): its shelf is not this one (review R9);
        // checked and kept under the store's lock, so the link cannot change in between (review 2, S11)
        if (!store.putShelfIf(shortChip(asked), body)) throw LibbyError(0, "changed", "Libby's account on this reader changed meanwhile. Tap Refresh.")
        return LibbyJson.shelf(body)
    }

    // ------------------------------------------------------------------ the catalog

    /**
     * One page of [card]'s library for [query], narrowed and ordered by [filters]. Ebooks only: the reader has nothing to
     * do with an audiobook. A blank [query] is a list with no search word (seen live: the catalog takes no query at all),
     * of a [subject] (OverDrive's subject id) when one is named. The facets are left out: nothing here reads them, and
     * they are most of the page (450 to 830 KB of JSON, against about 120 KB without them, seen live).
     */
    fun search(card: Card, query: String, page: Int = 1, filters: SearchFilters = SearchFilters(), subject: String = ""): SearchPage {
        if (card.libraryKey.isBlank()) throw LibbyError(0, "", "This card's library is not known yet. Refresh, then search again.")
        val q = StringBuilder("$THUNDER/libraries/${enc(card.libraryKey)}/media?")
        if (query.isNotBlank()) q.append("query=").append(enc(query)).append('&')
        q.append("mediaTypes=ebook&page=$page&perPage=$PER_PAGE")
        if (subject.isNotBlank()) q.append("&subject=").append(enc(subject))

        if (filters.availableOnly) q.append("&showOnlyAvailable=true")
        q.append("&sortBy=").append(enc(filters.sort.ifBlank { SearchFilters.RELEVANCE })).append("&includeFacets=false&x-client-id=dewey")
        val r = catalog("GET", q.toString().removePrefix(THUNDER))
        if (r.code !in 200..299) throw catalogError(r, "The catalog does not know this card's library. Refresh, then search again.",
            "The library's catalog could not run that search")
        return try { LibbyJson.searchPage(r.body, page, PER_PAGE, filters) } catch (_: org.json.JSONException) { throw LibbyError(r.code, "", UNREADABLE) }
    }

    /**
     * The subjects [card]'s library has ebooks in, with how many, from the facets of a one-title page of its whole
     * catalog (the only call here that keeps them: about 80 KB sent at Riverside, seen live, most of it other facets).
     */
    fun subjects(card: Card): List<Subject> {
        if (card.libraryKey.isBlank()) throw LibbyError(0, "", "This card's library is not known yet. Refresh, then try again.")
        val r = catalog("GET", "/libraries/${enc(card.libraryKey)}/media?mediaTypes=ebook&page=1&perPage=1&x-client-id=dewey")
        if (r.code !in 200..299) throw catalogError(r, "The catalog does not know this card's library. Refresh, then try again.",
            "The library's catalog did not send its subjects")
        return try { LibbyJson.subjects(r.body) } catch (_: org.json.JSONException) { throw LibbyError(r.code, "", UNREADABLE) }
    }

    /**
     * What [libraryKey]'s library has of [ids] right now, by title id. A search's numbers are a snapshot; this is the
     * catalog's live answer, asked just before a borrow, after a refusal, and for results that have sat a while. At most
     * [AVAILABILITY_BATCH] ids go in one call, one call after another. Public, no account; one unknown id makes Libby
     * refuse the whole call (seen live), so only ids Libby gave are asked about.
     */
    fun availability(libraryKey: String, ids: List<String>): Map<String, Availability> {
        if (libraryKey.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, Availability>()
        for (batch in ids.filter { it.isNotBlank() }.distinct().chunked(AVAILABILITY_BATCH)) {
            val body = JSONObject().put("ids", JSONArray(batch)).toString()
            val r = catalog("POST", "/libraries/${enc(libraryKey)}/media/availability?x-client-id=dewey", body)
            if (r.code !in 200..299) throw catalogError(r, "The library's catalog does not know one of these titles.", "The library's catalog did not say what it has")
            out.putAll(try { LibbyJson.availability(r.body) } catch (_: Exception) { emptyMap() })
        }
        return out
    }

    /**
     * [titleId]'s full record in [card]'s library catalog: the description, the series and the rest that a loan or hold
     * from the sync comes without. Public, no account.
     */
    fun title(card: Card, titleId: String): TitleInfo {
        if (card.libraryKey.isBlank()) throw LibbyError(0, "", "This card's library is not known yet. Refresh, then try again.")
        val r = catalog("GET", "/libraries/${enc(card.libraryKey)}/media/${enc(titleId)}?x-client-id=dewey")
        if (r.code !in 200..299) throw catalogError(r, "The library's catalog does not have this title any more.", "The library's catalog did not send this title")
        return try { LibbyJson.info(JSONObject(r.body)) } catch (_: Exception) { throw LibbyError(r.code, "", "Libby did not send this title's details.") }
    }

    /**
     * What kind of title [titleId] is (ebook, audiobook, magazine), from [card]'s library catalog: for a record that came
     * without one, so a borrow never guesses. A failed lookup is a refusal, never a default kind: Libby would lend the
     * wrong one.
     */
    fun kindOf(card: Card, titleId: String): String {
        val refused = "Libby did not say what kind of title this is, so nothing was borrowed. Try again in a minute."
        if (card.libraryKey.isBlank()) throw LibbyError(0, "", "This card's library is not known yet. Refresh, then try again.")
        val r = try { catalog("GET", "/libraries/${enc(card.libraryKey)}/media/${enc(titleId)}?x-client-id=dewey") }
            catch (_: java.io.IOException) { throw LibbyError(0, "", refused) }
        if (r.code == 429 || result(r) == "whoa") throw catalogError(r, refused, refused)       // a slow-down stops everything, as ever
        if (r.code !in 200..299) throw LibbyError(r.code, "", refused)
        val kind = try { JSONObject(r.body).optJSONObject("type")?.optString("id").orEmpty() } catch (_: Exception) { "" }
        return kind.ifBlank { throw LibbyError(r.code, "", refused) }
    }

    // ------------------------------------------------------------------ holds and loans (these change the account)

    /**
     * A hold, delivered as soon as it comes in. The body is the one Libby's web app sends: the suspension alone, no email
     * address. Returns where the hold stands in line, from the hold Libby sends back; null when it does not say.
     */
    fun placeHold(card: Card, titleId: String): Int? =
        LibbyJson.lineFrom(sentry("POST", "/card/${enc(card.id)}/hold/${enc(titleId)}", JSONObject().put("days_to_suspend", 0).toString()))

    fun cancelHold(cardId: String, titleId: String) { sentry("DELETE", "/card/${enc(cardId)}/hold/${enc(titleId)}") }

    /**
     * The lending periods Libby offers for [titleId] on [cardId] (for a borrow, and for a renewal of a loan): its options
     * and the one it prefers; none when it names none.
     */
    fun periods(cardId: String, titleId: String): Periods {
        val body = sentry("GET", "/card/${enc(cardId)}/loan/${enc(titleId)}/periods")
        return try { LibbyJson.periods(JSONObject(body)) } catch (_: Exception) { Periods.NONE }
    }

    /**
     * The periods to offer for [titleId]: the title's own from Libby, else the card's preference for [kind] as the one
     * option (the card's list may not be the title's, so nothing is offered to choose from it), else none (the borrow
     * then names none and Libby uses its default). A refusal of the periods call falls back the same way, except those
     * that stop everything: a "whoa", a lost link, an outdated client.
     */
    fun loanPeriods(card: Card, titleId: String, kind: String): Periods {
        val offered = try { periods(card.id, titleId) } catch (e: LibbyError) {
            if (e.result == "whoa" || e.result == "missing_chip" || e.result == "client_upgrade_required" || (e.code == 401 && !cardRefused(e))) throw e
            Periods.NONE
        }
        return if (offered.preferred != null) offered else card.period(kind)?.let { Periods.one(it) } ?: Periods.NONE
    }

    /** The one period [loanPeriods] would pick when nobody chooses. */
    fun loanPeriod(card: Card, titleId: String, kind: String): Period? = loanPeriods(card, titleId, kind).preferred

    /**
     * Borrow a title that is on the shelf (or a hold that has come in) for [period], or with no period named when it is
     * null. The kind is the title's own; a record without one has it looked up ([kindOf]) rather than guessed. The body
     * carries the reporting context Libby's web app sends with every borrow, naming this client's version.
     *
     * Returns the loan Libby sends back (its end, for "due Oct 7"), or null when the answer is not one.
     */
    fun borrow(card: Card, info: TitleInfo, luckyDay: Boolean, period: Period?): Loan? {
        val kind = info.kind.ifBlank { kindOf(card, info.id) }
        val answer = sentry("POST", "/card/${enc(card.id)}/loan/${enc(info.id)}", loanBody(kind, luckyDay, period))
        return LibbyJson.lent(answer, info.copy(kind = kind), card.id)
    }

    /**
     * Renew a loan whose window has opened ([Loan.renewable]) for [period]: the borrow's call made with PUT, and the
     * borrow's body (docs/plugin-research-api.md, section 4). Libby then sets the new end; the loan it sends back
     * carries it, or null when the answer is not one. Libby turns it down while others wait for the title.
     */
    fun renew(card: Card, info: TitleInfo, period: Period?): Loan? {
        val kind = info.kind.ifBlank { kindOf(card, info.id) }
        val answer = sentry("PUT", "/card/${enc(card.id)}/loan/${enc(info.id)}", loanBody(kind, false, period))
        return LibbyJson.lent(answer, info.copy(kind = kind), card.id)
    }

    /**
     * A borrow's (and a renewal's) body: the period when there is one, the kind, lucky_day, and reporting_context,
     * where Libby's web app names itself on every borrow: the client's name, its version (the [CLIENT] the identity call
     * sends, without its "d:") and the environment. Those names and values are Libby's (docs/provenance.md); the keys go
     * in the order this reader has always sent them.
     */
    private fun loanBody(kind: String, luckyDay: Boolean, period: Period?): String {
        val body = JSONObject()
        if (period != null) body.put("period", period.n).put("units", period.unit)
        // lucky_day always goes, 0 or 1: libby-archiver reports a 500 for a borrow without it
        body.put("title_format", kind).put("lucky_day", if (luckyDay) 1 else 0)
        val self = linkedMapOf("clientName" to "Dewey", "clientVersion" to CLIENT.removePrefix("d:"), "environment" to "charlie")
        return body.put("reporting_context", JSONObject(self)).toString()
    }

    fun returnLoan(cardId: String, titleId: String) { sentry("DELETE", "/card/${enc(cardId)}/loan/${enc(titleId)}") }

    /**
     * Where to fetch a loan's file in [formatId] (a DRM-free one: the reader never asks for the others). Libby answers
     * with the address in JSON; older services redirected instead, and both are taken. The identity is the caller's to
     * renew first ([refreshIfOld]), so a renewal that fails is told apart from a fulfil that was asked for.
     */
    fun downloadUrl(cardId: String, titleId: String, formatId: String): String {
        val path = "/card/${enc(cardId)}/loan/${enc(titleId)}/fulfill/${enc(formatId)}"
        var r = sentryRaw("GET", path, null)
        // as every other call: a lost chip is renewed once and the call tried again (fulfilment is where it shows most)
        if (r.code == 403 && result(r) == "missing_chip") { val was = store.identity; store.swapIdentity(was, renew(was)); r = sentryRaw("GET", path, null) }
        if (r.code in 300..399) r.location?.takeIf { it.startsWith("https://") }?.let { return it }
        if (r.code !in 200..299) throw error(r, path)
        val href = try { JSONObject(r.body).optJSONObject("fulfill")?.optString("href") ?: "" } catch (_: Exception) { "" }
        if (!href.startsWith("https://")) throw LibbyError(r.code, "", "Libby did not give a download for this book.")
        return href
    }

    // ------------------------------------------------------------------ reading a loan in Libby's own reader

    /** Where Libby's own reader shows a loan: its per-loan read host, with the signed pass that opens it there. */
    class ReadPass(val url: String, val expires: Long)

    /**
     * A loan opened for reading in Libby's own web reader, the way Libby's web app opens one: the gateway answers with
     * an address on a host of the loan's own and a pass (its "message"), and loading that address with the pass
     * appended starts the reader's session there. Libby's reader renders the book and keeps it under the loan's terms;
     * nothing of the book passes through this app. Only a libbyapp.com host over https is taken, since the page runs
     * script in the app's window.
     */
    fun openLoan(cardId: String, titleId: String, kind: String = "ebook"): ReadPass {
        refreshIfOld()
        val o = JSONObject(sentry("GET", "/open/${openKind(kind)}/card/${enc(cardId)}/title/${enc(titleId)}"))
        val web = o.optJSONObject("urls")?.optString("web").orEmpty()
        val message = o.optString("message")
        if (!isLibbyHost(web) || message.isBlank()) throw LibbyError(0, "", "Libby did not open this book. Try again, or read it in Libby.")
        val expires = o.optString("expires").takeIf { it.isNotBlank() }?.let { try { LibbyJson.expiry(it) } catch (_: Exception) { 0L } } ?: 0L
        return ReadPass(web + (if ('?' in web) "&" else "?") + message.removePrefix("?"), expires)
    }

    // ------------------------------------------------------------------ the identity

    /**
     * An identity lasts about a week. Renewed when under two days are left (a renewal while it is still good gives a
     * fresh week); once it has run out, the reader has to be linked again.
     */
    fun refreshIfOld(within: Long = 2 * DAY_MS) {
        val id = store.identity
        if (id.isEmpty()) throw LibbyError(401, "", NOT_LINKED)
        val exp = claims(id)?.optLong("exp", 0L) ?: 0L
        if (exp > 0 && exp * 1000 < now()) throw LibbyError(401, "expired", RELINK)
        if (exp > 0 && exp * 1000 - now() < within) store.swapIdentity(id, renew(id))
    }

    /**
     * [current] renewed. Only kept when it is the same chip: an answer naming another one would be a fresh anonymous
     * device, and storing it would quietly swap the account for an empty one.
     */
    private fun renew(current: String): String {
        val next = mint(current)
        if (shortChip(next) != shortChip(current)) { store.lose(current); throw LibbyError(401, "chip_changed", RELINK) }
        return next
    }

    /** A new identity: anonymous with no [current] one, else the renewal of [current]. Always with its check value. */
    private fun mint(current: String?): String {
        val v = current?.let { shortChip(it) }?.let { "&v=${enc(it)}" } ?: ""
        val o = JSONObject(sentry("POST", "/chip?c=${enc(CLIENT)}&s=0$v", identity = current ?: "", keep = null,
            extra = mapOf("Accept-Language" to checkValue(current))))
        return o.optString("identity").ifBlank { throw LibbyError(0, "", "Libby did not answer as expected. Try again in a minute.") }
    }

    // ------------------------------------------------------------------ the wire

    /**
     * A call to the account service as [identity] (the account's, unless a link is being made). "missing_chip" means the
     * service lost track of that identity: it is renewed once with [renewWith], kept with [keep], and the call tried again.
     * [keep] null: no second try (asking for an identity, or for a code with one just made).
     */
    private fun sentry(
        method: String, path: String, json: String? = null, identity: String = store.identity,
        keep: ((String) -> Unit)? = { store.swapIdentity(identity, it) }, renewWith: (String) -> String = { renew(it) }, extra: Map<String, String> = emptyMap(),
    ): String {
        var r = sentryRaw(method, path, json, identity, extra)
        if (keep != null && r.code == 403 && result(r) == "missing_chip" && identity.isNotEmpty()) {
            val next = renewWith(identity)
            keep(next)
            r = sentryRaw(method, path, json, next, extra)
        }
        if (r.code !in 200..299) throw error(r, path)
        return r.body
    }

    /**
     * A call to the catalog ([path] under [THUNDER], its x-client-id included): public, no account, so no token and
     * none of the account's dress. Noted in the log as the account's calls are, the query left out.
     */
    private fun catalog(method: String, path: String, json: String? = null): Http.Response {
        val r = http.send(Http.Request(method, THUNDER + path, mapOf("Accept" to "application/json"), json))
        log(listOf(method, path.substringBefore('?'), r.code.toString(), catalogWord(r)).filter { it.isNotBlank() }.joinToString(" "))
        return r
    }

    /**
     * A catalog failure in the catalog's own words. It knows no account, so nothing here says to link again or to
     * refresh the shelf: a title it does not have reads [notFound], another refusal "[refused] (HTTP 400).". Its word
     * goes in [LibbyError.upstream], never in [LibbyError.result], where the account's words ("missing_chip") would
     * stop everything. A "whoa" or a 429 is the same slow-down as the account's, and does stop everything.
     */
    private fun catalogError(r: Http.Response, notFound: String, refused: String): LibbyError {
        val word = catalogWord(r)
        if (r.code == 429 || result(r) == "whoa" || word == "whoa") {
            store.slowUntil = now() + SLOW_MS
            return LibbyError(r.code, "whoa", "The library's catalog asked this reader to slow down. Try again in a few minutes.", word)
        }
        val msg = when {
            r.code >= 500 -> "The library's catalog is not answering properly right now (HTTP ${r.code}). Try again later."
            r.code == 404 -> notFound
            else -> "$refused (HTTP ${r.code})."
        }
        return LibbyError(r.code, "", msg, word)
    }

    /** The catalog's word for a refusal ({ errorCode: "BadRequest", message: ... }), a single word or "", never its free text. */
    private fun catalogWord(r: Http.Response): String =
        if (r.code in 200..299) "" else try { JSONObject(r.body).let { o -> word(o.opt("errorCode")).ifBlank { word(o.opt("result")) } } } catch (_: Exception) { "" }

    /** One request, dressed as Libby's own web app sends it ([AS_LIBBYS_PAGE]), the identity as its bearer token. */
    private fun sentryRaw(method: String, path: String, json: String?, identity: String = store.identity, extra: Map<String, String> = emptyMap()): Http.Response {
        val h = LinkedHashMap(AS_LIBBYS_PAGE)
        h.putAll(extra)
        if (identity.isNotEmpty()) h["Authorization"] = "Bearer $identity"
        val r = http.send(Http.Request(method, SENTRY + path, h, json))
        log(listOf(method, path.substringBefore('?'), r.code.toString(), result(r), upstream(r)).filter { it.isNotBlank() }.joinToString(" "))
        return r
    }

    /**
     * A failure as a sentence someone can act on. A 5xx is Libby failing, whatever word comes with it (its checkout
     * answers "upstream_failure" and may still have lent the book), so it is told apart before any refusal is read.
     */
    private fun error(r: Http.Response, path: String = ""): LibbyError {
        val res = result(r); val up = upstream(r)
        if (res == "whoa") store.slowUntil = now() + SLOW_MS
        val msg = when {
            res == "whoa" -> "Libby asked this reader to slow down. Try again in a few minutes."
            r.code >= 500 -> "Libby is not answering properly right now (HTTP ${r.code}). Try again later."
            res == "client_upgrade_required" -> "Libby has changed how it talks to readers. This plugin needs an update."
            // the library turning down one card is not the link: the link and every other card still work
            cardRefused(r.code, up) -> cardRefusal(path)
            res == "missing_chip" || r.code == 401 -> NOT_LINKED
            r.code == 404 -> "Libby does not have that any more. Refresh to see your shelf as it is."
            up.isNotBlank() || res.isNotBlank() -> refusal(res, up)
            else -> "Libby refused that (HTTP ${r.code})."
        }
        return LibbyError(r.code, res, msg, up)
    }

    private fun result(r: Http.Response): String = try { JSONObject(r.body).optString("result") } catch (_: Exception) { "" }

    /**
     * The card's library could not confirm the card: a 401 whose upstream word names the patron or the card
     * ("PatronCardFailedAuthentication", seen live on 2026-09-24 when Lakeside would not take a borrow). Libby says so
     * itself when a card needs signing in to again; the reader's link is fine.
     */
    private fun cardRefusal(path: String): String {
        val id = CARD_IN_PATH.find(path)?.groupValues?.get(1)
        id?.let { store.refuse(it) }
        val name = id?.let { store.shelf().card(it)?.name }
        return (name ?: "Your library") + CARD_REFUSED
    }

    /**
     * The service behind Libby's word for a refusal ("TitleNoLongerAvailable"), read from "upstream" whatever its shape:
     * a word, an object naming one, a list of them. "" when there is none. Only a single word is taken, never free text,
     * so it can go in the log.
     */
    private fun upstream(r: Http.Response): String = try { word(JSONObject(r.body).opt("upstream")) } catch (_: Exception) { "" }

    private fun word(v: Any?): String = when (v) {
        is String -> v.trim().takeIf { WORD.matches(it) }.orEmpty()
        is JSONObject -> listOf("errorCode", "code", "errorName", "error", "result").firstNotNullOfOrNull { k -> word(v.opt(k)).ifBlank { null } }.orEmpty()
        is JSONArray -> (0 until v.length()).firstNotNullOfOrNull { word(v.opt(it)).ifBlank { null } }.orEmpty()
        else -> ""
    }

    companion object {
        /**
         * What a call from Libby's own page carries besides its token: JSON wanted, the page it comes from
         * (libbyapp.com, a sibling of the service's host, hence "same-site"), the browser's marks for a script's fetch,
         * and no cached answer. Standard browser headers with the values a libbyapp.com tab gives them; the list was
         * learned from libby-dashboard.koplugin, which sends the same (docs/provenance.md).
         */
        private val AS_LIBBYS_PAGE: Map<String, String> = linkedMapOf(
            // in the order this reader has always sent them (HttpURLConnection keeps it), so a borrow or a sync traced
            // today still matches one traced before
            "Accept" to "application/json",
            "Origin" to "https://libbyapp.com", "Referer" to "https://libbyapp.com/",
            "Sec-Fetch-Dest" to "empty", "Sec-Fetch-Mode" to "cors", "Sec-Fetch-Site" to "same-site",
            "Cache-Control" to "no-cache", "Pragma" to "no-cache",
        )

        const val SENTRY = "https://sentry.libbyapp.com"
        /** Libby's library search, by name, city or ZIP code (public). */
        const val LOCATE = "https://locate.libbyapp.com"
        /**
         * Where Libby sends someone back to once they have passed its check or signed in on their library's own page: a
         * page of Libby's own app, which this reader stops at without loading, to read what came with it ("captcha",
         * "continuation"). Libby's web app has the same page for the same end.
         */
        const val SIGN_IN_RETURN = "https://libbyapp.com/interview/authenticate/card"
        /** Libby's check that a person is signing in, on its own page, for [key] (the library's forms name it). */
        fun checkPage(key: String): String = "$SENTRY/auth/captcha?key=${enc(key)}&continuation=${enc(SIGN_IN_RETURN)}"
        /** A library's own sign-in page, by way of Libby, for its card system [ils]. */
        fun libraryPage(websiteId: String, ils: String): String =
            "$SENTRY/auth/link/${enc(websiteId)}?ils=${enc(ils)}&continuation=${enc(SIGN_IN_RETURN)}"
        /** [url] is Libby sending the person back ([SIGN_IN_RETURN]), with or without what it carries. */
        fun isSignInReturn(url: String): Boolean = url == SIGN_IN_RETURN || url.startsWith("$SIGN_IN_RETURN?") || url.startsWith("$SIGN_IN_RETURN#")
        /**
         * The path to send a library sign-in's [continuation] to: its path and query on Libby's account service, as an
         * address or a path, and only under /auth/ (nothing else is sent with the account's token from a page's say-so).
         */
        fun continuationPath(continuation: String): String? {
            val c = continuation.trim()
            val path = try {
                if (c.startsWith("https://") || c.startsWith("//")) java.net.URI(if (c.startsWith("//")) "https:$c" else c).let { u ->
                    if (u.host != null && u.host != java.net.URI(SENTRY).host) return null
                    u.rawPath + (u.rawQuery?.let { "?$it" } ?: "")
                } else if (c.startsWith("/")) c else "/$c"
            } catch (_: Exception) { return null }
            return path.takeIf { it.startsWith("/auth/") && ".." !in it }
        }
        const val FORMS_FAILED = "Libby could not say how this library signs its readers in just now. Wait a moment and try again."
        const val NO_LIBRARY = "Libby could not reach the library to check the card. That is often for a moment only: wait a little and try again."
        const val THUNDER = "https://thunder.api.overdrive.com/v2"
        /** The Libby web client version the identity call names. Libby answers client_upgrade_required when it is too old. */
        const val CLIENT = "d:22.0.3"
        const val PER_PAGE = 24
        /**
         * The most ids sent in one availability call: a batch size of this reader's, which keeps each answer near 230
         * KB. libby-archiver reports 100 as the catalog's cap, but the catalog answered 101 and 120 ids in one call
         * when checked live on 2026-09-24 (docs/provenance.md).
         */
        const val AVAILABILITY_BATCH = 100
        /** A setup code works for 60 seconds (Libby's own answer carries an expiry 60 s out). */
        const val CODE_LIFE_MS = 60_000L
        private const val DAY_MS = 24 * 3_600_000L
        const val NOT_LINKED = "This reader is not linked to Libby. Link it in Settings, Libby."
        /** After the card's library name: the library would not confirm the card (see cardRefused). */
        const val CARD_REFUSED = " could not confirm your library card. Sign in to it again: Settings, Libby, Your libraries."
        private val CARD_IN_PATH = Regex("/card/([^/?]+)")
        private val CARD_WORD = Regex("patron|card", RegexOption.IGNORE_CASE)
        /** A 401 from the card's library about the card itself, not the reader's link to Libby. */
        fun cardRefused(code: Int, upstream: String) = code == 401 && CARD_WORD.containsMatchIn(upstream)
        fun cardRefused(e: LibbyError) = cardRefused(e.code, e.upstream)
        const val LINK_REFUSED = "Libby did not accept this reader. Show a new code and try again."
        const val NO_CARDS = "Libby sent no library cards from that device, so nothing changed here. Check Libby there shows your card, then show a new code."
        const val RELINK = "The link to Libby has run out. Add your libraries again: Settings, Libby, Your libraries."
        const val UNREADABLE = "The library's catalog sent an answer this reader could not read. Try again later."
        /** How long to leave Libby alone after it says "whoa". */
        const val SLOW_MS = 10 * 60_000L
        private val WORD = Regex("[A-Za-z][A-Za-z0-9_.-]{0,63}")

        /** The service's word for a copy that went between the look and the borrow. */
        const val TITLE_GONE = "TitleNoLongerAvailable"
        /** What [TITLE_GONE] reads as. Whether a hold can be placed instead is for the tab to add: it knows the title and the card. */
        const val TAKEN = "The last copy was just taken."

        /**
         * A refusal in words: the ones worth a sentence of their own, the rest read out plainly ("hold_limit_reached",
         * "PatronHasTooManyLoans": "hold limit reached", "patron has too many loans"). The service's word is the more
         * telling when Libby's own is only that the service failed.
         */
        fun refusal(result: String, upstream: String = ""): String {
            if (TITLE_GONE in listOf(result, upstream)) return TAKEN
            val w = if (upstream.isNotBlank() && (result.isBlank() || result.startsWith("upstream"))) upstream else result.ifBlank { upstream }
            return "Libby said no: ${plainWords(w)}."
        }

        /** "hold_limit_reached" and "PatronHasTooManyLoans" as plain lowercase words. */
        fun plainWords(w: String): String =
            w.replace('_', ' ').replace(Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])"), " ").lowercase().replace(Regex("\\s+"), " ").trim()

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        /** The identity's claims (the JWT's middle part), or null when it is not one. */
        fun claims(jwt: String): JSONObject? = try {
            JSONObject(String(Base64.getUrlDecoder().decode(jwt.split('.')[1].trimEnd('='))))
        } catch (_: Exception) { null }

        /** The gateway's word for a kind of loan: "book" for an ebook, as Libby's web app says it. */
        fun openKind(kind: String): String = when (kind) { "audiobook" -> "audiobook"; "magazine" -> "magazine"; else -> "book" }

        /** An https address on Libby's own hosts (libbyapp.com and its per-loan subdomains), and nothing else. */
        fun isLibbyHost(url: String): Boolean = try {
            val u = java.net.URI(url)
            u.scheme == "https" && u.host != null && (u.host == "libbyapp.com" || u.host.endsWith(".libbyapp.com"))
        } catch (_: Exception) { false }

        /** What the check value is taken from while there is no token yet. A protocol value: see [checkValue]. */
        private const val ANON_SEED = "cudlkahllcnsjxhbmddl"

        /**
         * The Accept-Language value an identity call carries. Going back from the end of the current token (or of
         * [ANON_SEED] while there is none), it is the fifth and the sixth lowercase letter met; a token with fewer
         * gives what it has. Libby hands out an identity without it too, but marks it as on probation (the token's
         * "prbn" claim), and only a renewal that sends the right value clears the mark.
         *
         * The rule and the word were learned from libby-dashboard.koplugin, which sends the same value; this is written
         * from the rule, not from its code. Checked against Libby on 2026-09-23: a renewal with no value or a wrong one
         * came back still marked, one with this value came back clear, and the Boox's first link went through once it
         * was sent (docs/plugin-research-api.md, docs/provenance.md).
         */
        fun checkValue(identity: String?): String {
            val from = if (identity.isNullOrEmpty()) ANON_SEED else identity
            val kept = StringBuilder(2)
            var met = 0
            var i = from.length
            while (i > 0 && met < 6) {
                val c = from[--i]
                if (c !in 'a'..'z') continue
                met++
                if (met >= 5) kept.append(c)
            }
            return kept.toString()
        }

        /** The short chip id the renewal names: the chip id up to its first hyphen. */
        fun shortChip(jwt: String): String? = claims(jwt)?.optJSONObject("chip")?.optString("id")?.substringBefore('-')?.takeIf { it.isNotBlank() }
    }
}
