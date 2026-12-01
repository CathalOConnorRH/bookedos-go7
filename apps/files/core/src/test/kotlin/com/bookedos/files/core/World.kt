// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Random

/** The process dying at a fault point: an Error, so the engine (which catches exceptions) does not handle it. */
class Crash : Error("simulated crash")

/** Two volumes in a temporary folder, a journal that survives a "crash", and controllable free space. */
class World : AutoCloseable {
    val base: Path = Files.createTempDirectory("bookedfiles").toRealPath()
    val volA: Path = Files.createDirectories(base.resolve("volA"))
    val volB: Path = Files.createDirectories(base.resolve("volB"))
    val outside: Path = Files.createDirectories(base.resolve("outside"))
    val policy = PathPolicy(listOf(volA, volB))
    val store = MemoryJournalStore()
    var free: Long = 50L shl 30
    val space = SpaceProbe { free }

    fun ops(fault: FaultHook = FaultHook.NONE) = LocalFileOps(policy, Journal(store), fault, space)
    fun planner() = OperationPlanner(policy, space)
    fun recovery(ops: LocalFileOps = ops()) = Recovery(policy, ops)

    fun write(p: Path, bytes: ByteArray): Path { Files.createDirectories(p.parent); Files.write(p, bytes); return p }
    fun write(p: Path, text: String) = write(p, text.toByteArray())

    /** The usual source tree: small files, one over several engine chunks, a nested folder, an empty folder. */
    fun fixture(root: Path = volA.resolve("src")): Path {
        val rnd = Random(7)
        write(root.resolve("A/a.txt"), "hello")
        write(root.resolve("A/big.bin"), ByteArray(600_000).also { rnd.nextBytes(it) })
        write(root.resolve("A/sub/c.txt"), "nested c")
        Files.createDirectories(root.resolve("A/sub/empty"))
        write(root.resolve("single.txt"), "single file")
        return root
    }

    /** Relative path -> SHA-256 (folders as "/"), skipping Trash. */
    fun snapshot(dir: Path): Map<String, String> {
        val out = sortedMapOf<String, String>()
        if (!Files.exists(dir)) return out
        Files.walk(dir).use { s ->
            s.filter { it != dir }.forEach { p ->
                val rel = dir.relativize(p).toString()
                if (rel.startsWith(LocalTrash.DIR)) return@forEach
                out[rel] = if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) "/" else if (Files.isSymbolicLink(p)) "link" else Hash.of(p).first
            }
        }
        return out
    }

    /** Hashes of everything in both Trash folders. */
    fun trashHashes(): List<String> = listOf(volA, volB).flatMap { v ->
        val f = v.resolve(LocalTrash.DIR).resolve("files")
        if (!Files.exists(f)) emptyList() else Files.walk(f).use { s -> s.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.map { Hash.of(it).first }.toList() }
    }.sorted()

    /** Every file's hash anywhere on both volumes, Trash included. */
    fun allHashes(): Set<String> = listOf(volA, volB).flatMap { v ->
        Files.walk(v).use { s -> s.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && !it.toString().contains("/info/") }.map { Hash.of(it).first }.toList() }
    }.toSet()

    /** Temporary siblings and staging folders left anywhere. */
    fun parts(): List<Path> = listOf(volA, volB).flatMap { v ->
        Files.walk(v).use { s -> s.filter { it.fileName.toString().startsWith(LocalFileOps.PART_MARK) }.toList() }
    }

    override fun close() { try { Tree.delete(base) } catch (_: IOException) {} }
}

/** Records every fault point a clean run passes. */
class Recorder : FaultHook {
    val points = ArrayList<Triple<Point, Stage, String?>>()
    override fun at(point: Point, stage: Stage, path: Path?) { points += Triple(point, stage, path?.fileName?.toString()) }
}

/** Throws [make] at the [k]-th fault point (0-based), once. */
class FaultAt(private val k: Int, private val make: () -> Throwable) : FaultHook {
    var n = 0; var fired = false
    override fun at(point: Point, stage: Stage, path: Path?) {
        if (n++ == k && !fired) { fired = true; throw make() }
    }
}
