package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

const val IOS_GPL_REFUSAL =
    "iOS and tvOS GPL refusal: FFmpegLicense.GPL is unsupported for iOS and tvOS; use LGPL."

const val LGPL_ONLY_REFUSAL =
    "GPL refusal: KiteFFmpeg builds and publishes the LGPL flavour only. To use a GPL FFmpeg, " +
        "build it yourself and follow \"Use a GPL FFmpeg of your own\" in docs/building-from-source.md."

/** Debian's multiarch tuple for a Linux target, the directory component both lookups below need. */
private fun multiarchTuple(target: TargetTriple): String =
    if (target == TargetTriple.LinuxArm64) "aarch64-linux-gnu" else "x86_64-linux-gnu"

/**
 * Where to look for libav* headers on Linux, in order.
 *
 * The multiarch directory comes FIRST and its absence was a real defect: Debian and Ubuntu install
 * `libavformat-dev` headers to `/usr/include/<tuple>/libavformat/`, not `/usr/include/libavformat/`.
 * The lib lookup had always known this; the include lookup had not, so a correctly installed apt
 * FFmpeg resolved to nothing, cinterop was skipped for the host target, and every native file then
 * failed with `Unresolved reference 'ffmpeg'`.
 */
internal fun linuxIncludeCandidates(target: TargetTriple): List<String> =
    listOf("/usr/include/${multiarchTuple(target)}", "/usr/include", "/usr/local/include")

/** Same ordering rule, and for the same reason: /usr/lib may hold a foreign-architecture copy. */
internal fun linuxLibCandidates(target: TargetTriple): List<String> =
    listOf("/usr/lib/${multiarchTuple(target)}", "/usr/lib", "/usr/local/lib")

/** The header trees FFmpeg installs. A distribution that omits one simply has no such directory. */
internal val FFMPEG_HEADER_TREES = listOf(
    "libavcodec", "libavdevice", "libavfilter", "libavformat",
    "libavutil", "libswresample", "libswscale",
)

/**
 * Copies ONLY the FFmpeg header trees out of [systemInclude] into [destination].
 *
 * **Why this exists.** On Debian and Ubuntu the libav* headers share a directory with glibc's:
 * `/usr/include/<tuple>` holds `libavformat/` and `sys/cdefs.h` alike. Every consumer of a resolved
 * include directory hands it to clang with `-I`, and there are two of them, the C helper task and
 * the cinterop, which is why fixing one still left CI red. Those clang invocations target konan's
 * own sysroot, so the host's glibc headers won over the sysroot's and the compile collapsed with
 * `function-like macro '__glibc_clang_prereq' is not defined`.
 *
 * Pointing everything at a directory that contains nothing but FFmpeg removes the collision at its
 * source instead of ordering flags around it, and needs no change in any consumer.
 */
internal fun stageFFmpegHeaders(systemInclude: File, destination: File) {
    destination.mkdirs()
    FFMPEG_HEADER_TREES.forEach { tree ->
        val source = systemInclude.resolve(tree)
        if (!source.isDirectory) return@forEach
        val target = destination.resolve(tree)
        target.deleteRecursively()
        source.copyRecursively(target, overwrite = true)
    }
}

/**
 * Resolves where libav* headers and link libraries live for a given Kotlin/Native target.
 *
 * Two resolution modes:
 *
 *   - **System / Homebrew (default)**: for developer machines, just use whatever the OS package
 *     manager dropped on the box. Fastest path to a working build; users of the resulting library
 *     need their own FFmpeg installed.
 *
 *   - **Vendored static**: for releases. We expect a directory tree like
 *     `<repoRoot>/native-libs/<license>/<targetTriple>/{include,lib}` populated by the
 *     `./kotlin do buildFFmpegFor<Target>` commands, which build LGPL trees only. A GPL tree is one that
 *     you build yourself, and iOS and tvOS refuse it. The resulting binaries fully embed FFmpeg. The `<license>` segment (`lgpl` / `gpl`) keeps the two flavours from colliding.
 *
 * Layered: vendored static wins if present; otherwise fall back to the system install.
 */
data class FFmpegPaths(
    val includeDir: String,
    val libDir: String,
    val isStaticVendored: Boolean,
) {
    companion object {
        /**
         * [repoRoot] holds `native-libs/`. [homebrewPrefix] is the Homebrew prefix to try first on
         * macOS, and [buildDir] receives the staged Linux system headers.
         */
        fun resolve(
            repoRoot: File,
            target: TargetTriple,
            license: FFmpegLicense = FFmpegLicense.LGPL,
            homebrewPrefix: String? = null,
            buildDir: File = repoRoot.resolve("build"),
        ): FFmpegPaths {
            if (target.isMobileApple && license == FFmpegLicense.GPL) {
                throw BuildFailure(IOS_GPL_REFUSAL)
            }
            val vendored = repoRoot.resolve("native-libs/${license.dirName}/${target.dirName}")
            if (vendored.resolve("include").isDirectory && vendored.resolve("lib").isDirectory) {
                return FFmpegPaths(
                    includeDir = vendored.resolve("include").absolutePath,
                    libDir = vendored.resolve("lib").absolutePath,
                    isStaticVendored = true,
                )
            }
            val host = hostTriple()
            return resolveSystem(target, homebrewPrefix, buildDir)
                ?: throw BuildFailure(
                    buildString {
                        append("No FFmpeg install found for $target (${license.dirName}). ")
                        val folder = "native-libs/${license.dirName}/${target.dirName}/"
                        if (license == FFmpegLicense.GPL) {
                            append("Nothing here builds a GPL tree. Build FFmpeg yourself and put its include and lib folders into $folder")
                        } else {
                            append("Run `./kotlin do buildFFmpegFor${target.commandSuffix}` to vendor a static build into $folder")
                        }
                        if (target == host) {
                            append(", or install FFmpeg system-wide (brew install ffmpeg / apt install the ")
                            append("libav*-dev packages).")
                        } else {
                            append(". A system FFmpeg cannot be used here: this host is ")
                            append("${host ?: "an unrecognised platform"}, so its libraries are built for ")
                            append("the wrong architecture. Only a vendored cross-build is valid for $target.")
                        }
                    },
                )
        }

        /**
         * A system FFmpeg is only ever valid for the HOST's own target.
         *
         * The paths below (`/opt/homebrew`, `/usr/lib/x86_64-linux-gnu`, …) are matched by
         * existence, not by architecture, so without this gate `resolve(root, MacosX64)` on an
         * Apple-silicon Mac happily returns the arm64 Homebrew prefix and `resolve(root,
         * LinuxArm64)` on an x64 box returns the x86_64 libraries: cinterop then parses headers
         * for one architecture and the linker is handed archives for another. Cross targets have
         * exactly one correct answer: a vendored build under `native-libs/`.
         */
        private fun hostTriple(): TargetTriple? {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val arch = System.getProperty("os.arch").orEmpty().lowercase()
            val isArm64 = arch in setOf("aarch64", "arm64")
            val isX64 = arch in setOf("amd64", "x86_64")
            return when {
                "mac" in os && isArm64 -> TargetTriple.MacosArm64
                "mac" in os && isX64 -> TargetTriple.MacosX64
                "linux" in os && isX64 -> TargetTriple.LinuxX64
                "linux" in os && isArm64 -> TargetTriple.LinuxArm64
                else -> null
            }
        }

        private fun resolveSystem(target: TargetTriple, homebrewPrefix: String?, buildDir: File): FFmpegPaths? {
            // iOS, tvOS, mingw and Android never have a system install; every other target only counts
            // when it IS this host (see hostTriple).
            if (target != hostTriple()) return null
            return when (target) {
                TargetTriple.MacosArm64, TargetTriple.MacosX64 -> {
                    val configured = homebrewPrefix
                    val prefixCandidates = listOfNotNull(configured, "/opt/homebrew", "/usr/local")
                    val prefix = prefixCandidates.firstOrNull { File("$it/include/libavformat/avformat.h").exists() }
                        ?: return null
                    FFmpegPaths("$prefix/include", "$prefix/lib", isStaticVendored = false)
                }
                TargetTriple.LinuxX64, TargetTriple.LinuxArm64 -> {
                    val include = linuxIncludeCandidates(target)
                        .firstOrNull { File("$it/libavformat/avformat.h").exists() } ?: return null
                    val lib = linuxLibCandidates(target)
                        .firstOrNull { File("$it/libavformat.so").exists() } ?: return null
                    // Never hand out the system include directory itself: on multiarch it carries
                    // glibc's headers beside FFmpeg's, and konan cross-compiles against its own
                    // sysroot. See stageFFmpegHeaders. macOS is left alone deliberately: Homebrew's
                    // prefix has no competing libc headers and that path is green.
                    val staged = buildDir
                        .resolve("ffmpeg-system-headers/${target.dirName}")
                    stageFFmpegHeaders(File(include), staged)
                    FFmpegPaths(staged.absolutePath, lib, isStaticVendored = false)
                }
                else -> null
            }
        }
    }
}

/**
 * Which FFmpeg license profile a vendored build was produced under.
 *
 *   - [LGPL] is the ONLY flavour this project builds: no `--enable-gpl`, no x264 / x265. Every
 *     profile is portable (SDK zlib, VideoToolbox on Apple, MediaCodec on Android) and is safe for
 *     the App Store and closed-source distribution.
 *   - [GPL] labels a tree the CONSUMER built, not one this project produces: [BuildFFmpegTask]
 *     refuses a GPL licence. iOS and tvOS refuse it a second time.
 *
 * [dirName] keeps the flavours apart under `native-libs/` and rides into the identity report, so a
 * consumer linking their own x264 build can say so and the build knows what it linked.
 */
enum class FFmpegLicense(val dirName: String) {
    LGPL("lgpl"),
    GPL("gpl"),
}

enum class TargetTriple(val dirName: String, val commandSuffix: String) {
    MacosArm64("macos-arm64", "MacosArm64"),
    MacosX64("macos-x64", "MacosX64"),
    IosArm64("ios-arm64", "IosArm64"),
    IosSimulatorArm64("ios-simulator-arm64", "IosSimulatorArm64"),
    IosX64("ios-x64", "IosX64"),
    TvosArm64("tvos-arm64", "TvosArm64"),
    TvosSimulatorArm64("tvos-simulator-arm64", "TvosSimulatorArm64"),
    LinuxX64("linux-x64", "LinuxX64"),
    LinuxArm64("linux-arm64", "LinuxArm64"),
    MingwX64("mingw-x64", "MingwX64"),
    AndroidArm64("android-arm64", "AndroidArm64"),
    AndroidArm32("android-arm32", "AndroidArm32"),
    AndroidX64("android-x64", "AndroidX64"),
    ;

    val isAndroid: Boolean get() = this == AndroidArm64 || this == AndroidArm32 || this == AndroidX64

    /** iOS and tvOS: the Apple targets of the mobile profile, which also refuse a GPL tree. */
    val isMobileApple: Boolean
        get() = this == IosArm64 || this == IosSimulatorArm64 || this == IosX64 ||
            this == TvosArm64 || this == TvosSimulatorArm64

    /**
     * Linux and Windows: desktop targets with no cross-built third-party stack.
     *
     * They get the reduced profile, which plays the whole format matrix. A full desktop profile
     * demands x264, svt-av1, libass and more libraries that nobody has cross-built for these triples.
     * Someone who wants that stack builds their own tree and selects it with
     * `KITEFFMPEG_FFMPEG_LICENSE=gpl`.
     */
    val isPortableDesktop: Boolean get() = this == LinuxX64 || this == LinuxArm64 || this == MingwX64

    /** The five desktop targets: macOS, Linux and Windows. Only they link libvpx (#219). */
    val isDesktop: Boolean get() = isPortableDesktop || this == MacosArm64 || this == MacosX64

    /** How Kotlin/Native spells this target, which is how the C tasks key their sysroots. */
    val konanTargetName: String get() = dirName.replace('-', '_')

    /**
     * What every C and C++ compile of a bake for this target adds ([CompileKiteFFmpegCTask.hardeningFlagsFor], #314).
     *
     * An Android tree has no checked calls. It is compiled for API [BuildFFmpegTask.ANDROID_API], where they
     * include `__write_chk`, `__fwrite_chk` and `__poll_chk`. Kotlin/Native links every androidNative app
     * against API 21, whose C library has none of the three, so the link failed.
     */
    val hardeningFlags: List<String>
        get() = if (isAndroid) listOf(CompileKiteFFmpegCTask.STACK_PROTECTOR) else CompileKiteFFmpegCTask.hardeningFlagsFor(konanTargetName)
}
