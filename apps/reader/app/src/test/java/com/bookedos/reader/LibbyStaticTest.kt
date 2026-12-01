// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.net.Uri
import com.bookedos.reader.plugin.libby.LibbyStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Only Libby's reader's own program files are kept for offline opening (2026-10-31), never a book's. */
@RunWith(RobolectricTestRunner::class)
class LibbyStaticTest {
    private fun key(u: String) = LibbyStatic.keyOf(Uri.parse(u))

    @Test fun theReadersFilesAndNothingElse() {
        assertEquals("bifocal-9.2.1-aa" to "themes/read/dewey/theme.js", key("https://bflat.read.libbyapp.com/_d/bifocal-9.2.1-aa/themes/read/dewey/theme.js"))
        assertEquals("bifocal-9.2.1-aa" to "themes/read/dewey/inc/str/en-US.js", key("https://bflat.read.libbyapp.com/_d/bifocal-9.2.1-aa/themes/read/dewey/inc/str/en-US.js"))
        assertEquals("bifocal-9.2.1-aa" to "themes/read/dewey/theme.css", key("https://bflat.read.libbyapp.com/_d/bifocal-9.2.1-aa/themes/read/dewey/theme.css"))
        assertNull("a book's page", key("https://dewey-e67a4d373346d7edd3fc52ec734ead57.read.libbyapp.com/c90.xhtml"))
        assertNull("the loan's own page", key("https://dewey-e67a4d373346d7edd3fc52ec734ead57.read.libbyapp.com/?m=abc"))
        assertNull("another host", key("https://example.com/_d/bifocal-9.2.1-aa/theme.js"))
        assertNull("not https", key("http://bflat.read.libbyapp.com/_d/bifocal-9.2.1-aa/theme.js"))
        assertNull("a query", key("https://bflat.read.libbyapp.com/_d/bifocal-9.2.1-aa/theme.js?x=1"))
        assertNull("up a folder", key("https://bflat.read.libbyapp.com/_d/bifocal-9.2.1-aa/../../x.js"))
        assertNull("not a script or sheet", key("https://bflat.read.libbyapp.com/_d/bifocal-9.2.1-aa/img/a.png"))
    }
}
