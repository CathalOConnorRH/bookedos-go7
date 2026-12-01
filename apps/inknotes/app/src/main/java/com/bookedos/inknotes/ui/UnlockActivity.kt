// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle

/**
 * The lock, asked for the way the device asks for it (2026-09-22).
 *
 * BiometricPrompt drew its own keypad inside its own panel, and on this device the two action keys
 * came out as black circles with nothing on them, while the reader's real lock screen was fine.
 * The difference was the host, not the keys: the prompt panel hosts KeyguardPinFlowView itself. So
 * this asks through KeyguardManager instead, which hands the request to the screen that already
 * works, and this activity exists only to receive its answer.
 *
 * No title and no description of ours (2026-09-23). The panel prints the app's name and icon
 * and says what it wants said; anything passed here is one more line nobody asked for, and passing the
 * app's own name printed it twice.
 *
 * It is invisible and takes no part in anything else: the window is transparent, it is out of
 * recents, and it finishes the moment the answer comes back.
 */
class UnlockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)
        if (savedInstanceState != null) return   // already asked; the answer is on its way
        val km = getSystemService(KeyguardManager::class.java)
        val intent = try {
            km?.createConfirmDeviceCredentialIntent(null, null)
        } catch (e: Exception) { null }
        if (intent == null) { AppLock.couldNotAsk(this); finish(); return }
        try { startActivityForResult(intent, ASK) }
        catch (e: Exception) { AppLock.couldNotAsk(this); finish() }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != ASK) return
        if (resultCode == RESULT_OK) { AppLock.opened(); finish() }
        else AppLock.refused(this)               // turned away: the app goes with it
    }

    override fun onBackPressed() { AppLock.refused(this) }

    private companion object { const val ASK = 41 }
}
