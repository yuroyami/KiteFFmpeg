package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * The libva loader of the Linux trees (#217). `native/vaapi-shim/kiteffmpeg_va.c` defines the libva
 * and libva-drm entry points that FFmpeg calls and loads the real libraries with dlopen on first
 * use, so no library that the Linux trees make names libva as a dependency. The bake compiles it
 * with the FFmpeg compiler, archives it as [ARCHIVE] and puts the archive in the tree.
 */
object VaapiShim {
    /** The archive in the deps scratch and in each Linux tree's `lib/`. */
    const val ARCHIVE: String = "libkiteffmpeg_va.a"

    /** The source in the repository. */
    const val SOURCE_PATH: String = "native/vaapi-shim/kiteffmpeg_va.c"

    /** The targets whose trees carry the loader: both Linux ones. */
    fun usedBy(target: TargetTriple): Boolean = target == TargetTriple.LinuxX64 || target == TargetTriple.LinuxArm64

    /**
     * The pkg-config file that stands for libva ([module] `libva`) or libva-drm (`libva-drm`). Both
     * point at [ARCHIVE]. FFmpeg's configure asks pkg-config without `--static`, so the libraries the
     * archive needs ride the Libs line.
     */
    fun pkgConfig(module: String, vaApiVersion: String): String = """
        prefix=${'$'}{pcfiledir}/../..
        libdir=${'$'}{prefix}/lib
        includedir=${'$'}{prefix}/include

        Name: $module
        Description: The $module entry points, loaded by KiteFFmpeg at run time
        Version: $vaApiVersion
        Libs: -L${'$'}{libdir} -l${ARCHIVE.removePrefix("lib").removeSuffix(".a")} -ldl -lpthread
        Cflags: -I${'$'}{includedir}
    """.trimIndent() + "\n"

    /** The compile of [source] into [objectFile] with [compiler], the FFmpeg compiler of the target. */
    fun compileCommand(compiler: List<String>, include: File, source: File, objectFile: File): List<String> =
        compiler + CompileKiteFFmpegCTask.HARDENING_FLAGS + listOf(
            "-std=gnu11", "-O2", "-fPIC", "-fvisibility=hidden", "-Wall",
            "-I${include.absolutePath}", "-c", source.absolutePath, "-o", objectFile.absolutePath,
        )
}
