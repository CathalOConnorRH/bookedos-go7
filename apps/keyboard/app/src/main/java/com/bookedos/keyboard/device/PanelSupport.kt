// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.device

import java.io.File

/**
 * What the display under the keyboard does for it. The keyboard only asks: it drives no waveform, writes no refresh
 * setting and asks for no clean of its own, because on this build the display service already does that for any
 * input method (it paints typing while keys come, keeps the dark page clean away while they do, and cleans what the
 * keyboard covered when it closes). On any other device the keyboard is an ordinary one, drawn the same way.
 */
interface PanelSupport {
    /** The display's own service manages the panel's refresh around the keyboard. */
    val managesRefresh: Boolean
    val description: String

    companion object {
        /** The build's display service is installed (tools/epdbridge, /system/bin/epdbridge). */
        fun detect(binary: File = File("/system/bin/epdbridge")): PanelSupport = if (binary.exists()) BookedOsDisplay else PlainDisplay
    }
}

object BookedOsDisplay : PanelSupport {
    override val managesRefresh = true
    override val description = "BookedOS display service"
}

object PlainDisplay : PanelSupport {
    override val managesRefresh = false
    override val description = "standard display"
}
