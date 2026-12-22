package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * NVDEC and VAAPI decode in the two Linux trees (#217). FFmpeg loads the NVIDIA libraries itself,
 * and the archive of native/vaapi-shim loads libva, so no Linux library names either as a dependency.
 */
class LinuxHardwareDecodeRecipeTest {

    private val repoRoot: File = File(System.getProperty("kiteffmpeg.repo.root") ?: "..").canonicalFile
    private val task = BuildFFmpegTask().apply { name = "ffmpeg" }
    private val scratch: Path = Files.createTempDirectory("kiteffmpeg-linux-hw-recipe")
    private val linux = setOf(TargetTriple.LinuxX64, TargetTriple.LinuxArm64)

    @AfterTest
    fun cleanUp() {
        scratch.toFile().deleteRecursively()
    }

    private fun arguments(target: TargetTriple): List<String> {
        val bin = scratch.resolve("ndk/bin").createDirectories()
        listOf("aarch64-linux-android", "armv7a-linux-androideabi", "x86_64-linux-android").forEach { prefix ->
            val compiler = bin.resolve("$prefix${BuildFFmpegTask.ANDROID_API}-clang")
            if (!Files.exists(compiler)) compiler.createFile()
        }
        return task.configureArguments(
            target = target,
            installPrefix = "/scratch/install",
            sdkPath = { "/SDK/$it" },
            ndkToolchainBin = { bin.toFile() },
            dav1dRoot = File("/stub/dav1d"),
            lameRoot = File("/stub/lame"),
            konanBin = { triple ->
                BuildFFmpegTask.KonanTools(
                    clang = "/fake/clang", toolchainBin = "/fake", runtimeDir = null, ar = "/fake/ar",
                    nm = "/usr/bin/nm", ranlib = "/fake/ar s", triple = "fake-${triple.dirName}", sysroot = "/fake/sysroot",
                )
            },
        )
    }

    private fun hwaccels(target: TargetTriple): List<String> =
        arguments(target).filter { it.startsWith("--enable-hwaccel=") }.flatMap { it.substringAfter('=').split(',') }

    private val decodeFlags = listOf("--enable-ffnvcodec", "--enable-cuda", "--enable-nvdec", "--enable-vaapi")
    private val pinned = listOf("h264", "hevc", "vp9", "av1").flatMap { listOf("${it}_nvdec", "${it}_vaapi") }

    @Test
    fun bothLinuxRecipesAskForNvdecAndVaapi() {
        linux.forEach { target ->
            val args = arguments(target)
            decodeFlags.forEach { assertTrue(it in args, "${target.dirName} lacks $it") }
            assertTrue(hwaccels(target).containsAll(pinned), "${target.dirName} pins ${hwaccels(target)}")
            // configure takes the last word, so the requests must follow --disable-autodetect.
            assertTrue(args.indexOf("--enable-vaapi") > args.indexOf("--disable-autodetect"))
        }
    }

    @Test
    fun noOtherRecipeAsksForNvdecOrVaapi() {
        (TargetTriple.entries - linux).forEach { target ->
            val args = arguments(target)
            listOf("--enable-cuda", "--enable-nvdec", "--enable-vaapi").forEach { flag ->
                assertFalse(flag in args, "${target.dirName} asks for $flag")
            }
            assertFalse(hwaccels(target).any { it.endsWith("_nvdec") || it.endsWith("_vaapi") }, "${target.dirName} pins a Linux hwaccel")
        }
    }

    @Test
    fun theLinuxBakesRequireEveryPinnedHwaccelAfterConfigure() {
        val expected = pinned.map { "CONFIG_${it.uppercase()}_HWACCEL" }.toSet()
        linux.forEach { assertTrue(BuildFFmpegTask.requiredComponents(it).containsAll(expected)) }
        assertTrue(BuildFFmpegTask.requiredComponents(TargetTriple.MacosArm64).isEmpty())
    }

    @Test
    fun theHeadersArePinnedByDigest() {
        assertEquals(
            "https://github.com/FFmpeg/nv-codec-headers/releases/download/n13.1.15.0/nv-codec-headers-13.1.15.0.tar.gz",
            NvCodecHeaders.SOURCE.url,
        )
        assertEquals("52532ceade3d5c1af62624986f13cf01b63c910576b08c0c278756c5e4b41ad0", NvCodecHeaders.SOURCE.sha256)
        assertEquals("https://github.com/intel/libva/releases/download/2.24.1/libva-2.24.1.tar.bz2", LibvaHeaders.SOURCE.url)
        assertEquals("eec6050b52876f229bd35e9df17cd31a06785e18e6f7990c445b584628483d67", LibvaHeaders.SOURCE.sha256)
        val fetch = repoRoot.resolve(".github/scripts/fetch-pinned-tarballs.sh").readText()
        assertTrue("fetch NvCodecHeaders nv-codec-headers" in fetch)
        assertTrue("fetch LibvaHeaders libva" in fetch)
    }

    @Test
    fun onlyTheLinuxBakesTakeTheHeadersAndTheShim() {
        linux.forEach { target ->
            val bake = Bakes.ffmpegTask(repoRoot, target)
            assertEquals(repoRoot.resolve("vendor/nv-codec-headers/${NvCodecHeaders.SOURCE.fileName}"), bake.nvCodecHeaders.orNull?.asFile)
            assertEquals(repoRoot.resolve("vendor/libva/${LibvaHeaders.SOURCE.fileName}"), bake.libvaHeaders.orNull?.asFile)
            assertEquals(repoRoot.resolve(VaapiShim.SOURCE_PATH), bake.vaapiShimSource.orNull?.asFile)
        }
        (TargetTriple.entries - linux - TargetTriple.MingwX64).forEach { target ->
            val bake = Bakes.ffmpegTask(repoRoot, target)
            assertNull(bake.nvCodecHeaders.orNull, "${target.dirName} takes the NVIDIA headers")
            assertNull(bake.libvaHeaders.orNull, "${target.dirName} takes the libva headers")
            assertNull(bake.vaapiShimSource.orNull, "${target.dirName} takes the libva loader")
        }
    }

    @Test
    fun aChangedPinOrShimBakesTheLinuxTreesAgain() {
        val values = Bakes.hardwareStampValues(TargetTriple.LinuxX64)
        assertTrue("nv-codec-headers=13.1.15.0@${NvCodecHeaders.SOURCE.sha256}" in values)
        assertTrue("libva=2.24.1@${LibvaHeaders.SOURCE.sha256}" in values)
        assertTrue(Bakes.hardwareStampValues(TargetTriple.MacosArm64).isEmpty())
        val files = Bakes.ffmpegStampFiles(Bakes.ffmpegTask(repoRoot, TargetTriple.LinuxX64))
        assertTrue(repoRoot.resolve(VaapiShim.SOURCE_PATH) in files)
    }

    @Test
    fun theLinuxTreesBundleTheShimArchiveLast() {
        linux.forEach { target ->
            assertEquals(VaapiShim.ARCHIVE, StaticLinkFlags.bundledArchives(target).last())
        }
        (TargetTriple.entries - linux).forEach { target ->
            assertFalse(VaapiShim.ARCHIVE in StaticLinkFlags.bundledArchives(target), "${target.dirName} bundles the libva loader")
        }
        val lib = scratch.resolve("lib").createDirectories().toFile()
        lib.resolve("libvpx.a").writeText("")
        assertEquals(listOf("libvpx.a"), StaticLinkFlags.desktopArchivesIn(TargetTriple.LinuxX64, lib))
        lib.resolve(VaapiShim.ARCHIVE).writeText("")
        assertEquals(listOf("libvpx.a", VaapiShim.ARCHIVE), StaticLinkFlags.desktopArchivesIn(TargetTriple.LinuxX64, lib))
        assertEquals(listOf("libvpx.a"), StaticLinkFlags.desktopArchivesIn(TargetTriple.MingwX64, lib))
        assertEquals(listOf("-lvpx", "-lkiteffmpeg_va"), StaticLinkFlags.bundledLinkFlags(lib))
    }

    @Test
    fun theShimStandsForLibvaAndLibvaDrmWithoutNamingThem() {
        listOf("libva", "libva-drm").forEach { module ->
            val pc = VaapiShim.pkgConfig(module, "1.24.0")
            assertTrue("Name: $module" in pc)
            assertTrue("Version: 1.24.0" in pc)
            assertTrue("prefix=\${pcfiledir}/../.." in pc)
            assertTrue(Regex("""^Libs: -L\$\{libdir} -lkiteffmpeg_va -ldl -lpthread$""", RegexOption.MULTILINE).containsMatchIn(pc), pc)
            assertFalse(Regex("""-lva\b""").containsMatchIn(pc), pc)
        }
        assertEquals("1.24.0", LibvaHeaders.vaApiVersion("#define VA_MAJOR_VERSION 1\n#define VA_MINOR_VERSION 24\n#define VA_MICRO_VERSION 0\n"))
    }

    @Test
    fun theShimIsCompiledWithHiddenSymbols() {
        val command = VaapiShim.compileCommand(listOf("/fake/clang", "-target", "x"), File("/inc"), File("/src/kiteffmpeg_va.c"), File("/o.o"))
        assertEquals(listOf("/fake/clang", "-target", "x"), command.take(3))
        listOf("-fPIC", "-fvisibility=hidden", "-I/inc", "-c").forEach { assertTrue(it in command, "the compile lacks $it") }
    }

    @Test
    fun theLoadTimeCheckRefusesALibraryThatNamesLibvaOrAnNvidiaLibrary() {
        val script = repoRoot.resolve("scripts/check-runtime-loaded-libraries.sh")
        val library = scratch.resolve("libkitecodec_jni.so").toFile().apply { writeText("") }
        fun run(vararg needed: String): Pair<Int, String> {
            val fake = scratch.resolve("objdump").toFile()
            fake.writeText("#!/bin/sh\n" + needed.joinToString("") { "echo '  NEEDED  $it'\n" })
            fake.setExecutable(true)
            val process = ProcessBuilder("bash", script.absolutePath, library.absolutePath)
                .apply { environment()["OBJDUMP"] = fake.absolutePath }
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            return process.waitFor() to output
        }
        assertEquals(0, run("libc.so.6", "libdl.so.2").first)
        listOf("libva.so.2", "libva-drm.so.2", "libcuda.so.1", "libnvcuvid.so.1").forEach { name ->
            val (code, output) = run("libc.so.6", name)
            assertEquals(1, code, output)
            assertTrue(name in output, output)
        }
        assertEquals(2, run().first, "a file with no dependency means objdump did not read it")
    }

    @Test
    fun theStagedHeadersCarryTheirNotices() {
        val nv = repoRoot.resolve("vendor/nv-codec-headers/${NvCodecHeaders.SOURCE.fileName}")
        val va = repoRoot.resolve("vendor/libva/${LibvaHeaders.SOURCE.fileName}")
        if (!nv.isFile || !va.isFile) {
            println("header staging check degraded: the pinned tarballs are not under vendor/")
            return
        }
        VendoredTarball.requirePinned(nv, NvCodecHeaders.SOURCE)
        VendoredTarball.requirePinned(va, LibvaHeaders.SOURCE)
        val nvRoot = scratch.resolve("nv").toFile()
        NvCodecHeaders.stage(nv, nvRoot)
        assertTrue(nvRoot.resolve("include/ffnvcodec/dynlink_loader.h").isFile)
        val pc = nvRoot.resolve("lib/pkgconfig/ffnvcodec.pc").readText()
        assertTrue("prefix=\${pcfiledir}/../.." in pc && "Version: 13.1.15.0" in pc, pc)
        val nvNotice = nvRoot.resolve(NvCodecHeaders.LICENSE_FILE).readText()
        assertTrue("Permission is hereby granted" in nvNotice)
        assertTrue("NVIDIA Corporation" in nvNotice, "the notice of the NVIDIA headers is missing")
        val vaRoot = scratch.resolve("va").toFile()
        assertEquals("1.24.0", LibvaHeaders.stage(va, vaRoot))
        listOf("va.h", "va_drm.h", "va_drmcommon.h", "va_str.h", "va_enc_av1.h").forEach {
            assertTrue(vaRoot.resolve("include/va/$it").isFile, "the libva headers lack $it")
        }
        assertTrue("Permission is hereby granted" in vaRoot.resolve(LibvaHeaders.LICENSE_FILE).readText())
    }
}
