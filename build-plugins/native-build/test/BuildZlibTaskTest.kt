package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BuildZlibTaskTest {

    /** Kotlin/Native's MinGW sysroot holds zlib 1.2.11 of 2017, and no other target needs a copy (#317). */
    @Test
    fun `only the Windows tree bundles zlib, last, and embeds it in the klib`() {
        TargetTriple.entries.forEach { target ->
            val windows = target == TargetTriple.MingwX64
            assertEquals(windows, "zlib" in BuildFFmpegTask.bundledDeps(target), target.dirName)
            assertEquals(windows, StaticLinkFlags.bundledArchives(target).last() == "libz.a", target.dirName)
        }
        val lib = Files.createTempDirectory("kiteffmpeg-zlib-tree").toFile()
        try {
            lib.resolve("libvpx.a").writeText("")
            lib.resolve("libz.a").writeText("")
            assertEquals(listOf("libvpx.a", "libz.a"), StaticLinkFlags.desktopArchivesIn(TargetTriple.MingwX64, lib))
            assertEquals(listOf("libvpx.a"), StaticLinkFlags.desktopArchivesIn(TargetTriple.LinuxX64, lib))
            assertEquals(listOf("-lvpx", "-lz"), StaticLinkFlags.bundledLinkFlags(lib))
        } finally {
            lib.deleteRecursively()
        }
        assertEquals(listOf("COPYING.zlib"), BuildFFmpegTask.BUNDLED_LICENSES["zlib"])
    }

    @Test
    fun `the bake takes the static target of zlib's MinGW makefile with the compiler of the tree`() {
        val konan = KonanCross(
            clang = "/llvm/bin/clang", toolchainBin = "/llvm/bin", runtimeDir = null, ar = "/llvm/bin/llvm-ar",
            triple = "x86_64-w64-mingw32", sysroot = "/sysroot",
        )
        assertEquals(
            listOf(
                "make", "-f", "win32/Makefile.gcc", "libz.a",
                "CC=/llvm/bin/clang -target x86_64-w64-mingw32 --sysroot=/sysroot -fstack-protector-strong -std=gnu11",
                "CFLAGS=-O3 -Wall", "AR=/llvm/bin/llvm-ar",
            ),
            BuildZlibTask.makeArguments(konan, TargetTriple.MingwX64),
        )
    }

    /** A release zip names each pinned tarball in BUILD-INFO.txt, and the workflow fetches each one. */
    @Test
    fun `the packaging names the zlib release`() {
        val root = File(checkNotNull(System.getProperty("kiteffmpeg.repo.root")))
        assertTrue("fetch BuildZlibTask zlib" in root.resolve(".github/scripts/fetch-pinned-tarballs.sh").readText())
        assertTrue("zlib:             " in root.resolve(".github/scripts/package-ffmpeg.sh").readText())
    }
}
