package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class FFmpegInteropTest {

    private val repoRoot = File(checkNotNull(System.getProperty("kiteffmpeg.repo.root"))).canonicalFile

    /** The definition that every published klib is built from. Its flags are the ones of a consumer's link. */
    private val shipped = repoRoot.resolve("kiteffmpeg/interop/ffmpeg.def").readText()

    /**
     * Every Apple profile turns on VideoToolbox and AudioToolbox, so the static archives hold undefined
     * references into the media frameworks, and all three Apple families need the same list.
     */
    @Test
    fun theAppleLinksNameZlibAndTheMediaFrameworks() {
        val frameworks = listOf("CoreFoundation", "CoreMedia", "CoreVideo", "VideoToolbox", "AudioToolbox")
        listOf("osx", "ios", "tvos").forEach { family ->
            assertEquals(listOf("-lz") + frameworks.flatMap { listOf("-framework", it) }, FFmpegInterop.linkerFlags(shipped, family), family)
        }
    }

    @Test
    fun theLinuxAndAndroidLinksNameTheirPlatformLibraries() {
        assertEquals(listOf("-lz", "-lm", "-ldl", "-lpthread"), FFmpegInterop.linkerFlags(shipped, "linux"))
        assertEquals(listOf("-lmediandk", "-landroid", "-llog", "-lz"), FFmpegInterop.linkerFlags(shipped, "android"))
    }

    /**
     * iconv and libssp are named by their static archives. A plain `-liconv` takes the import library
     * beside it, and every app then needs libiconv-2.dll (#186). zlib is not named: the tree carries it.
     */
    @Test
    fun theWindowsLinkTakesIconvAndLibsspFromTheirStaticArchives() {
        assertEquals(
            listOf(
                "-l:libiconv.a", "-l:libssp.a",
                "-lws2_32", "-lbcrypt", "-lsecur32", "-lmfplat", "-lole32", "-lstrmiids", "-lmfuuid", "-luuid",
            ),
            FFmpegInterop.linkerFlags(shipped, "mingw"),
        )
    }

    /** GNU ld reads the archives left to right, so each one comes before the ones it draws from. */
    @Test
    fun theDefinitionEmbedsTheBundledArchivesAfterLibavcodec() {
        val embedded = FFmpegInterop.staticLibraries(shipped)
        assertEquals("libkitecodec.a", embedded.first())
        assertEquals(StaticLinkFlags.BUNDLED_ARCHIVES, embedded.takeLast(StaticLinkFlags.BUNDLED_ARCHIVES.size))
        assertEquals(BuildFFmpegTask.REQUIRED_LIBS.map { "$it.a" }.toSet(), embedded.drop(1).dropLast(StaticLinkFlags.BUNDLED_ARCHIVES.size).toSet())
    }

    @Test
    fun theAndroidDefinitionEmbedsOnlyTheMergedArchive() {
        val template = """
            headers = kitecodec_helpers.h
            staticLibraries = libkitecodec.a libavformat.a libavutil.a
            linkerOpts.android = -lmediandk -landroid -llog -lz
        """.trimIndent()

        val android = FFmpegInterop.replaceStaticLibraries(template, FFmpegInterop.SINGLE_ARCHIVE_NAME)

        assertEquals(listOf("libkiteffmpeg-all.a"), FFmpegInterop.staticLibraries(android))
        assertEquals(template.lines().filterNot { it.startsWith("staticLibraries") }, android.lines().filterNot { it.startsWith("staticLibraries") })
    }

    @Test
    fun aSystemFFmpegKeepsTheLibrariesOfTheTemplateBesideItsOwnFolder() {
        val template = """
            staticLibraries = libkitecodec.a
            linkerOpts.osx = -lavformat -lavutil
        """.trimIndent()

        val osx = FFmpegInterop.withLinkerFlags(template, "linkerOpts.osx", "-L/opt/ffmpeg/lib -rpath /opt/ffmpeg/lib")
        val linux = FFmpegInterop.withLinkerFlags(osx, "linkerOpts.linux", "-L/opt/ffmpeg/lib")

        assertEquals(
            listOf(
                "staticLibraries = libkitecodec.a",
                "linkerOpts.osx = -lavformat -lavutil -L/opt/ffmpeg/lib -rpath /opt/ffmpeg/lib",
                "linkerOpts.linux = -L/opt/ffmpeg/lib",
            ),
            linux.lines().filter { it.isNotBlank() },
        )
    }
}
