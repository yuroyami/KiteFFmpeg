package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * Holds every place that names the FFmpeg release, or the release of its prebuilt trees, to one
 * value: the bake recipe, the workflows, each FFmpeg clone of CI, the pinned digests and
 * `vendor/ffmpeg/RELEASE`.
 */
object FFmpegRefs {

    /** The workflows that fetch prebuilt trees. Each pins `FFMPEG_VERSION` and `FFMPEG_ASSET_TAG`. */
    private val WORKFLOWS = listOf("ci.yml", "publish.yml", "fuzz.yml", "docs.yml")

    /** The digests of the prebuilt trees, with the release they belong to on a `release:` line. */
    private const val DIGESTS = ".github/prebuilt-ffmpeg.sha256"

    /** Fails when two places under [root] disagree, and answers how many FFmpeg versions it compared. */
    fun check(root: File): Int {
        val texts = WORKFLOWS.associateWith { name -> read(root, ".github/workflows/$name") }
        val versions = texts.map { (name, text) ->
            val ref = BuildFFmpegTask.readWorkflowFFmpegVersion(text)
                ?: throw BuildFailure("Cannot check the FFmpeg release pins: .github/workflows/$name has no `FFMPEG_VERSION:` line.")
            BuildFFmpegTask.FFmpegRefSite(".github/workflows/$name FFMPEG_VERSION", ref)
        }
        val clones = BuildFFmpegTask.readWorkflowFFmpegCloneRefs(texts.getValue("ci.yml"))
        if (clones.isEmpty()) {
            throw BuildFailure(
                "Cannot check the FFmpeg release pins: .github/workflows/ci.yml clones FFmpeg nowhere. Either a job " +
                    "stopped building from source, or the clone line changed shape and this check cannot see it.",
            )
        }
        val vendorRelease = root.resolve("vendor/ffmpeg/RELEASE").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
        val sites = listOf(
            BuildFFmpegTask.FFmpegRefSite(
                "build-plugins/native-build/src/BuildFFmpegTask.kt DEFAULT_SOURCE_REF",
                BuildFFmpegTask.DEFAULT_SOURCE_REF,
            ),
        ) + versions + clones.mapIndexed { index, ref -> BuildFFmpegTask.FFmpegRefSite("ci.yml FFmpeg clone ${index + 1}", ref) }
        BuildFFmpegTask.assertFFmpegRefsAgree(sites, vendorRelease)

        val tags = texts.map { (name, text) -> ".github/workflows/$name FFMPEG_ASSET_TAG" to ASSET_TAG.find(text)?.groupValues?.get(1) } +
            (DIGESTS to Regex("(?m)^release:\\s*(\\S+)").find(read(root, DIGESTS))?.groupValues?.get(1))
        if (tags.map { it.second }.distinct().size != 1 || tags.any { it.second == null }) {
            throw BuildFailure(
                "These places must all name the release that the prebuilt FFmpeg trees come from:\n" +
                    tags.joinToString("\n") { (where, tag) -> "  $where: ${tag ?: "(none)"}" },
            )
        }
        return sites.size
    }

    private val ASSET_TAG = Regex("(?m)^\\s*FFMPEG_ASSET_TAG:\\s*\"?([^\"\\s#]+)")

    private fun read(root: File, path: String): String =
        root.resolve(path).takeIf { it.isFile }?.readText() ?: throw BuildFailure("Cannot check the FFmpeg release pins: no $path.")
}
