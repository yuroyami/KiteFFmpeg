package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The dependency bakes of an FFmpeg tree and the record that ties the tree to them (#300). */
class DependencyBakeTest {

    private val repoRoot: File = Files.createTempDirectory("dependency-bake-test").toFile()
    private val target = TargetTriple.MacosArm64

    @AfterTest
    fun cleanUp() {
        repoRoot.deleteRecursively()
    }

    private fun tree(name: String): File = repoRoot.resolve("native-libs/deps/${target.dirName}/$name")

    /** Puts a tree in place that holds every required file of [name] and an old release, with no bake record. */
    private fun oldUnrecordedTree(name: String, files: List<String>) {
        files.forEach { path -> tree(name).resolve(path).apply { parentFile.mkdirs() }.writeText("old") }
        tree(name).resolve("lib/pkgconfig/$name.pc").apply { parentFile.mkdirs() }.writeText("Version: 1.5.4\n")
    }

    private val bakes: Map<String, Pair<List<String>, (File, TargetTriple, (() -> Unit) -> Unit) -> Unit>> = mapOf(
        "dav1d" to (listOf("lib/libdav1d.a", "include/dav1d/dav1d.h") to Bakes::dav1d),
        "opus" to (listOf("lib/libopus.a", "include/opus/opus.h", BuildOpusTask.LICENSE_FILE) to Bakes::opus),
        "lame" to (listOf("lib/libmp3lame.a", "include/lame/lame.h", BuildLameTask.LICENSE_FILE) to Bakes::lame),
        "vpx" to (
            listOf("lib/libvpx.a", "include/vpx/vp8cx.h", BuildVpxTask.LICENSE_FILE, BuildVpxTask.PATENTS_FILE) to Bakes::vpx
        ),
    )

    @Test
    fun aDependencyTreeWithNoRecordIsBuiltAgain() {
        bakes.forEach { (name, bake) ->
            val (files, run) = bake
            oldUnrecordedTree(name, files)
            var built = 0
            run(repoRoot, target) { built++ }
            assertEquals(1, built, "the $name tree without a record was reused")
            assertTrue(tree(name).resolve(BakeStamp.FILE_NAME).isFile, "the $name bake wrote no record")
        }
    }

    @Test
    fun aRecordedDependencyTreeIsReused() {
        bakes.forEach { (name, bake) ->
            val (files, run) = bake
            oldUnrecordedTree(name, files)
            run(repoRoot, target) {}
            var built = 0
            run(repoRoot, target) { built++ }
            assertEquals(0, built, "the current $name tree was built again")
        }
    }

    @Test
    fun theFFmpegRecordChangesWithTheRecordOfADependencyTree() {
        assertEquals(emptyList(), Bakes.dependencyRecords(repoRoot, target))
        bakes.forEach { (name, bake) ->
            oldUnrecordedTree(name, bake.first)
            bake.second(repoRoot, target) {}
        }
        assertEquals(listOf("dav1d", "opus", "lame", "vpx"), Bakes.dependencyRecords(repoRoot, target).map { it.substringBefore("-tree=") })
        val ffmpeg = Bakes.ffmpegTask(repoRoot, target)
        val before = Bakes.ffmpegInputs(repoRoot, ffmpeg)
        listOf("dav1d", "opus", "lame", "vpx").forEach { name ->
            val record = tree(name).resolve(BakeStamp.FILE_NAME)
            val kept = record.readText()
            record.writeText(kept.replace("value ", "value new-"))
            assertNotEquals(before, Bakes.ffmpegInputs(repoRoot, ffmpeg), "the FFmpeg record ignores a new $name release")
            record.writeText(kept)
        }
        assertEquals(before, Bakes.ffmpegInputs(repoRoot, ffmpeg))
    }
}
