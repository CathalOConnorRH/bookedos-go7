// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bookedos.updater.core.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import java.io.File
import java.util.Base64

/** The USB handoff's content call answers only adb's shell, and asks the engine only for a known staging id. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UsbProviderTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val provider = Robolectric.setupContentProvider(UsbProvider::class.java, "com.bookedos.updater.usb")
    private val requests get() = File(ctx.createDeviceProtectedStorageContext().filesDir, "requests")

    @Test
    fun onlyTheShellUserIsAnswered() {
        for (uid in listOf(10123, 0, 1000)) {
            ShadowBinder.setCallingUid(uid)
            for (m in listOf("check", "offer", "staging", "install", "status", "restart")) {
                val b = provider.call(m, "2026112001-5f530ac67be1", null)
                assertEquals("$uid $m", "error", b.getString("result"))
                assertTrue(b.getString("message")!!.contains("shell"))
            }
        }
        assertEquals(0, requests.listFiles()?.size ?: 0)
    }

    @Test
    fun everyReplyCarriesItselfAsBase64Json() {
        ShadowBinder.setCallingUid(UsbProvider.SHELL_UID)
        Updates(ctx)
        val b = provider.call("install", "2026112001-5f530ac67be1", null)
        val whole = Json.parse(String(Base64.getDecoder().decode(b.getString("b64")!!), Charsets.UTF_8)) as Map<*, *>
        assertEquals("error", whole["result"])
        assertEquals(b.getString("message"), whole["message"])
        ShadowBinder.setCallingUid(10123)
        assertTrue(provider.call("check", null, null).getString("b64")!!.isNotEmpty())   // refusals too
    }

    @Test
    fun theShellUserGetsAnswersAndNoInstallWithoutAnOffer() {
        ShadowBinder.setCallingUid(UsbProvider.SHELL_UID)
        Updates(ctx)                                                     // makes the app's folders, as the app does
        assertEquals("ok", provider.call("status", null, null).getString("result"))
        assertEquals("Check first", provider.call("offer", null, null).getString("message"))
        assertEquals("Give the staging id", provider.call("install", "../../etc", null).getString("message"))
        assertTrue(provider.call("install", "2026112001-5f530ac67be1", null).getString("message")!!.contains("not the update"))
        assertEquals("Unknown method", provider.call("rm", null, null).getString("message"))
        assertEquals("Nothing is waiting for a restart", provider.call("restart", null, null).getString("message"))
        assertEquals(0, requests.listFiles()?.size ?: 0)                // nothing was asked of the engine
    }
}
