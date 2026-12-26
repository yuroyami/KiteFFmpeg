package io.github.yuroyami.kiteffmpeg

/** Says why the pictures that an encoder made do not fit beside the copied ones (#553). */
internal class PartsDiffer(val reason: String) : Exception(reason)

/** Reads the bits of an H.264 or an HEVC unit without its emulation prevention. Fails with [PartsDiffer] past the end. */
internal class BitReader(private val bytes: ByteArray, var at: Int = 0) {
    val size: Int get() = bytes.size * 8

    fun bit(): Int {
        if (at >= size) throw PartsDiffer("a header of the stream is cut off")
        return (bytes[at shr 3].toInt() shr (7 - (at++ and 7))) and 1
    }

    fun flag(): Boolean = bit() == 1

    fun bits(count: Int): Long {
        var value = 0L
        repeat(count) { value = value shl 1 or bit().toLong() }
        return value
    }

    fun skip(count: Int) {
        at = minOf(at + count, size)
    }

    /** `ue(v)` of both specifications. */
    fun unsigned(): Int {
        var zeros = 0
        while (bit() == 0) if (++zeros > 31) throw PartsDiffer("a header of the stream is damaged")
        return ((1L shl zeros) - 1 + bits(zeros)).toInt()
    }

    /** `ue(v)` that the specifications bound to [most]. */
    fun unsigned(most: Int): Int = unsigned().also { if (it !in 0..most) throw PartsDiffer("a header of the stream is damaged") }

    /** `se(v)` of both specifications. */
    fun signed(): Int = unsigned().let { if (it and 1 == 1) (it + 1) / 2 else -(it / 2) }
}

/** Writes what [BitReader] reads. */
internal class BitWriter {
    private var bytes = ByteArray(64)
    private var at = 0

    fun bit(value: Int) {
        if (at shr 3 == bytes.size) bytes = bytes.copyOf(bytes.size * 2)
        if (value != 0) bytes[at shr 3] = (bytes[at shr 3].toInt() or (1 shl (7 - (at and 7)))).toByte()
        at++
    }

    fun flag(value: Boolean): Unit = bit(if (value) 1 else 0)

    fun bits(value: Long, count: Int) {
        for (shift in count - 1 downTo 0) bit((value shr shift and 1).toInt())
    }

    fun unsigned(value: Int) {
        val code = value.toLong() + 1
        val length = 64 - code.countLeadingZeroBits()
        bits(0, length - 1)
        bits(code, length)
    }

    fun signed(value: Int): Unit = unsigned(if (value > 0) 2 * value - 1 else -2 * value)

    /** Copies the bits of [source] from [from] up to [until]. */
    fun copy(source: ByteArray, from: Int, until: Int) {
        var next = from
        if (at and 7 == 0 && from and 7 == 0) {
            val whole = (until - from) shr 3
            while ((at shr 3) + whole > bytes.size) bytes = bytes.copyOf(bytes.size * 2)
            source.copyInto(bytes, at shr 3, from shr 3, (from shr 3) + whole)
            at += whole * 8
            next += whole * 8
        }
        while (next < until) {
            bit((source[next shr 3].toInt() shr (7 - (next and 7))) and 1)
            next++
        }
    }

    /** Fills the byte with ones, as CABAC wants it in front of the data of a slice. */
    fun alignWithOnes() {
        while (at and 7 != 0) bit(1)
    }

    /** Ends a unit with its stop bit. */
    fun stop() {
        bit(1)
        while (at and 7 != 0) bit(0)
    }

    fun toByteArray(): ByteArray {
        check(at and 7 == 0) { "the unit ends inside a byte" }
        return bytes.copyOf(at shr 3)
    }
}

/** This unit without the bytes that keep start codes out of it. */
internal fun ByteArray.withoutEmulation(): ByteArray {
    val out = ByteArray(size)
    var length = 0
    var zeros = 0
    for (byte in this) {
        if (zeros >= 2 && byte == 3.toByte()) {
            zeros = 0
            continue
        }
        out[length++] = byte
        zeros = if (byte == 0.toByte()) zeros + 1 else 0
    }
    return out.copyOf(length)
}

/** This unit with the bytes that keep start codes out of it. */
internal fun ByteArray.withEmulation(): ByteArray {
    val out = ByteArray(size + size / 2 + 1)
    var length = 0
    var zeros = 0
    for (byte in this) {
        if (zeros == 2 && byte in 0..3) {
            out[length++] = 3
            zeros = 0
        }
        out[length++] = byte
        zeros = if (byte == 0.toByte()) zeros + 1 else 0
    }
    // A unit does not end with a zero.
    if (zeros > 0) out[length++] = 3
    return out.copyOf(length)
}

/** Where the stop bit of this unit without emulation prevention lies. */
internal fun ByteArray.stopBit(): Int {
    val last = indexOfLast { it != 0.toByte() }
    if (last < 0) throw PartsDiffer("a unit of the stream is empty")
    return last * 8 + 7 - this[last].countTrailingZeroBits()
}
