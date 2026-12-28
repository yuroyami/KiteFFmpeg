package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The web codec module's link: it exports what the web backend calls and holds the runtime pieces
 * KiteFFmpegWeb.attach checks for, so a module linked from this command is one the backend accepts.
 */
class LinkKiteFFmpegWasmModuleTaskTest {

    private val repoRoot: File = File(System.getProperty("kiteffmpeg.repo.root") ?: "..").canonicalFile

    @Test
    fun theExportsAreTheBindingsHelpersAndTheHandWrittenCalls() {
        val baseline = repoRoot.resolve("native/kitecodec-c/signature-baseline.txt").readText()
        val exports = LinkKiteFFmpegWasmModuleTask.exports(baseline)
        val generated = GenerateWasmBindingTask.parse(baseline).filterNot { it.name in GenerateWasmBindingTask.HAND_WRITTEN }
        assertEquals(generated.size + 4, exports.size)
        assertTrue("_ffkmp_fmt_open_input_io" in exports, "the byte source open is missing")
        assertTrue("_ffkmp_log_set_sink" in exports, "the log sink setter is missing")
        assertTrue("_ffkmp_copy_bytes" in exports, "a generated helper is missing")
        assertTrue("_kc_jvm_attach" !in exports, "the JVM-only attach must not be exported")
    }

    @Test
    fun theModuleHasEveryRuntimePieceAttachChecks() {
        // The list KiteFFmpegWeb.kt's missingRuntimeMethods checks, besides _malloc and _free.
        val web = repoRoot.resolve("kiteffmpeg/src@web/io/github/yuroyami/kiteffmpeg/KiteFFmpegWeb.kt").readText()
        val checked = Regex("""\[("[A-Za-z0-9_]+"(?:,\s*"[A-Za-z0-9_]+")*)]\.filter""").find(web)
            ?.groupValues?.get(1)?.split(',')?.map { it.trim().trim('"') }
            ?: error("KiteFFmpegWeb.kt no longer lists the runtime pieces it checks")
        for (name in checked) {
            val present = name in LinkKiteFFmpegWasmModuleTask.RUNTIME_METHODS || name in LinkKiteFFmpegWasmModuleTask.EXTRA_EXPORTS
            assertTrue(present, "attach checks $name, which the link does not export")
        }
    }

    @Test
    fun theCommandLinksTheHelpersBeforeFFmpegAndWritesAnEsModule() {
        val command = LinkKiteFFmpegWasmModuleTask.command(
            "emcc", File("/k/libkitecodec.a"), File("/ff/lib"), File("/t/exports.json"), File("/out/kite.mjs"),
        )
        assertEquals("/k/libkitecodec.a", command[2])
        assertEquals("/ff/lib/libavfilter.a", command[3])
        assertEquals("/ff/lib/libavutil.a", command[8])
        for (flag in listOf("-sMODULARIZE=1", "-sEXPORT_ES6=1", "-sALLOW_TABLE_GROWTH=1", "-sWASM_BIGINT=1")) {
            assertTrue(flag in command, "missing $flag")
        }
        assertEquals(listOf("-o", "/out/kite.mjs"), command.takeLast(2))
    }

    /**
     * The film grain of a 10-bit HEVC picture alone takes 68,736 bytes of the C stack, and nothing checks for an overflow. In an
     * asynchronous module the calls that wait keep their part of it too.
     */
    @Test
    fun everyModuleHasAStackOfOneMegabyte() {
        val plain = LinkKiteFFmpegWasmModuleTask.command(
            "emcc", File("/k/libkitecodec.a"), File("/ff/lib"), File("/t/exports.json"), File("/out/kite.mjs"),
        )
        val async = LinkKiteFFmpegAsyncWasmModulesTask.Strategy.entries.map { strategy ->
            LinkKiteFFmpegAsyncWasmModulesTask.command(
                "emcc", strategy, File("/b/bridge.o"), File("/k/libkitecodec.a"), File("/ff/lib"), File("/i/imports.js"),
                File("/t/exports.json"), File("/out/kite-async.mjs"),
            )
        }
        for (command in async + listOf(plain)) {
            assertEquals(listOf("-sSTACK_SIZE=1048576"), command.filter { it.startsWith("-sSTACK_SIZE=") }, "in $command")
        }
    }

    /** A tree with dav1d links it after the FFmpeg libraries, both modules alike (#211). */
    @Test
    fun aTreeThatCarriesDav1dLinksItAfterFFmpeg() {
        val tree = kotlin.io.path.createTempDirectory("kite-wasm-tree").toFile()
        try {
            val plain = LinkKiteFFmpegWasmModuleTask.ffmpegArchives(tree)
            assertTrue(plain.none { "dav1d" in it }, "a tree without dav1d links no dav1d")
            tree.resolve("libdav1d.a").writeText("")
            val withDav1d = LinkKiteFFmpegWasmModuleTask.ffmpegArchives(tree)
            assertEquals(tree.resolve("libdav1d.a").path, withDav1d.last())
            val module = LinkKiteFFmpegWasmModuleTask.command(
                "emcc", File("/k/libkitecodec.a"), tree, File("/t/exports.json"), File("/out/kite.mjs"),
            )
            assertEquals(tree.resolve("libdav1d.a").path, module[9])
            val async = LinkKiteFFmpegAsyncWasmModulesTask.command(
                "emcc", LinkKiteFFmpegAsyncWasmModulesTask.Strategy.Jspi, File("/b/bridge.o"), File("/k/libkitecodec.a"),
                tree, File("/i/imports.js"), File("/t/exports.json"), File("/out/kite-jspi.mjs"),
            )
            assertTrue(tree.resolve("libdav1d.a").path in async, "the async modules link no dav1d")
        } finally {
            tree.deleteRecursively()
        }
    }

    /** Each module links the libraries of its own set of formats (#561). */
    @Test
    fun theFullModuleLinksItsOwnLibraries() {
        val files = LinkKiteFFmpegWasmModuleTask.Module.entries.associate { it.moduleFile to it.profile.libDir }
        assertEquals(mapOf("kite.mjs" to "lib", "kite-full.mjs" to "full/lib"), files)
    }

    /** webpack refuses a `node:` address in a bundle for a page, and the comment stops it (#562). */
    @Test
    fun webpackLeavesTheImportForNodeAlone() {
        val script = """if(ENVIRONMENT_IS_NODE){const{createRequire}=await(import("node:module"))}import(url);import("./other.mjs")"""
        assertEquals(
            """if(ENVIRONMENT_IS_NODE){const{createRequire}=await(import(/* webpackIgnore: true */ "node:module"))}import(url);import("./other.mjs")""",
            LinkKiteFFmpegWasmModuleTask.withNodeImportsLeftAlone(script),
        )
    }
}
