package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * What a little-endian ELF shared object needs from the system: the [libraries] of its
 * `DT_NEEDED` entries, the symbol [versions] it asks them for, such as `GLIBC_2.17`, and the [symbols]
 * without which it does not load.
 */
data class ElfDependencies(val libraries: List<String>, val versions: Set<String>, val symbols: List<String>) {

    /** The versions of glibc above [floor], such as "2.17", which a system of that version does not have. */
    fun glibcAbove(floor: String): List<String> = versions.filter { it.startsWith(GLIBC) }
        .filter { compareVersions(it.removePrefix(GLIBC), floor) > 0 }.sorted()

    companion object {
        private const val GLIBC = "GLIBC_"
        private const val DT_NEEDED = 1L
        private const val DT_VERNEED = 0x6ffffffeL
        private const val DT_VERNEEDNUM = 0x6fffffffL

        /** Reads [bytes], or throws [BuildFailure] when they are not a little-endian ELF. */
        fun read(bytes: ByteArray): ElfDependencies {
            val elf = ElfFile(bytes)
            val versions = mutableSetOf<String>()
            var need = elf.dynamicValue(DT_VERNEED)?.let(elf::offsetOf) ?: 0
            repeat(elf.dynamicValue(DT_VERNEEDNUM)?.toInt() ?: 0) {
                var symbol = need + elf.int(need + 8)
                repeat(elf.short(need + 2)) {
                    versions += elf.string(elf.int(symbol + 8).toLong())
                    symbol += elf.int(symbol + 12)
                }
                need += elf.int(need + 12)
            }
            return ElfDependencies(elf.dynamic.filter { it.first == DT_NEEDED }.map { elf.string(it.second) }, versions, elf.strongImports())
        }

        private fun compareVersions(a: String, b: String): Int {
            val (left, right) = listOf(a, b).map { text -> text.split('.').map { it.toIntOrNull() ?: 0 } }
            for (i in 0 until maxOf(left.size, right.size)) {
                val order = (left.getOrElse(i) { 0 }).compareTo(right.getOrElse(i) { 0 })
                if (order != 0) return order
            }
            return 0
        }
    }
}

/** The oldest macOS that a 64-bit Mach-O library accepts, such as "12.0", or null when it names none. */
fun machOMinimumVersion(bytes: ByteArray): String? {
    val file = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    if (bytes.size < 32 || file.getInt(0) != 0xfeedfacf.toInt()) throw BuildFailure("not a 64-bit Mach-O file")
    var command = 32
    repeat(file.getInt(16)) {
        val version = when (file.getInt(command)) {
            0x32 -> file.getInt(command + 12) // LC_BUILD_VERSION: platform, then minos
            0x24 -> file.getInt(command + 8) // LC_VERSION_MIN_MACOSX
            else -> null
        }
        if (version != null) return "${version ushr 16}.${version ushr 8 and 0xff}"
        command += file.getInt(command + 4)
    }
    return null
}
