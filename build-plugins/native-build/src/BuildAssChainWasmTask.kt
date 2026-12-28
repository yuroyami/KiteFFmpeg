package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * Builds the libass chain (fribidi, freetype, harfbuzz, libass) for wasm32 with emscripten and
 * installs it into `native-libs/deps/wasm32/ass-chain/`, the same layout the konan targets get.
 *
 * Its own task rather than a branch of [BuildAssChainTask], for the reason [BuildFFmpegWasmTask]
 * is separate from its sibling: wasm32 is not a [TargetTriple], has no konan sysroot and no
 * archive-format question, and everything it needs is `emcc` on PATH. The chain is single-threaded,
 * as the codec module is: a module that hangs on an embedder's site without cross-origin isolation is
 * worse than a slower one. It carries no SIMD.
 *
 * No font provider exists here at all: fonts reach the web renderer only as container attachments,
 * application-supplied files, or the script's own `[Fonts]` section, which is what
 * `--disable-require-system-font-provider` lets libass accept.
 */
open class BuildAssChainWasmTask : BuildStep() {

    val vendorDir = DirectoryProperty()

    /** The patches from `native/patches/libass`, applied to libass as [BuildAssChainTask] applies them. */
    val sourcePatches = ConfigurableFileCollection()

    val outputDir = DirectoryProperty()

    fun run() {
        val vendor = vendorDir.get().asFile
        val output = outputDir.get().asFile
        BuildAssChainTask.requirePristineSources(vendor)
        val emcc = which("emcc") ?: throw BuildFailure("emcc not found. brew install emscripten")
        val emxx = which("em++") ?: throw BuildFailure("em++ not found beside emcc")
        val emar = which("emar") ?: throw BuildFailure("emar not found beside emcc")
        val emranlib = which("emranlib") ?: throw BuildFailure("emranlib not found beside emcc")
        val meson = which("meson") ?: throw BuildFailure("meson not found. brew install meson ninja")
        val ninja = which("ninja") ?: throw BuildFailure("ninja not found. brew install ninja")
        BakeScratch.use("wasm32-ass-chain") { folder ->
            val scratch = folder.toFile()
            val install = scratch.resolve("install")
            val pkgconfig = install.resolve("lib/pkgconfig")
            val cross = scratch.resolve("emscripten.cross").apply {
                writeText(crossFile(emcc, emxx, emar, emranlib, which("emstrip") ?: "emstrip"))
            }
            val env = mapOf("PKG_CONFIG_LIBDIR" to pkgconfig.absolutePath)
            fun mesonBuild(name: String, options: List<String>) {
                val source = scratch.resolve("src-$name")
                copyTreeKeepingExecutableBits(vendor.resolve(name), source)
                val build = scratch.resolve("build-$name")
                val setup = mutableListOf(
                    meson, "setup", build.absolutePath, source.absolutePath,
                    "--prefix", install.absolutePath,
                    "--libdir", "lib",
                    "--buildtype", "release",
                    "--default-library", "static",
                    "--cross-file", cross.absolutePath,
                    "-Dpkg_config_path=${pkgconfig.absolutePath}",
                )
                setup.addAll(options)
                runIn("ass-chain wasm", source, setup, env)
                runIn("ass-chain wasm", build, listOf(ninja), env)
                runIn("ass-chain wasm", build, listOf(ninja, "install"), env)
            }
            mesonBuild("fribidi", BuildAssChainTask.FRIBIDI_OPTIONS)
            mesonBuild("freetype", FREETYPE_OPTIONS)
            mesonBuild("harfbuzz", BuildAssChainTask.HARFBUZZ_OPTIONS)

            val source = scratch.resolve("src-libass")
            copyTreeKeepingExecutableBits(vendor.resolve("libass"), source)
            val patches = BuildFFmpegTask.orderedPatches(sourcePatches.files)
            patches.forEach { patch -> runIn("ass-chain wasm", source, BuildFFmpegTask.patchCommand(patch), env) }
            val toolchain = env + mapOf(
                "CC" to emcc, "CXX" to emxx, "AR" to emar, "RANLIB" to emranlib,
                "LDFLAGS" to LIBASS_LDFLAGS,
                // Without it autoconf picks "-g -O2" and libass carries DWARF (#191).
                "CFLAGS" to BuildAssChainTask.LIBASS_CFLAGS,
            )
            runIn("ass-chain wasm", source, listOf("autoreconf", "-ivf"), toolchain)
            val build = scratch.resolve("build-libass").also(File::mkdirs)
            runIn(
                "ass-chain wasm",
                build,
                listOf(
                    // A relative path, because assert keeps the name of each source in the archive.
                    source.resolve("configure").relativeTo(build).path,
                    "--prefix=${install.absolutePath}",
                ) + LIBASS_OPTIONS,
                toolchain,
            )
            runIn("ass-chain wasm", build, listOf("make", "-j${Runtime.getRuntime().availableProcessors()}"), toolchain)
            runIn("ass-chain wasm", build, listOf("make", "install"), toolchain)
            BuildFFmpegTask.writePatchEvidence(
                patches, install.toPath(), BuildAssChainTask.LIBASS_PATCH_EVIDENCE, "libass",
            )

            listOf("libfribidi.a", "libfreetype.a", "libharfbuzz.a", "libass.a").forEach { archive ->
                check(install.resolve("lib/$archive").isFile) { "the wasm chain build produced no lib/$archive" }
            }
            BakeScratch.requireNoScratchPath(install)
            output.deleteRecursively()
            output.mkdirs()
            install.resolve("include").copyRecursively(output.resolve("include"), overwrite = true)
            install.resolve("lib").copyRecursively(output.resolve("lib"), overwrite = true)
            output.resolve("lib/pkgconfig").listFiles { f: File -> f.extension == "pc" }?.forEach { pc ->
                pc.writeText(
                    pc.readText().replace(Regex("^prefix=.*$", RegexOption.MULTILINE)) { "prefix=\${pcfiledir}/../.." },
                )
            }
            logger.lifecycle("[KiteFFmpeg] ass chain (${BuildAssChainTask.releases()}) for wasm32 installed into $output")
        }
    }

    companion object {
        /**
         * freetype takes its own bundled zlib: emscripten's libc has none, and the port flag would
         * drag a second toolchain feature into a chain that is otherwise plain C.
         */
        val FREETYPE_OPTIONS: List<String> = BuildAssChainTask.FREETYPE_OPTIONS + "-Dzlib=internal"

        /** libass's configure options, without the paths. */
        val LIBASS_OPTIONS: List<String> = listOf(
            "--host=wasm32-unknown-emscripten",
            "--enable-static", "--disable-shared",
            "--disable-fontconfig", "--disable-require-system-font-provider",
            "--disable-asm", "--disable-libunibreak",
        )

        /** configure's link probes must not try to produce and run a native binary. */
        const val LIBASS_LDFLAGS: String = "-O2"

        /** What the bake record names of the build, so a changed option bakes again (#455). */
        val RECIPE: List<String> = BuildAssChainTask.named("fribidi", BuildAssChainTask.FRIBIDI_OPTIONS) +
            BuildAssChainTask.named("freetype", FREETYPE_OPTIONS) +
            BuildAssChainTask.named("harfbuzz", BuildAssChainTask.HARFBUZZ_OPTIONS) +
            BuildAssChainTask.named(
                "libass",
                LIBASS_OPTIONS + "CFLAGS=${BuildAssChainTask.LIBASS_CFLAGS}" + "LDFLAGS=$LIBASS_LDFLAGS",
            ) + crossFile("emcc", "em++", "emar", "emranlib", "emstrip").lines().filter { it.isNotBlank() }

        /** The meson cross file for emscripten. */
        fun crossFile(emcc: String, emxx: String, emar: String, emranlib: String, emstrip: String): String =
            """
            [binaries]
            c = '$emcc'
            cpp = '$emxx'
            ar = '$emar'
            ranlib = '$emranlib'
            strip = '$emstrip'
            pkg-config = 'pkg-config'

            [built-in options]
            c_args = ['-O2']
            # HarfBuzz promotes its warnings to errors with pragmas in hb.hh, which no command
            # line flag can undo, and emscripten's clang is newer than the one it was tuned
            # for: -Wunused-template fires on hb-meta.hh's helper templates. The macro is
            # HarfBuzz's own switch for exactly this situation.
            cpp_args = ['-O2', '-DHB_NO_PRAGMA_GCC_DIAGNOSTIC_ERROR']

            [host_machine]
            system = 'emscripten'
            cpu_family = 'wasm32'
            cpu = 'wasm32'
            endian = 'little'
            """.trimIndent() + "\n"
    }
}
