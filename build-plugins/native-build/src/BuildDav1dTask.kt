package io.github.yuroyami.kiteffmpeg.buildtools


/**
 * Cross-compiles dav1d (VideoLAN's SIMD AV1 software decoder) as a static library for one
 * [target] and installs it into `native-libs/deps/<target>/{include,lib}` where
 * [BuildFFmpegTask] picks it up. Every FFmpeg bake needs it, because FFmpeg has no software AV1
 * decoder of its own.
 *
 * Needs meson, ninja and (for x86 asm) nasm on the host, and a git checkout of dav1d at
 * [sourceDir] holding exactly [sourceCommit]: `git clone --depth 1 --branch 1.5.5
 * https://code.videolan.org/videolan/dav1d.git vendor/dav1d`. Like the FFmpeg task, it refuses a
 * checkout at another commit or with anything changed, added or ignored in it, and the checkout's
 * state is an input (#145).
 */
open class BuildDav1dTask : BuildStep() {

    val target = Property<TargetTriple>("target")

    /** The dav1d tag this task builds, an input so bumping it rebuilds. */
    val sourceRef = Property<String>("sourceRef")

    /** The full commit [sourceRef] names upstream, the only one the [sourceDir] checkout may hold. */
    val sourceCommit = Property<String>("sourceCommit")

    val sourceDir = DirectoryProperty()

    val outputDir = DirectoryProperty()

    fun run() {
        val target = target.get()
        val source = sourceDir.get().asFile
        val output = outputDir.get().asFile
        VendoredCheckout.requirePristine(
            source,
            PinnedSource("dav1d", SOURCE_URL, sourceRef.get(), sourceCommit.get()),
            "This repository builds dav1d exactly as released and carries no patches for it, so " +
                "the checkout has to be the pinned commit and nothing else.",
        )
        val meson = which("meson") ?: throw BuildFailure("meson not found. brew install meson ninja nasm")
        val ninja = which("ninja") ?: throw BuildFailure("ninja not found. brew install ninja")

        BakeScratch.use("${target.dirName}-dav1d") { folder ->
            val scratch = folder.toFile()
            // Built from a copy, because nasm writes the path of each source into its object. meson passes
            // paths relative to the build folder, so with the copy they are the same on every machine.
            val copy = scratch.resolve("source")
            BuildFFmpegTask.copySourceTree(source.toPath(), copy.toPath())
            val build = scratch.resolve("build")
            val install = scratch.resolve("install")
            val setup = listOf(
                meson, "setup", build.absolutePath, copy.absolutePath,
                "--prefix", install.absolutePath,
                "--libdir", "lib",
                "--buildtype", "release",
                "--default-library", "static",
            ) + MESON_OPTIONS
            val withCross = setup + listOfNotNull(
                MesonCrossFile.write(target, scratch) { logger.lifecycle("[KiteFFmpeg dav1d] $it") }
                    ?.let { "--cross-file=${it.absolutePath}" },
            )
            // The macOS floor rides the environment rather than c_args, because a -Dc_args on the
            // command line would replace the Intel cross file's own c_args and drop its -arch.
            val env = BuildFFmpegTask.macosDeploymentEnv(target)
            runIn("dav1d", copy, withCross, env)
            runIn("dav1d", build, listOf(ninja), env)
            runIn("dav1d", build, listOf(ninja, "install"), env)

            check(install.resolve("lib/libdav1d.a").isFile) {
                "meson install produced no lib/libdav1d.a under $install"
            }
            ArchiveMembers.requireStackProtector(install.resolve("lib/libdav1d.a"), target)
            BakeScratch.requireNoScratchPath(install)
            output.deleteRecursively()
            output.mkdirs()
            install.resolve("include").copyRecursively(output.resolve("include"), overwrite = true)
            install.resolve("lib").copyRecursively(output.resolve("lib"), overwrite = true)
            // meson bakes the SCRATCH prefix into the installed .pc; without this rewrite,
            // pkg-config resolves the package to a directory that no longer exists and FFmpeg's
            // configure compile-probe dies on the missing dav1d headers. pcfiledir rather
            // than the absolute path, because this repo lives under '#Kite' and pkg-config
            // treats '#' as a comment start with no escape (the same character that banned
            // make from build-host.sh).
            val pc = output.resolve("lib/pkgconfig/dav1d.pc")
            check(pc.isFile) { "meson install produced no dav1d.pc under $output" }
            pc.writeText(
                pc.readText().replace(Regex("^prefix=.*$", RegexOption.MULTILINE)) { "prefix=\${pcfiledir}/../.." },
            )
            logger.lifecycle("[KiteFFmpeg] dav1d ${sourceRef.get()} (${target.dirName}) installed into $output")
        }
    }

    companion object {
        /** The dav1d release this repo builds by default; mpv-android ships the same series. */
        const val DEFAULT_SOURCE_REF = "1.5.5"

        /** The commit [DEFAULT_SOURCE_REF] names upstream, read with `git ls-remote` on 2026-11-26. */
        const val DEFAULT_SOURCE_COMMIT = "6c7bee685677fd997a431302be4fea8ea4017606"

        /** The meson options that decide what the library holds. The bake record names them, so a change bakes again (#455). */
        val MESON_OPTIONS: List<String> = listOf("-Denable_tools=false", "-Denable_tests=false", "-Denable_examples=false")

        /** Where dav1d's tags are cloned from. */
        const val SOURCE_URL = "https://code.videolan.org/videolan/dav1d.git"

        /**
         * Every target this task can write a cross file for, and therefore every target
         * that has a `buildDav1dFor<Target>` command.
         *
         * ONE list, read by both the command registration in the kiteffmpeg-native plugin and the
         * refusal above, because the two drifting apart produces the worst shape of this bug: a
         * task that exists, runs, and dies on "needs its cross file written first".
         *
         * wasm32 is absent because it is not a [TargetTriple]. [BuildDav1dWasmTask] builds dav1d
         * for the web.
         */
        val SUPPORTED_TARGETS: Set<TargetTriple> = TargetTriple.entries.toSet()
    }
}
