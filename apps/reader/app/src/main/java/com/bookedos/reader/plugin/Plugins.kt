// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin

import android.content.Context
import com.bookedos.reader.plugin.libby.LibbyPlugin

/** Every plugin the reader has. A new one is written as a [ReaderPlugin] and added here. */
object Plugins {
    val all: List<ReaderPlugin> = listOf(LibbyPlugin)

    fun enabled(ctx: Context): List<ReaderPlugin> = all.filter { it.isEnabled(ctx) }
    fun byId(id: String): ReaderPlugin? = all.firstOrNull { it.id == id }
}
