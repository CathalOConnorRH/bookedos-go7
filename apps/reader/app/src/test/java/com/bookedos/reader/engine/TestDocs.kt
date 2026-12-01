// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine

import java.io.File

/** The sample books under apps/reader/testdocs, found from wherever Gradle runs the tests. */
object TestDocs {
    fun file(name: String): File {
        val candidates = listOf("testdocs/$name", "../testdocs/$name", "../../testdocs/$name", "apps/reader/testdocs/$name")
        return candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: throw IllegalStateException("test document $name not found from " + File(".").absolutePath)
    }

    fun text(name: String): String = file(name).readText()
}
