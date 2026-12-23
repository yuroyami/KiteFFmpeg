package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * Reads the member names of an `ar` archive in the GNU and the BSD layouts, so a bake can check what
 * a third-party build compiled. A configure that silently loses its SIMD still links, so the check
 * reads the archive instead of the build log (#219).
 */
internal object ArchiveMembers {

    /** The object names in [archive], without the symbol tables and the long-name table. */
    fun names(archive: File): List<String> {
        val bytes = archive.readBytes()
        if (bytes.size < MAGIC.length || String(bytes, 0, MAGIC.length, Charsets.ISO_8859_1) != MAGIC) {
            throw BuildFailure("$archive is not an ar archive.")
        }
        val names = mutableListOf<String>()
        var longNames = ""
        var at = MAGIC.length
        while (at + HEADER <= bytes.size) {
            val raw = String(bytes, at, 16, Charsets.ISO_8859_1).trimEnd()
            val size = String(bytes, at + 48, 10, Charsets.ISO_8859_1).trim().toIntOrNull()
                ?: throw BuildFailure("$archive has a member header with no size at byte $at.")
            val data = at + HEADER
            when {
                raw == "//" -> longNames = String(bytes, data, size, Charsets.ISO_8859_1)
                raw == "/" || raw == "/SYM64/" || raw.startsWith("__.SYMDEF") -> Unit
                // BSD: the name follows the header and counts toward the member size.
                raw.startsWith("#1/") -> {
                    val length = raw.removePrefix("#1/").toInt()
                    val name = String(bytes, data, length, Charsets.ISO_8859_1).trimEnd('\u0000')
                    if (!name.startsWith("__.SYMDEF")) names += name
                }
                // GNU: an offset into the long-name table, each name ending in "/\n".
                raw.startsWith("/") -> {
                    val offset = raw.removePrefix("/").toInt()
                    names += longNames.substring(offset).substringBefore('\n').removeSuffix("/")
                }
                else -> names += raw.removeSuffix("/")
            }
            at = data + size + (size and 1)
        }
        return names
    }

    /** The member-name fragment that the SIMD code of [target] carries: AVX2 on x86, Neon on Arm. */
    fun simdFragment(target: TargetTriple): String =
        if (target == TargetTriple.MacosArm64 || target == TargetTriple.LinuxArm64) "neon" else "avx2"

    /** Refuses [archive] when no member holds the SIMD code of [target]. */
    fun requireSimd(archive: File, target: TargetTriple, library: String) {
        val fragment = simdFragment(target)
        if (names(archive).none { fragment in it.lowercase() }) {
            throw BuildFailure(
                "$library for ${target.dirName} has no $fragment objects in ${archive.name}, so its " +
                    "configure lost the SIMD code. Read the configure log of the bake.",
            )
        }
    }

    /** Refuses [archive] when a member name holds [fragment]. */
    fun refuse(archive: File, fragment: String, reason: String) {
        val found = names(archive).filter { fragment in it.lowercase() }
        if (found.isNotEmpty()) throw BuildFailure("$reason: ${found.take(5).joinToString()} in ${archive.name}.")
    }

    /**
     * Refuses [archive] when none of its objects calls the stack protector although [target] builds
     * with one. The release check of the linked library cannot see this, because one hardened archive
     * is enough to satisfy it (#314).
     */
    fun requireStackProtector(archive: File, target: TargetTriple) {
        if (target.hardeningFlags.isEmpty() || archive.readBytes().holds("__stack_chk_fail")) return
        throw BuildFailure(
            "No object in ${archive.name} for ${target.dirName} uses the stack protector, so its build " +
                "did not take ${CompileKiteFFmpegCTask.STACK_PROTECTOR}.",
        )
    }

    private const val MAGIC = "!<arch>\n"
    private const val HEADER = 60
}

/** Whether these bytes hold [text] anywhere. */
internal fun ByteArray.holds(text: String): Boolean {
    val wanted = text.toByteArray()
    return (0..size - wanted.size).any { at -> this[at] == wanted[0] && wanted.indices.all { this[at + it] == wanted[it] } }
}
