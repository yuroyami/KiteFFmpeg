package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The parts of a little-endian ELF shared object, 32-bit or 64-bit, that the release checks read. */
internal class ElfFile(private val bytes: ByteArray) {

    /** A program header. [offset] and [fileSize] place it in the file, [address] in memory. */
    class Segment(val type: Int, val offset: Long, val address: Long, val fileSize: Long, val alignment: Long)

    private val elf: ByteBuffer
    private val is64: Boolean

    init {
        val magic = bytes.size >= 52 && bytes[0] == 0x7f.toByte() && String(bytes, 1, 3, Charsets.US_ASCII) == "ELF"
        if (!magic || bytes[4].toInt() !in 1..2 || bytes[5].toInt() != 1) throw BuildFailure("not a little-endian ELF file")
        is64 = bytes[4].toInt() == 2
        elf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    val segments: List<Segment> = run {
        val first = if (is64) long(0x20) else long(0x1c)
        val size = short(if (is64) 0x36 else 0x2a)
        List(short(if (is64) 0x38 else 0x2c)) { index ->
            val at = first.toInt() + index * size
            if (is64) Segment(int(at), long(at + 8), long(at + 16), long(at + 32), long(at + 48))
            else Segment(int(at), long(at + 4), long(at + 8), long(at + 16), long(at + 28))
        }
    }

    /** The tags and values of the dynamic section, up to its end mark. */
    val dynamic: List<Pair<Long, Long>> = run {
        val section = segments.firstOrNull { it.type == PT_DYNAMIC } ?: return@run emptyList()
        val word = if (is64) 8 else 4
        (section.offset.toInt() until (section.offset + section.fileSize).toInt() step 2 * word)
            .map { long(it) to long(it + word) }.takeWhile { it.first != DT_NULL }
    }

    fun dynamicValue(tag: Long): Long? = dynamic.firstOrNull { it.first == tag }?.second

    /** The place in the file of the byte that is loaded at [address]. */
    fun offsetOf(address: Long): Int {
        val segment = segments.firstOrNull { it.type == PT_LOAD && address - it.address in 0 until it.fileSize }
            ?: throw BuildFailure("the ELF file loads nothing at address $address")
        return (address - segment.address + segment.offset).toInt()
    }

    /** The text at [at] in the dynamic string table. */
    fun string(at: Long): String {
        val strings = dynamicValue(DT_STRTAB) ?: throw BuildFailure("the ELF file has no dynamic string table")
        val from = offsetOf(strings) + at.toInt()
        return String(bytes, from, (from until bytes.size).first { bytes[it] == 0.toByte() } - from, Charsets.US_ASCII)
    }

    /** The names that other libraries can link: the defined symbols of the dynamic symbol table, sorted. */
    fun exports(): List<String> {
        val table = offsetOf(dynamicValue(DT_SYMTAB) ?: return emptyList())
        val size = if (is64) 24 else 16
        return List(symbolCount()) { table + it * size }.filter { symbol ->
            val binding = bytes[symbol + if (is64) 4 else 12].toInt() and 0xff ushr 4
            val visibility = bytes[symbol + if (is64) 5 else 13].toInt() and 3
            binding != STB_LOCAL && visibility !in STV_INTERNAL..STV_HIDDEN && short(symbol + if (is64) 6 else 14) != SHN_UNDEF
        }.map { string(int(it).toLong() and 0xffffffffL) }.sorted()
    }

    /** The names that this file cannot do without: the undefined symbols of the dynamic symbol table that are not weak, sorted. */
    fun strongImports(): List<String> {
        val table = offsetOf(dynamicValue(DT_SYMTAB) ?: return emptyList())
        val size = if (is64) 24 else 16
        return List(symbolCount()) { table + it * size }.filter { symbol ->
            bytes[symbol + if (is64) 4 else 12].toInt() and 0xff ushr 4 == STB_GLOBAL && short(symbol + if (is64) 6 else 14) == SHN_UNDEF
        }.map { string(int(it).toLong() and 0xffffffffL) }.sorted()
    }

    /** No field gives the size of the dynamic symbol table. Either hash table says how many symbols it covers. */
    private fun symbolCount(): Int {
        dynamicValue(DT_HASH)?.let { return int(offsetOf(it) + 4) }
        val hash = offsetOf(dynamicValue(DT_GNU_HASH) ?: throw BuildFailure("the ELF file has no symbol hash table"))
        val buckets = int(hash)
        val firstHashed = int(hash + 4)
        val bloom = int(hash + 8) * (if (is64) 8 else 4)
        val chains = hash + 16 + bloom + buckets * 4
        var last = List(buckets) { int(hash + 16 + bloom + it * 4) }.maxOrNull() ?: 0
        if (last < firstHashed) return firstHashed
        while (int(chains + (last - firstHashed) * 4) and 1 == 0) last++
        return last + 1
    }

    fun contains(text: String): Boolean {
        val needle = text.toByteArray()
        return (0..bytes.size - needle.size).any { start -> needle.indices.all { bytes[start + it] == needle[it] } }
    }

    fun int(at: Int): Int = elf.getInt(at)
    fun short(at: Int): Int = elf.getShort(at).toInt() and 0xffff

    /** An address, an offset or a size: 8 bytes in a 64-bit file, 4 in a 32-bit one. */
    private fun long(at: Int): Long = if (is64) elf.getLong(at) else elf.getInt(at).toLong() and 0xffffffffL

    companion object {
        const val PT_LOAD = 1
        const val PT_DYNAMIC = 2
        const val PT_GNU_RELRO = 0x6474e552
        private const val DT_NULL = 0L
        private const val DT_HASH = 4L
        private const val DT_STRTAB = 5L
        private const val DT_SYMTAB = 6L
        private const val DT_GNU_HASH = 0x6ffffef5L
        private const val STB_LOCAL = 0
        private const val STB_GLOBAL = 1
        private const val STV_INTERNAL = 1
        private const val STV_HIDDEN = 2
        private const val SHN_UNDEF = 0
    }
}
