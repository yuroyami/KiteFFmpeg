package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files

/**
 * Cross-compiles libvpx as a static library for one desktop [target] and installs it into
 * `native-libs/deps/<target>/vpx/{include,lib}`, where [BuildFFmpegTask] finds it through
 * pkg-config. FFmpeg has no VP9 encoder of its own, so its `libvpx-vp9` encoder is the VP9 encoder
 * of the desktop trees (#219).
 *
 * Only the VP9 encoder is built: no VP8 codec and no decoder, because FFmpeg decodes VP8 and VP9
 * itself. libvpx builds from its release tarball at [sourceTarball], pinned by SHA-256 in [SOURCE],
 * with its own configure script. The compilers are the ones the FFmpeg bake uses for the same
 * target, and the x86 assembly needs nasm.
 */
open class BuildVpxTask : BuildStep() {

    val target = Property<TargetTriple>("target")

    /** `vendor/libvpx/<file name of [SOURCE]>`. */
    val sourceTarball = RegularFileProperty()

    val outputDir = DirectoryProperty()

    fun run() {
        val target = target.get()
        require(target.isDesktop) { "libvpx is built for the desktop targets only, not ${target.dirName}." }
        val tarball = sourceTarball.get().asFile
        val output = outputDir.get().asFile
        VendoredTarball.requirePinned(tarball, SOURCE)
        val nasm = if (targetUsesNasm(target)) which("nasm") ?: throw BuildFailure("nasm not found. brew install nasm") else null

        BakeScratch.use("${target.dirName}-vpx") { folder ->
            val scratch = folder.toFile()
            val source = scratch.resolve("source")
            VendoredTarball.extract(tarball, source)
            // libvpx builds where configure runs, so the build folder is a sibling of the source.
            val build = scratch.resolve("build").apply { mkdirs() }
            val install = scratch.resolve("install")
            // configure checks nasm's ELF section alignment with readelf, which macOS lacks, and
            // skips the check for an assembler with another name. The check is for nasm 2.08 and
            // older, far below the nasm that dav1d needs.
            val assembler = nasm?.let { real ->
                scratch.resolve("bin/$NASM_ALIAS").also {
                    it.parentFile.mkdirs()
                    Files.createSymbolicLink(it.toPath(), File(real).toPath())
                }
            }
            val env = BuildFFmpegTask.macosDeploymentEnv(target) + toolchainEnv(target) +
                listOfNotNull(assembler?.let { "AS" to it.absolutePath })
            // A relative path to configure gives relative paths to nasm, which writes them into its objects.
            runIn("vpx", build, configureArguments(source.relativeTo(build), install, target), env)
            if (target == TargetTriple.MingwX64) useWindowsThreads(source, build)
            BakeScratch.removeMachinePaths(build.resolve("vpx_config.c").toPath(), folder)
            runIn("vpx", build, listOf("make", "-j${Runtime.getRuntime().availableProcessors()}"), env)
            runIn("vpx", build, listOf("make", "install"), env)

            val archive = install.resolve("lib/libvpx.a")
            check(archive.isFile) { "make install produced no lib/libvpx.a under $install" }
            ArchiveMembers.requireSimd(archive, target, "libvpx")
            ArchiveMembers.refuse(archive, "vp8", "libvpx carries VP8 code")
            ArchiveMembers.refuse(archive, "_dx_iface", "libvpx carries a decoder")
            if (target == TargetTriple.MingwX64) {
                ArchiveMembers.refuseWindowsCalls(archive, "pthread_", "libvpx uses winpthreads and not the threads of Windows")
                ArchiveMembers.refuseWindowsCalls(archive, "SetThreadPriority", "libvpx raises its threads above the ones of the app")
            }
            check(install.resolve("include/vpx/vp8cx.h").isFile) { "make install produced no include/vpx/vp8cx.h under $install" }
            ArchiveMembers.requireStackProtector(archive, target)
            BakeScratch.requireNoScratchPath(install)
            output.deleteRecursively()
            output.mkdirs()
            install.resolve("include").copyRecursively(output.resolve("include"), overwrite = true)
            install.resolve("lib").copyRecursively(output.resolve("lib"), overwrite = true)
            source.resolve("LICENSE").copyTo(output.resolve(LICENSE_FILE), overwrite = true)
            source.resolve("PATENTS").copyTo(output.resolve(PATENTS_FILE), overwrite = true)
            // The scratch prefix is gone, and FFmpeg's link probe needs -lpthread from Libs.private.
            val pc = output.resolve("lib/pkgconfig/vpx.pc")
            check(pc.isFile) { "make install produced no vpx.pc under $output" }
            pc.writeText(VendoredTarball.staticPkgConfig(pc.readText()))
            logger.lifecycle("[KiteFFmpeg] libvpx ${SOURCE.version} (${target.dirName}) installed into $output")
        }
    }

    /** CC, CXX, LD, AR and the other tools for [target]. konan's toolchain for Linux and Windows. */
    private fun toolchainEnv(target: TargetTriple): Map<String, String> = when (target) {
        TargetTriple.MacosArm64, TargetTriple.MacosX64 -> mapOf(
            "CC" to "clang", "CXX" to "clang++", "LD" to "clang", "AR" to "ar", "STRIP" to "strip",
        )
        TargetTriple.LinuxX64, TargetTriple.LinuxArm64, TargetTriple.MingwX64 -> {
            val konan = KonanCross.resolve(target) { logger.lifecycle("[KiteFFmpeg vpx] $it") }
            // CC must hold no link flag. configure probes each SIMD flag with -Werror, and an unused
            // -fuse-ld fails every probe, which turns all SIMD off without an error. LD links.
            mapOf(
                "CC" to (listOf(konan.clang) + konan.compileArgs(target)).joinToString(" "),
                "CXX" to (listOf("${konan.clang}++") + konan.cppCompileArgs(target)).joinToString(" "),
                "LD" to (listOf(konan.clang) + konan.linkArgs(target)).joinToString(" "),
                "AR" to konan.ar,
                // Nothing is stripped: these are static archives, and the JNI link strips.
                "STRIP" to "true",
                "NM" to "/usr/bin/nm",
            )
        }
        else -> error("BuildVpxTask has no toolchain for ${target.dirName}")
    }

    companion object {
        /** The libvpx release, from the WebM project's release folder; its SHA-256 read on 2026-12-04. */
        val SOURCE = PinnedTarball(
            name = "libvpx",
            version = "1.17.0",
            url = "https://storage.googleapis.com/downloads.webmproject.org/releases/webm/libvpx-1.17.0.tar.gz",
            sha256 = "7f98aae5c52c46e85b7b26feabcab9b1554605e771bd1df1d6e6a00ee22fa8ed",
        )

        /** Where the bake copies libvpx's LICENSE, in the deps tree and in each desktop tree's `lib/kiteffmpeg`. */
        const val LICENSE_FILE: String = "COPYING.libvpx"

        /** Where the bake copies libvpx's patent grant, beside [LICENSE_FILE]. */
        const val PATENTS_FILE: String = "PATENTS.libvpx"

        /** The name nasm runs under in the libvpx build. See [run]. */
        const val NASM_ALIAS: String = "kiteffmpeg-nasm"

        /** The targets that libvpx is built for: the five desktop ones. */
        val SUPPORTED_TARGETS: Set<TargetTriple> = TargetTriple.entries.filter { it.isDesktop }.toSet()

        /** libvpx's own name for [target], as its configure lists it. */
        fun configureTarget(target: TargetTriple): String = when (target) {
            // darwin21 is macOS 12, the floor of every macOS tree. libvpx adds no version flag for it.
            TargetTriple.MacosArm64 -> "arm64-darwin21-gcc"
            TargetTriple.MacosX64 -> "x86_64-darwin21-gcc"
            TargetTriple.LinuxX64 -> "x86_64-linux-gcc"
            TargetTriple.LinuxArm64 -> "arm64-linux-gcc"
            TargetTriple.MingwX64 -> "x86_64-win64-gcc"
            else -> throw BuildFailure("libvpx is built for the desktop targets only, not ${target.dirName}.")
        }

        /** Part of the bake inputs of the Windows tree, so that a libvpx on winpthreads is built again. */
        const val WINDOWS_THREADS: String = "windows-threads-2"

        /**
         * Puts libvpx on the threads of Windows itself, after configure ran in [build]. configure takes winpthreads where
         * it finds it, and its `pthread_cond_wait` can lose a wake-up, so a VP9 encode with two threads waited for ever
         * (#219). libvpx has the other code for Visual C++ and picks it by `HAVE_PTHREAD_H`, and there is no option for it.
         * That code raises its threads above the ones of the app, which a background encode must not do, so the line goes.
         * `ratectrl_rtc.cc` does not compile with it, and only a real-time caller outside of FFmpeg needs that file.
         */
        internal fun useWindowsThreads(source: File, build: File) {
            replaceOnce(build.resolve("vpx_config.h"), "#define HAVE_PTHREAD_H 1", "#define HAVE_PTHREAD_H 0")
            replaceOnce(source.resolve("vpx_util/vpx_pthread.h"), "  SetThreadPriority(*thread, THREAD_PRIORITY_ABOVE_NORMAL);\n", "")
            replaceOnce(source.resolve("libs.mk"), "  RC_RTC_SRCS += \$(VP9_PREFIX)ratectrl_rtc.cc\n", "")
        }

        private fun replaceOnce(file: File, old: String, new: String) {
            val text = file.readText()
            if (text.split(old).size != 2) throw BuildFailure("${file.name} of libvpx ${SOURCE.version} does not hold \"${old.trim()}\" once, so the Windows threads need a new look.")
            file.writeText(text.replace(old, new))
        }

        /** Whether [target] assembles libvpx's x86 code, which takes nasm. */
        fun targetUsesNasm(target: TargetTriple): Boolean =
            target == TargetTriple.MacosX64 || target == TargetTriple.LinuxX64 || target == TargetTriple.MingwX64

        /**
         * The library only, with the VP9 encoder and nothing else: no VP8, no decoder, no tools and
         * no C++ helpers. The objects are position independent, because the JNI libraries are shared.
         */
        val CONFIGURE_OPTIONS: List<String> = listOf(
            "--enable-static", "--disable-shared", "--enable-pic",
            "--disable-vp8", "--enable-vp9", "--disable-vp9-decoder",
            "--disable-examples", "--disable-tools", "--disable-docs", "--disable-unit-tests",
            "--disable-webm-io", "--disable-libyuv",
            "--enable-runtime-cpu-detect", "--disable-dependency-tracking",
        )

        /** libvpx's configure line for [target]. nasm comes through the `AS` variable, see [run]. */
        fun configureArguments(source: File, install: File, target: TargetTriple): List<String> = listOf(
            source.resolve("configure").path,
            "--prefix=${install.absolutePath}",
            "--target=${configureTarget(target)}",
        ) + CONFIGURE_OPTIONS +
            // vpx_pthread.h names EBUSY in its code for Windows and leaves the include to its caller.
            listOfNotNull("--extra-cflags=-include errno.h".takeIf { target == TargetTriple.MingwX64 })
    }
}
