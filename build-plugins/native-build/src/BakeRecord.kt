package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * Compares what an FFmpeg tree says it was built from with what a bake of this checkout would use:
 * the FFmpeg commit, the patches, and the releases of dav1d, libopus, LAME, libvpx and the header
 * packages (#313).
 *
 * A tree baked here carries the record of [BakeStamp]. A tree from a release zip carries the same
 * record as [ZIP_FILE_NAME]. The zips made before that file existed name the releases in
 * `BUILD-INFO.txt` only, without dav1d, so for them the comparison covers what that file names.
 */
object BakeRecord {

    /** The name of the bake record in the root of a release zip, where `package-ffmpeg.sh` puts it. */
    const val ZIP_FILE_NAME: String = "BAKE-INPUTS.txt"

    private const val BUILD_INFO: String = "BUILD-INFO.txt"

    /** How `package-ffmpeg.sh` spells each pinned release in BUILD-INFO.txt, and its name in the bake record. */
    private val BUILD_INFO_NAMES: Map<String, String> = mapOf(
        "libopus" to "opus", "LAME" to "lame", "libvpx" to "vpx", "zlib" to "zlib", "nv-codec-headers" to "nv-codec-headers",
        "libva headers" to "libva", "AMF headers" to "amf-headers",
    )

    private val BUILD_INFO_RELEASE = Regex("""^([^:]+):\s+(\S+) \([^,]+, SHA-256 ([0-9a-f]{64})\)$""")

    /**
     * Why the tree at [tree] was built from other inputs than [expected], the text of
     * [BakeStamp.inputs], or null when nothing it records differs. A tree that names none of its
     * inputs passes, unless [strict] is on.
     */
    fun staleReason(tree: File, expected: String, strict: Boolean): String? {
        val wanted = comparable(expected)
        val record = listOf(BakeStamp.FILE_NAME, ZIP_FILE_NAME).map(tree::resolve).firstOrNull { it.isFile }
        if (record != null) return difference(comparable(record.readText()), wanted, record.name)
        val named = tree.resolve(BUILD_INFO).takeIf { it.isFile }?.let { buildInfoReleases(it.readText()) }.orEmpty()
        if (named.isEmpty()) {
            return if (strict) "it has no $ZIP_FILE_NAME, so nothing says which releases it was built from" else null
        }
        // Only what the file can name. It never says which dav1d a tree holds.
        val names = BUILD_INFO_NAMES.values.map { "value $it=" }
        return difference(named, wanted.filter { line -> names.any(line::startsWith) }.toSet(), BUILD_INFO)
    }

    /**
     * The lines of a bake record that another machine can compare. The digests of the dependency
     * trees are left out, because those trees exist only on the machine that baked them.
     */
    private fun comparable(record: String): Set<String> =
        record.lines().map { it.trimEnd('\r') }.filter { it.isNotBlank() && !DEPENDENCY_TREE.containsMatchIn(it) }.toSet()

    private val DEPENDENCY_TREE = Regex("""^value \w+-tree=""")

    private fun buildInfoReleases(text: String): Set<String> = text.lines().mapNotNull { line ->
        val (label, version, sha256) = BUILD_INFO_RELEASE.find(line.trimEnd('\r'))?.destructured ?: return@mapNotNull null
        BUILD_INFO_NAMES[label]?.let { "value $it=$version@$sha256" }
    }.toSet()

    private fun difference(found: Set<String>, wanted: Set<String>, file: String): String? {
        if (found == wanted) return null
        return buildString {
            append("its $file names other inputs than this checkout pins")
            (wanted - found).sorted().forEach { append("\n    pinned here, but NOT in the tree: ${it.substringAfter(' ')}") }
            (found - wanted).sorted().forEach { append("\n    in the tree, but not pinned here: ${it.substringAfter(' ')}") }
        }
    }
}
