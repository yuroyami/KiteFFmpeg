package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files

/**
 * Cross-compiles libmp3lame, LAME's encoder library, as a static library for one [target] and
 * installs it into `native-libs/deps/<target>/lame/{include,lib}`. FFmpeg has no MP3 encoder of
 * its own, so its `libmp3lame` encoder is the MP3 encoder of every tree (#220).
 *
 * LAME has no git repository, so it builds from its release tarball at [sourceTarball], pinned by
 * SHA-256 in [SOURCE]. The tarball carries a generated configure, and only the library is built:
 * no frontend, no mpg123 decoder and no analyzer hooks. The objects are position independent,
 * because the desktop and Android JNI libraries are shared objects. The compilers are the ones the
 * FFmpeg bake uses for the same target, so all archives of a tree share one toolchain and floor.
 */
open class BuildLameTask : BuildStep() {

    val target = Property<TargetTriple>("target")

    /** `vendor/lame/<file name of [SOURCE]>`. */
    val sourceTarball = RegularFileProperty()

    /** The tarball's SHA-256, or `absent`, from [VendoredTarball.state]. */
    val sourceState: String
        get() = VendoredTarball.state(sourceTarball.get().asFile)

    val outputDir = DirectoryProperty()

    init {
        group = "kiteffmpeg"
        description = "Cross-compile libmp3lame as a static library for the given target."
    }

    fun run() {
        val target = target.get()
        val tarball = sourceTarball.get().asFile
        val output = outputDir.get().asFile
        VendoredTarball.requirePinned(tarball, SOURCE)

        val scratch = Files.createTempDirectory("kiteffmpeg-lame").toFile()
        try {
            val source = scratch.resolve("source")
            VendoredTarball.extract(tarball, source)
            val install = scratch.resolve("install")
            // The macOS floor rides the environment, as in the meson builds.
            val env = BuildFFmpegTask.macosDeploymentEnv(target) + toolchainEnv(target) + ("CFLAGS" to CFLAGS)
            runIn(source, configureArguments(source, install, target), env)
            runIn(source, listOf("make", "-j${Runtime.getRuntime().availableProcessors()}"), env)
            runIn(source, listOf("make", "install"), env)

            val archive = checkNotNull(installedArchive(install)) { "make install produced no lib/libmp3lame.a under $install" }
            check(install.resolve("include/lame/lame.h").isFile) { "make install produced no include/lame/lame.h under $install" }
            output.deleteRecursively()
            output.mkdirs()
            install.resolve("include").copyRecursively(output.resolve("include"), overwrite = true)
            output.resolve("lib").mkdirs()
            archive.copyTo(output.resolve("lib/libmp3lame.a"), overwrite = true)
            source.resolve("COPYING").copyTo(output.resolve(LICENSE_FILE), overwrite = true)
            logger.lifecycle("[KiteFFmpeg] LAME ${SOURCE.version} (${target.dirName}) installed into $output")
        } finally {
            BuildFFmpegTask.deleteScratch(scratch.toPath())
        }
    }

    /** CC, AR and RANLIB for [target]. Empty for this host. */
    private fun toolchainEnv(target: TargetTriple): Map<String, String> = when (target) {
        TargetTriple.MacosArm64 -> emptyMap()
        TargetTriple.MacosX64 -> mapOf("CC" to "clang -arch x86_64")
        TargetTriple.IosArm64, TargetTriple.IosSimulatorArm64, TargetTriple.IosX64,
        TargetTriple.TvosArm64, TargetTriple.TvosSimulatorArm64 -> {
            val (sdkName, minFlag) = when (target) {
                TargetTriple.IosArm64 -> "iphoneos" to "-mios-version-min=${BuildFFmpegTask.IOS_DEPLOYMENT_TARGET}"
                TargetTriple.TvosArm64 -> "appletvos" to "-mtvos-version-min=${BuildFFmpegTask.TVOS_DEPLOYMENT_TARGET}"
                TargetTriple.TvosSimulatorArm64 ->
                    "appletvsimulator" to "-mtvos-simulator-version-min=${BuildFFmpegTask.TVOS_DEPLOYMENT_TARGET}"
                else -> "iphonesimulator" to "-mios-simulator-version-min=${BuildFFmpegTask.IOS_DEPLOYMENT_TARGET}"
            }
            val arch = if (target == TargetTriple.IosX64) "x86_64" else "arm64"
            mapOf("CC" to "clang -arch $arch -isysroot ${xcrunSdkPath(sdkName)} $minFlag")
        }
        TargetTriple.AndroidArm64, TargetTriple.AndroidArm32, TargetTriple.AndroidX64 -> {
            val bin = ndkToolchainBin()
            val prefix = when (target) {
                TargetTriple.AndroidArm64 -> "aarch64-linux-android"
                TargetTriple.AndroidArm32 -> "armv7a-linux-androideabi"
                else -> "x86_64-linux-android"
            }
            val cc = bin.resolve("$prefix${BuildFFmpegTask.ANDROID_API}-clang")
            if (!cc.exists()) throw BuildFailure("NDK compiler not found: $cc")
            mapOf(
                "CC" to cc.absolutePath,
                "AR" to bin.resolve("llvm-ar").absolutePath,
                "RANLIB" to bin.resolve("llvm-ranlib").absolutePath,
            )
        }
        // The konan toolchain that FFmpeg and dav1d use for these targets. configure links a probe
        // program before it trusts the compiler, so the link flags ride CC too.
        TargetTriple.LinuxX64, TargetTriple.LinuxArm64, TargetTriple.MingwX64 -> {
            val konan = KonanCross.resolve(target) { logger.lifecycle("[KiteFFmpeg lame] $it") }
            mapOf(
                "CC" to (listOf(konan.clang) + konan.linkArgs(target)).joinToString(" "),
                "AR" to konan.ar,
                "RANLIB" to "${konan.ar} s",
            )
        }
    }

    private fun ndkToolchainBin(): File {
        val fromEnv = sequenceOf("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "ANDROID_NDK_LATEST_HOME")
            .mapNotNull { System.getenv(it) }
            .map(::File)
            .firstOrNull { it.isDirectory }
        val ndk = fromEnv ?: run {
            val sdkNdk = File(System.getProperty("user.home"), "Library/Android/sdk/ndk")
                .takeIf { it.isDirectory }
                ?: File(System.getProperty("user.home"), "Android/Sdk/ndk").takeIf { it.isDirectory }
            sdkNdk?.let(::newestNdk)
                ?: throw BuildFailure("Android NDK not found. Set ANDROID_NDK_HOME or install one via the SDK manager.")
        }
        val prebuilt = ndk.resolve("toolchains/llvm/prebuilt")
        val hostDir = prebuilt.listFiles { f: File -> f.isDirectory }?.firstOrNull()
            ?: throw BuildFailure("No prebuilt toolchain under $prebuilt")
        return hostDir.resolve("bin")
    }

    private fun xcrunSdkPath(sdkName: String): String {
        val proc = ProcessBuilder("xcrun", "--sdk", sdkName, "--show-sdk-path").redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText().trim()
        check(proc.waitFor() == 0 && output.isNotEmpty()) { "xcrun --sdk $sdkName --show-sdk-path failed: $output" }
        return output
    }

    private fun runIn(workDir: File, command: List<String>, env: Map<String, String>) {
        logger.lifecycle("[KiteFFmpeg lame] " + command.joinToString(" "))
        val builder = ProcessBuilder(command).directory(workDir).redirectErrorStream(true)
        builder.environment().putAll(env)
        val proc = builder.start()
        proc.inputStream.bufferedReader().useLines { lines -> lines.forEach { logger.lifecycle("  $it") } }
        val code = proc.waitFor()
        check(code == 0) { "Command exited with $code: ${command.joinToString(" ")}" }
    }

    companion object {
        /**
         * LAME 4.1, the release the recipe names; its SHA-256 read from the SourceForge file on
         * 2026-12-10. 3.101 fixed an overflow of the caller's buffer in `lame_encode_flush`, which
         * FFmpeg's encoder calls at the end of every MP3 encode (#302).
         */
        val SOURCE = PinnedTarball(
            name = "LAME",
            version = "4.1",
            url = "https://downloads.sourceforge.net/project/lame/lame/4.1/lame-4.1.tar.gz",
            sha256 = "9e429838b6f7d222c1c8b13aba22adf51a3dbb5e85ef835a1a9dc3d17967bb11",
        )

        /** Where the bake copies LAME's COPYING, in the deps tree and in each FFmpeg tree's `lib/kiteffmpeg`. */
        const val LICENSE_FILE: String = "COPYING.lame"

        /** Optimised and without debug information, as the meson builds of the tree are. */
        const val CFLAGS: String = "-O2 -DNDEBUG"

        /**
         * The static library that `make install` put under [install], or null. libtool names it
         * `libmp3lame.lib` for Windows, because it takes the konan `clang` for Microsoft's `cl` by
         * its name. The file is still an `ar` archive, so the deps tree stores it as `libmp3lame.a`.
         */
        fun installedArchive(install: File): File? =
            listOf("libmp3lame.a", "libmp3lame.lib").map { install.resolve("lib/$it") }.firstOrNull { it.isFile }

        /** The `--host` triple that LAME's 2018 config.sub knows for [target], or null for this host. */
        fun hostTriple(target: TargetTriple): String? = when (target) {
            TargetTriple.MacosArm64 -> null
            TargetTriple.MacosX64, TargetTriple.IosX64 -> "x86_64-apple-darwin"
            TargetTriple.IosArm64, TargetTriple.IosSimulatorArm64,
            TargetTriple.TvosArm64, TargetTriple.TvosSimulatorArm64 -> "aarch64-apple-darwin"
            TargetTriple.LinuxX64 -> "x86_64-unknown-linux-gnu"
            TargetTriple.LinuxArm64 -> "aarch64-unknown-linux-gnu"
            TargetTriple.MingwX64 -> "x86_64-w64-mingw32"
            TargetTriple.AndroidArm64 -> "aarch64-linux-android"
            TargetTriple.AndroidArm32 -> "arm-linux-androideabi"
            TargetTriple.AndroidX64 -> "x86_64-linux-android"
        }

        /**
         * LAME's configure line for [target]: the library only, static and position independent.
         * From 4.1 LAME adds fortified calls and a stack protector by default. Those call into a
         * runtime library (`__memcpy_chk`, `__stack_chk_fail`) that the archive would then need
         * from every consumer's link, and the konan MinGW sysroot has no libssp, so the build keeps
         * the plain code of 3.100 with `--disable-hardening`, as FFmpeg's own build does (#302).
         */
        fun configureArguments(source: File, install: File, target: TargetTriple): List<String> = listOf(
            source.resolve("configure").absolutePath,
            "--prefix=${install.absolutePath}",
            "--enable-static", "--disable-shared", "--with-pic",
            "--disable-frontend", "--disable-decoder", "--disable-analyzer-hooks",
            "--disable-gtktest", "--disable-dependency-tracking", "--disable-hardening",
        ) + listOfNotNull(hostTriple(target)?.let { "--host=$it" })
    }
}
