package io.github.yuroyami.kiteffmpeg.buildtools

/**
 * What a JNI library for Linux or Android says about its link (#224, #319): a RELRO segment, immediate
 * binding, a reference to the stack protector, the smallest alignment of its loadable segments and its
 * exported symbols. The release checks read it from each library that ships, because a flag that a
 * build stops passing changes nothing else a test can see.
 */
data class ElfHardening(
    val relro: Boolean,
    val bindNow: Boolean,
    val stackProtector: Boolean,
    val pageAlignment: Long,
    val exports: List<String>,
) {

    /** What is wrong with a JNI library that must run on memory pages of [pageSize] bytes, or empty. */
    fun problems(pageSize: Long): List<String> = buildList {
        if (!relro) add("it lacks a RELRO segment (-z relro)")
        if (!bindNow) add("it lacks immediate binding (-z now)")
        if (!stackProtector) add("it lacks the stack protector (-fstack-protector-strong)")
        if (pageAlignment < pageSize) {
            add("a loadable segment is aligned to 0x${pageAlignment.toString(16)} and not to 0x${pageSize.toString(16)} (-z max-page-size)")
        }
        if (exports != listOf("JNI_OnLoad")) add("it exports ${exports.ifEmpty { listOf("nothing") }} and not JNI_OnLoad alone")
    }

    companion object {
        private const val DT_FLAGS = 30L
        private const val DT_FLAGS_1 = 0x6ffffffbL
        private const val DF_BIND_NOW = 0x8L
        private const val DF_1_NOW = 0x1L

        /** The page size that every desktop system and every 32-bit phone has. */
        const val SMALL_PAGE: Long = 0x1000

        /** The page size of newer 64-bit phones. Google Play asks for it from Android 15 on. */
        const val LARGE_PAGE: Long = 0x4000

        /** Reads [bytes], or throws [BuildFailure] when they are not a little-endian ELF. */
        fun read(bytes: ByteArray): ElfHardening {
            val elf = ElfFile(bytes)
            return ElfHardening(
                relro = elf.segments.any { it.type == ElfFile.PT_GNU_RELRO },
                bindNow = (elf.dynamicValue(DT_FLAGS) ?: 0) and DF_BIND_NOW != 0L || (elf.dynamicValue(DT_FLAGS_1) ?: 0) and DF_1_NOW != 0L,
                stackProtector = elf.contains("__stack_chk_fail"),
                pageAlignment = elf.segments.filter { it.type == ElfFile.PT_LOAD }.minOfOrNull { it.alignment } ?: 0,
                exports = elf.exports(),
            )
        }
    }
}
