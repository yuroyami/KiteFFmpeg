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
import kotlin.test.assertTrue

/**
 * The video encoders of #219 in the recipes. The five desktop trees link libvpx, for VP9 only. No
 * tree links SVT-AV1, which adds about 7 MB to a desktop library. The mobile trees link no video
 * encoder library, and the Android trees gain the MediaCodec encoders of VP8, VP9 and AV1. The web
 * recipe encodes nothing.
 */
class VideoEncoderRecipeTest {

    private val task = BuildFFmpegTask().apply { name = "ffmpeg" }
    private val ndk: Path = Files.createTempDirectory("kiteffmpeg-video-encoder-recipe")

    @AfterTest
    fun cleanUp() {
        ndk.toFile().deleteRecursively()
    }

    private fun arguments(target: TargetTriple): List<String> {
        val bin = ndk.resolve("bin").createDirectories()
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
            konanBin = { target ->
                BuildFFmpegTask.KonanTools(
                    clang = "/fake/clang", toolchainBin = "/fake", runtimeDir = null, ar = "/fake/ar",
                    nm = "/usr/bin/nm", ranlib = "/fake/ar s", triple = "fake-${target.dirName}", sysroot = "/fake/sysroot",
                )
            },
        )
    }

    private val desktop = listOf(
        TargetTriple.LinuxX64, TargetTriple.LinuxArm64, TargetTriple.MingwX64, TargetTriple.MacosArm64, TargetTriple.MacosX64,
    )
    private val mobile = TargetTriple.entries - desktop.toSet()

    @Test
    fun theFiveDesktopRecipesLinkTheVp9EncoderOfLibvpx() {
        desktop.forEach { target ->
            val recipe = arguments(target)
            assertEquals(
                VIDEO_ENCODER_ARGUMENTS,
                recipe.dropLast(1).takeLast(VIDEO_ENCODER_ARGUMENTS.size),
                "${target.dirName} lists the video encoder libraries right before --prefix",
            )
        }
    }

    @Test
    fun noRecipeLinksAVp8EncoderOrALibvpxDecoder() {
        TargetTriple.entries.forEach { target ->
            val recipe = arguments(target)
            val encoders = recipe.filter { it.startsWith("--enable-encoder=") }.flatMap { it.substringAfter('=').split(',') }
            assertFalse("libvpx_vp8" in encoders, "${target.dirName} enables the VP8 encoder of libvpx")
            assertFalse(recipe.any { it.startsWith("--enable-decoder=") && "libvpx" in it }, "${target.dirName} enables a libvpx decoder")
            assertFalse(recipe.any { "libsvtav1" in it }, "${target.dirName} links SVT-AV1")
        }
    }

    @Test
    fun theMobileRecipesLinkNoVideoEncoderLibrary() {
        mobile.forEach { target ->
            val recipe = arguments(target)
            listOf("--enable-libvpx", "--enable-libsvtav1").forEach { flag ->
                assertFalse(flag in recipe, "${target.dirName} carries $flag")
            }
            assertFalse(recipe.any { "libvpx" in it || "libsvtav1" in it }, "${target.dirName} names a video encoder library")
        }
    }

    @Test
    fun theWebRecipeEncodesNoVideo() {
        listOf("base", "simd", "mt").forEach { variant ->
            val recipe = BuildFFmpegWasmTask().configureArgs(variant, Path.of("/tmp/prefix"))
            assertFalse(recipe.any { "libvpx" in it || "libsvtav1" in it || "_mediacodec" in it }, "the $variant web recipe: $recipe")
        }
    }

    @Test
    fun androidEncodesVp8Vp9AndAv1ThroughMediaCodec() {
        listOf(TargetTriple.AndroidArm64, TargetTriple.AndroidArm32, TargetTriple.AndroidX64).forEach { target ->
            val encoders = arguments(target).filter { it.startsWith("--enable-encoder=") }.flatMap { it.substringAfter('=').split(',') }
            listOf("h264_mediacodec", "hevc_mediacodec", "vp8_mediacodec", "vp9_mediacodec", "av1_mediacodec").forEach {
                assertTrue(it in encoders, "${target.dirName} has no $it encoder: $encoders")
            }
        }
    }

    @Test
    fun configureMustReportLibvpxOnTheDesktopOnly() {
        desktop.forEach { target ->
            val libraries = ExternalLibraries.EXPECTED.getValue(target).libraries
            assertTrue("libvpx" in libraries && "libsvtav1" !in libraries, "${target.dirName} expects $libraries")
        }
        mobile.forEach { target ->
            val libraries = ExternalLibraries.EXPECTED.getValue(target).libraries
            assertFalse("libvpx" in libraries || "libsvtav1" in libraries, "${target.dirName} expects $libraries")
        }
    }

    @Test
    fun theDesktopTreesBundleLibvpxAfterTheAudioArchives() {
        desktop.forEach { target ->
            assertEquals(
                listOf("libdav1d.a", "libopus.a", "libmp3lame.a", "libvpx.a"),
                StaticLinkFlags.bundledArchives(target).take(4),
                target.dirName,
            )
        }
        mobile.forEach { target ->
            assertEquals(
                listOf("libdav1d.a", "libopus.a", "libmp3lame.a"),
                StaticLinkFlags.bundledArchives(target),
                target.dirName,
            )
        }
    }

    private companion object {
        val VIDEO_ENCODER_ARGUMENTS = listOf(
            "--enable-libvpx", "--enable-encoder=libvpx_vp9", "--disable-decoder=libvpx_vp8,libvpx_vp9",
        )
    }
}
