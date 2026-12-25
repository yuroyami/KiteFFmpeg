package io.github.yuroyami.kiteffmpeg

/**
 * Numbers the frames of a FLAC file made of several others, and describes them (#596). A frame begins with its place
 * in the file, as the number of the frame or of its first sample, and a player goes by it. The frames of joined files
 * differ in length, so all of them get the number of their first sample. The coded sound stays as it is.
 * [first] holds the headers of the first file.
 */
internal class FlacFrames(private val first: ByteArray?) {
    private var samples = 0L
    private var smallest = Int.MAX_VALUE
    private var largest = 0
    private var lastSamples = 0
    private var fewestBytes = Int.MAX_VALUE
    private var mostBytes = 0

    /** [frame] with the place that follows the frames before it, or null when it is no whole frame of FLAC. */
    fun next(frame: ByteArray): ByteArray? {
        val head = headOf(frame) ?: return null
        val number = utf8(samples)
        val numbered = ByteArray(frame.size - head.numberSize + number.size)
        frame.copyInto(numbered, 0, 0, FIXED)
        numbered[1] = (numbered[1].toInt() or 1).toByte()
        number.copyInto(numbered, FIXED)
        frame.copyInto(numbered, FIXED + number.size, FIXED + head.numberSize, frame.size)
        val headEnd = head.size - head.numberSize + number.size
        numbered[headEnd] = crc8(numbered, headEnd).toByte()
        val whole = crc16(numbered, numbered.size - 2)
        numbered[numbered.size - 2] = (whole shr 8).toByte()
        numbered[numbered.size - 1] = whole.toByte()

        // The shortest frame counts without the last one of the file.
        if (lastSamples > 0) smallest = minOf(smallest, lastSamples)
        lastSamples = head.samples
        largest = maxOf(largest, head.samples)
        fewestBytes = minOf(fewestBytes, numbered.size)
        mostBytes = maxOf(mostBytes, numbered.size)
        samples += head.samples
        return numbered
    }

    /** The headers of the first file with what the frames so far add up to, or null when there are none to change. */
    fun headers(): ByteArray? {
        if (first == null || first.size != STREAMINFO || samples == 0L) return null
        val headers = first.copyOf()
        fun put(at: Int, bytes: Int, value: Long) = repeat(bytes) { headers[at + it] = (value shr 8 * (bytes - 1 - it)).toByte() }
        // A short last block of a clip lies inside the file, and the format allows no number below 16.
        put(0, 2, minOf(smallest, largest).coerceAtLeast(16).toLong())
        put(2, 2, largest.coerceAtLeast(16).toLong())
        put(4, 3, if (fewestBytes < 1 shl 24) fewestBytes.toLong() else 0L)
        put(7, 3, if (mostBytes < 1 shl 24) mostBytes.toLong() else 0L)
        // 36 bits, of which the upper four share a byte with the sample format. Zero says that nothing knows the length.
        val length = if (samples < 1L shl 36) samples else 0L
        headers[13] = ((headers[13].toInt() and 0xF0) or (length shr 32).toInt()).toByte()
        put(14, 4, length and 0xFFFFFFFFL)
        // The digest of all the sound, which only a decode could tell.
        headers.fill(0, 18, STREAMINFO)
        return headers
    }

    /** The head of a frame: its [size] without the checksum, how long its number is, and the samples of the frame. */
    private class Head(val size: Int, val numberSize: Int, val samples: Int)

    private fun headOf(frame: ByteArray): Head? {
        fun at(index: Int) = frame[index].toInt() and 0xFF
        if (frame.size < SHORTEST || at(0) != 0xFF || at(1) and 0xFE != 0xF8) return null
        val first = at(FIXED)
        val numberSize = when {
            first < 0x80 -> 1
            first in 0xC0..0xFE -> (first xor 0xFF).countLeadingZeroBits() - 24
            else -> return null
        }
        var end = FIXED + numberSize
        val length = at(2) shr 4
        val rate = at(2) and 0x0F
        val extra = (if (length == 6) 1 else if (length == 7) 2 else 0) + (if (rate == 12) 1 else if (rate == 13 || rate == 14) 2 else 0)
        // Behind the head come its checksum, one byte at least of sound and the checksum of the frame.
        if (frame.size < end + extra + 4) return null
        val samples = when (length) {
            0 -> return null
            1 -> 192
            in 2..5 -> 576 shl (length - 2)
            6 -> at(end) + 1
            7 -> (at(end) shl 8 or at(end + 1)) + 1
            else -> 256 shl (length - 8)
        }
        end += extra
        return if (crc8(frame, end) == at(end)) Head(end, numberSize, samples) else null
    }

    /** [value] as FLAC writes it: as UTF-8 does, and on to seven bytes. */
    private fun utf8(value: Long): ByteArray {
        if (value < 0x80) return byteArrayOf(value.toByte())
        var size = 2
        while (size < 7 && value >= 1L shl (5 * size + 1)) size++
        return ByteArray(size) { at ->
            val bits = (value shr 6 * (size - 1 - at)).toInt()
            (if (at == 0) (0xFF00 shr size and 0xFF) or bits else 0x80 or (bits and 0x3F)).toByte()
        }
    }

    private companion object {
        const val STREAMINFO = 34

        /** The bytes in front of the number. */
        const val FIXED = 4
        const val SHORTEST = 9

        /** The checksums of FLAC, of the polynomials x8+x2+x+1 and x16+x15+x2+1. */
        val table8 = IntArray(256) { start -> (0 until 8).fold(start) { crc, _ -> (crc shl 1 xor (if (crc and 0x80 != 0) 0x07 else 0)) and 0xFF } }
        val table16 = IntArray(256) { start -> (0 until 8).fold(start shl 8) { crc, _ -> (crc shl 1 xor (if (crc and 0x8000 != 0) 0x8005 else 0)) and 0xFFFF } }

        fun crc8(bytes: ByteArray, end: Int): Int {
            var crc = 0
            for (at in 0 until end) crc = table8[crc xor (bytes[at].toInt() and 0xFF)]
            return crc
        }

        fun crc16(bytes: ByteArray, end: Int): Int {
            var crc = 0
            for (at in 0 until end) crc = (crc shl 8 and 0xFFFF) xor table16[(crc shr 8) xor (bytes[at].toInt() and 0xFF)]
            return crc
        }
    }
}
