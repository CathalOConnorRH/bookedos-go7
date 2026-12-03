// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** The first-start check, with the vector bookedos-installer/tests/test_install.py checks on the computer's side. */
class InstallCheckTest {
    private val nonce = ByteArray(16) { it.toByte() }

    /** The challenge exactly as install.challenge_block lays it out. */
    private fun region(build: String, suffix: String): ByteArray {
        val body = "BKOSCHL1".toByteArray() + nonce + build.toByteArray().copyOf(64) + suffix.toByteArray().copyOf(4)
        val r = ByteArray(InstallCheck.REGION)
        val blk = body + MessageDigest.getInstance("SHA-256").digest(body)
        blk.copyInto(r)
        return r
    }

    @Test
    fun codesMatchTheInstaller() {
        assertEquals("211409", InstallCheck.code(nonce, "2026120201", "_b", true))
        assertEquals("497357", InstallCheck.code(nonce, "2026120201", "_b", false))
    }

    @Test
    fun parsesAnswersOnceAndRejectsDamage() {
        val r = region("2026120201", "_b")
        val c = assertNotNull(InstallCheck.parse(r)).let { InstallCheck.parse(r)!! }
        assertEquals("2026120201", c.build); assertEquals("_b", c.suffix)
        assertNull(InstallCheck.answered(r, c))
        InstallCheck.answer(c, "2026120201", "_b", true).copyInto(r, InstallCheck.ANSWER_OFFSET)
        val a = InstallCheck.answered(r, c)!!
        assertTrue(a.healthy); assertEquals("211409", a.code); assertEquals("_b", a.suffix)
        val broken = r.copyOf(); broken[30] = (broken[30] + 1).toByte()
        assertNull(InstallCheck.parse(broken))
        assertNull(InstallCheck.parse(ByteArray(InstallCheck.REGION)))
        val other = InstallCheck.Challenge(ByteArray(16), c.build, c.suffix)
        assertNull(InstallCheck.answered(r, other))
        assertFalse(InstallCheck.code(nonce, "2026120201", "_a", true) == a.code)
    }
}
