// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import java.io.File

/** The sample books under apps/reader/testdocs, found from wherever Gradle runs the tests. */
internal object TestDocs {
    fun file(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, "testdocs/$name")
            if (f.exists()) return f
            dir = dir.parentFile
        }
        throw IllegalStateException("testdocs/$name not found above ${File("").absolutePath}")
    }
}
