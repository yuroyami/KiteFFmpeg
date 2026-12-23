package io.github.yuroyami.kiteffmpeg.buildtools


/**
 * Cross-compiles libopus as a static library for one [target] and installs it into
 * `native-libs/deps/<target>/opus/{include,lib}`, where [BuildFFmpegTask] finds it through
 * pkg-config. FFmpeg links it for its `libopus` encoder only. FFmpeg's own Opus decoder stays the
 * decoder, so the recipe turns the `libopus` decoder off (#220).
 *
 * libopus builds from its release tarball at [sourceTarball], pinned by SHA-256 in [SOURCE], with
 * meson and the cross files that dav1d uses ([MesonCrossFile]). The DNN features (deep packet loss
 * concealment, DRED and OSCE) stay off: they would add the model weights to every tree, and an
 * encoder for files needs none of them. The tarball is unpacked into a scratch folder and carries
 * no patches.
 */
open class BuildOpusTask : BuildStep() {

    val target = Property<TargetTriple>("target")

    /** `vendor/opus/<file name of [SOURCE]>`. */
    val sourceTarball = RegularFileProperty()

    val outputDir = DirectoryProperty()

    fun run() {
        val target = target.get()
        val tarball = sourceTarball.get().asFile
        val output = outputDir.get().asFile
        VendoredTarball.requirePinned(tarball, SOURCE)
        val meson = which("meson") ?: throw BuildFailure("meson not found. brew install meson ninja")
        val ninja = which("ninja") ?: throw BuildFailure("ninja not found. brew install ninja")

        BakeScratch.use("${target.dirName}-opus") { folder ->
            val scratch = folder.toFile()
            val source = scratch.resolve("source")
            VendoredTarball.extract(tarball, source)
            val build = scratch.resolve("build")
            val install = scratch.resolve("install")
            val setup = mutableListOf(
                meson, "setup", build.absolutePath, source.absolutePath,
                "--prefix", install.absolutePath,
                "--libdir", "lib",
                "--buildtype", "release",
                "--default-library", "static",
            ) + MESON_OPTIONS
            val withCross = setup + listOfNotNull(
                MesonCrossFile.write(target, scratch, crossCArgs(target)) { logger.lifecycle("[KiteFFmpeg opus] $it") }
                    ?.let { "--cross-file=${it.absolutePath}" },
            )
            // The macOS floor rides the environment, as in the dav1d build.
            val env = BuildFFmpegTask.macosDeploymentEnv(target)
            runIn("opus", source, withCross, env)
            runIn("opus", build, listOf(ninja), env)
            runIn("opus", build, listOf(ninja, "install"), env)

            check(install.resolve("lib/libopus.a").isFile) { "meson install produced no lib/libopus.a under $install" }
            ArchiveMembers.requireStackProtector(install.resolve("lib/libopus.a"), target)
            BakeScratch.requireNoScratchPath(install)
            output.deleteRecursively()
            output.mkdirs()
            install.resolve("include").copyRecursively(output.resolve("include"), overwrite = true)
            install.resolve("lib").copyRecursively(output.resolve("lib"), overwrite = true)
            source.resolve("COPYING").copyTo(output.resolve(LICENSE_FILE), overwrite = true)
            // A prefix relative to the .pc file, as the dav1d build writes it: the scratch prefix is gone.
            val pc = output.resolve("lib/pkgconfig/opus.pc")
            check(pc.isFile) { "meson install produced no opus.pc under $output" }
            pc.writeText(pc.readText().replace(Regex("^prefix=.*$", RegexOption.MULTILINE)) { "prefix=\${pcfiledir}/../.." })
            logger.lifecycle("[KiteFFmpeg] libopus ${SOURCE.version} (${target.dirName}) installed into $output")
        }
    }

    companion object {
        /** The libopus release, read from downloads.xiph.org/releases/opus/SHA256SUMS.txt on 2026-12-04. */
        val SOURCE = PinnedTarball(
            name = "libopus",
            version = "1.6.1",
            url = "https://downloads.xiph.org/releases/opus/opus-1.6.1.tar.gz",
            sha256 = "6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1",
        )

        /** Where the bake copies libopus' COPYING, in the deps tree and in each FFmpeg tree's `lib/kiteffmpeg`. */
        const val LICENSE_FILE: String = "COPYING.opus"

        /**
         * The library only: no tests, programs or documentation. The three DNN features are named
         * off although they default to off, so a later default cannot turn them on unnoticed.
         */
        val MESON_OPTIONS: List<String> = listOf(
            "-Dtests=disabled", "-Ddocs=disabled", "-Dextra-programs=disabled",
            "-Ddeep-plc=disabled", "-Ddred=disabled", "-Dosce=disabled",
        )

        /**
         * libopus' meson build marks each API function `dllexport` on Windows, also in a static
         * library, so every DLL that embeds it would export them (#301). An empty `OPUS_EXPORT`
         * keeps them inside.
         */
        fun crossCArgs(target: TargetTriple): List<String> =
            if (target == TargetTriple.MingwX64) listOf("-DOPUS_EXPORT=") else emptyList()
    }
}
