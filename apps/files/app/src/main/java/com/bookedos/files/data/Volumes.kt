// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import com.bookedos.files.core.PathPolicy
import java.io.File
import java.nio.file.Path

/** A mounted storage volume. [id] is "primary" for internal storage, else the volume's folder name (its UUID). */
data class Volume(val id: String, val label: String, val root: File, val removable: Boolean, val primary: Boolean) {
    fun space(): Pair<Long, Long> = try { StatFs(root.path).let { it.totalBytes to it.availableBytes } } catch (_: Exception) { 0L to 0L }
}

object Volumes {
    fun list(ctx: Context): List<Volume> {
        val sm = ctx.getSystemService(StorageManager::class.java) ?: return emptyList()
        return sm.storageVolumes.mapNotNull { v ->
            val dir = v.directory ?: return@mapNotNull null
            val state = v.state
            if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) return@mapNotNull null
            Volume(if (v.isPrimary) "primary" else dir.name, if (v.isPrimary) "Internal storage" else v.getDescription(ctx), dir, v.isRemovable, v.isPrimary)
        }
    }

    fun primary(ctx: Context): Volume? = list(ctx).firstOrNull { it.primary }

    fun of(ctx: Context, p: Path): Volume? = list(ctx).filter { p.startsWith(it.root.toPath()) }.maxByOrNull { it.root.path.length }

    /** The policy over the volumes mounted right now. */
    fun policy(ctx: Context): PathPolicy = PathPolicy(list(ctx).map { it.root.toPath() })
}

/** All files access, checked each time it matters (plan R1a: a revocation in Settings stands, and the app falls back). */
object Access {
    fun allFiles(): Boolean = Environment.isExternalStorageManager()

    fun grantIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
}
