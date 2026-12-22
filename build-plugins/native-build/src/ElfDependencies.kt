package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * What a 64-bit little-endian ELF shared object needs from the system: the [libraries] of its
 * `DT_NEEDED` entries, and the symbol [versions] it asks them for, such as `GLIBC_2.17`.
 */
data class ElfDependencies(val libraries: List<String>, val versions: Set<String>) {

    /** The versions of glibc above [floor], such as "2.17", which a system of that version does not have. */
    fun glibcAbove(floor: String): List<String> = versions.filter { it.startsWith(GLIBC) }
        .filter { compareVersions(it.removePrefix(GLIBC), floor) > 0 }.sorted()

    companion object {
        private const val GLIBC = "GLIBC_"
        private const val PT_LOAD = 1
        private const val PT_DYNAMIC = 2
        private const val DT_NULL = 0L
        private const val DT_NEEDED = 1L
        private const val DT_STRTAB = 5L
        private const val DT_VERNEED = 0x6ffffffeL
        private const val DT_VERNEEDNUM = 0x6fffffffL

        /** Reads [bytes], or throws [BuildFailure] when they are not a 64-bit little-endian ELF. */
        fun read(bytes: ByteArray): ElfDependencies {
            val elf = ElfHardening.open(bytes)
            val headers = ElfHardening.programHeaders(elf)

            /** The place in the file of the byte that is loaded at [address]. */
            fun offsetOf(address: Long): Int {
                val segment = headers.firstOrNull { header ->
                    elf.getInt(header) == PT_LOAD && address - elf.getLong(header + 0x10) in 0 until elf.getLong(header + 0x20)
                } ?: throw BuildFailure("the ELF file loads nothing at address $address")
                return (address - elf.getLong(segment + 0x10) + elf.getLong(segment + 0x08)).toInt()
            }

            val dynamic = headers.firstOrNull { elf.getInt(it) == PT_DYNAMIC } ?: return ElfDependencies(emptyList(), emptySet())
            val start = elf.getLong(dynamic + 0x08).toInt()
            val entries = (start until start + elf.getLong(dynamic + 0x20).toInt() step 16)
                .map { elf.getLong(it) to elf.getLong(it + 8) }.takeWhile { it.first != DT_NULL }
            val values = entries.toMap()
            val strings = values[DT_STRTAB]?.let(::offsetOf) ?: return ElfDependencies(emptyList(), emptySet())
            fun string(at: Long): String {
                val from = strings + at.toInt()
                return String(bytes, from, (from until bytes.size).first { bytes[it] == 0.toByte() } - from, Charsets.US_ASCII)
            }

            val versions = mutableSetOf<String>()
            var need = values[DT_VERNEED]?.let(::offsetOf) ?: 0
            repeat(values[DT_VERNEEDNUM]?.toInt() ?: 0) {
                var symbol = need + elf.getInt(need + 8)
                repeat(elf.getShort(need + 2).toInt() and 0xffff) {
                    versions += string(elf.getInt(symbol + 8).toLong())
                    symbol += elf.getInt(symbol + 12)
                }
                need += elf.getInt(need + 12)
            }
            return ElfDependencies(entries.filter { it.first == DT_NEEDED }.map { string(it.second) }, versions)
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
