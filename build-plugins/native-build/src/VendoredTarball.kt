package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.security.MessageDigest

/**
 * A source this repository compiles from a release tarball under `vendor/`: the library, its
 * version, where upstream publishes the file and the SHA-256 the file had when it was pinned.
 *
 * LAME has no git repository to pin a commit in, and the git tree of libopus lacks the generated
 * DNN data files that its meson build lists even when the DNN features are off. So both build from
 * their release tarballs, and the digest does the work that the commit does for a checkout (#220).
 */
data class PinnedTarball(val name: String, val version: String, val url: String, val sha256: String) {
    init {
        require(SHA256.matches(sha256)) { "$name's pinned SHA-256 must be 64 lower-case hex digits, not '$sha256'" }
    }

    /** The file name upstream gives the tarball, which is also its name under `vendor/<name>/`. */
    val fileName: String get() = url.substringAfterLast('/')

    /** The command that fetches this tarball to [path], quoted for a POSIX shell. */
    fun downloadCommand(path: String): String = "curl -fL -o ${shellQuoted(path)} $url"

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}

/** Proves that a vendored tarball is the pinned file, and unpacks it. */
object VendoredTarball {

    /** Refuses unless [file] exists and has [tarball]'s SHA-256. */
    fun requirePinned(file: File, tarball: PinnedTarball) {
        val path = file.absolutePath
        if (!file.isFile) {
            throw BuildFailure(
                "The ${tarball.name} ${tarball.version} source is not at $path. Fetch the pinned release:\n" +
                    "  mkdir -p ${shellQuoted(file.parentFile.absolutePath)} && ${tarball.downloadCommand(path)}",
            )
        }
        val found = sha256(file)
        if (found != tarball.sha256) {
            throw BuildFailure(
                "$path is not the ${tarball.name} ${tarball.version} release this repository pins.\n" +
                    "  pinned SHA-256: ${tarball.sha256}\n" +
                    "  found SHA-256:  $found\n" +
                    "Delete it and fetch the pinned release:\n" +
                    "  ${tarball.downloadCommand(path)}",
            )
        }
    }

    /** Unpacks [file], gzip or bzip2, into [into] without the release's top folder. */
    fun extract(file: File, into: File) {
        into.mkdirs()
        val process = ProcessBuilder("tar", if (file.name.endsWith(".bz2")) "-xjf" else "-xzf", file.absolutePath, "-C", into.absolutePath, "--strip-components=1")
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        if (process.waitFor() != 0) throw BuildFailure("tar could not unpack $file: $output")
    }

    /** Names the [staticPkgConfig] rule in the bake stamps, so a change to the rule bakes again. */
    const val STATIC_PKG_CONFIG: String = "pkg-config: relative prefix, Libs.private on Libs"

    /**
     * The .pc file of a static library, as FFmpeg's configure needs it: a prefix relative to the file,
     * and the Libs.private flags on the Libs line, because configure asks pkg-config without --static.
     */
    fun staticPkgConfig(text: String): String {
        val multiline = setOf(RegexOption.MULTILINE)
        val private = Regex("^Libs\\.private:(.*)$", multiline).find(text)?.groupValues?.get(1).orEmpty()
        return text
            .replace(Regex("^prefix=.*$", multiline)) { "prefix=\${pcfiledir}/../.." }
            .replace(Regex("^Libs:(.*)$", multiline)) { line ->
                val flags = "${line.groupValues[1]} $private".split(Regex("\\s+")).filter { it.isNotEmpty() }.distinct()
                "Libs: ${flags.joinToString(" ")}"
            }
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
