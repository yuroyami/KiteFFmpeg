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
 * AV1 through Direct3D 11 on Windows (#213). The MinGW sysroot of Kotlin/Native has a dxva.h without
 * the AV1 structs, so the Windows bake puts the shim in native/compat/mingw ahead of it. The recipe
 * pins av1_d3d11va2, and the bake fails when configure still drops it.
 */
class Av1D3d11vaRecipeTest {

    private val repoRoot: File = File(System.getProperty("kiteffmpeg.repo.root") ?: "..").canonicalFile
    private val task = BuildFFmpegTask().apply { name = "ffmpeg" }
    private val ndk: Path = Files.createTempDirectory("kiteffmpeg-av1-d3d11va-recipe")

    @AfterTest
    fun cleanUp() {
        ndk.toFile().deleteRecursively()
    }

    private fun arguments(target: TargetTriple, compatInclude: File? = null): List<String> {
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
            konanBin = { triple ->
                BuildFFmpegTask.KonanTools(
                    clang = "/fake/clang", toolchainBin = "/fake", runtimeDir = null, ar = "/fake/ar",
                    nm = "/usr/bin/nm", ranlib = "/fake/ar s", triple = "fake-${triple.dirName}", sysroot = "/fake/sysroot",
                )
            },
            compatInclude = compatInclude,
        )
    }

    private fun hwaccels(target: TargetTriple): List<String> =
        arguments(target).filter { it.startsWith("--enable-hwaccel=") }.flatMap { it.substringAfter('=').split(',') }

    @Test
    fun theWindowsRecipePinsTheAv1Direct3d11Hwaccel() {
        assertTrue("av1_d3d11va2" in hwaccels(TargetTriple.MingwX64))
    }

    @Test
    fun noOtherRecipePinsADirect3dHwaccel() {
        (TargetTriple.entries - TargetTriple.MingwX64).forEach { target ->
            assertFalse(hwaccels(target).any { "d3d11va" in it }, "${target.dirName} pins a Direct3D 11 hwaccel")
        }
    }

    @Test
    fun theShimFolderRidesTheIncludePathAheadOfTheSysroot() {
        val compat = File("/scratch/compat")
        assertTrue("--extra-cflags=-I${compat.absolutePath}" in arguments(TargetTriple.MingwX64, compat))
        assertFalse(arguments(TargetTriple.MingwX64).any { "compat" in it })
    }

    @Test
    fun theBakeRequiresTheAv1Direct3d11HwaccelAfterConfigure() {
        assertTrue("CONFIG_AV1_D3D11VA2_HWACCEL" in BuildFFmpegTask.namedComponents(arguments(TargetTriple.MingwX64)))
        assertFalse("CONFIG_AV1_D3D11VA2_HWACCEL" in BuildFFmpegTask.namedComponents(arguments(TargetTriple.LinuxX64)))
    }

    @Test
    fun aDroppedComponentIsNamed() {
        val required = listOf("CONFIG_AV1_D3D11VA2_HWACCEL", "CONFIG_H264_D3D11VA2_HWACCEL")
        val dropped = "#define CONFIG_AV1_D3D11VA2_HWACCEL 0\n#define CONFIG_H264_D3D11VA2_HWACCEL 1\n"
        assertEquals(listOf("CONFIG_AV1_D3D11VA2_HWACCEL"), BuildFFmpegTask.missingComponents(dropped, required))
        assertEquals(listOf("CONFIG_H264_D3D11VA2_HWACCEL"), BuildFFmpegTask.missingComponents("#define CONFIG_AV1_D3D11VA2_HWACCEL 1\n", required))
        assertEquals(emptyList(), BuildFFmpegTask.missingComponents(dropped.replace(" 0", " 1"), required))
    }

    @Test
    fun onlyTheWindowsBakeTakesTheShim() {
        val shim = repoRoot.resolve("native/compat/mingw/dxva.h")
        assertEquals(setOf(shim), Bakes.ffmpegTask(repoRoot, TargetTriple.MingwX64).compatHeaders.files)
        (TargetTriple.entries - TargetTriple.MingwX64).forEach { target ->
            assertTrue(Bakes.ffmpegTask(repoRoot, target).compatHeaders.isEmpty, "${target.dirName} takes a compat header")
        }
    }

    @Test
    fun theShimAddsTheAv1StructsBehindTheSysrootHeader() {
        val text = repoRoot.resolve("native/compat/mingw/dxva.h").readText()
        assertTrue(text.contains("#include_next <dxva.h>"))
        assertTrue(text.contains("GNU Lesser General Public"), "the shim keeps the notice of the file it copies from")
        listOf("DXVA_PicEntry_AV1", "DXVA_PicParams_AV1", "DXVA_Tile_AV1").forEach { struct ->
            assertTrue(text.contains("} $struct, *LP$struct;"), "the shim defines $struct")
        }
        assertFalse(text.contains("DXVA_Status_AV1"), "the shim adds only what FFmpeg needs")
        assertTrue(Regex("""_Static_assert\(sizeof\(DXVA_PicParams_AV1\) == 912""").containsMatchIn(text))
        assertTrue(Regex("""_Static_assert\(offsetof\(DXVA_PicParams_AV1, frame_refs\) == 288""").containsMatchIn(text))
    }

    @Test
    fun aChangedShimBakesTheWindowsTreeAgain() {
        val files = Bakes.ffmpegStampFiles(Bakes.ffmpegTask(repoRoot, TargetTriple.MingwX64))
        assertTrue(repoRoot.resolve("native/compat/mingw/dxva.h") in files)
        assertNull(Bakes.ffmpegStampFiles(Bakes.ffmpegTask(repoRoot, TargetTriple.LinuxX64)).firstOrNull { it.name == "dxva.h" })
    }
}
