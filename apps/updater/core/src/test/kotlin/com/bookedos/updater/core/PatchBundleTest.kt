// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class PatchBundleTest {
    private val dir = T.tempDir("bundle")
    private fun put(path: String, text: String = "x", op: String = "replace", mode: String = "0644", label: String = T.LABEL) = T.Entry(path, op, text.toByteArray(), mode, label = label)
    private fun open(vararg e: T.Entry, json: String? = null): PatchBundle = PatchBundle.open(T.bundle(File(dir, "b${System.nanoTime()}.zip"), 7, "a17-1", e.toList(), listOf("com.bookedos.reader"), json))

    @Test
    fun readsTheList() {
        open(put("/system/bin/tool", "new", mode = "0755"), put("/system/app/A/A.apk", op = "add"), T.Entry("/system/app/Old/Old.apk", "delete")).use { b ->
            assertEquals(7, b.build); assertEquals("a17-1", b.base); assertEquals(listOf("com.bookedos.reader"), b.compile)
            assertEquals(3, b.files.size)
            assertEquals(Op.REPLACE, b.files[0].op); assertEquals(0b111_101_101, b.files[0].mode); assertEquals(3L, b.files[0].size)
            assertEquals(Op.DELETE, b.files[2].op)
            assertEquals("new", b.open(0).use { String(it.readBytes()) })
        }
    }

    @Test
    fun confinesPathsToSystem() {
        for (bad in listOf(
            "/data/local/x", "/system", "/system/", "system/bin/x", "/system/../data/x", "/system/bin/../../data/x", "/system/bin/./x",
            "/system//bin/x", "/system/bin/x/", "/system/bin/a b", "/system/bin/a\nb", "/system/bin/a;b", "/systemx/bin/x",
            "/system/.bookedos/rollback/0", "/system/.bookedos", "/system/bin/x.bookedos-new", "/system/" + "a".repeat(600),
        )) assertThrows(bad, JsonException::class.java) { open(put(bad)) }
    }

    @Test
    fun refusesDuplicatesAndFileFolderClashes() {
        assertThrows(JsonException::class.java) { open(put("/system/bin/x"), put("/system/bin/x")) }
        assertThrows(JsonException::class.java) { open(put("/system/bin/x"), T.Entry("/system/bin/x", "delete")) }
        assertThrows(JsonException::class.java) { open(put("/system/app/A"), put("/system/app/A/A.apk")) }
    }

    @Test
    fun refusesBadFieldsAndMissingContent() {
        assertThrows(JsonException::class.java) { open(put("/system/bin/x", mode = "4755")) }          // no setuid
        assertThrows(JsonException::class.java) { open(put("/system/bin/x", mode = "755")) }
        assertThrows(JsonException::class.java) { open(put("/system/bin/x", label = "u:object_r:system_file:s0 extra")) }
        assertThrows(JsonException::class.java) { open(put("/system/bin/x", op = "move")) }
        assertThrows(JsonException::class.java) { open(T.Entry("/system/bin/x", "replace", "x".toByteArray(), sha = "12")) }
        assertThrows(JsonException::class.java) { open(json = """{"schema":1,"kind":"patch","build":7,"base":"a17-1","files":[]}""") }
        assertThrows(JsonException::class.java) { open(json = """{"schema":1,"kind":"system","build":7,"base":"a17-1","files":[{"path":"/system/a","op":"delete"}]}""") }
        assertThrows(JsonException::class.java) { open(json = """{"schema":1,"kind":"patch","build":7,"base":"a17-1","files":[{"path":"/system/a","op":"delete","mode":"0644"}]}""") }
        // the list names content the zip does not hold
        assertThrows(JsonException::class.java) { open(json = T.listJson(7, "a17-1", listOf(put("/system/bin/x")))) }
        assertThrows(JsonException::class.java) { PatchBundle.open(T.bundle(File(dir, "c.zip"), 7, "a17-1", listOf(put("/system/bin/x")), listOf("not a package"))) }
    }
}
