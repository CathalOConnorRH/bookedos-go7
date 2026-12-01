// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.data

import android.content.Context
import java.io.File

/**
 * The bundled reading fonts (assets/fonts/reading, SIL Open Font License; see NOTICE.md) copied to the app's files, where
 * the engine can read them by absolute path from the stylesheet's @font-face rules (Typography.fontFaces). Copied once,
 * and again when a file is missing or its size differs (an update with new faces).
 */
object BookedFonts {
    const val ASSET_DIR = "fonts/reading"

    /** Installs the fonts if need be and points Typography at them. Returns the directory. */
    fun install(ctx: Context): File {
        val dir = File(ctx.filesDir, "fonts")
        try {
            dir.mkdirs()
            val am = ctx.assets
            for (name in am.list(ASSET_DIR).orEmpty()) {
                if (!name.endsWith(".ttf")) continue
                val out = File(dir, name)
                val size = try { am.openFd("$ASSET_DIR/$name").use { it.length } } catch (_: Exception) { -1L }
                if (out.exists() && (size < 0 || out.length() == size)) continue
                am.open("$ASSET_DIR/$name").use { input -> out.outputStream().use { input.copyTo(it) } }
            }
        } catch (e: Exception) {
            android.util.Log.w("Reader/fonts", "bundled fonts not installed: ${e.message}")
        }
        Typography.bundledDir = dir.absolutePath
        return dir
    }
}
