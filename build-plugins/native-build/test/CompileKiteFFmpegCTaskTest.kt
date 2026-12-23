package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The two core cases for [CompileKiteFFmpegCTask]: a correct object archives,
 * and an object of the wrong architecture fails with a message naming both architectures and the
 * target. A third case covers the output-directory guard, because that guard is the other half of
 * the architecture guard and is as easy to break as it is to state.
 *
 * The compiler is the real konan clang and the objects are real objects. A fixture would prove that
 * a fake `file` output matches a hand written expectation and nothing about the toolchain. The
 * translation unit is deliberately trivial and includes nothing, so these cases need no FFmpeg tree
 * and run on any host whose Kotlin/Native distribution is installed.
 */
class CompileKiteFFmpegCTaskTest {

    @Test
    fun aCorrectObjectArchives() {
        val fixture = fixture()
        val task = newTask("macos_arm64", fixture)
        task.compile()

        val archive = fixture.outputRoot.resolve("macos_arm64/${CompileKiteFFmpegCTask.ARCHIVE_NAME}")
        assertTrue(archive.isFile, "no archive at ${archive.absolutePath}")
        assertTrue(archive.length() > 0, "the archive at ${archive.absolutePath} is empty")
        assertContains(describe(archive), "ar archive")

        val objectFile = fixture.outputRoot.resolve("macos_arm64/obj/probe.o")
        assertTrue(objectFile.isFile, "no object at ${objectFile.absolutePath}")
        assertContains(describe(objectFile), CompileKiteFFmpegCTask.expectedObjectDescription("macos_arm64"))
    }

    @Test
    fun anObjectOfTheWrongArchitectureIsRefusedNamingBothArchitecturesAndTheTarget() {
        // A real object of the wrong architecture: the same source, compiled for macos_x64, which is
        // what an output directory shared between two targets would leave behind.
        val fixture = fixture()
        newTask("macos_x64", fixture).compile()
        val x64Object = fixture.outputRoot.resolve("macos_x64/obj/probe.o")
        assertTrue(x64Object.isFile, "the x64 object was not produced at ${x64Object.absolutePath}")

        val actual = describe(x64Object)
        val failure = assertFails {
            CompileKiteFFmpegCTask.verifyObjectArchitecture("macos_arm64", x64Object, actual)
        }
        val message = failure.message ?: ""
        // Both architectures, so the reader does not have to guess which end is wrong.
        assertContains(message, actual)
        assertContains(message, CompileKiteFFmpegCTask.expectedObjectDescription("macos_arm64"))
        // And the target, so the reader knows which archive would have been poisoned.
        assertContains(message, "macos_arm64")
        assertContains(message, x64Object.absolutePath)
    }

    @Test
    fun anOutputDirectoryNotNamedAfterItsTargetIsRefused() {
        val fixture = fixture()
        val task = newTask("macos_arm64", fixture)
        // The one mistake that produces a wrong-architecture archive without any compiler being
        // wrong: two targets writing into one directory.
        task.outputDir.set(fixture.outputRoot.resolve("shared"))

        val message = assertFails { task.compile() }.message ?: ""
        assertContains(message, "named after its konan target")
        assertContains(message, "macos_arm64")
        assertContains(message, "shared")
    }

    /**
     * The producer-side guard is a guard only if the task action CALLS it. A review
     * measured that replacing the verifyObjectArchitecture call site with a comment left this
     * whole suite green at 4 tests, because every case drove the predicate directly. This case
     * runs the real compile() with a describeFile that lies about the produced object, and the
     * only thing standing between that lie and a poisoned archive is the call site.
     */
    @Test
    fun compileItselfRefusesAnObjectWhoseDescriptionIsWrong() {
        val fixture = fixture()
        val task = LyingDescribeTask(ExecOperations())
        task.konanTargetName.set("macos_arm64")
        task.sourceDir.set(fixture.sourceDir)
        task.includeDir.set(fixture.includeDir)
        task.ffmpegIncludeDirs.set(emptyList<String>())
        task.konanDataDir.set(konanDataDir)
        task.outputDir.set(fixture.outputRoot.resolve("macos_arm64"))

        val message = assertFails { task.compile() }.message ?: ""
        assertContains(message, "macos_arm64")
        assertContains(message, LyingDescribeTask.WRONG_DESCRIPTION)
        assertContains(message, CompileKiteFFmpegCTask.expectedObjectDescription("macos_arm64"))
    }

    /** A task whose `file -b` answer is always wrong, for the call-site case above. */
    class LyingDescribeTask(
        execOperations: ExecOperations,
    ) : CompileKiteFFmpegCTask(execOperations) {
        override fun describeFile(file: File): String = WRONG_DESCRIPTION
        companion object {
            const val WRONG_DESCRIPTION: String = "Mach-O 64-bit object x86_64 (a lie, planted by the call-site test)"
        }
    }

    @Test
    fun aStaleObjectFromAPreviousRunIsCleared() {
        // The clearing line in compile() had no test, so deleting it kept the
        // suite green. A renamed or removed source must not leave its old object behind, where
        // the CI archive listing and any obj/-globbing tool would read it as current.
        val fixture = fixture()
        val task = newTask("macos_arm64", fixture)
        val stale = fixture.outputRoot.resolve("macos_arm64/obj/stale.o")
        stale.parentFile.mkdirs()
        stale.writeText("not an object at all")

        task.compile()

        assertTrue(!stale.exists(), "the stale object survived the compile")
        val objects = fixture.outputRoot.resolve("macos_arm64/obj").listFiles().orEmpty().map { it.name }
        assertEquals(listOf("probe.o"), objects, "obj/ must hold exactly the objects of this run")
    }

    @Test
    fun theLlvmPackageResolverPrefersTheNamedPackage() {
        val root = createTempDirectory()
        val preferred = root.resolve("llvm-21-aarch64-macos-essentials-97/bin")
        writeExecutable(preferred.resolve("clang"))
        writeExecutable(root.resolve("llvm-19-aarch64-macos-essentials-79/bin/clang"))

        val resolved = CompileKiteFFmpegCTask.resolveLlvmBinDir(root, "llvm-21-aarch64-macos-essentials-97")
        assertEquals(preferred.absolutePath, resolved.absolutePath)
    }

    @Test
    fun theLlvmPackageResolverFallsBackNumericallyAndSaysSo() {
        // Copied across from CompileKiteRtTaskTest so the two near-twin
        // tasks are covered identically. Numbers, not text: llvm-9 must not sort above llvm-21,
        // and essentials-97 must beat essentials-79 within the same LLVM version.
        val root = createTempDirectory()
        writeExecutable(root.resolve("llvm-9-aarch64-macos-essentials-99/bin/clang"))
        writeExecutable(root.resolve("llvm-21-aarch64-macos-essentials-79/bin/clang"))
        val newest = root.resolve("llvm-21-aarch64-macos-essentials-97/bin")
        writeExecutable(newest.resolve("clang"))

        val messages = mutableListOf<String>()
        val resolved = CompileKiteFFmpegCTask.resolveLlvmBinDir(root, "llvm-22-does-not-exist") { messages += it }

        assertEquals(newest.absolutePath, resolved.absolutePath)
        assertEquals(1, messages.size, "the substitution must be reported exactly once")
        assertContains(messages.single(), "llvm-21-aarch64-macos-essentials-97")
    }

    @Test
    fun noLlvmPackageAtAllFailsNamingWhatIsMissing() {
        val root = createTempDirectory()
        val failure = assertFails {
            CompileKiteFFmpegCTask.resolveLlvmBinDir(root, "llvm-21-aarch64-macos-essentials-97")
        }
        assertContains(failure.message.orEmpty(), "llvm-21-aarch64-macos-essentials-97")
    }


    @Test
    fun aWindowsShapedDependenciesTreeResolvesTheExeNames() {
        // A Windows konan package ships clang.exe and llvm-ar.exe, and the
        // review measured File("bin/clang").canExecute() false against a Windows shaped tree, so
        // every candidate was rejected and the windows-x64 CI job could not pass. Resolution now
        // tries the bare name and then the .exe name.
        val root = createTempDirectory()
        val bin = root.resolve("llvm-21-x86_64-windows-essentials-97/bin")
        writeExecutable(bin.resolve("clang.exe"))
        writeExecutable(bin.resolve("llvm-ar.exe"))

        val resolved = CompileKiteFFmpegCTask.resolveLlvmBinDir(root, "llvm-21-x86_64-windows-essentials-97")
        assertEquals(bin.absolutePath, resolved.absolutePath)
        assertEquals("clang.exe", CompileKiteFFmpegCTask.resolveTool(resolved, "clang")?.name)
        assertEquals("llvm-ar.exe", CompileKiteFFmpegCTask.resolveTool(resolved, "llvm-ar")?.name)
    }

    @Test
    fun theAndroidToolchainPackageIsNamedAfterTheBuildHost() {
        // The sysroot path hardcoded the osx infix, and on an Ubuntu runner
        // the osx package never exists, so the C compile threw before cinterop and the three
        // android CI jobs could not pass. The infix now follows the host, the way konan's own
        // konan.properties names the packages.
        val root = createTempDirectory()
        val linuxSysroot = root.resolve("target-toolchain-2-linux-android_ndk/sysroot")
        assertTrue(linuxSysroot.mkdirs())

        assertEquals("osx", CompileKiteFFmpegCTask.konanHostInfix("Mac OS X"))
        assertEquals("windows", CompileKiteFFmpegCTask.konanHostInfix("Windows Server 2022"))
        assertEquals("linux", CompileKiteFFmpegCTask.konanHostInfix("Linux"))
        assertTrue(
            root.resolve(CompileKiteFFmpegCTask.androidToolchainSysroot("Linux")).isDirectory,
            "the Linux shaped tree must resolve on a Linux host name",
        )
    }

    private fun writeExecutable(file: File) {
        file.parentFile.mkdirs()
        file.writeText("#!/bin/sh\nexit 0\n")
        file.setExecutable(true)
    }

    @Test
    fun theFFmpegVersionHeadersAreTrackedByContent() {
        // The path STRINGS of the include folders survive a rebake that rewrites every file under
        // them, which once left the C compile current while cinterop regenerated, so the two
        // bakings inside one klib disagreed at byte level. The version headers live in the FFmpeg
        // tree, and each ffmpegInterop task takes that tree as an @Input, which the toolchain tracks
        // by content. This case pins that declaration so it cannot be dropped quietly.
        val repoRoot = File(checkNotNull(System.getProperty("kiteffmpeg.repo.root")))
        val actions = repoRoot.resolve("build-plugins/kiteffmpeg-native/src/nativeTasks.kt").readText()
        val prepare = actions.substringAfter("fun prepareFFmpegInterop(").substringBefore(") {")
        assertTrue(
            "@Input(inferTaskDependency = false) ffmpegTree: Path" in prepare,
            "prepareFFmpegInterop no longer takes the FFmpeg tree as a tracked input",
        )
        val pluginYaml = repoRoot.resolve("build-plugins/kiteffmpeg-native/plugin.yaml").readText()
        val interopTasks = pluginYaml.split("\n  ffmpegInterop").drop(1)
        assertEquals(12, interopTasks.size, "one ffmpegInterop task per native target")
        interopTasks.forEach { task ->
            assertTrue(
                "ffmpegTree: \${project.rootDir}/native-libs/lgpl/" in task.substringBefore("\n\n"),
                "an ffmpegInterop task does not read its tree under native-libs/lgpl: ${task.substringBefore(':')}",
            )
        }
    }

    /**
     * One trivial translation unit plus the directories the task requires. The `.c` includes nothing
     * and is warning clean under `-Wall -Wextra -Werror`, so it compiles for every target the task
     * knows without an FFmpeg tree.
     */
    private class Fixture(val sourceDir: File, val includeDir: File, val outputRoot: File)

    private fun fixture(): Fixture {
        val root = createTempDirectory()
        val sourceDir = root.resolve("src").also { it.mkdirs() }
        val includeDir = root.resolve("include").also { it.mkdirs() }
        sourceDir.resolve("probe.c").writeText("int kc_probe(void) { return 0; }\n")
        return Fixture(sourceDir, includeDir, root.resolve("out"))
    }

    private fun newTask(konanTarget: String, fixture: Fixture): CompileKiteFFmpegCTask {
        val task = CompileKiteFFmpegCTask(ExecOperations()).apply { name = "compileKiteFFmpegCFor$konanTarget" }
        task.konanTargetName.set(konanTarget)
        task.sourceDir.set(fixture.sourceDir)
        task.includeDir.set(fixture.includeDir)
        task.ffmpegIncludeDirs.set(emptyList<String>())
        task.konanDataDir.set(konanDataDir)
        task.outputDir.set(fixture.outputRoot.resolve(konanTarget))
        return task
    }

    /** `~/.konan`, or whatever `KONAN_DATA_DIR` points at, the same resolution the build uses. */
    private val konanDataDir: File
        get() {
            val fromEnv = System.getenv("KONAN_DATA_DIR")
            val dir = if (fromEnv.isNullOrBlank()) {
                File(System.getProperty("user.home"), ".konan")
            } else {
                File(fromEnv)
            }
            assertTrue(
                dir.resolve("dependencies").isDirectory,
                "No konan dependencies under ${dir.absolutePath}. They arrive with the " +
                    "Kotlin/Native distribution, so run any Kotlin/Native compilation first.",
            )
            return dir
        }

    private fun describe(file: File): String {
        val tool = if (File("/usr/bin/file").canExecute()) "/usr/bin/file" else "file"
        val process = ProcessBuilder(tool, "-b", file.absolutePath).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText().trim()
        assertTrue(process.waitFor() == 0, "$tool -b failed: $output")
        return output
    }

    private fun createTempDirectory(): File =
        File.createTempFile("compile-kitecodec-c", "").let { placeholder ->
            placeholder.delete()
            placeholder.mkdirs()
            placeholder.deleteOnExit()
            placeholder
        }

    /**
     * The three defines of the identity gate, as clang sees them.
     *
     * The value has to arrive wrapped in C string quotes: `src/kitecodec_abi.c` reads each one as a
     * `const char *`, so `-DKC_BUILD_FFMPEG_REF=n8.0` would expand to an identifier that unit has never
     * heard of and the compile would fail. No shell is involved, because ExecOperations.exec passes argv
     * straight through, so the quotes are characters clang receives rather than something a shell strips.
     *
     * Sorted by name so the command line is deterministic: an unordered map would make the compile
     * arguments differ between runs, and an up-to-date check would flap on nothing.
     */
    @Test
    fun buildDefinesBecomeQuotedMinusDArgumentsInNameOrder() {
        assertEquals(
            listOf(
                """-DKC_BUILD_FFMPEG_DIR="/opt/homebrew/lib"""",
                """-DKC_BUILD_FFMPEG_LICENSE="lgpl"""",
                """-DKC_BUILD_FFMPEG_REF="n8.0"""",
            ),
            CompileKiteFFmpegCTask.defineArguments(
                mapOf(
                    CompileKiteFFmpegCTask.DEFINE_FFMPEG_REF to "n8.0",
                    CompileKiteFFmpegCTask.DEFINE_FFMPEG_DIR to "/opt/homebrew/lib",
                    CompileKiteFFmpegCTask.DEFINE_FFMPEG_LICENSE to "lgpl",
                ),
            ),
        )
        assertEquals(emptyList(), CompileKiteFFmpegCTask.defineArguments(emptyMap()))
    }

    /**
     * A caller may wrap a build step failure, so the exception it sees is not always the
     * [BuildFailure] the step threw. This walks the cause chain for it and fails when there is
     * none, which keeps every assertion below about the message rather than about the wrapper.
     */
    private fun assertFails(block: () -> Unit): Throwable {
        val thrown = try {
            block()
            null
        } catch (e: Throwable) {
            e
        }
        assertTrue(thrown != null, "expected a failure, but the call succeeded")
        var candidate: Throwable? = thrown
        while (candidate != null) {
            if (candidate is BuildFailure) return candidate
            candidate = candidate.cause
        }
        return thrown
    }

    /**
     * FFmpeg's include directories must never be able to shadow a system header.
     *
     * On Debian and Ubuntu the libav* headers live in the MULTIARCH system include directory,
     * `/usr/include/x86_64-linux-gnu`, right next to `sys/cdefs.h`. Passing that as `-I` puts the
     * HOST's glibc ahead of the konan sysroot this cross-compile targets, and konan's clang then
     * read the host's `sys/cdefs.h` against a glibc 2.19 sysroot and produced roughly two hundred
     * errors starting with `function-like macro '__glibc_clang_prereq' is not defined`.
     *
     * `-idirafter` is exactly the right tool: it is searched AFTER the system directories, so the
     * sysroot wins every header it actually has, while `libavformat/avformat.h`, which no sysroot
     * has, still resolves. The project's OWN include directory stays `-I`, because those headers
     * are ours and must win.
     */
    @Test
    fun ffmpegIncludesAreSearchedAfterTheSysrootAndOnlyOursUsesDashI() {
        val args = CompileKiteFFmpegCTask.includeArguments(
            ownInclude = "/work/native/kitecodec-c/include",
            ffmpegIncludes = listOf("/usr/include/x86_64-linux-gnu", "/work/native-libs/lgpl/linux-x64/include"),
        )
        assertEquals(
            listOf(
                "-I/work/native/kitecodec-c/include",
                "-idirafter/usr/include/x86_64-linux-gnu",
                "-idirafter/work/native-libs/lgpl/linux-x64/include",
            ),
            args,
        )
    }

    /** With no FFmpeg directories at all, only our own include survives, still as -I. */
    @Test
    fun onlyTheProjectIncludeIsEmittedWhenThereAreNoFfmpegDirectories() {
        assertEquals(
            listOf("-I/work/include"),
            CompileKiteFFmpegCTask.includeArguments(ownInclude = "/work/include", ffmpegIncludes = emptyList()),
        )
    }

    /**
     * `file` renames things, and the guard must survive that without going blind.
     *
     * The Windows runner's `file` describes a mingw object as "x86-64 COFF object file"; the guard
     * had been written against an older wording, "Intel amd64 COFF object file". Both describe the
     * SAME architecture, so the object was correct and the build failed anyway, on a string. The
     * guard exists to catch a wrong ARCHITECTURE, so it accepts every spelling
     * of the right one and no spelling of a wrong one.
     */
    @Test
    fun bothSpellingsOfAnX8664CoffObjectAreAccepted() {
        val stand_in = File("/tmp/helpers_codec.o")
        CompileKiteFFmpegCTask.verifyObjectArchitecture(
            "mingw_x64", stand_in,
            "x86-64 COFF object file, not stripped, 8 sections, symbol offset=0xba7, 63 symbols",
        )
        CompileKiteFFmpegCTask.verifyObjectArchitecture(
            "mingw_x64", stand_in,
            "Intel amd64 COFF object file, not stripped, 8 sections",
        )
    }

    /** A genuinely wrong architecture still fails, which is the whole point of the guard. */
    @Test
    fun aMachOObjectIsStillRefusedForMingw() {
        val failure = assertFailsWith<BuildFailure> {
            CompileKiteFFmpegCTask.verifyObjectArchitecture(
                "mingw_x64", File("/tmp/helpers_codec.o"), "Mach-O 64-bit object arm64",
            )
        }
        assertContains(failure.message.orEmpty(), "Wrong object architecture")
    }

    /**
     * Build metadata reaches the compiler through a generated header, not through `-D`.
     *
     * `-DNAME="value"` is broken on Windows in two independent ways. Java's process launcher does
     * not preserve the inner quotes, so clang saw `-DKC_BUILD_FFMPEG_REF=n8.0` and reported
     * `use of undeclared identifier 'n8'`. And even with quotes intact, the provisioning directory
     * on Windows is a path like `D:\a\KiteFFmpeg`, whose backslashes are escape sequences inside a
     * C string literal: `\a` is a bell character.
     *
     * A generated header sidesteps both. The values are written as properly escaped C string
     * literals, and the file reaches every translation unit through `-include`, which carries no
     * quoting at all.
     */
    @Test
    fun theGeneratedHeaderEscapesWindowsPathsIntoValidCStringLiterals() {
        val header = CompileKiteFFmpegCTask.buildDefinesHeader(
            mapOf(
                "KC_BUILD_FFMPEG_REF" to "n8.0",
                "KC_BUILD_FFMPEG_DIR" to """D:\a\KiteFFmpeg\native-libs""",
            ),
        )
        assertContains(header, """#define KC_BUILD_FFMPEG_REF "n8.0"""")
        assertContains(header, """#define KC_BUILD_FFMPEG_DIR "D:\\a\\KiteFFmpeg\\native-libs"""")
    }

    /** A value carrying a quote must not be able to end the literal early. */
    @Test
    fun theGeneratedHeaderEscapesEmbeddedQuotes() {
        val header = CompileKiteFFmpegCTask.buildDefinesHeader(mapOf("KC_X" to """a"b"""))
        assertContains(header, """#define KC_X "a\"b"""")
    }

    /** Emitted in sorted order, so the header is byte-stable and does not flap the up-to-date check. */
    @Test
    fun theGeneratedHeaderIsSortedAndStable() {
        val header = CompileKiteFFmpegCTask.buildDefinesHeader(mapOf("KC_Z" to "z", "KC_A" to "a"))
        assertTrue(header.indexOf("KC_A") < header.indexOf("KC_Z"), "defines must be emitted in key order")
    }
    /**
     * The C helper layer targets the SAME macOS floor as everything else in the product.
     *
     * It compiled at `macos11.0` while Kotlin/Native links at 12.0 and the FFmpeg archives had
     * inherited the SDK's 26.0. Three floors in one binary, none of them agreeing. 11.0 was the
     * harmless one of the three, but it was still a fourth number to keep in sync by hand, and
     * this row exists because hand-synced numbers drifted.
     */
    @Test
    fun `both macOS C targets compile at the one deployment floor`() {
        val floor = BuildFFmpegTask.MACOS_DEPLOYMENT_TARGET
        assertEquals(
            "arm64-apple-macos$floor",
            CompileKiteFFmpegCTask.specFor("macos_arm64").triple,
        )
        assertEquals(
            "x86_64-apple-macos$floor",
            CompileKiteFFmpegCTask.specFor("macos_x64").triple,
        )
    }


    /** Linux and Android ask for the stack protector and checked calls their toolchains do not add (#224, #314). */
    @Test
    fun everyTargetButAppleAsksForTheStackProtector() {
        for (target in listOf("linux_x64", "linux_arm64", "android_arm64", "android_arm32", "android_x64")) {
            assertEquals(listOf("-fstack-protector-strong", "-D_FORTIFY_SOURCE=2"), CompileKiteFFmpegCTask.hardeningFlagsFor(target), target)
        }
        assertEquals(listOf("-fstack-protector-strong"), CompileKiteFFmpegCTask.hardeningFlagsFor("mingw_x64"))
        for (target in listOf("macos_arm64", "ios_arm64", "tvos_arm64")) {
            assertEquals(emptyList(), CompileKiteFFmpegCTask.hardeningFlagsFor(target), target)
        }
    }

    /** The path of the checkout was compiled into each library, so two checkouts gave different bytes (#315). */
    @Test
    fun theHelpersNameAVendoredTreeWithoutThePathOfTheCheckout() {
        fun dir(libDir: String) = helperBuildDefines(libDir).getValue(CompileKiteFFmpegCTask.DEFINE_FFMPEG_DIR)
        assertEquals("native-libs/lgpl/linux-x64/lib", dir("/home/a/one/native-libs/lgpl/linux-x64/lib"))
        assertEquals("native-libs/lgpl/linux-x64/lib", dir("/srv/native-libs/two/native-libs/lgpl/linux-x64/lib"))
        assertEquals("native-libs/lgpl/mingw-x64/lib", dir("""D:\a\KiteFFmpeg\native-libs\lgpl\mingw-x64\lib"""))
        assertEquals("/opt/homebrew/lib", dir("/opt/homebrew/lib"))
    }
}
