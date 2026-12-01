// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup

/**
 * App stores & microG as a step of first-time setup: LineageOS's setup app opens whatever answers
 * org.lineageos.settings.device.SUW_SETTINGS (its device-specific page, after Wi-Fi) for a result, and goes on to its
 * next page on RESULT_OK, back on RESULT_CANCELED. Choose and Install, or Skip (with how to install later). Its own
 * class only for the manifest: MainActivity is singleTask, which cannot return a result.
 */
class SetupStepActivity : MainActivity() {
    override val inSetup: Boolean get() = true
}
