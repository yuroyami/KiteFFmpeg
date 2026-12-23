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
 * Hardware encode in the Windows and Linux trees (#218). FFmpeg opens the NVIDIA, AMD and Media
 * Foundation libraries at run time, so the recipes add encoders and headers, never a library to link.
 */
class HardwareEncodeRecipeTest {

    private val repoRoot: File = File(System.getProperty("kiteffmpeg.repo.root") ?: "..").canonicalFile
    private val task = BuildFFmpegTask().apply { name = "ffmpeg" }
    private val scratch: Path = Files.createTempDirectory("kiteffmpeg-hw-encode-recipe")
    private val linux = setOf(TargetTriple.LinuxX64, TargetTriple.LinuxArm64)

    private val windowsEncoders = listOf("nvenc", "amf", "mf").flatMap { api -> listOf("h264", "hevc", "av1").map { "${it}_$api" } }
    private val linuxEncoders = listOf("nvenc", "vaapi").flatMap { api -> listOf("h264", "hevc", "av1").map { "${it}_$api" } }

    @AfterTest
    fun cleanUp() {
        scratch.toFile().deleteRecursively()
    }

    private fun arguments(target: TargetTriple, hardwareIncludes: List<File> = emptyList()): List<String> {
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
            hardwareIncludes = hardwareIncludes,
        )
    }

    private fun encoders(target: TargetTriple): List<String> =
        arguments(target).filter { it.startsWith("--enable-encoder=") }.flatMap { it.substringAfter('=').split(',') }

    @Test
    fun theWindowsRecipeAsksForNvencAmfAndMediaFoundation() {
        val args = arguments(TargetTriple.MingwX64)
        listOf("--enable-ffnvcodec", "--enable-nvenc", "--enable-amf", "--enable-mediafoundation").forEach { flag ->
            assertTrue(flag in args, "the Windows recipe lacks $flag")
            // configure takes the last word, so the requests must follow --disable-autodetect.
            assertTrue(args.indexOf(flag) > args.indexOf("--disable-autodetect"), "$flag comes before --disable-autodetect")
        }
        assertTrue(encoders(TargetTriple.MingwX64).containsAll(windowsEncoders), "the Windows recipe pins ${encoders(TargetTriple.MingwX64)}")
        // Windows encodes in hardware only: NVDEC stays a Linux decoder.
        assertFalse("--enable-nvdec" in args)
    }

    @Test
    fun bothLinuxRecipesAskForNvencAndTheVaapiEncoders() {
        linux.forEach { target ->
            val args = arguments(target)
            assertTrue("--enable-nvenc" in args, "${target.dirName} lacks --enable-nvenc")
            assertTrue(args.indexOf("--enable-nvenc") > args.indexOf("--disable-autodetect"))
            assertTrue(encoders(target).containsAll(linuxEncoders), "${target.dirName} pins ${encoders(target)}")
            assertFalse(encoders(target).any { it.endsWith("_amf") || it.endsWith("_mf") }, "${target.dirName} pins a Windows encoder")
        }
    }

    @Test
    fun noOtherRecipeAsksForAWindowsOrLinuxHardwareEncoder() {
        (TargetTriple.entries - linux - TargetTriple.MingwX64).forEach { target ->
            val args = arguments(target)
            listOf("--enable-nvenc", "--enable-amf", "--enable-mediafoundation").forEach { flag ->
                assertFalse(flag in args, "${target.dirName} asks for $flag")
            }
            assertFalse(
                encoders(target).any { name -> listOf("_nvenc", "_amf", "_mf", "_vaapi").any { name.endsWith(it) } },
                "${target.dirName} pins ${encoders(target)}",
            )
        }
    }

    @Test
    fun theBakesRequireEveryPinnedEncoderAfterConfigure() {
        val windows = BuildFFmpegTask.namedComponents(arguments(TargetTriple.MingwX64))
        assertTrue(windowsEncoders.map { "CONFIG_${it.uppercase()}_ENCODER" }.all { it in windows }, windows.toString())
        assertTrue("CONFIG_AV1_D3D11VA2_HWACCEL" in windows)
        linux.forEach { target ->
            val required = BuildFFmpegTask.namedComponents(arguments(target))
            assertTrue(linuxEncoders.map { "CONFIG_${it.uppercase()}_ENCODER" }.all { it in required }, required.toString())
            assertTrue("CONFIG_AV1_VAAPI_HWACCEL" in required)
        }
    }

    @Test
    fun theAmfHeadersArePinnedByDigest() {
        assertEquals(
            "https://github.com/GPUOpen-LibrariesAndSDKs/AMF/releases/download/v1.5.3/AMF-headers-v1.5.3.tar.gz",
            AmfHeaders.SOURCE.url,
        )
        assertEquals("0f521ad98041f8001147cded4a660127f18b1c27a801a5cd691bda1fa48381be", AmfHeaders.SOURCE.sha256)
        val fetch = repoRoot.resolve(".github/scripts/fetch-pinned-tarballs.sh").readText()
        assertTrue("fetch AmfHeaders amf" in fetch)
    }

    @Test
    fun theWindowsBakeTakesTheNvidiaAndAmdHeaders() {
        val bake = Bakes.ffmpegTask(repoRoot, TargetTriple.MingwX64)
        assertEquals(repoRoot.resolve("vendor/nv-codec-headers/${NvCodecHeaders.SOURCE.fileName}"), bake.nvCodecHeaders.orNull?.asFile)
        assertEquals(repoRoot.resolve("vendor/amf/${AmfHeaders.SOURCE.fileName}"), bake.amfHeaders.orNull?.asFile)
        assertNull(bake.libvaHeaders.orNull)
        (TargetTriple.entries - TargetTriple.MingwX64).forEach { target ->
            assertNull(Bakes.ffmpegTask(repoRoot, target).amfHeaders.orNull, "${target.dirName} takes the AMF headers")
        }
        val values = Bakes.hardwareStampValues(TargetTriple.MingwX64)
        assertTrue("nv-codec-headers=13.1.15.0@${NvCodecHeaders.SOURCE.sha256}" in values, values.toString())
        assertTrue("amf-headers=1.5.3@${AmfHeaders.SOURCE.sha256}" in values, values.toString())
        assertTrue(AmfHeaders.NOTICE_RULE in values, values.toString())
    }

    @Test
    fun theHardwareIncludesRideTheCompilerFlags() {
        val include = File("/scratch/hw/amf/include")
        assertTrue("--extra-cflags=-I${include.absolutePath}" in arguments(TargetTriple.MingwX64, listOf(include)))
    }

    @Test
    fun everyWindowsLinkNamesTheMediaFoundationGuidLibrary() {
        val native = FFmpegInterop.linkerFlags(repoRoot.resolve("kiteffmpeg/interop/ffmpeg.def").readText(), "mingw")
        assertTrue("-lmfuuid" in native, native.toString())
        val windows = LinkKiteFFmpegJniTask.DESKTOP_JNI_RECIPES.single { it.isWindows }
        val jni = LinkKiteFFmpegJniTask.desktopLinkFlags(windows, emptyList(), emptyList())
        listOf("-lmfuuid", "-lstrmiids").forEach { assertTrue(it in jni, "the Windows JNI link lacks $it: $jni") }
        // The GUID libraries hold data only; mfplat stays out, because FFmpeg opens mfplat.dll at run time.
        assertFalse("-lmfplat" in jni, jni.toString())
    }

    @Test
    fun theLoadTimeCheckRefusesADllThatImportsAnEncoderRuntime() {
        val script = repoRoot.resolve("scripts/check-runtime-loaded-libraries.sh")
        val library = scratch.resolve("kitecodec_jni.dll").toFile().apply { writeText("") }
        fun run(vararg imports: String): Pair<Int, String> {
            val fake = scratch.resolve("objdump").toFile()
            fake.writeText("#!/bin/sh\n" + imports.joinToString("") { "echo '\tDLL Name: $it'\n" })
            fake.setExecutable(true)
            val process = ProcessBuilder("bash", script.absolutePath, library.absolutePath)
                .apply { environment()["OBJDUMP"] = fake.absolutePath }
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            return process.waitFor() to output
        }
        assertEquals(0, run("KERNEL32.dll", "ole32.dll").first)
        listOf("mfplat.dll", "nvEncodeAPI64.dll", "amfrt64.dll").forEach { name ->
            val (code, output) = run("KERNEL32.dll", name)
            assertEquals(1, code, output)
            assertTrue(name in output, output)
        }
    }

    @Test
    fun theStagedAmfHeadersCarryTheirNotices() {
        val amf = repoRoot.resolve("vendor/amf/${AmfHeaders.SOURCE.fileName}")
        if (!amf.isFile) {
            println("AMF header staging check degraded: the pinned tarball is not under vendor/")
            return
        }
        VendoredTarball.requirePinned(amf, AmfHeaders.SOURCE)
        val root = scratch.resolve("amf").toFile()
        AmfHeaders.stage(amf, root)
        assertTrue(root.resolve("include/AMF/core/Version.h").isFile)
        assertTrue(root.resolve("include/AMF/components/VideoEncoderAV1.h").isFile)
        val notice = root.resolve(AmfHeaders.LICENSE_FILE).readText()
        assertTrue("Permission is hereby granted" in notice)
        assertTrue("Advanced Micro Devices" in notice)
        assertTrue(notice.length < 40_000, "the notice repeats itself: ${notice.length} characters")
    }

    @Test
    fun theAmfNoticeKeepsEachDifferentNoticeOnce() {
        val a = "//\n// MIT license\n//\n// Copyright (c) 2017 AMD\n// Permission is hereby granted\n#pragma once\n"
        val b = "// \n// MIT license \n// Copyright (c) 2017 AMD\n//\n// Permission is hereby granted\n#pragma once\n"
        val c = "//\n// MIT license\n// Copyright (c) 2018 AMD\n// Permission is hereby granted\n"
        val notice = AmfHeaders.notice(listOf(a, b, c))
        assertEquals(1, Regex("2017").findAll(notice).count(), notice)
        assertEquals(1, Regex("2018").findAll(notice).count(), notice)
        assertFalse("#pragma" in notice)
    }
}
