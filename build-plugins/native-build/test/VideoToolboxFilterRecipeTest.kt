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
 * The VideoToolbox filters of #273 in the recipes. The two macOS trees carry scale_vt, which scales
 * a picture without leaving the video hardware. VTPixelTransferSession exists from macOS 10.8, so
 * the macOS floor of 12.0 needs no guard. The iPhone and Apple TV trees carry no VideoToolbox
 * filter: there the session needs iOS and tvOS 16, above the floor of 15.0, and FFmpeg's configure
 * drops a filter whose function check fails under its own -Werror=partial-availability.
 * transpose_vt needs macOS 13 as well, so no tree carries it.
 */
class VideoToolboxFilterRecipeTest {

    private val task = BuildFFmpegTask().apply { name = "ffmpeg" }
    private val ndk: Path = Files.createTempDirectory("kiteffmpeg-vt-filter-recipe")

    @AfterTest
    fun cleanUp() {
        ndk.toFile().deleteRecursively()
    }

    private fun filters(target: TargetTriple): Set<String> = named(target, "filter")

    private fun named(target: TargetTriple, kind: String): Set<String> {
        val bin = ndk.resolve("bin").createDirectories()
        listOf("aarch64-linux-android", "armv7a-linux-androideabi", "x86_64-linux-android").forEach { prefix ->
            val compiler = bin.resolve("$prefix${BuildFFmpegTask.ANDROID_API}-clang")
            if (!Files.exists(compiler)) compiler.createFile()
        }
        val recipe = task.configureArguments(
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
        return recipe.filter { it.startsWith("--enable-$kind=") }.flatMap { it.substringAfter('=').split(',') }.toSet()
    }

    private val macos = listOf(TargetTriple.MacosArm64, TargetTriple.MacosX64)

    @Test
    fun theMacosRecipesCarryScaleVt() {
        macos.forEach { target ->
            assertEquals(setOf("scale_vt"), filters(target).filter { it.endsWith("_vt") }.toSet(), target.dirName)
        }
    }

    @Test
    fun noOtherRecipeCarriesAVideoToolboxFilter() {
        (TargetTriple.entries - macos.toSet()).forEach { target ->
            assertFalse(filters(target).any { it.endsWith("_vt") }, "${target.dirName} enables a VideoToolbox filter")
        }
    }

    /** The AAC encoder of the system writes HE-AAC, which FFmpeg's own does not, so every Apple tree has it (#566). */
    @Test
    fun everyAppleRecipeAndNoOtherCarriesTheAudioToolboxEncoders() {
        TargetTriple.entries.forEach { target ->
            val apple = listOf("macos", "ios", "tvos").any { target.dirName.startsWith(it) }
            val expected = if (apple) setOf("aac_at", "alac_at") else emptySet()
            assertEquals(expected, named(target, "encoder").filter { it.endsWith("_at") }.toSet(), target.dirName)
        }
    }

    /** AVIF needs a writer, and the encoder comes from the device (#549). */
    @Test
    fun everyRecipeCarriesTheAvifWriter() {
        TargetTriple.entries.forEach { assertTrue("avif" in named(it, "muxer"), it.dirName) }
    }
}
