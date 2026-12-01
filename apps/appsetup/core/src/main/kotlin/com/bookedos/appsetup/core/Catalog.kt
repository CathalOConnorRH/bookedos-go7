// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup.core

/**
 * What the App stores & microG page can install, where each comes from, and the signing key each must carry
 * (the design of 2026-11-16 and its review). Nothing here is shipped in the image: the person's
 * tap downloads each app from its publisher.
 *
 * Keys are the SHA-256 of the APK signing certificate, read with apksigner on 2026-11-16:
 * - microG (Services, Companion) and microG's repository: "NOGAPPS Project", the same certificate
 *   LineageOS's framework accepts for microG (com.android.internal.content.MicrogUtils).
 * - F-Droid's own client: its developer key (Ciaran Gultnieks).
 * - Aurora Store as built and signed by F-Droid (F-Droid's build key).
 *
 * A key never changes here by itself: a publisher's new key is a new release of this app, after it is checked.
 * [Pkg.floor] is the oldest version accepted (the version current on 2026-11-16); the journal raises it to every
 * version seen since, so an old release replayed to the device is refused.
 */
enum class Group(val title: String) { MICROG("microG"), AURORA("Aurora Store"), FDROID("F-Droid") }

data class Pkg(val id: String, val name: String, val group: Group, val key: String, val floor: Long, val fromMicrog: Boolean)

/** The three choices on the first page. */
enum class Choice(val title: String, val line: String, val groups: List<Group>) {
    PLAY("Popular apps", "microG and Aurora Store. Most popular apps work, no account needed.", listOf(Group.MICROG, Group.AURORA)),
    OPEN("Open-source apps only", "F-Droid. Free and open-source apps.", listOf(Group.FDROID)),
    BOTH("Both", "microG, Aurora Store and F-Droid.", listOf(Group.MICROG, Group.AURORA, Group.FDROID)),
}

object Catalog {
    const val MICROG_REPO = "https://repo.microg.org/fdroid/repo"
    const val MICROG_KEY = "9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165"   // gitleaks:allow (a public certificate fingerprint, not a secret)
    const val FDROID_REPO = "https://f-droid.org/repo"
    const val FDROID_API = "https://f-droid.org/api/v1/packages/"
    const val FDROID_CLIENT_KEY = "43238d512c1e5eb2d6569f4a3afbf5523418b82e0a3ed1552770abb9a9c9ccab"   // gitleaks:allow (a public certificate fingerprint, not a secret)
    const val FDROID_BUILD_KEY = "5c83c7672b929955dc0a1db89a5e6ae4389e2eae7ec939956041694e5815f532"   // gitleaks:allow (a public certificate fingerprint, not a secret)

    val GMS = Pkg("com.google.android.gms", "microG Services", Group.MICROG, MICROG_KEY, 252432036, true)
    // microG Services Framework (com.google.android.gsf) is left out: microG still publishes it for Android 6 (target
    // SDK 23) and Android 17 refuses to install that (INSTALL_FAILED_DEPRECATED_SDK_VERSION, Go 7, 2026-11-16). Only
    // old apps used it; microG's Self-Check lists it, and the Finish page says to pass over that one line.
    val VENDING = Pkg("com.android.vending", "microG Companion", Group.MICROG, MICROG_KEY, 84022636, true)
    val AURORA = Pkg("com.aurora.store", "Aurora Store", Group.AURORA, FDROID_BUILD_KEY, 76, false)
    val FDROID = Pkg("org.fdroid.fdroid", "F-Droid", Group.FDROID, FDROID_CLIENT_KEY, 2000053, false)

    /** In install order: microG's three first (the stores need them in place), then the stores. */
    val ALL = listOf(GMS, VENDING, AURORA, FDROID)

    fun of(group: Group): List<Pkg> = ALL.filter { it.group == group }
    fun of(groups: Collection<Group>): List<Pkg> = ALL.filter { it.group in groups }
    fun byId(id: String): Pkg? = ALL.firstOrNull { it.id == id }
}
