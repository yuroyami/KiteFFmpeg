package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * Cross-compiles the libass rendering chain (fribidi, freetype, harfbuzz, libass) as static
 * libraries for one [target] and installs them into `native-libs/deps/<target>/ass-chain/`
 * The chain is OPTIONAL by decision: nothing here enters a default artifact; the `kiteplayer-libass` module and the
 * plugin's libass toggle are its only consumers.
 *
 * Fontconfig and libunibreak are deliberately absent from this first chain: libass renders
 * without both (CoreText provides fonts on Apple; Android supplies fonts at runtime through
 * `ass_add_font`, which is how every Android libass consumer works), and each would be its own
 * cross-build with its own maintenance duty.
 *
 * Needs meson, ninja, autotools (libass builds with autoconf) and a git checkout of each of
 * [SOURCES] at `vendor/{fribidi,freetype,harfbuzz,libass}`, each holding exactly its pinned commit
 * with nothing changed, added or ignored in it (#145). Builds happen in a scratch directory because
 * a checkout path can contain `#`, which pkg-config and autotools cannot be trusted with.
 *
 * The patches under `native/patches/libass` ([sourcePatches]) are applied to the scratch copy of
 * libass before configure, and listed with their digests in `lib/kiteffmpeg/libass-patches.txt`,
 * which `scripts/package-ass-chain.sh` checks against the repository, so a chain built before a
 * patch changed reads as stale rather than shipping. The first one gives a build with no system
 * font provider a glyph fallback through the loaded fonts (#152).
 */
open class BuildAssChainTask : BuildStep() {

    val target = Property<TargetTriple>("target")

    val vendorDir = DirectoryProperty()

    /**
     * Committed patches from `native/patches/libass`, applied in name order to the scratch copy of
     * libass, exactly as `BuildFFmpegTask` applies its own. Content-tracked, so editing one rebuilds.
     */
    val sourcePatches = ConfigurableFileCollection()

    val outputDir = DirectoryProperty()

    fun run() {
        val target = target.get()
        val vendor = vendorDir.get().asFile
        val output = outputDir.get().asFile
        requirePristineSources(vendor)
        val meson = which("meson") ?: throw BuildFailure("meson not found. brew install meson ninja")
        val ninja = which("ninja") ?: throw BuildFailure("ninja not found. brew install ninja")

        BakeScratch.use("${target.dirName}-ass-chain") { folder ->
            val scratch = folder.toFile()
            val install = scratch.resolve("install")
            val pkgconfig = install.resolve("lib/pkgconfig")
            val cross = crossFileFor(target, scratch)
            // The macOS floor rides the environment, so the meson members and libass' autotools
            // build both honour it without touching any cross file.
            val env = mapOf("PKG_CONFIG_LIBDIR" to pkgconfig.absolutePath) +
                BuildFFmpegTask.macosDeploymentEnv(target)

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
                )
                setup.addAll(options)
                // Cross builds ignore PKG_CONFIG_LIBDIR from the environment for host-machine
                // dependencies; the built-in option reaches them either way.
                setup.add("-Dpkg_config_path=${pkgconfig.absolutePath}")
                cross?.let { setup.addAll(listOf("--cross-file", it.absolutePath)) }
                runIn("ass-chain", source, setup, env)
                runIn("ass-chain", build, listOf(ninja), env)
                runIn("ass-chain", build, listOf(ninja, "install"), env)
            }

            mesonBuild("fribidi", FRIBIDI_OPTIONS)
            // freetype first WITHOUT harfbuzz: the two reference each other, and libass'
            // shaping needs harfbuzz-with-freetype, not the reverse.
            mesonBuild("freetype", freetypeOptions(target))
            mesonBuild("harfbuzz", HARFBUZZ_OPTIONS)

            buildLibass(target, vendor, scratch, install, env)

            // libtool names a Windows static archive `libass.lib`; the meson members of the chain
            // produce `.a` on every target including this one. The extension is convention and the
            // bytes are an ordinary ar archive, so normalising here keeps ONE filename downstream:
            // the check below, `-lass`, and kiteplayer-libass' link line all stay target-agnostic.
            if (target == TargetTriple.MingwX64) {
                val windowsName = install.resolve("lib/libass.lib")
                val unixName = install.resolve("lib/libass.a")
                if (windowsName.isFile && !unixName.isFile) {
                    check(windowsName.renameTo(unixName)) { "could not rename $windowsName to $unixName" }
                }
            }
            listOf("libfribidi.a", "libfreetype.a", "libharfbuzz.a", "libass.a").forEach { archive ->
                check(install.resolve("lib/$archive").isFile) { "the chain build produced no lib/$archive" }
            }
            install.resolve("lib").listFiles().orEmpty().filter { it.extension == "a" }.forEach { ArchiveMembers.requireStackProtector(it, target) }
            BakeScratch.requireNoScratchPath(install)
            output.deleteRecursively()
            output.mkdirs()
            install.resolve("include").copyRecursively(output.resolve("include"), overwrite = true)
            install.resolve("lib").copyRecursively(output.resolve("lib"), overwrite = true)
            // Every installed .pc gets the pcfiledir prefix: the '#' in this repo's path has no
            // pkg-config escape (the dav1d task documents the same rewrite).
            output.resolve("lib/pkgconfig").listFiles { f: File -> f.extension == "pc" }?.forEach { pc ->
                pc.writeText(
                    pc.readText().replace(Regex("^prefix=.*$", RegexOption.MULTILINE)) { "prefix=\${pcfiledir}/../.." },
                )
            }
            logger.lifecycle("[KiteFFmpeg] ass chain (${releases()}) for ${target.dirName} installed into $output")
        }
    }

    private fun buildLibass(
        target: TargetTriple,
        vendor: File,
        scratch: File,
        install: File,
        env: Map<String, String>,
    ) {
        val source = scratch.resolve("src-libass")
        copyTreeKeepingExecutableBits(vendor.resolve("libass"), source)
        val patches = BuildFFmpegTask.orderedPatches(sourcePatches.files)
        patches.forEach { patch -> runIn("ass-chain", source, BuildFFmpegTask.patchCommand(patch), env) }
        // CFLAGS set on purpose: unset, autoconf's AC_PROG_CC picks "-g -O2", so every libass
        // object carried DWARF that each library linked from the chain inherited, a third of the
        // published Android adapter (#191). The meson members build with --buildtype release.
        val fullEnv = env + toolchainEnv(target, scratch) + ("CFLAGS" to libassCflags(target))
        runIn("ass-chain", source, listOf("autoreconf", "-ivf"), fullEnv)
        val build = scratch.resolve("build-libass").also(File::mkdirs)
        val configure = listOf(
            // Relative, because nasm writes the path of each source into its object (#315).
            source.resolve("configure").relativeTo(build).path,
            "--prefix=${install.absolutePath}",
        ) + libassOptions(target) + listOfNotNull(hostTripleFor(target)?.let { "--host=$it" })
        runIn("ass-chain", build, configure, fullEnv)
        runIn("ass-chain", build, listOf("make", "-j${Runtime.getRuntime().availableProcessors()}"), fullEnv)
        runIn("ass-chain", build, listOf("make", "install"), fullEnv)
        BuildFFmpegTask.writePatchEvidence(patches, install.toPath(), LIBASS_PATCH_EVIDENCE, "libass")
    }

    /**
     * The one define that lets harfbuzz compile against konan's msys2 package.
     *
     * `hb.hh` reaches for `<intrin.h>` on MinGW unless `__MINGW32_VERSION` is defined, in which
     * case it sets WIN32_LEAN_AND_MEAN and skips the header entirely. That header is the problem:
     * konan ships a 2019-era msys2, clang 21 declares the SSE3 intrinsics constexpr, and msys2's
     * `intrin.h` redeclares them non-constexpr, which ends every harfbuzz translation unit with
     * "non-constexpr declaration of '_mm_movedup_pd' follows constexpr declaration". Only C++ is
     * affected, which is why FFmpeg and dav1d cross-build to Windows without noticing.
     *
     * Defining it is safe to the letter: `__MINGW32_VERSION` appears in exactly ONE place in all
     * of harfbuzz, the branch above, so this buys the WIN32_LEAN_AND_MEAN path and nothing else.
     * The alternative was a newer mingw sysroot, and the libraries must link against the one Kotlin/Native ships.
     */
    private fun mingwCppDefines(target: TargetTriple): List<String> =
        if (target == TargetTriple.MingwX64) listOf("-D__MINGW32_VERSION=1") else emptyList()

    /**
     * llvm-ar, pinned to the GNU archive format, for mingw only.
     *
     * Left to itself on an arm64 macOS host, llvm-ar wrote freetype's archive with an ARM64EC
     * symbol index ("Archive EC map" rather than "Archive map"), which lld does not consult when
     * linking x86-64 mingw. That produces the worst shape of link error: libfreetype.a sits on the
     * command line, no library is reported missing, and every FT_* symbol is undefined anyway.
     * Only freetype tripped it; the flag covers the whole chain because the other members already
     * produce exactly what it asks for.
     */
    private fun gnuArWrapper(scratch: File, realAr: String): String {
        val script = scratch.resolve("ar-gnu-format.sh")
        script.writeText("#!/bin/sh\nexec \"" + realAr + "\" --format=gnu \"$@\"\n")
        script.setExecutable(true)
        return script.absolutePath
    }

    /**
     * The resource compiler behind a two-line script that hands it the mingw headers.
     *
     * `windows.compile_resources()` passes meson's own arguments and nothing of `c_args`, so the
     * resource compiler runs its preprocessor with no include path and dies on `windows.h`. Meson
     * offers no cross-file knob for this, so the include path is baked into the binary it is told
     * to use, which is a wrapper rather than a lie about what the compiler is.
     */
    private fun windresWrapper(scratch: File, sysroot: String): String {
        val real = windresOrThrow()
        // clang's mingw driver finds the Windows headers on its own; windres does not. The
        // directory is SEARCHED rather than composed from the triple, because the two spellings
        // disagree: clang calls this target `x86_64-pc-windows-gnu` while the msys2 package lays
        // its headers out under the GNU spelling `x86_64-w64-mingw32`.
        val root = File(sysroot)
        val includeDir = sequenceOf(root.resolve("include"))
            .plus(root.listFiles().orEmpty().asSequence().filter { it.isDirectory }.map { it.resolve("include") })
            .firstOrNull { it.resolve("windows.h").isFile }
            ?: throw BuildFailure("No windows.h under $sysroot; cannot preprocess resources.")
        val script = scratch.resolve("windres-with-includes.sh")
        script.writeText(
            "#!/bin/sh\nexec \"$real\" --include-dir \"${includeDir.absolutePath}\" \"$@\"\n",
        )
        script.setExecutable(true)
        return script.absolutePath
    }

    /**
     * A GNU-windres-compatible resource compiler, for the one target that needs one.
     *
     * konan's LLVM is the "essentials" set and ships none, and the msys2 package's own binaries are
     * Windows PE and cannot run on this host. `llvm-windres` from an Android NDK is the copy most
     * likely to already exist on a machine that builds this project; it is a thin GNU-compatible
     * wrapper over llvm-rc, which is exactly the interface meson drives.
     */
    private fun windresOrThrow(): String {
        which("llvm-windres")?.let { return it }
        which("windres")?.let { return it }
        val candidates = listOfNotNull(
            runCatching { ndkToolchainBin() }.getOrNull(),
            File("/opt/homebrew/opt/llvm/bin"),
            File("/usr/local/opt/llvm/bin"),
        )
        candidates.forEach { dir ->
            listOf("llvm-windres", "windres").forEach { name ->
                dir.resolve(name).takeIf { it.canExecute() }?.let { return it.absolutePath }
            }
        }
        throw BuildFailure(
            "No Windows resource compiler found, and mingw-x64 needs one: freetype compiles " +
                "ftver.rc for every windows host. Put `llvm-windres` on PATH (an Android NDK's " +
                "llvm toolchain ships one, so does Homebrew's llvm formula).",
        )
    }

    /** CC/CXX/AR/RANLIB for autotools cross builds; empty for the host. */
    private fun toolchainEnv(target: TargetTriple, scratch: File): Map<String, String> = when (target) {
        TargetTriple.MacosArm64 -> emptyMap()
        TargetTriple.AndroidArm64, TargetTriple.AndroidArm32, TargetTriple.AndroidX64 -> {
            val bin = ndkToolchainBin()
            val prefix = when (target) {
                TargetTriple.AndroidArm64 -> "aarch64-linux-android"
                TargetTriple.AndroidArm32 -> "armv7a-linux-androideabi"
                else -> "x86_64-linux-android"
            }
            val cc = bin.resolve("$prefix${BuildFFmpegTask.ANDROID_API}-clang")
            require(cc.exists()) { "NDK compiler not found: $cc" }
            // -fPIC is not optional on Android and the meson members already get it by default
            // (meson's b_staticpic). libass builds through autotools, which does not, and the
            // omission only surfaces at the far end: its archive links fine into a Kotlin/Native
            // executable and then refuses to go into a SHARED library, which is exactly what the
            // JNI adapter needs, with "relocation R_AARCH64_ADR_PREL_PG_HI21 cannot be used
            // against symbol 'font_cache_desc'".
            mapOf(
                "CC" to "${cc.absolutePath} -fPIC",
                "CXX" to "${cc.absolutePath}++ -fPIC",
                "AR" to bin.resolve("llvm-ar").absolutePath,
                "RANLIB" to bin.resolve("llvm-ranlib").absolutePath,
                "STRIP" to bin.resolve("llvm-strip").absolutePath,
            )
        }
        in APPLE_CROSS_TARGETS -> {
            val flags = appleFlags(target).joinToString(" ")
            mapOf(
                "CC" to "clang $flags",
                "CXX" to "clang++ $flags",
            )
        }
        // Linux and Windows use the SAME konan toolchain FFmpeg and dav1d use for them, so
        // libass links against the libc its neighbours in the final binary were built against.
        // -fuse-ld=lld is as mandatory here as everywhere else: autoconf link-probes a program
        // before it believes the compiler exists, and Apple's ld cannot link ELF or PE.
        TargetTriple.LinuxX64, TargetTriple.LinuxArm64, TargetTriple.MingwX64 -> {
            val konan = KonanCross.resolve(target) { logger.lifecycle("[KiteFFmpeg ass-chain] $it") }
            val common = "-target ${konan.triple} --sysroot=${konan.sysroot}" +
                // __USE_MINGW_ANSI_STDIO fixes a cause rather than silencing a symptom. libass
                // prints with the standard PRId64, which mingw expands to "I64d" for the old
                // msvcrt; clang then reports it is not ISO C, and libass compiles that warning
                // with -Werror=format-non-iso of its own choosing, so a correct line fails the
                // build. The define selects mingw-w64's own standards-conforming stdio, where
                // PRId64 is "lld" and there is nothing to warn about. Suppressing the warning
                // instead would not work anyway: libass appends its flags to CFLAGS, so nothing
                // passed through CC can come after them.
                (if (target == TargetTriple.MingwX64) " -std=gnu11 -D__USE_MINGW_ANSI_STDIO=1" else "")
            val link = "-fuse-ld=lld -B${konan.toolchainBin}" +
                (konan.runtimeDir?.let { " -B$it -L$it" } ?: "")
            // -fPIC for the same reason Android has it: libass builds through autotools, which adds
            // none, and the archive then refuses to enter a shared object with "relocation
            // R_X86_64_PC32 cannot be used against symbol 'font_constructors'". kiteplayer-libass
            // links the desktop JVM adapter, a shared library, from exactly these archives; the
            // Kotlin/Native executables that also link them do not mind PIC code.
            mapOf(
                "CC" to "${konan.clang} $common $link -fPIC",
                // The C++ half is harfbuzz's, and it reaches this env only through libass'
                // configure; the chain's own C++ came out of the meson builds above.
                "CXX" to "${konan.clang}++ $common $link -fPIC",
                "AR" to if (target == TargetTriple.MingwX64) gnuArWrapper(scratch, konan.ar) else konan.ar,
                "RANLIB" to "${konan.ar} s",
            )
        }
        else -> throw BuildFailure("BuildAssChainTask has no toolchain for $target yet.")
    }

    private fun hostTripleFor(target: TargetTriple): String? = when (target) {
        TargetTriple.MacosArm64 -> null
        TargetTriple.AndroidArm64 -> "aarch64-linux-android"
        TargetTriple.AndroidArm32 -> "arm-linux-androideabi"
        TargetTriple.AndroidX64 -> "x86_64-linux-android"
        TargetTriple.IosArm64, TargetTriple.IosSimulatorArm64, TargetTriple.TvosArm64, TargetTriple.TvosSimulatorArm64 ->
            "arm64-apple-darwin"
        TargetTriple.IosX64, TargetTriple.MacosX64 -> "x86_64-apple-darwin"
        TargetTriple.LinuxX64 -> "x86_64-unknown-linux-gnu"
        TargetTriple.LinuxArm64 -> "aarch64-unknown-linux-gnu"
        TargetTriple.MingwX64 -> "x86_64-w64-mingw32"
        else -> null
    }

    /** Null means a native host build. The same shape the dav1d task generates. */
    private fun crossFileFor(target: TargetTriple, scratch: File): File? {
        val text = when (target) {
            TargetTriple.MacosArm64 -> return null
            TargetTriple.AndroidArm64, TargetTriple.AndroidArm32, TargetTriple.AndroidX64 -> {
                val (cpuFamily, cpu, ccPrefix) = when (target) {
                    TargetTriple.AndroidArm64 -> Triple("aarch64", "aarch64", "aarch64-linux-android")
                    // The streaming sticks and budget boxes: 32-bit ARM stays a supported ABI.
                    TargetTriple.AndroidArm32 -> Triple("arm", "armv7a", "armv7a-linux-androideabi")
                    else -> Triple("x86_64", "x86_64", "x86_64-linux-android")
                }
                val bin = ndkToolchainBin()
                val cc = bin.resolve("$ccPrefix${BuildFFmpegTask.ANDROID_API}-clang")
                require(cc.exists()) { "NDK compiler not found: $cc" }
                val hardening = target.hardeningFlags.joinToString { "'$it'" }
                """
                [binaries]
                c = '${cc.absolutePath}'
                cpp = '${cc.absolutePath}++'
                ar = '${bin.resolve("llvm-ar").absolutePath}'
                strip = '${bin.resolve("llvm-strip").absolutePath}'
                pkg-config = 'pkg-config'

                [built-in options]
                c_args = [$hardening]
                cpp_args = [$hardening]

                [host_machine]
                system = 'android'
                cpu_family = '$cpuFamily'
                cpu = '$cpu'
                endian = 'little'
                """.trimIndent()
            }
            in APPLE_CROSS_TARGETS -> {
                val args = appleFlags(target).joinToString { "'$it'" }
                val cpuFamily = if (target == TargetTriple.IosX64 || target == TargetTriple.MacosX64) "x86_64" else "aarch64"
                """
                [binaries]
                c = 'clang'
                cpp = 'clang++'
                ar = 'ar'
                strip = 'strip'
                pkg-config = 'pkg-config'

                [built-in options]
                c_args = [$args]
                c_link_args = [$args]
                cpp_args = [$args]
                cpp_link_args = [$args]

                [host_machine]
                system = 'darwin'
                cpu_family = '$cpuFamily'
                cpu = '$cpuFamily'
                endian = 'little'
                """.trimIndent()
            }
            TargetTriple.LinuxX64, TargetTriple.LinuxArm64, TargetTriple.MingwX64 -> {
                val konan = KonanCross.resolve(target) { logger.lifecycle("[KiteFFmpeg ass-chain] $it") }
                val cpuFamily = if (target == TargetTriple.LinuxArm64) "aarch64" else "x86_64"
                val system = if (target == TargetTriple.MingwX64) "windows" else "linux"
                val compileArgs = konan.compileArgs(target)
                val linkArgs = konan.linkArgs(target)
                // pkg-config MUST be named here. In a cross build meson resolves host-machine
                // dependencies through a HOST-machine pkg-config, and with none declared it reports
                // "Found pkg-config: NO" and then fails harfbuzz on a freetype2 that was installed
                // into the chain prefix seconds earlier. The Apple and Android cross files get away
                // without it; these do not.
                val pkgConfig = which("pkg-config")
                    ?: throw BuildFailure("pkg-config not found. brew install pkg-config")
                // A Windows resource compiler is required for mingw and for nothing else: freetype
                // compiles `ftver.rc` whenever the host system is windows, with no option to skip
                // it, even for the static library this chain actually wants.
                val windres = if (target == TargetTriple.MingwX64) {
                    windresWrapper(scratch, konan.sysroot)
                } else {
                    null
                }
                val archiver = if (target == TargetTriple.MingwX64) {
                    gnuArWrapper(scratch, konan.ar)
                } else {
                    konan.ar
                }
                """
                [binaries]
                c = '${konan.clang}'
                cpp = '${konan.clang}++'
                ar = '$archiver'
                strip = 'true'
                pkg-config = '$pkgConfig'
${windres?.let { "                windres = '$it'\n" } ?: ""}
                [built-in options]
                c_args = [${compileArgs.joinToString { "'$it'" }}]
                c_link_args = [${linkArgs.joinToString { "'$it'" }}]
                cpp_args = [${(konan.cppCompileArgs(target) + mingwCppDefines(target)).joinToString { "'$it'" }}]
                cpp_link_args = [${konan.cppLinkArgs(target).joinToString { "'$it'" }}]

                [host_machine]
                system = '$system'
                cpu_family = '$cpuFamily'
                cpu = '$cpuFamily'
                endian = 'little'
                """.trimIndent()
            }
            else -> throw BuildFailure("BuildAssChainTask has no cross file for $target yet.")
        }
        val file = scratch.resolve("cross-${target.dirName}.txt")
        file.writeText(text)
        return file
    }

    /**
     * The compile and link flags of an Apple cross target: the architecture, and on iOS and tvOS the
     * SDK and the deployment floor. The Intel Mac takes its floor from the environment, as the
     * Apple silicon host build does.
     */
    private fun appleFlags(target: TargetTriple): List<String> {
        val ios = BuildFFmpegTask.IOS_DEPLOYMENT_TARGET
        val tvos = BuildFFmpegTask.TVOS_DEPLOYMENT_TARGET
        val (sdkName, minFlag) = when (target) {
            TargetTriple.MacosX64 -> return listOf("-arch", "x86_64")
            TargetTriple.IosArm64 -> "iphoneos" to "-mios-version-min=$ios"
            TargetTriple.IosSimulatorArm64, TargetTriple.IosX64 -> "iphonesimulator" to "-mios-simulator-version-min=$ios"
            TargetTriple.TvosArm64 -> "appletvos" to "-mtvos-version-min=$tvos"
            TargetTriple.TvosSimulatorArm64 -> "appletvsimulator" to "-mtvos-simulator-version-min=$tvos"
            else -> throw BuildFailure("$target is not an Apple cross target.")
        }
        val arch = if (target == TargetTriple.IosX64) "x86_64" else "arm64"
        return listOf("-arch", arch, "-isysroot", xcrunSdkPath(sdkName), minFlag)
    }

    companion object {
        /** libass's C flags: optimised, without debug info, as the meson members of the chain (#191). */
        const val LIBASS_CFLAGS: String = "-O2"

        /** [LIBASS_CFLAGS] and the hardening of [target]. The meson members of the chain get it from their cross file. */
        fun libassCflags(target: TargetTriple): String = (listOf(LIBASS_CFLAGS) + target.hardeningFlags).joinToString(" ")

        /**
         * Every target this task can cross-build the chain for, and therefore every target
         * `:kiteffmpeg` may register a `buildAssChainFor<Target>` task for. One list, read by
         * both the registration and the refusals, so the two can never disagree.
         *
         * wasm32 is absent because it is not a [TargetTriple]; [BuildAssChainWasmTask] builds it
         * with emscripten into the same deps layout.
         */
        val SUPPORTED_TARGETS: Set<TargetTriple> = setOf(
            TargetTriple.MacosArm64, TargetTriple.MacosX64,
            TargetTriple.AndroidArm64, TargetTriple.AndroidArm32, TargetTriple.AndroidX64,
            TargetTriple.IosArm64, TargetTriple.IosSimulatorArm64, TargetTriple.IosX64,
            TargetTriple.TvosArm64, TargetTriple.TvosSimulatorArm64,
            TargetTriple.LinuxX64, TargetTriple.LinuxArm64, TargetTriple.MingwX64,
        )

        /** The Apple targets that this arm64 Mac cross-builds the chain for, with Apple's clang (#285). */
        private val APPLE_CROSS_TARGETS: Set<TargetTriple> = setOf(
            TargetTriple.MacosX64,
            TargetTriple.IosArm64, TargetTriple.IosSimulatorArm64, TargetTriple.IosX64,
            TargetTriple.TvosArm64, TargetTriple.TvosSimulatorArm64,
        )

        /** Where under the install's `lib/kiteffmpeg` the applied libass patches are listed. */
        const val LIBASS_PATCH_EVIDENCE = "libass-patches.txt"

        /**
         * fribidi's meson options. `-Dbin=false`: its command-line tools are no use to a static
         * chain anywhere, and on mingw they fail to link `fribidi.exe` and take the whole build with
         * them, long after libfribidi.a itself was fine.
         */
        val FRIBIDI_OPTIONS: List<String> = listOf("-Ddocs=false", "-Dtests=false", "-Dbin=false")

        /** harfbuzz's meson options. */
        val HARFBUZZ_OPTIONS: List<String> = listOf(
            "--auto-features=disabled", "-Dfreetype=enabled",
            "-Dtests=disabled", "-Ddocs=disabled", "-Dutilities=disabled",
        )

        /** freetype's meson options that every target takes, the web included. */
        val FREETYPE_OPTIONS: List<String> = listOf(
            "-Dharfbuzz=disabled", "-Dbrotli=disabled", "-Dbzip2=disabled", "-Dpng=disabled", "-Dtests=disabled",
        )

        /** freetype's meson options for [target]. */
        fun freetypeOptions(target: TargetTriple): List<String> = FREETYPE_OPTIONS + listOf(
            // FreeType 2.15 links Apple's libhvf when the SDK has it, and the Xcode 27 SDKs do. A
            // consumer's link would have to name it, and macOS 12 and iOS 15 do not carry it.
            "-Dhvf=disabled",
            // mingw takes freetype's own bundled zlib. The system one is present in the msys2
            // package, but meson resolves it to a WRAPDB SUBPROJECT that ships its own `zlib1.rc`,
            // which drags a second file through the resource compiler for no gain. 'internal' is
            // freetype's vendored copy and needs neither.
            if (target == TargetTriple.MingwX64) "-Dzlib=internal" else "-Dzlib=system",
        )

        /** libass's configure options for [target], without the paths and the host triple. */
        fun libassOptions(target: TargetTriple): List<String> = listOfNotNull(
            "--enable-static", "--disable-shared",
            "--disable-fontconfig",
            // No system font provider is reachable on these. On Android fonts arrive through
            // ass_add_font, and the Linux/Windows chain deliberately carries no fontconfig (see the
            // class KDoc), so the same escape hatch applies for the same reason.
            "--disable-require-system-font-provider".takeIf { target.isAndroid || target.isPortableDesktop },
        )

        /** What the bake record names of the build for [target], so a changed option bakes again (#455). */
        fun recipe(target: TargetTriple): List<String> = named("fribidi", FRIBIDI_OPTIONS) +
            named("freetype", freetypeOptions(target)) +
            named("harfbuzz", HARFBUZZ_OPTIONS) +
            named("libass", libassOptions(target) + "CFLAGS=${libassCflags(target)}")

        /** The [options] of one library of the chain, as the bake record names them. */
        internal fun named(library: String, options: List<String>): List<String> = options.map { "$library $it" }

        /**
         * The releases of the chain as the bake record names them, `<name>=<tag>@<commit>`.
         * `scripts/package-ass-chain.sh` reads them into the CHAIN.txt of a zip.
         */
        fun recordedSources(): List<String> = SOURCES.map { "${it.name}=${it.tag}@${it.commit}" }

        /** The releases of the chain for a log line. */
        internal fun releases(): String = SOURCES.joinToString(" ") { "${it.name} ${it.tag}" }

        /**
         * The four checkouts under `vendor/`, each named by its directory, with the tag
         * `release-ass-chain.yml` clones and the commit that tag names upstream, read with
         * `git ls-remote` on 2026-11-26, and for libass on 2026-10-04. Moving a tag means moving
         * its commit with it.
         */
        val SOURCES: List<PinnedSource> = listOf(
            PinnedSource(
                "fribidi", "https://github.com/fribidi/fribidi.git", "v1.0.18",
                "15393e4937aa95bcf865d92143735746aeb654fa",
            ),
            PinnedSource(
                "freetype", "https://gitlab.freedesktop.org/freetype/freetype.git", "VER-2-15-0",
                "37515cf56ba3349656049edbed89ffc6f6466f2d",
            ),
            PinnedSource(
                "harfbuzz", "https://github.com/harfbuzz/harfbuzz.git", "15.2.0",
                "ed51d202cfd0c29372d3ee056eb0dc715688a410",
            ),
            PinnedSource(
                "libass", "https://github.com/libass/libass.git", "0.17.5",
                "4a05d8127f525943ebf45fdc6497c9e665947f0d",
            ),
        )

        /** Refuses unless every checkout of [SOURCES] under [vendor] holds its commit and nothing else. */
        fun requirePristineSources(vendor: File) {
            SOURCES.forEach { source ->
                VendoredCheckout.requirePristine(
                    vendor.resolve(source.name),
                    source,
                    "This repository builds the libass chain from its pinned releases and applies " +
                        "its patches under native/patches/libass to a scratch copy, so each checkout " +
                        "has to be its pinned commit and nothing else.",
                )
            }
        }
    }
}
