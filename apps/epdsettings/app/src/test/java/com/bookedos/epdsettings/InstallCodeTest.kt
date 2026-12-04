// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import org.junit.Assert.assertTrue
import org.junit.Test

class InstallCodeTest {
    /** The updater's end of the question: the same method and key, and an answer only until setup is done. */
    @Test fun theUpdaterAnswersTheSameQuestion() {
        val text = java.io.File("../../updater/app/src/main/java/com/bookedos/updater/NoticeProvider.kt").readText()
        assertTrue("\"install_code\"" in text && "putString(\"code\"" in text && "user_setup_complete" in text)
    }
}
