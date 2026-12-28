package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * Links the codec modules the web backend loads: `kite.mjs` and `kite.wasm`, from the C helper
 * layer compiled for the web and the web FFmpeg libraries. `KiteFFmpegWeb.load()` fetches
 * `./kite.mjs` by default, so a page serves both files beside itself. `kite-full.mjs` and
 * `kite-full.wasm` are the same with more formats (#561), for a page that names them.
 *
 * The module exports every C helper the generated web binding calls, the hand-written open that
 * takes a byte source, and the runtime pieces `KiteFFmpegWeb.attach` checks for. Needs `emcc` on
 * PATH when it runs.
 */
open class LinkKiteFFmpegWasmModuleTask : BuildStep() {

    /** `libkitecodec.a` from `compileKiteFFmpegCForWasm`. */
    val helperArchive = RegularFileProperty()

    /** The web FFmpeg tree, which holds the libraries of every [BuildFFmpegWasmTask.Profile]. */
    val ffmpegTree = DirectoryProperty()

    /** `native/kitecodec-c/signature-baseline.txt`, which names every helper to export. */
    val signatureBaseline = RegularFileProperty()

    val outputDir = DirectoryProperty()

    fun link() {
        val emcc = locate("emcc")
        val out = outputDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val exportsFile = temporaryDir.resolve("exports.json")
        exportsFile.writeText(exports(signatureBaseline.get().asFile.readText()).joinToString(",", "[", "]") { "\"$it\"" })
        for (module in Module.entries) {
            val libDir = ffmpegTree.get().asFile.resolve(module.profile.libDir)
            val script = out.resolve(module.moduleFile)
            val command = command(emcc, helperArchive.get().asFile, libDir, exportsFile, script)
            logger.lifecycle("[KiteFFmpeg wasm] linking $script with $emcc")
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            if (process.waitFor() != 0) throw BuildFailure("emcc failed linking ${module.moduleFile}:\n$output")
            if (!out.resolve(module.wasmFile).isFile) throw BuildFailure("emcc wrote no ${module.wasmFile} into $out")
            script.writeText(withNodeImportsLeftAlone(script.readText()))
        }
    }

    /** The modules, with the set of formats and the files of each. */
    enum class Module(val profile: BuildFFmpegWasmTask.Profile, val moduleFile: String, val wasmFile: String) {
        Default(BuildFFmpegWasmTask.Profile.Default, "kite.mjs", "kite.wasm"),
        Full(BuildFFmpegWasmTask.Profile.Full, "kite-full.mjs", "kite-full.wasm"),
    }

    private fun locate(tool: String): String {
        val process = ProcessBuilder("sh", "-c", "command -v $tool").redirectErrorStream(true).start()
        val path = process.inputStream.bufferedReader().readText().trim()
        if (process.waitFor() != 0 || path.isEmpty()) {
            throw BuildFailure("$tool is not on PATH. Install emscripten (brew install emscripten) to link the web codec module.")
        }
        return path
    }

    companion object {
        /** What the web backend calls besides the generated binding. */
        val EXTRA_EXPORTS = listOf("_ffkmp_fmt_open_input_io", "_ffkmp_log_set_sink", "_malloc", "_free")

        /** The runtime pieces the backend reads; KiteFFmpegWeb.attach refuses a module without them. */
        val RUNTIME_METHODS = listOf(
            "ccall", "cwrap", "UTF8ToString", "stringToUTF8", "lengthBytesUTF8",
            "addFunction", "removeFunction", "HEAP32", "HEAPU8", "HEAPU32",
        )

        /**
         * The C stack of every module, in bytes. Emscripten's default of 64 KB is too small, and an overflow writes over the
         * static data without a word: the film grain of a 10-bit HEVC picture takes 69 KB. In an asynchronous module a parked
         * call keeps its part while a decode runs below it, and an HLS read parks about 20 KB deep (#340).
         */
        const val STACK_BYTES = 1 shl 20

        /** The FFmpeg libraries, in the order the linker resolves them. */
        val FFMPEG_LIBS = listOf("avfilter", "avformat", "avcodec", "swscale", "swresample", "avutil")

        /**
         * The archives of the FFmpeg tree in link order: [FFMPEG_LIBS], then `libdav1d.a` when the
         * tree carries it. The web tree does, for AV1 (#211), and libavcodec calls into it.
         */
        fun ffmpegArchives(ffmpegLibDir: File): List<String> =
            FFMPEG_LIBS.map { ffmpegLibDir.resolve("lib$it.a").path } +
                listOfNotNull(ffmpegLibDir.resolve("libdav1d.a").takeIf { it.isFile }?.path)

        /** Every exported C name: the generated binding's helpers plus [EXTRA_EXPORTS]. */
        fun exports(signatureBaseline: String): List<String> =
            GenerateWasmBindingTask.parse(signatureBaseline)
                .filterNot { it.name in GenerateWasmBindingTask.HAND_WRITTEN }
                .map { "_${it.name}" } + EXTRA_EXPORTS

        /**
         * The linked [script] with a comment that keeps webpack away from its imports of Node's own modules. They run
         * only in Node, and webpack stops with "Unhandled scheme" at a `node:` address in a bundle for a page (#562).
         */
        fun withNodeImportsLeftAlone(script: String): String =
            Regex("""\bimport\((?=["']node:)""").replace(script, "import(/* webpackIgnore: true */ ")

        fun command(emcc: String, helperArchive: File, ffmpegLibDir: File, exportsFile: File, output: File): List<String> =
            listOf(emcc, "-O3", helperArchive.path) +
                ffmpegArchives(ffmpegLibDir) +
                listOf(
                    "-sEXPORTED_FUNCTIONS=@${exportsFile.path}",
                    "-sEXPORTED_RUNTIME_METHODS=${RUNTIME_METHODS.joinToString(",", "[", "]") { "\"$it\"" }}",
                    // addFunction needs a table that can grow; 64-bit timestamps cross as BigInt.
                    "-sALLOW_TABLE_GROWTH=1",
                    "-sSTACK_SIZE=$STACK_BYTES",
                    "-sWASM_BIGINT=1",
                    "-sALLOW_MEMORY_GROWTH=1",
                    "-sMODULARIZE=1",
                    "-sEXPORT_ES6=1",
                    "-o", output.path,
                )
    }
}
