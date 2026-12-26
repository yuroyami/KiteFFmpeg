package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Makes an isolated generated copy of a JNI/opaque-header tree and performs one exact mutation.
 * The exact-once gate is load bearing: a renamed or duplicated manifest/header record must fail the
 * harness producer instead of silently turning a falsifiability arm into a normal-library test.
 */
open class PrepareKiteFFmpegJniHarnessTask(
    private val fileSystemOperations: FileSystemOperations,
) : BuildStep() {

    val sourceDirectory = DirectoryProperty()

    /** File whose bytes are transformed into [relativeFile]; it may be an overlay outside the tree. */
    val mutationSourceFile = RegularFileProperty()

    val relativeFile = Property<String>("relativeFile")

    val expectedText = Property<String>("expectedText")

    val replacementText = Property<String>("replacementText")

    val outputDirectory = DirectoryProperty()

    fun prepare() {
        val sourceRoot = sourceDirectory.get().asFile
        val outputRoot = outputDirectory.get().asFile.canonicalFile
        fileSystemOperations.sync {
            from(sourceRoot)
            into(outputRoot)
        }

        val target = outputRoot.resolve(relativeFile.get()).canonicalFile
        if (!target.toPath().startsWith(outputRoot.toPath()) || !target.isFile) {
            throw BuildFailure(
                "Harness mutation target '${relativeFile.get()}' is not a file inside " +
                    outputRoot.absolutePath,
            )
        }
        val original = mutationSourceFile.get().asFile.readText(StandardCharsets.UTF_8)
        target.writeText(
            replaceExactlyOnce(original, expectedText.get(), replacementText.get(), relativeFile.get()),
            StandardCharsets.UTF_8,
        )
    }

    companion object {



        internal fun replaceExactlyOnce(
            source: String,
            expected: String,
            replacement: String,
            label: String,
        ): String {
            if (expected.isEmpty()) {
                throw BuildFailure("Harness mutation for '$label' has an empty expected value.")
            }
            val first = source.indexOf(expected)
            val second = if (first >= 0) source.indexOf(expected, first + expected.length) else -1
            if (first < 0 || second >= 0) {
                val count = if (first < 0) 0 else 2
                throw BuildFailure(
                    "Harness mutation for '$label' expected exactly one source occurrence; found $count${if (second >= 0) "+" else ""}.",
                )
            }
            return source.replaceRange(first, first + expected.length, replacement)
        }
    }
}

/** The konan clang and the flags a desktop cross link needs, resolved from the konan tree. */
class KonanJniLinkTools(val clang: String, val flags: List<String>)

/**
 * Cross-link settings for a Linux or Windows JNI library, from the SAME konan toolchain
 * Kotlin/Native links with, so the result agrees with everything else this project ships.
 *
 * The konan sysroots carry glibc 2.19 for x64 and 2.25 for arm64, and the libraries use no symbol
 * above 2.17 ([DesktopJni.GLIBC_FLOOR], which `DesktopJni.check` holds them to). Building inside a
 * modern container instead would pin the floor at that container's glibc and quietly drop older
 * distributions. Windows links against konan's MinGW sysroot the same way.
 */
fun konanJniLinkTools(konanTarget: String): KonanJniLinkTools {
    val dependencies = konanDataDir().resolve("dependencies")
    val llvmBin = CompileKiteFFmpegCTask.resolveLlvmBinDir(
        dependencies,
        CompileKiteFFmpegCTask.DEFAULT_LLVM_PACKAGE,
    )
    val clang = CompileKiteFFmpegCTask.resolveTool(llvmBin, "clang")
        ?: throw BuildFailure("no clang under ${llvmBin.absolutePath}")
    val spec = CompileKiteFFmpegCTask.specFor(konanTarget)
    val sysrootRelative = requireNotNull(spec.konanSysroot) { "$konanTarget has no sysroot" }
    val sysroot = dependencies.resolve(sysrootRelative)
    val packageRoot = dependencies.resolve(sysrootRelative.substringBefore('/'))
    val runtime = packageRoot.resolve("lib/gcc").listFiles().orEmpty()
        .filter { it.isDirectory }
        .flatMap { it.listFiles().orEmpty().filter { version -> version.isDirectory } }
        .firstOrNull { it.resolve("libgcc.a").isFile }
    val flags = buildList {
        add("-target"); add(spec.triple)
        add("--sysroot=${sysroot.absolutePath}")
        // Apple's ld cannot link ELF, so lld is named explicitly and found through -B.
        add("-fuse-ld=lld")
        add("-B${llvmBin.absolutePath}")
        if (runtime != null) { add("-B${runtime.absolutePath}"); add("-L${runtime.absolutePath}") }
    }
    return KonanJniLinkTools(clang.absolutePath, flags)
}

/**
 * Compiles the `native/kitecodec-jni` adapter and links ONE shared JNI library against the opaque
 * helper archive and a static FFmpeg tree.
 *
 * The callers (the kiteffmpeg-native and android-jni plugins) link the desktop libraries of the JVM
 * jar, the test-only macOS dylibs of the JNI harness, and one Android library per
 * [ANDROID_ABI_RECIPES] entry, which goes into the jar of kiteffmpeg-android-natives. The Android
 * arms use the NDK's clang with the version script, and the 64-bit ones add the 16 KiB page flags;
 * the macOS arm uses the system clang with an `-exported_symbols_list`, because a Mach-O link does
 * not read an ELF version script. Both recipes were proved by hand before being encoded here.
 *
 * Every output must export exactly `JNI_OnLoad`. [ElfHardening] reads that from the Linux and Android
 * libraries, with their hardening and the 16 KiB segments of the 64-bit Android ones (#319):
 * `./kotlin do checkDesktopJni` and `./kotlin check androidJni`, which run before a release.
 * `scripts/symbol-audit.sh` reads the export table of the Windows DLL in CI (#301).
 */
open class LinkKiteFFmpegJniTask(
    private val execOperations: ExecOperations,
) : BuildStep() {

    /** `native/kitecodec-jni`: the adapter sources, headers and manifest. */
    val jniSources = ConfigurableFileCollection()

    /** `native/kitecodec-c/include`: the opaque boundary headers. */
    val opaqueIncludeDir = DirectoryProperty()

    /** The compiled opaque helper archive for this target. */
    val helperArchive = ConfigurableFileCollection()

    /** The static FFmpeg install tree's `lib` directory for this target. */
    val ffmpegLibDir = DirectoryProperty()

    /** Absolute path of the C compiler driver (NDK clang for Android, /usr/bin/clang for macOS). */
    val compiler = Property<String>("compiler")

    /** Directories added as `-I` beyond the adapter's own and the opaque include dir (JNI headers). */
    val extraIncludeDirs = ListProperty<String>()

    /** Exact link flags AFTER the objects and archives (libraries, frameworks, export control). */
    val linkFlags = ListProperty<String>()

    /** The one platform-specific file that limits the dynamic export surface to `JNI_OnLoad`. */
    val exportControlFile = RegularFileProperty()

    /** Selects the linker spelling for [exportControlFile]. */
    val exportControlKind = Property<ExportControlKind>("exportControlKind")

    /** Extra `-L` directories, absolute. */
    val libSearchDirs = ListProperty<String>()

    /**
     * The platform half of `jni.h`, for a link whose platform is not the building JDK's own. It
     * is written to this task's temporary directory as `jni_md.h` and searched before
     * [extraIncludeDirs], so the building JDK's `jni.h` picks it up. See [jniPlatformHeader].
     */
    val jniPlatformHeader = Property<String>("jniPlatformHeader")

    /**
     * The folder that the library is linked into. For Android it is `lib/` in the resources of a plain
     * jar, with one folder per ABI, which AGP packages as native libraries of the app.
     */
    val outputDirectory = DirectoryProperty()

    /** The shared library inside [outputDirectory]. */
    val outputLibrary = RegularFileProperty()

    /**
     * How [link] strips [outputLibrary], or unset to keep its symbol tables. The loader never reads
     * those tables, so a strip only removes names from a crash report. [symbolsLibrary] keeps the
     * unstripped library, so a crash address can still be read against it (#192).
     */
    val strip = Property<JniStrip>("strip")

    /** Where [link] keeps the unstripped library. Needed when [strip] is set. */
    val symbolsLibrary = RegularFileProperty()

    fun link() {
        val outputRoot = outputDirectory.get().asFile.canonicalFile
        val out = outputLibrary.get().asFile.canonicalFile
        assertOutputLibraryInsideDirectory(outputRoot, out)
        outputRoot.mkdirs()
        out.parentFile.mkdirs()
        val sources = jniSources.files.filter { it.name.endsWith(".c") }.sortedBy { it.name }
        if (sources.isEmpty()) throw BuildFailure("no adapter .c sources found for $name")
        // Every directory that holds a source, not just the first one's. The handle table moved to
        // native/kitecodec-handles so the web binding shares it, and `sorted by name`
        // puts kc_handles.c ahead of kj_*.c, so deriving one include dir from the first source
        // would have hidden kj_internal.h from the files that include it.
        val sourceDirs = sources.map { it.parentFile }.distinct()
        val platformHeaderDir = jniPlatformHeader.orNull?.let { header ->
            temporaryDir.resolve("jni-platform").apply {
                deleteRecursively()
                mkdirs()
                resolve("jni_md.h").writeText(header)
            }
        }

        val args = buildList {
            add(compiler.get())
            add("-shared")
            add("-fPIC")
            add("-fvisibility=hidden")
            add("-O2")
            add("-Wall"); add("-Wextra"); add("-Werror")
            sourceDirs.forEach { add("-I"); add(it.absolutePath) }
            add("-I"); add(opaqueIncludeDir.get().asFile.absolutePath)
            platformHeaderDir?.let { add("-I"); add(it.absolutePath) }
            extraIncludeDirs.get().forEach { add("-I"); add(it) }
            sources.forEach { add(it.absolutePath) }
            helperArchive.files.forEach { add(it.absolutePath) }
            add("-L"); add(ffmpegLibDir.get().asFile.absolutePath)
            libSearchDirs.get().forEach { add("-L"); add(it) }
            addAll(linkFlags.get())
            addAll(exportControlArguments(exportControlKind.get(), exportControlFile.get().asFile))
            if (exportControlKind.get() == ExportControlKind.MACHO_EXPORTED_SYMBOLS) addAll(machoAbsoluteSymbolArguments())
        }
        logger.lifecycle("linking ${out.name} with ${sources.size} adapter units")
        val stripping = strip.orNull
        val symbols = symbolsLibrary.orNull?.asFile?.canonicalFile
        if (stripping != null && symbols == null) throw BuildFailure("$name strips its library but sets no symbolsLibrary")
        symbols?.parentFile?.mkdirs()
        when (stripping) {
            null -> linkTo(args, out)
            // Two links of the same inputs. lld puts the symbol tables after everything it loads,
            // so the stripped library has the addresses of the unstripped one.
            JniStrip.Linker -> {
                linkTo(args, symbols!!)
                linkTo(args + "-Wl,--strip-all", out)
            }
            is JniStrip.Tool -> {
                linkTo(args, out)
                out.copyTo(symbols!!, overwrite = true)
                run(stripping.command + out.absolutePath)
                if (stripping.resign.isNotEmpty()) run(stripping.resign + out.absolutePath)
            }
        }
    }

    /**
     * Leaves the local absolute symbols of the input archives out of a Mach-O link. They are
     * constants from assembly sources, such as dav1d's struct offsets and libvpx's config flags,
     * not code, so no crash address needs them. Apple's linker writes them in a different order on
     * different machines, and the UUID it writes hashes that order. The strip keeps the UUID, so
     * without this step the Intel Mac library differed between two runners in its UUID alone.
     */
    private fun machoAbsoluteSymbolArguments(): List<String> {
        val archives = ffmpegLibDir.get().asFile.listFiles().orEmpty().filter { it.isFile && it.extension == "a" } +
            helperArchive.files
        val names = sortedSetOf<String>()
        archives.sortedBy { it.absolutePath }.forEach { archive ->
            val listing = ByteArrayOutputStream()
            execOperations.exec {
                commandLine("/usr/bin/nm", "-ap", archive.absolutePath)
                standardOutput = listing
                errorOutput = ByteArrayOutputStream()
            }
            names += localAbsoluteSymbols(listing.toString(StandardCharsets.UTF_8))
        }
        if (names.isEmpty()) return emptyList()
        val list = temporaryDir.resolve("absolute-locals.txt")
        list.parentFile.mkdirs()
        list.writeText(names.joinToString("\n", postfix = "\n"))
        return listOf("-Wl,-non_global_symbols_strip_list,${list.absolutePath}")
    }

    private fun linkTo(args: List<String>, target: File) {
        run(args + listOf("-o", target.absolutePath))
        if (!target.isFile) throw BuildFailure("link reported success but ${target.absolutePath} does not exist")
    }

    private fun run(command: List<String>) {
        execOperations.exec { commandLine(command) }.assertNormalExitValue()
    }

    /** How a JNI link strips its library. */
    sealed interface JniStrip {
        /** lld drops the symbol tables and the debug sections at link time, with `--strip-all`. */
        data object Linker : JniStrip

        /**
         * A strip tool runs on the linked library: [command] followed by the file. [resign] runs
         * after it when it is not empty, because a strip breaks the signature of a Mach-O library.
         */
        data class Tool(val command: List<String>, val resign: List<String> = emptyList()) : JniStrip
    }

    enum class ExportControlKind {
        ELF_VERSION_SCRIPT,
        MACHO_EXPORTED_SYMBOLS,
        /** A Windows module-definition file, which lld reads as an ordinary input. */
        PE_MODULE_DEFINITION,
    }

    data class AndroidAbiRecipe(
        val linkTaskName: String,
        val helperTaskName: String,
        val ffmpegDirName: String,
        val konanTargetName: String,
        val ndkTarget: String,
        val abiDirectory: String,
        val outputRelativePath: String,
        /**
         * Whether the library is aligned to 16 KiB pages. Android requires that of 64-bit
         * libraries only. A 32-bit ARM device runs 4 KiB pages, so that library keeps the
         * linker's own 4 KiB alignment rather than paying the padding for nothing.
         */
        val sixteenKibPages: Boolean,
    )

    /** One desktop JVM platform besides macOS, whose JNI library its `kiteffmpeg-natives-<platform>` jar carries. */
    data class DesktopJniRecipe(
        /** The jar resource directory `JniLibrary.jvm.kt` reads, such as `linux-x64`. */
        val platformDirectory: String,
        /** The vendored FFmpeg tree under `native-libs/lgpl/`. */
        val ffmpegDirName: String,
        val konanTargetName: String,
        /** The end of this platform's task names, such as `LinuxX64`. */
        val taskSuffix: String,
        val libraryFileName: String,
    ) {
        val isWindows: Boolean get() = konanTargetName == "mingw_x64"
    }

    companion object {
        /**
         * The Android arms, one per ABI the AAR carries. The ordinary Android KMP target does not
         * register an `androidNative*` target, so each recipe names its own dedicated
         * opaque-helper producer. `armeabi-v7a` is here for the streaming sticks and budget
         * television boxes, which are 32-bit only.
         */
        val ANDROID_ABI_RECIPES: List<AndroidAbiRecipe> = listOf(
            AndroidAbiRecipe(
                linkTaskName = "linkKiteFFmpegJniAndroidArm64",
                helperTaskName = "compileKiteFFmpegCForJniAndroidArm64",
                ffmpegDirName = "android-arm64",
                konanTargetName = "android_arm64",
                ndkTarget = "aarch64-linux-android24",
                abiDirectory = "arm64-v8a",
                outputRelativePath = "kitecodec-jni/android-arm64/arm64-v8a/libkitecodec_jni.so",
                sixteenKibPages = true,
            ),
            AndroidAbiRecipe(
                linkTaskName = "linkKiteFFmpegJniAndroidArm32",
                helperTaskName = "compileKiteFFmpegCForJniAndroidArm32",
                ffmpegDirName = "android-arm32",
                konanTargetName = "android_arm32",
                ndkTarget = "armv7a-linux-androideabi24",
                abiDirectory = "armeabi-v7a",
                outputRelativePath = "kitecodec-jni/android-arm32/armeabi-v7a/libkitecodec_jni.so",
                sixteenKibPages = false,
            ),
            AndroidAbiRecipe(
                linkTaskName = "linkKiteFFmpegJniAndroidX64",
                helperTaskName = "compileKiteFFmpegCForJniAndroidX64",
                ffmpegDirName = "android-x64",
                konanTargetName = "android_x64",
                ndkTarget = "x86_64-linux-android24",
                abiDirectory = "x86_64",
                outputRelativePath = "kitecodec-jni/android-x64/x86_64/libkitecodec_jni.so",
                sixteenKibPages = true,
            ),
        )

        /** The exact Android link recipe after the objects and opaque helper archive.
         *  [bundled] follows the tree-presence truth: the `-l` flags of the archives the vendored
         *  tree bundles, which libavcodec then draws symbols from ([StaticLinkFlags.bundledLinkFlags]). */
        fun androidLinkFlags(recipe: AndroidAbiRecipe, bundled: List<String> = emptyList()): List<String> = listOf(
            "--target=${recipe.ndkTarget}",
            "-lavformat", "-lavcodec", "-lavfilter", "-lavutil", "-lswscale", "-lswresample",
        ) + bundled + listOf(
            "-lmediandk", "-landroid", "-llog", "-lz", "-ldl", "-lm",
            "-Wl,-z,defs", "-Wl,-z,noexecstack", "-Wl,-z,relro", "-Wl,-z,now",
            "-Wl,--gc-sections", "-Wl,--exclude-libs,ALL",
        ) + CompileKiteFFmpegCTask.HARDENING_FLAGS + if (recipe.sixteenKibPages) {
            listOf("-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384")
        } else {
            emptyList()
        }

        /**
         * The NDK clang that runs on this build host. An NDK carries one prebuilt toolchain,
         * named after the host it was made for, and a Mac NDK names its `darwin-x86_64` on Apple
         * silicon too. Parameterised on the os.name so a test can drive every host from one
         * machine (#176).
         */
        fun ndkClang(ndkHome: String, osName: String = System.getProperty("os.name").orEmpty()): String {
            val (host, executable) = when {
                osName.startsWith("Mac") || osName.startsWith("Darwin") -> "darwin-x86_64" to "clang"
                osName.startsWith("Windows") -> "windows-x86_64" to "clang.exe"
                else -> "linux-x86_64" to "clang"
            }
            return "$ndkHome/toolchains/llvm/prebuilt/$host/bin/$executable"
        }

        /** The NDK's `llvm-strip`, beside [ndkClang] in the same toolchain folder. */
        fun ndkStrip(ndkHome: String, osName: String = System.getProperty("os.name").orEmpty()): String {
            val clang = File(ndkClang(ndkHome, osName))
            return clang.resolveSibling(if (osName.startsWith("Windows")) "llvm-strip.exe" else "llvm-strip").path
        }

        /**
         * The strip of the macOS libraries. `strip -x` drops the local symbols, which FFmpeg's
         * archives fill, and keeps the exported ones. The strip breaks the signature that the
         * linker wrote, so `codesign` signs the library again, ad hoc.
         */
        val MACHO_STRIP: JniStrip = JniStrip.Tool(
            command = listOf("/usr/bin/strip", "-x"),
            resign = listOf("/usr/bin/codesign", "-s", "-", "-f"),
        )

        /**
         * The JVM platforms besides macOS, each with its `kiteffmpeg-natives-<platform>` jar. Each
         * is cross-linked with konan's toolchain ([konanJniLinkTools]), which works from any host,
         * so the publish workflow links all three on its macOS runner.
         */
        val DESKTOP_JNI_RECIPES: List<DesktopJniRecipe> = listOf(
            DesktopJniRecipe(
                platformDirectory = "linux-arm64",
                ffmpegDirName = "linux-arm64",
                konanTargetName = "linux_arm64",
                taskSuffix = "LinuxArm64",
                libraryFileName = "libkitecodec_jni.so",
            ),
            DesktopJniRecipe(
                platformDirectory = "linux-x64",
                ffmpegDirName = "linux-x64",
                konanTargetName = "linux_x64",
                taskSuffix = "LinuxX64",
                libraryFileName = "libkitecodec_jni.so",
            ),
            DesktopJniRecipe(
                platformDirectory = "windows-x64",
                ffmpegDirName = "mingw-x64",
                konanTargetName = "mingw_x64",
                taskSuffix = "MingwX64",
                libraryFileName = "kitecodec_jni.dll",
            ),
        )

        /** The file of `native/compat/linux` that defines a wrapper for each of [LIBC_WRAPS]. */
        const val LIBC_SOURCE: String = "kiteffmpeg_libc.c"

        /**
         * The names whose calls go through [LIBC_SOURCE] in a Linux library, so that it loads on glibc and
         * on musl (#557). All but `pthread_create` are names that musl does not have, or has in another library.
         */
        val LIBC_WRAPS: List<String> = listOf(
            "__memcpy_chk", "__memset_chk", "__strcpy_chk", "__strncpy_chk", "__snprintf_chk", "__vsnprintf_chk",
            "__fprintf_chk", "__vfprintf_chk", "__longjmp_chk",
            "__exp_finite", "__log_finite", "__log10_finite", "__log10f_finite", "__pow_finite", "__powf_finite",
            "__isnan", "__isnanf", "__isinf",
            "__tls_get_addr", "__stack_chk_guard", "pthread_create",
        )

        /**
         * The link flags after the objects for a desktop cross link: konan's [toolchainFlags],
         * FFmpeg's archives, the [bundled] archives that the tree carries, then what those archives
         * need from the platform. The platform libraries are the ones the tree's own pkg-config files name.
         *
         * On ELF, `--no-undefined` makes a missing archive a link error, because `-shared` would
         * otherwise leave the symbol for the loader to miss on a user's machine. On Windows,
         * `-Bstatic` takes every library below from its static archive: the MinGW sysroot also
         * ships DLL import libraries for zlib, iconv and winpthreads, and a DLL that imports them
         * does not load on a machine without MSYS2. The Windows system libraries are import stubs
         * either way. `mfuuid` and `strmiids` hold only the GUIDs of the Media Foundation encoders,
         * which open `mfplat.dll` at run time (#218). The link task strips the symbol tables and the DWARF sections after the
         * link ([JniStrip.Linker]), and keeps an unstripped copy for crash addresses (#192).
         * `--build-id` keeps both copies on one layout. lld always adds a `.buildid` section to the
         * copy with debug sections, and without the flag the stripped copy has none, which moves
         * every section after `.rdata`.
         * `--no-insert-timestamp` leaves the PE header's link time at zero, so two links give the
         * same DLL and the publish run's second build matches the attested files.
         */
        fun desktopLinkFlags(recipe: DesktopJniRecipe, toolchainFlags: List<String>, bundled: List<String>): List<String> {
            val ffmpeg = listOf("-lavformat", "-lavcodec", "-lavfilter", "-lavutil", "-lswscale", "-lswresample") + bundled
            return if (recipe.isWindows) {
                toolchainFlags + "-Wl,-Bstatic" + ffmpeg + listOf(
                    "-liconv", "-lz", "-lssp", "-lm", "-lpthread",
                    "-lole32", "-luser32", "-lws2_32", "-lbcrypt", "-lmfuuid", "-lstrmiids",
                    CompileKiteFFmpegCTask.STACK_PROTECTOR, "-static-libgcc", "-Wl,--no-insert-timestamp", "-Wl,--build-id",
                )
            } else {
                // The same hardening as the Android link: a GOT that is read-only once loaded, and
                // a stack that cannot run code. The compile flags apply to the adapter's own
                // sources, which this same clang call compiles (#224).
                toolchainFlags + ffmpeg + listOf("-lz", "-lm", "-ldl", "-lpthread", "-Wl,--no-undefined") +
                    listOf("-Wl,-z,noexecstack", "-Wl,-z,relro", "-Wl,-z,now") +
                    CompileKiteFFmpegCTask.HARDENING_FLAGS + LIBC_WRAPS.map { "-Wl,--wrap=$it" }
            }
        }

        /**
         * `jni_md.h` for [recipe]'s platform: three macros and three typedefs, with the values the
         * JDK's own header for that platform uses. `jni.h` is identical on every platform and comes
         * from the building JDK, so a cross link needs no JDK, and no container, for its target.
         *
         * On Windows `JNIEXPORT` is empty rather than `__declspec(dllexport)`. The adapter marks
         * every native method with it, and `dllexport` would export all of them, so the
         * module-definition file exports `JNI_OnLoad` instead. Nothing else may carry `dllexport`:
         * the C archive's `KC_API` is empty on Windows, and libopus builds with an empty
         * `OPUS_EXPORT`, so the DLL exports `JNI_OnLoad` alone (#301).
         *
         * `JNICALL` is empty on Windows too. JDK 25 dropped 32-bit Windows and defines it as empty
         * in `jni.h` itself, so `__stdcall` here was a macro redefinition that `-Werror` refused.
         * On x86_64 the compiler ignores `__stdcall`, so the calling convention does not change.
         */
        fun jniPlatformHeader(recipe: DesktopJniRecipe): String {
            val body = if (recipe.isWindows) {
                """
                #define JNIEXPORT
                #define JNIIMPORT __declspec(dllimport)
                #define JNICALL
                typedef long jint;
                typedef long long jlong;
                typedef signed char jbyte;
                """
            } else {
                """
                #define JNIEXPORT __attribute__((visibility("default")))
                #define JNIIMPORT __attribute__((visibility("default")))
                #define JNICALL
                typedef int jint;
                #ifdef _LP64
                typedef long jlong;
                #else
                typedef long long jlong;
                #endif
                typedef signed char jbyte;
                """
            }.trimIndent()
            return "/* Written by the KiteFFmpeg build for a ${recipe.platformDirectory} JNI link. */\n" +
                "#ifndef _JAVASOFT_JNI_MD_H_\n#define _JAVASOFT_JNI_MD_H_\n" +
                body + "\n#endif\n"
        }

        /**
         * The local absolute symbols (`nm` type `a`) of an `nm -ap` listing. A name with a wildcard
         * character is left out, because the linker would read it as a pattern.
         */
        internal fun localAbsoluteSymbols(nmListing: String): Set<String> =
            nmListing.lineSequence()
                .map { it.trim().split(Regex("\\s+")) }
                .filter { it.size == 3 && it[1] == "a" }
                .map { it[2] }
                .filter { name -> name.none { it in "*?[]" } }
                .toSortedSet()

        fun exportControlArguments(kind: ExportControlKind, file: File): List<String> = when (kind) {
            ExportControlKind.ELF_VERSION_SCRIPT ->
                listOf("-Wl,--version-script=${file.absolutePath}")
            ExportControlKind.MACHO_EXPORTED_SYMBOLS ->
                listOf("-Wl,-exported_symbols_list,${file.absolutePath}")
            ExportControlKind.PE_MODULE_DEFINITION -> listOf(file.absolutePath)
        }

        internal fun assertOutputLibraryInsideDirectory(outputDirectory: File, outputLibrary: File) {
            val directoryPath = outputDirectory.canonicalFile.toPath()
            val libraryPath = outputLibrary.canonicalFile.toPath()
            if (libraryPath == directoryPath || !libraryPath.startsWith(directoryPath)) {
                throw BuildFailure(
                    "output library ${outputLibrary.absolutePath} must be inside output directory " +
                        outputDirectory.absolutePath,
                )
            }
        }
    }
}
