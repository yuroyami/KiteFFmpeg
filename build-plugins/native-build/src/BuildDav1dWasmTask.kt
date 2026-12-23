package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.file.Files

/**
 * Builds dav1d for wasm32 with emscripten, on one thread, and installs it into
 * `native-libs/deps/wasm32/dav1d/`, the layout the konan targets get (#211).
 *
 * Its own task rather than a branch of [BuildDav1dTask], for the reason [BuildAssChainWasmTask] is
 * separate from its sibling: wasm32 is not a [TargetTriple] and needs only `emcc` on PATH. dav1d's
 * meson.build takes the threads dependency on every host but Windows, and with emscripten that
 * compiles every object with `-pthread`, which the single-threaded web module refuses to link. The
 * patches under `native/patches/dav1d` drop it, and they are applied here only: the native dav1d
 * builds take the release as it is. dav1d has no wasm assembly, so the build is
 * plain C, which the compiler turns into SIMD where it can (#351).
 */
open class BuildDav1dWasmTask : BuildStep() {

    /** The dav1d tag this task builds, an input so bumping it rebuilds. */
    val sourceRef = Property<String>("sourceRef")

    /** The full commit [sourceRef] names upstream, the only one the [sourceDir] checkout may hold. */
    val sourceCommit = Property<String>("sourceCommit")

    val sourceDir = DirectoryProperty()

    /** The patches from `native/patches/dav1d`, applied to a scratch copy of the source. */
    val sourcePatches = ConfigurableFileCollection()

    val outputDir = DirectoryProperty()

    fun run() {
        val source = sourceDir.get().asFile
        val output = outputDir.get().asFile
        VendoredCheckout.requirePristine(
            source,
            PinnedSource("dav1d", BuildDav1dTask.SOURCE_URL, sourceRef.get(), sourceCommit.get()),
            "A change to dav1d for the web belongs in a patch under native/patches/dav1d.",
        )
        val emcc = which("emcc") ?: throw BuildFailure("emcc not found. brew install emscripten")
        val emar = which("emar") ?: throw BuildFailure("emar not found beside emcc")
        val emranlib = which("emranlib") ?: throw BuildFailure("emranlib not found beside emcc")
        val meson = which("meson") ?: throw BuildFailure("meson not found. brew install meson ninja")
        val ninja = which("ninja") ?: throw BuildFailure("ninja not found. brew install ninja")
        val scratch = Files.createTempDirectory("kiteffmpeg-dav1d-wasm").toFile()
        try {
            val copy = scratch.resolve("src")
            source.copyRecursively(copy, overwrite = true)
            copy.resolve(".git").deleteRecursively()
            val patches = BuildFFmpegTask.orderedPatches(sourcePatches.files)
            patches.forEach { patch -> runIn("dav1d wasm", copy, BuildFFmpegTask.patchCommand(patch)) }

            val cross = scratch.resolve("emscripten.cross").apply { writeText(crossFile(emcc, emar, emranlib)) }
            val build = scratch.resolve("build")
            val install = scratch.resolve("install")
            runIn(
                "dav1d wasm",
                copy,
                listOf(
                    meson, "setup", build.absolutePath, copy.absolutePath,
                    "--prefix", install.absolutePath,
                    "--libdir", "lib",
                    "--buildtype", "release",
                    "--default-library", "static",
                    "--cross-file", cross.absolutePath,
                ) + MESON_OPTIONS,
            )
            runIn("dav1d wasm", build, listOf(ninja))
            runIn("dav1d wasm", build, listOf(ninja, "install"))
            BuildFFmpegTask.writePatchEvidence(patches, install.toPath(), PATCH_EVIDENCE, "dav1d")

            check(install.resolve("lib/libdav1d.a").isFile) { "meson install produced no lib/libdav1d.a under $install" }
            output.deleteRecursively()
            output.mkdirs()
            install.resolve("include").copyRecursively(output.resolve("include"), overwrite = true)
            install.resolve("lib").copyRecursively(output.resolve("lib"), overwrite = true)
            // A relative prefix, as BuildDav1dTask writes it: the scratch prefix is gone after this.
            val pc = output.resolve("lib/pkgconfig/dav1d.pc")
            check(pc.isFile) { "meson install produced no dav1d.pc under $output" }
            pc.writeText(pc.readText().replace(Regex("^prefix=.*$", RegexOption.MULTILINE)) { "prefix=\${pcfiledir}/../.." })
            logger.lifecycle("[KiteFFmpeg] dav1d ${sourceRef.get()} for wasm32 installed into $output")
        } finally {
            BuildFFmpegTask.deleteScratch(scratch.toPath())
        }
    }

    companion object {
        /** The record of the applied patches, beside the library, as the libass chain keeps its own. */
        const val PATCH_EVIDENCE: String = "dav1d-patches.txt"

        /** The options of the native dav1d, without its assembly, which wasm32 has none of. */
        val MESON_OPTIONS: List<String> = BuildDav1dTask.MESON_OPTIONS + "-Denable_asm=false"

        /** What the bake record names of the build (#455): the options and the cross file. */
        val RECIPE: List<String> = MESON_OPTIONS + crossFile("emcc", "emar", "emranlib").lines().filter { it.isNotBlank() }

        /** The meson cross file for emscripten, as [BuildAssChainWasmTask] writes its own. */
        fun crossFile(emcc: String, emar: String, emranlib: String): String =
            """
            [binaries]
            c = '$emcc'
            ar = '$emar'
            ranlib = '$emranlib'

            [built-in options]
            c_args = ['-O3', '-msimd128']

            [host_machine]
            system = 'emscripten'
            cpu_family = 'wasm32'
            cpu = 'wasm32'
            endian = 'little'
            """.trimIndent() + "\n"
    }
}
