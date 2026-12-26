package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Where [fakeElf] is loaded, so an address is never an offset in the file. */
private const val ADDRESS = 0x100000L

/**
 * A small ELF shared object with what the release checks read. It needs the libraries [needed], asks
 * the first of them for [versions], and defines [exports]. The defaults make a right JNI library.
 */
internal fun fakeElf(
    is64: Boolean = true,
    needed: List<String> = listOf("libc.so.6"),
    versions: List<String> = emptyList(),
    exports: List<String> = listOf("JNI_OnLoad"),
    alignment: Long = 0x4000,
    relro: Boolean = true,
    flags: Long = 0x8,
    flags1: Long = 0,
    stackProtector: Boolean = true,
    imported: String = "memcpy",
    weakImport: Boolean = false,
): ByteArray {
    // An undefined symbol and a hidden one stand first, as a linker puts what it does not export.
    val symbols = listOf(imported, "hidden") + exports
    val names = needed + versions + symbols + if (stackProtector) listOf("__stack_chk_fail") else emptyList()
    val nameAt = names.runningFold(1) { offset, name -> offset + name.length + 1 }
    val strings = byteArrayOf(0) + names.joinToString("") { "$it\u0000" }.toByteArray()

    val word = if (is64) 8 else 4
    val headerSize = if (is64) 64 else 52
    val segmentSize = if (is64) 56 else 32
    val symbolSize = if (is64) 24 else 16
    val dynamic = headerSize + 3 * segmentSize
    val need = dynamic + (needed.size + 8) * 2 * word
    val symbolTable = need + 16 + versions.size * 16
    val hash = symbolTable + (symbols.size + 1) * symbolSize
    val stringTable = hash + 16 + word + 4 + exports.size * 4
    val bytes = ByteArray(stringTable + strings.size)
    val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun word(at: Int, value: Long) { if (is64) b.putLong(at, value) else b.putInt(at, value.toInt()) }

    byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), if (is64) 2 else 1, 1).copyInto(bytes)
    word(if (is64) 0x20 else 0x1c, headerSize.toLong())
    b.putShort(if (is64) 0x36 else 0x2a, segmentSize.toShort())
    b.putShort(if (is64) 0x38 else 0x2c, 3)
    fun segment(index: Int, type: Int, offset: Int, size: Int, align: Long) {
        val at = headerSize + index * segmentSize
        b.putInt(at, type)
        // Offset, address, physical address, size in the file and in memory. A 64-bit header has its flags before them.
        listOf(offset.toLong(), ADDRESS + offset, 0L, size.toLong(), size.toLong())
            .forEachIndexed { i, value -> word(at + word + i * word, value) }
        word(at + segmentSize - word, align)
    }
    val entries = needed.indices.map { 1L to nameAt[it].toLong() } + listOf(
        5L to ADDRESS + stringTable, 6L to ADDRESS + symbolTable, 0x6ffffef5L to ADDRESS + hash,
        0x6ffffffeL to ADDRESS + need, 0x6fffffffL to if (versions.isEmpty()) 0L else 1L,
        30L to flags, 0x6ffffffbL to flags1, 0L to 0L,
    )
    segment(0, 1, 0, bytes.size, alignment)
    segment(1, 2, dynamic, entries.size * 2 * word, word.toLong())
    segment(2, if (relro) 0x6474e552 else 0, dynamic, 16, 1)
    entries.forEachIndexed { i, (tag, value) -> word(dynamic + i * 2 * word, tag); word(dynamic + (i * 2 + 1) * word, value) }

    b.putShort(need, 1); b.putShort(need + 2, versions.size.toShort()); b.putInt(need + 4, nameAt[0]); b.putInt(need + 8, 16)
    versions.indices.forEach { b.putInt(need + 16 + it * 16 + 8, nameAt[needed.size + it]); b.putInt(need + 16 + it * 16 + 12, 16) }

    symbols.indices.forEach { i ->
        val at = symbolTable + (i + 1) * symbolSize
        b.putInt(at, nameAt[needed.size + versions.size + i])
        bytes[at + if (is64) 4 else 12] = if (i == 0 && weakImport) 0x22 else 0x12 // a function, global or weak
        bytes[at + if (is64) 5 else 13] = if (symbols[i] == "hidden") 2 else 0
        b.putShort(at + if (is64) 6 else 14, if (i == 0) 0 else 1)
    }
    // A GNU hash table with one bucket. It covers the exports, and the lowest bit ends the chain.
    b.putInt(hash, 1); b.putInt(hash + 4, symbols.size - exports.size + 1); b.putInt(hash + 8, 1)
    b.putInt(hash + 16 + word, if (exports.isEmpty()) 0 else symbols.size - exports.size + 1)
    exports.indices.forEach { b.putInt(hash + 16 + word + 4 + it * 4, if (it == exports.lastIndex) 1 else 0) }
    strings.copyInto(bytes, stringTable)
    return bytes
}
