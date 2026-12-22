package io.github.yuroyami.kiteffmpeg.buildtools

/**
 * The third-party static archives that each vendored tree (`native-libs/<license>/<target>/`) bundles
 * beside FFmpeg's own, and the `-l` flags that name them. A static `libavcodec.a` resolves nothing,
 * so every archive it draws from must be in the tree and named at the link.
 *
 * They are dav1d, libopus and LAME (#220) in every tree, libvpx in the five desktop trees (#219) and
 * the libva loader in the two Linux trees (#217). zlib and iconv are not here: they come from the
 * platform. The platform flags of a consumer's link are the `linkerOpts` lines of `ffmpeg.def`.
 */
object StaticLinkFlags {

    /** The archives that every tree bundles, in link order: libavcodec draws from each, and none from another. */
    val BUNDLED_ARCHIVES: List<String> = listOf("libdav1d.a", "libopus.a", "libmp3lame.a")

    /** The video encoder archives that only the five desktop trees bundle (#219), after [BUNDLED_ARCHIVES]. */
    val DESKTOP_ARCHIVES: List<String> = BuildFFmpegTask.DESKTOP_VIDEO_DEPS.map { BuildFFmpegTask.BUNDLED_ARCHIVES.getValue(it) }

    /** The desktop video encoder archives that [libDir] holds, or none for a target that is not a desktop one. */
    fun desktopArchivesIn(target: TargetTriple, libDir: java.io.File): List<String> =
        desktopArchives(target).filter { libDir.resolve(it).isFile }

    /** The libva loader of the two Linux trees (#217), last: libavutil and libavcodec draw from it. */
    val LINUX_ARCHIVES: List<String> = listOf(VaapiShim.ARCHIVE)

    private fun desktopArchives(target: TargetTriple): List<String> =
        (if (target.isDesktop) DESKTOP_ARCHIVES else emptyList()) + if (VaapiShim.usedBy(target)) LINUX_ARCHIVES else emptyList()

    /** The archives that the tree of [target] bundles, in link order. */
    fun bundledArchives(target: TargetTriple): List<String> = BUNDLED_ARCHIVES + desktopArchives(target)

    /** The `-l` flag of each bundled archive that [libDir] holds, in link order. */
    fun bundledLinkFlags(libDir: java.io.File): List<String> =
        (BUNDLED_ARCHIVES + DESKTOP_ARCHIVES + LINUX_ARCHIVES).filter { libDir.resolve(it).isFile }.map(::linkFlag)

    private fun linkFlag(archive: String): String = "-l" + archive.removePrefix("lib").removeSuffix(".a")
}
