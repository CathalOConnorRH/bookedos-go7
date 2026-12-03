// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds

import android.content.Context
import com.bookedos.reader.data.Typography
import java.io.File

/**
 * Reader's four reading families (assets/fonts/reading, put there by the reflow module from Reader's own assets; SIL
 * Open Font License) copied to this app's files, where the engine reads them by absolute path from its @font-face rules.
 * Copied once, and again when a file is missing or its size differs.
 */
object Fonts {
    private const val ASSET_DIR = "fonts/reading"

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
            android.util.Log.w("Feeds/fonts", "reading fonts not installed: ${e.message}")
        }
        Typography.bundledDir = dir.absolutePath
        return dir
    }
}
