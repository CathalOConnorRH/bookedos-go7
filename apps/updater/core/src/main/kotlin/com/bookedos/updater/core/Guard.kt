// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

/**
 * The boot guard as the engine sees it (system/bookedos-bootguard.sh on the device). The engine arms it before it
 * switches to something new and reports a good start after; the guard itself undoes at early boot.
 */
interface Guard {
    data class Pending(val kind: String, val build: Long, val starts: Int)
    /** [reason]: starts (it did not start), interrupted (the switch was cut short), or the word given to fail(). */
    data class RolledBack(val kind: String, val build: Long, val reason: String)

    fun armPatch(build: Long, rollbackDir: String)
    /** Before a table swap; the table in force must already be saved in the guard's folder. */
    fun armSystem(build: Long)
    /** The system started well on the update: stop counting. */
    fun ok()
    /** The system started but is not well: the next start undoes the update. */
    fun fail(reason: String)
    /** The user has been told about an undo. */
    fun ack()
    fun pending(): Pending?
    fun rolledBack(): RolledBack?
}

/** Runs the guard script. [command] is how it is started (sh and the script's path); [env] is for tests. */
class ScriptGuard(private val command: List<String>, private val env: Map<String, String> = emptyMap()) : Guard {

    private fun run(vararg args: String): Pair<Int, String> {
        val pb = ProcessBuilder(command + args).redirectErrorStream(true)
        pb.environment().putAll(env)
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    private fun must(vararg args: String) {
        val (code, out) = run(*args)
        if (code != 0) throw IllegalStateException("the boot guard refused \"${args.joinToString(" ")}\": ${out.trim()}")
    }

    private fun status(): Map<String, String> =
        run("status").second.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()

    override fun armPatch(build: Long, rollbackDir: String) = must("arm", "patch", build.toString(), rollbackDir)
    override fun armSystem(build: Long) = must("arm", "system", build.toString())
    override fun ok() = must("ok")
    override fun fail(reason: String) = must("fail", reason)
    override fun ack() = must("ack")

    override fun pending(): Guard.Pending? {
        val s = status()
        if (s["pending"] != "yes") return null
        return Guard.Pending(s["kind"] ?: "", s["build"]?.toLongOrNull() ?: 0, s["starts"]?.toIntOrNull() ?: 0)
    }

    override fun rolledBack(): Guard.RolledBack? {
        val s = status()
        if (s["rolled_back"] != "yes") return null
        return Guard.RolledBack(s["rolled_kind"] ?: "", s["rolled_build"]?.toLongOrNull() ?: 0, s["rolled_reason"] ?: "starts")
    }
}
