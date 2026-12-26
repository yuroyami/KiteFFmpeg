package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The libvpx build task of #219, and the archive checks that its bake runs. */
class VideoEncoderBuildTasksTest {

    private val scratch: File = Files.createTempDirectory("video-encoder-tasks-test").toFile()

    @AfterTest
    fun cleanUp() {
        scratch.deleteRecursively()
    }

    private val desktop = setOf(
        TargetTriple.LinuxX64, TargetTriple.LinuxArm64, TargetTriple.MingwX64, TargetTriple.MacosArm64, TargetTriple.MacosX64,
    )

    @Test
    fun libvpxIsBuiltForTheFiveDesktopTargetsOnly() {
        assertEquals(desktop, BuildVpxTask.SUPPORTED_TARGETS)
        assertEquals(desktop, TargetTriple.entries.filter { it.isDesktop }.toSet())
    }

    @Test
    fun libvpxBuildsTheVp9EncoderAndNothingElse() {
        val options = BuildVpxTask.CONFIGURE_OPTIONS
        listOf("--disable-vp8", "--enable-vp9", "--disable-vp9-decoder", "--enable-pic", "--enable-static", "--disable-shared")
            .forEach { assertTrue(it in options, "libvpx's configure lacks $it") }
        listOf("--disable-examples", "--disable-tools", "--disable-unit-tests", "--disable-webm-io", "--disable-libyuv")
            .forEach { assertTrue(it in options, "libvpx's configure lacks $it, which keeps C++ out") }
    }

    @Test
    fun libvpxNamesEachDesktopTargetAndRefusesTheOthers() {
        assertEquals(
            mapOf(
                TargetTriple.MacosArm64 to "arm64-darwin21-gcc",
                TargetTriple.MacosX64 to "x86_64-darwin21-gcc",
                TargetTriple.LinuxX64 to "x86_64-linux-gcc",
                TargetTriple.LinuxArm64 to "arm64-linux-gcc",
                TargetTriple.MingwX64 to "x86_64-win64-gcc",
            ),
            desktop.associateWith(BuildVpxTask::configureTarget),
        )
        (TargetTriple.entries - desktop).forEach { target ->
            assertFailsWith<BuildFailure> { BuildVpxTask.configureTarget(target) }
        }
    }

    @Test
    fun theX86TargetsAssembleWithNasmUnderItsOtherName() {
        assertEquals(
            setOf(TargetTriple.LinuxX64, TargetTriple.MingwX64, TargetTriple.MacosX64),
            desktop.filter(BuildVpxTask::targetUsesNasm).toSet(),
        )
        // An assembler named nasm makes libvpx's configure call readelf, which macOS lacks.
        assertFalse(BuildVpxTask.NASM_ALIAS == "nasm")
        val line = BuildVpxTask.configureArguments(File("/src"), File("/install"), TargetTriple.LinuxX64)
        assertFalse(line.any { it.startsWith("--as=") }, "the assembler comes through AS, not --as: $line")
    }

    /** libvpx picks its own code for the threads of Windows by a line of its configuration. */
    @Test
    fun onWindowsLibvpxLeavesTheThreadsOfPosix() {
        val folder = Files.createTempDirectory("kiteffmpeg-vpx").toFile()
        try {
            val config = folder.resolve("vpx_config.h").apply { writeText("#define HAVE_PTHREAD_H 1\n#define HAVE_UNISTD_H 1\n") }
            val make = folder.resolve("libs.mk").apply { writeText("  RC_RTC_SRCS += \$(VP9_PREFIX)ratectrl_rtc.cc\n  RC_RTC_SRCS += \$(VP9_PREFIX)ratectrl_rtc.h\n") }
            val threads = folder.resolve("vpx_util/vpx_pthread.h").apply {
                parentFile.mkdirs()
                writeText("  if (*thread == NULL) return 1;\n  SetThreadPriority(*thread, THREAD_PRIORITY_ABOVE_NORMAL);\n  return 0;\n")
            }
            BuildVpxTask.useWindowsThreads(folder, folder)
            assertEquals("  if (*thread == NULL) return 1;\n  return 0;\n", threads.readText())
            assertEquals("#define HAVE_PTHREAD_H 0\n#define HAVE_UNISTD_H 1\n", config.readText())
            assertEquals("  RC_RTC_SRCS += \$(VP9_PREFIX)ratectrl_rtc.h\n", make.readText())
            // Another release may write it in another way, and then nothing would change.
            assertFailsWith<BuildFailure> { BuildVpxTask.useWindowsThreads(folder, folder) }
        } finally {
            folder.deleteRecursively()
        }
        desktop.forEach { target ->
            val line = BuildVpxTask.configureArguments(File("/src"), File("/install"), target)
            assertEquals(target == TargetTriple.MingwX64, "--extra-cflags=-include errno.h" in line, target.dirName)
        }
    }

    @Test
    fun onlyTheDesktopBakesRecordTheLibvpxRelease() {
        val vpx = "vpx=${BuildVpxTask.SOURCE.version}@${BuildVpxTask.SOURCE.sha256}"
        val zlib = "zlib=${BuildZlibTask.SOURCE.version}@${BuildZlibTask.SOURCE.sha256}"
        desktop.forEach { target ->
            assertEquals(if (target == TargetTriple.MingwX64) listOf(vpx, zlib) else listOf(vpx), Bakes.desktopBundled(target))
        }
        // The stamps of the other trees keep their inputs, so they are not baked again.
        (TargetTriple.entries - desktop).forEach { assertEquals(emptyList(), Bakes.desktopBundled(it)) }
    }

    @Test
    fun theLicenceAndThePatentGrantOfLibvpxReachTheTree() {
        assertEquals(listOf("COPYING.libvpx", "PATENTS.libvpx"), BuildFFmpegTask.BUNDLED_LICENSES["vpx"])
        assertEquals(listOf("vpx"), BuildFFmpegTask.DESKTOP_VIDEO_DEPS)
    }

    @Test
    fun theDefinitionOfADesktopTargetEmbedsTheLibvpxArchiveItsTreeHolds() {
        val lib = scratch.resolve("lib").apply { mkdirs() }
        assertEquals(emptyList(), StaticLinkFlags.desktopArchivesIn(TargetTriple.LinuxX64, lib))
        lib.resolve("libvpx.a").writeText("")
        assertEquals(listOf("libvpx.a"), StaticLinkFlags.desktopArchivesIn(TargetTriple.LinuxX64, lib))
        assertEquals(emptyList(), StaticLinkFlags.desktopArchivesIn(TargetTriple.IosArm64, lib))

        val template = "staticLibraries = libavcodec.a libdav1d.a libopus.a libmp3lame.a\nlinkerOpts.linux = -lm"
        val written = FFmpegInterop.replaceStaticLibraries(template, "libavcodec.a libdav1d.a libopus.a libmp3lame.a libvpx.a")
        assertEquals(
            listOf("libavcodec.a", "libdav1d.a", "libopus.a", "libmp3lame.a", "libvpx.a"),
            FFmpegInterop.staticLibraries(written),
        )
        assertTrue("linkerOpts.linux = -lm" in written, "the linker options stay as they were")
    }

    @Test
    fun thePkgConfigFileGivesFFmpegsLinkProbeThePrivateLibraries() {
        // The .pc that libvpx 1.17.0 installs. Without -lpthread the probe fails to link.
        val installed = """
            prefix=/tmp/scratch/install
            libdir=${'$'}{prefix}/lib
            Libs: -L${'$'}{libdir} -lvpx -lm
            Libs.private: -lm -lpthread
        """.trimIndent()
        val written = VendoredTarball.staticPkgConfig(installed).lines()
        assertTrue("prefix=${'$'}{pcfiledir}/../.." in written, written.toString())
        // -lm is on both lines and is not repeated.
        assertTrue("Libs: -L${'$'}{libdir} -lvpx -lm -lpthread" in written, written.toString())
        assertEquals("Libs: -lopus", VendoredTarball.staticPkgConfig("Libs: -lopus"))
    }

    @Test
    fun anArchiveIsReadInTheGnuLayout() {
        val archive = scratch.resolve("gnu.a")
        archive.writeBytes(
            arArchive(
                member("/", ByteArray(8)),
                member("//", "sad_avx2_with_a_long_name.c.o/\n".toByteArray()),
                member("/0", ByteArray(4)),
                member("vpx_mem.c.o/", ByteArray(3)),
            ),
        )
        assertEquals(listOf("sad_avx2_with_a_long_name.c.o", "vpx_mem.c.o"), ArchiveMembers.names(archive))
        ArchiveMembers.requireSimd(archive, TargetTriple.LinuxX64, "test")
        assertFailsWith<BuildFailure> { ArchiveMembers.requireSimd(archive, TargetTriple.LinuxArm64, "test") }
    }

    @Test
    fun anArchiveIsReadInTheBsdLayout() {
        val archive = scratch.resolve("bsd.a")
        val name = "sad_neon.c.o\u0000\u0000\u0000\u0000"
        archive.writeBytes(
            arArchive(
                member("#1/20", "__.SYMDEF SORTED\u0000\u0000\u0000\u0000".toByteArray() + ByteArray(4)),
                member("#1/${name.length}", name.toByteArray() + ByteArray(6)),
            ),
        )
        assertEquals(listOf("sad_neon.c.o"), ArchiveMembers.names(archive))
        ArchiveMembers.requireSimd(archive, TargetTriple.MacosArm64, "test")
    }

    @Test
    fun anArchiveWithoutSimdOrWithAnExcludedPartIsRefusedByName() {
        val archive = scratch.resolve("plain.a")
        archive.writeBytes(arArchive(member("vp9_encoder.c.o/", ByteArray(2)), member("vp9_dx_iface.o/", ByteArray(2))))
        val noSimd = assertFailsWith<BuildFailure> { ArchiveMembers.requireSimd(archive, TargetTriple.MingwX64, "libvpx") }
        assertTrue("avx2" in noSimd.message.orEmpty(), noSimd.message)
        val decoder = assertFailsWith<BuildFailure> { ArchiveMembers.refuse(archive, "_dx_iface", "libvpx carries a decoder") }
        assertTrue("vp9_dx_iface.o" in decoder.message.orEmpty(), decoder.message)
        assertFailsWith<BuildFailure> { ArchiveMembers.names(scratch.resolve("x.a").apply { writeText("not an archive") }) }
    }

    private fun member(name: String, data: ByteArray): ByteArray {
        val header = name.padEnd(16) + "0".padEnd(12) + "0".padEnd(6) + "0".padEnd(6) + "644".padEnd(8) +
            data.size.toString().padEnd(10) + "`\n"
        check(header.length == 60)
        return header.toByteArray(Charsets.ISO_8859_1) + data + if (data.size % 2 == 1) byteArrayOf('\n'.code.toByte()) else ByteArray(0)
    }

    private fun arArchive(vararg members: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write("!<arch>\n".toByteArray())
        members.forEach(::write)
    }.toByteArray()
}
