package io.github.yuroyami.kiteffmpeg.buildtools

/**
 * Cross-compiles zlib as a static library for Windows and installs it into
 * `native-libs/deps/mingw-x64/zlib/{include,lib}`. Every other target has a zlib in its system. The
 * MinGW sysroot that Kotlin/Native ships holds zlib 1.2.11 of 2017, which no update reaches (#317).
 *
 * It compiles the `libz.a` target of zlib's own MinGW makefile with the compiler of the FFmpeg bake.
 */
open class BuildZlibTask : BuildStep() {

    val target = Property<TargetTriple>("target")

    /** `vendor/zlib/<file name of [SOURCE]>`. */
    val sourceTarball = RegularFileProperty()

    val outputDir = DirectoryProperty()

    fun run() {
        val target = target.get()
        require(target in SUPPORTED_TARGETS) { "zlib is built for Windows only, not ${target.dirName}." }
        val tarball = sourceTarball.get().asFile
        val output = outputDir.get().asFile
        VendoredTarball.requirePinned(tarball, SOURCE)
        BakeScratch.use("${target.dirName}-zlib") { folder ->
            val source = folder.toFile().resolve("source")
            VendoredTarball.extract(tarball, source)
            val konan = KonanCross.resolve(target) { logger.lifecycle("[KiteFFmpeg zlib] $it") }
            runIn("zlib", source, makeArguments(konan, target))
            val archive = source.resolve("libz.a")
            check(archive.isFile) { "make produced no libz.a under $source" }
            BakeScratch.requireNoScratchPath(source)
            output.deleteRecursively()
            listOf("zlib.h", "zconf.h").forEach { source.resolve(it).copyTo(output.resolve("include/$it")) }
            archive.copyTo(output.resolve("lib/libz.a"))
            source.resolve("LICENSE").copyTo(output.resolve(LICENSE_FILE))
            output.resolve("lib/pkgconfig/zlib.pc").apply { parentFile.mkdirs() }.writeText(PKG_CONFIG)
            logger.lifecycle("[KiteFFmpeg] zlib ${SOURCE.version} (${target.dirName}) installed into $output")
        }
    }

    companion object {
        /**
         * The zlib release. Its SHA-256 was read from the file of the GitHub release on 2026-12-23, and
         * its sources are those of the tag `v1.4`.
         */
        val SOURCE = PinnedTarball(
            name = "zlib",
            version = "1.4",
            url = "https://github.com/madler/zlib/releases/download/v1.4/zlib-1.4.tar.gz",
            sha256 = "02dd159783677a749c04adbdd02b55b8a2bcc7e054f51b76b549199a916ad584",
        )

        /** Where the bake copies zlib's LICENSE, in the deps tree and in the Windows tree's `lib/kiteffmpeg`. */
        const val LICENSE_FILE: String = "COPYING.zlib"

        const val CFLAGS: String = "-O3 -Wall"

        val SUPPORTED_TARGETS: Set<TargetTriple> = setOf(TargetTriple.MingwX64)

        internal fun makeArguments(konan: KonanCross, target: TargetTriple): List<String> = listOf(
            "make", "-f", "win32/Makefile.gcc", "libz.a",
            "CC=${(listOf(konan.clang) + konan.compileArgs(target)).joinToString(" ")}",
            "CFLAGS=$CFLAGS", "AR=${konan.ar}",
        )

        /** What FFmpeg's configure asks for first. Without it, configure takes the zlib of the sysroot. */
        private val PKG_CONFIG: String = """
            prefix=${'$'}{pcfiledir}/../..
            Name: zlib
            Description: zlib compression library
            Version: ${SOURCE.version}
            Libs: -L${'$'}{prefix}/lib -lz
            Cflags: -I${'$'}{prefix}/include
        """.trimIndent() + "\n"
    }
}
