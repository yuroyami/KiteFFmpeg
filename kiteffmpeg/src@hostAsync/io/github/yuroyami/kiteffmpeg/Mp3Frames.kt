package io.github.yuroyami.kiteffmpeg

private val MPEG1_RATES = listOf(
    listOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448),
    listOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384),
    listOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320),
)
private val MPEG2_RATES = listOf(
    listOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256),
    listOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160),
)
private val SAMPLE_RATES = listOf(44_100, 48_000, 32_000)

/** The length of the MPEG audio frame that [header] starts, or 0 when it starts none. */
private fun mpegFrameSize(header: ByteArray): Int {
    if (header.size < 4 || header.unsigned(0) != 0xFF || header.unsigned(1) and 0xE0 != 0xE0) return 0
    val version = header.unsigned(1) shr 3 and 3
    val layer = 4 - (header.unsigned(1) shr 1 and 3)
    val rateIndex = header.unsigned(2) shr 4
    val sampleRate = SAMPLE_RATES.getOrNull(header.unsigned(2) shr 2 and 3) ?: return 0
    // Version 1 and layer 4 do not exist. Index 0 is a rate that the header does not state, and 15 is none.
    if (version == 1 || layer == 4 || rateIndex == 0 || rateIndex == 15) return 0
    val isFirst = version == 3
    val rate = 1000 * if (isFirst) MPEG1_RATES[layer - 1][rateIndex] else MPEG2_RATES[if (layer == 1) 0 else 1][rateIndex]
    val rateOfFile = sampleRate shr when (version) { 3 -> 0; 2 -> 1; else -> 2 }
    val padding = header.unsigned(2) shr 1 and 1
    return when {
        layer == 1 -> (12 * rate / rateOfFile + padding) * 4
        layer == 3 && !isFirst -> 72 * rate / rateOfFile + padding
        else -> 144 * rate / rateOfFile + padding
    }
}

/**
 * Whether MPEG audio starts the file, behind zeros at most. Two bytes look like a frame in other files too, such as the mark
 * at the start of a UTF-16 text, so a second frame has to follow where the first one ends (#550).
 */
internal fun startsWithMp3(file: TagBytes): Boolean {
    val start = file.peek(0, 1 shl 16)
    val first = start.indexOfFirst { it != 0.toByte() }
    if (first < 0) return false
    val header = file.peek(first.toLong(), 4)
    val size = mpegFrameSize(header)
    val next = file.peek(first.toLong() + size, 4)
    if (size == 0 || mpegFrameSize(next) == 0) return false
    // The version, the layer and the sample rate stay the same in one file.
    return header.unsigned(1) and 0xFE == next.unsigned(1) and 0xFE && header.unsigned(2) and 0x0C == next.unsigned(2) and 0x0C
}
