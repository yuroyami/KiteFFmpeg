package io.github.yuroyami.kiteffmpeg

/**
 * This time, counted in ticks of [from], in ticks of [to]: `33_333L.rescale(Rational.Microseconds, Rational(1, 30))` is 1.
 *
 * It rounds to the nearest tick and a half away from zero, as FFmpeg's `av_rescale_q` does, so frame times
 * that a container rounded come out on the frame that they belong to. [Rational.times] rounds toward zero and
 * would give two of them the same tick. The product has 128 bits, so it does not overflow on the way.
 * [FrameInfo.NOPTS] stays [FrameInfo.NOPTS].
 *
 * @throws IllegalArgumentException when [to] is zero
 * @throws ArithmeticException when the result does not fit a Long
 */
@Throws(IllegalArgumentException::class, ArithmeticException::class)
public fun Long.rescale(from: Rational, to: Rational): Long {
    require(to.num != 0) { "a time base of zero has no ticks" }
    if (this == FrameInfo.NOPTS || this == 0L || from.num == 0) return if (this == FrameInfo.NOPTS) this else 0L
    // this * num / den, where both fit a Long because each is a product of two 32-bit numbers.
    val num = from.num.toLong() * to.den
    val den = from.den.toLong() * to.num
    val negative = (this < 0) != ((num < 0) != (den < 0))
    val magnitude = divideRounded(magnitudeOf(this), magnitudeOf(num), magnitudeOf(den))
    val limit = Long.MAX_VALUE.toULong() + if (negative) 1uL else 0uL
    if (magnitude == null || magnitude > limit) throw ArithmeticException("$this ticks of $from do not fit a Long as ticks of $to")
    return if (negative) -magnitude.toLong() else magnitude.toLong()
}

private fun magnitudeOf(value: Long): ULong = if (value < 0) (-value).toULong() else value.toULong()

/** [a] * [b] / [c], rounded to the nearest with a half up, or null when it does not fit. [c] is below 2^63. */
private fun divideRounded(a: ULong, b: ULong, c: ULong): ULong? {
    val low32 = 0xFFFF_FFFFuL
    // The product as two halves of 64 bits, from the four products of 32-bit parts.
    val lowLow = (a and low32) * (b and low32)
    val middle = (a and low32) * (b shr 32) + (lowLow shr 32)
    val middle2 = (a shr 32) * (b and low32) + (middle and low32)
    var high = (a shr 32) * (b shr 32) + (middle shr 32) + (middle2 shr 32)
    var low = (middle2 shl 32) or (lowLow and low32)
    val half = c shr 1
    low += half
    if (low < half) high++
    if (high >= c) return null
    var quotient = 0uL
    for (bit in 63 downTo 0) {
        high = (high shl 1) or ((low shr bit) and 1uL)
        quotient = quotient shl 1
        if (high >= c) {
            high -= c
            quotient++
        }
    }
    return quotient
}
