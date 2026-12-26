package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * Reads the member names of an `ar` archive in the GNU and the BSD layouts, so a bake can check what
 * a third-party build compiled. A configure that silently loses its SIMD still links, so the check
 * reads the archive instead of the build log (#219).
 */
internal object ArchiveMembers {

    /** The object names in [archive], without the symbol tables and the long-name table. */
    fun names(archive: File): List<String> = members(archive).map { it.first }

    /** The name and the bytes of each object in [archive]. */
    private fun members(archive: File): List<Pair<String, ByteArray>> {
        val bytes = archive.readBytes()
        if (bytes.size < MAGIC.length || String(bytes, 0, MAGIC.length, Charsets.ISO_8859_1) != MAGIC) {
            throw BuildFailure("$archive is not an ar archive.")
        }
        val members = mutableListOf<Pair<String, ByteArray>>()
        var longNames = ""
        var at = MAGIC.length
        while (at + HEADER <= bytes.size) {
            val raw = String(bytes, at, 16, Charsets.ISO_8859_1).trimEnd()
            val size = String(bytes, at + 48, 10, Charsets.ISO_8859_1).trim().toIntOrNull()
                ?: throw BuildFailure("$archive has a member header with no size at byte $at.")
            val data = at + HEADER
            fun add(name: String, from: Int = data) { members += name to bytes.copyOfRange(from, data + size) }
            when {
                raw == "//" -> longNames = String(bytes, data, size, Charsets.ISO_8859_1)
                raw == "/" || raw == "/SYM64/" || raw.startsWith("__.SYMDEF") -> Unit
                // BSD: the name follows the header and counts toward the member size.
                raw.startsWith("#1/") -> {
                    val length = raw.removePrefix("#1/").toInt()
                    val name = String(bytes, data, length, Charsets.ISO_8859_1).trimEnd('\u0000')
                    if (!name.startsWith("__.SYMDEF")) add(name, data + length)
                }
                // GNU: an offset into the long-name table, each name ending in "/\n".
                raw.startsWith("/") -> {
                    val offset = raw.removePrefix("/").toInt()
                    add(longNames.substring(offset).substringBefore('\n').removeSuffix("/"))
                }
                else -> add(raw.removeSuffix("/"))
            }
            at = data + size + (size and 1)
        }
        return members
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

    /** Refuses the Windows [archive] when an object in it calls a function whose name holds [fragment]. */
    fun refuseWindowsCalls(archive: File, fragment: String, reason: String) {
        val found = members(archive).flatMap { (name, coff) ->
            undefinedCoffSymbols(coff, "$name in ${archive.name}").filter { fragment in it }.map { "$it from $name" }
        }
        if (found.isNotEmpty()) throw BuildFailure("$reason: ${found.take(5).joinToString()} in ${archive.name}.")
    }

    /** The symbols that the x64 COFF object [coff] needs from elsewhere. Its symbol table has 18 bytes for each. */
    private fun undefinedCoffSymbols(coff: ByteArray, what: String): List<String> {
        fun u16(at: Int) = (coff[at].toInt() and 0xff) or ((coff[at + 1].toInt() and 0xff) shl 8)
        fun u32(at: Int) = u16(at) or (u16(at + 2) shl 16)
        fun text(at: Int, longest: Int) = String(coff, at, (0 until longest).firstOrNull { coff[at + it] == 0.toByte() } ?: longest, Charsets.ISO_8859_1)
        if (coff.size < 20 || u16(0) != COFF_X64) throw BuildFailure("$what is not an object for Windows x64.")
        val table = u32(8)
        val count = u32(12)
        val strings = table + count * COFF_SYMBOL
        val found = mutableListOf<String>()
        var index = 0
        while (index < count) {
            val at = table + index * COFF_SYMBOL
            // Section 0 with the value 0 is an external name without a home. Any other value is the size of a common one.
            if (u16(at + 12) == 0 && u32(at + 8) == 0 && coff[at + 16].toInt() == COFF_EXTERNAL) {
                found += if (u32(at) == 0) text(strings + u32(at + 4), coff.size - strings - u32(at + 4)) else text(at, 8)
            }
            index += 1 + (coff[at + 17].toInt() and 0xff)
        }
        return found
    }

    private const val COFF_X64 = 0x8664
    private const val COFF_SYMBOL = 18
    private const val COFF_EXTERNAL = 2

    private const val MAGIC = "!<arch>\n"
    private const val HEADER = 60
}

/** Whether these bytes hold [text] anywhere. */
internal fun ByteArray.holds(text: String): Boolean {
    val wanted = text.toByteArray()
    return (0..size - wanted.size).any { at -> this[at] == wanted[0] && wanted.indices.all { this[at + it] == wanted[it] } }
}
