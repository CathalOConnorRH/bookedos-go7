// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.plugin.libby.LibbyAccountActivity
import com.bookedos.reader.ui.LibraryActivity
import com.bookedos.reader.ui.SettingsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The status bar's icons show against the app: white over the dark app, black over the light one (never black on black). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatusBarTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private var was = false

    @After fun tearDown() { Prefs(ctx).darkMode = was }

    private fun lightIcons(a: android.app.Activity) = !WindowCompat.getInsetsController(a.window, a.window.decorView).isAppearanceLightStatusBars

    @Test fun iconsFollowTheAppsInk() {
        was = Prefs(ctx).darkMode
        for (dark in listOf(true, false)) {
            Prefs(ctx).darkMode = dark
            for (cls in listOf(LibraryActivity::class.java, SettingsActivity::class.java, LibbyAccountActivity::class.java)) {
                val a = Robolectric.buildActivity(cls).setup().get()
                assertEquals("${cls.simpleName}, dark app $dark: light icons", dark, lightIcons(a))
                a.finish()
            }
        }
    }
}
