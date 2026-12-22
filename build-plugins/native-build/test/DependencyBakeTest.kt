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

    /** One bake with a record: its output tree, the files it must hold, an option its record must name, and how to run it. */
    private class RecordedBake(
        val tree: String,
        val files: List<String>,
        val option: String,
        val run: (emcc: String, build: (() -> Unit) -> Unit) -> Unit,
    )

    private val chainFiles = listOf("lib/libass.a", "lib/libfreetype.a", "lib/libfribidi.a", "lib/libharfbuzz.a")
    private val webTree = BuildFFmpegTask.REQUIRED_LIBS.map { "lib/$it.a" } + "include/libavformat/avformat.h"
    private val deps = "native-libs/deps/${target.dirName}"

    private val webBakes: Map<String, RecordedBake> = mapOf(
        "web dav1d" to RecordedBake(
            "native-libs/deps/wasm32/dav1d", listOf("lib/libdav1d.a", "include/dav1d/dav1d.h"), "dav1d -Denable_asm=false",
        ) { emcc, build -> Bakes.dav1dWasm(repoRoot, emcc, build) },
        "web libass chain" to RecordedBake("native-libs/deps/wasm32/ass-chain", chainFiles, "freetype -Dzlib=internal") { emcc, build ->
            Bakes.assChainWasm(repoRoot, emcc, build)
        },
        "web FFmpeg, base" to RecordedBake(
            "native-libs/lgpl/wasm32", webTree + "lib/libdav1d.a", "--enable-demuxer=${BuildFFmpegWasmTask.DEMUXERS}",
        ) { emcc, build -> Bakes.ffmpegWasm(repoRoot, "base", emcc, build) },
        "web FFmpeg, simd" to RecordedBake("native-libs/lgpl/wasm32-simd", webTree, "--extra-cflags=-O3 -msimd128") { emcc, build ->
            Bakes.ffmpegWasm(repoRoot, "simd", emcc, build)
        },
    )

    private val recordedBakes: Map<String, RecordedBake> = mapOf(
        "dav1d" to RecordedBake("$deps/dav1d", bakes.getValue("dav1d").first, "-Denable_tools=false") { _, build ->
            Bakes.dav1d(repoRoot, target, build)
        },
        "opus" to RecordedBake("$deps/opus", bakes.getValue("opus").first, "-Ddred=disabled") { _, build ->
            Bakes.opus(repoRoot, target, build)
        },
        "lame" to RecordedBake("$deps/lame", bakes.getValue("lame").first, BuildLameTask.CFLAGS) { _, build ->
            Bakes.lame(repoRoot, target, build)
        },
        "vpx" to RecordedBake("$deps/vpx", bakes.getValue("vpx").first, BuildVpxTask.CONFIGURE_OPTIONS.first()) { _, build ->
            Bakes.vpx(repoRoot, target, build)
        },
        "libass chain" to RecordedBake("$deps/ass-chain", chainFiles, "libass --disable-fontconfig") { _, build ->
            Bakes.assChain(repoRoot, target, build)
        },
    ) + webBakes

    /** Puts the files of [bake] in place, as its build would, and runs it, so that the tree has a record. */
    private fun recorded(bake: RecordedBake): File {
        bake.files.forEach { path -> repoRoot.resolve(bake.tree).resolve(path).apply { parentFile.mkdirs() }.writeText("built") }
        bake.run("emcc 1") {}
        return repoRoot.resolve(bake.tree).resolve(BakeStamp.FILE_NAME)
    }

    /** How many trees [bake] builds when it runs with [emcc]. A web FFmpeg tree builds its dav1d too. */
    private fun builds(bake: RecordedBake, emcc: String = "emcc 1"): Int {
        var built = 0
        bake.run(emcc) { built++ }
        return built
    }

    @Test
    fun aChangedOptionBuildsATreeAgain() {
        recordedBakes.forEach { (name, bake) ->
            val record = recorded(bake)
            assertEquals(0, builds(bake), "the current tree of $name was built again")
            val line = "value ${bake.option}\n"
            assertTrue(line in record.readText(), "the record of $name does not name ${bake.option}")
            record.writeText(record.readText().replace(line, ""))
            assertNotEquals(0, builds(bake), "$name kept a tree whose recipe did not have ${bake.option}")
        }
    }

    @Test
    fun aTreeWithNoRecordIsBuiltAgain() {
        recordedBakes.forEach { (name, bake) ->
            check(recorded(bake).delete())
            assertNotEquals(0, builds(bake), "$name reused a tree that has no record")
        }
    }

    @Test
    fun anotherEmscriptenBuildsAWebTreeAgain() {
        webBakes.forEach { (name, bake) ->
            recorded(bake)
            assertNotEquals(0, builds(bake, "emcc 2"), "$name kept a tree of another compiler")
        }
    }

    @Test
    fun theWebFFmpegRecordNamesTheRecipeOfItsDav1d() {
        val record = recorded(webBakes.getValue("web FFmpeg, base")).readText()
        BuildDav1dWasmTask.RECIPE.forEach { assertTrue("value dav1d $it\n" in record, "the record does not name $it") }
    }
}
