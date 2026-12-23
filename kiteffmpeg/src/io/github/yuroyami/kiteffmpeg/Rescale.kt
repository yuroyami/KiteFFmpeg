package io.github.yuroyami.kiteffmpeg

/**
 * This time, counted in ticks of [from], in ticks of [to]: `33_333L.rescale(Rational.Tb_us, Rational(1, 30))` is 1.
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
public fun Long.rescale(from: Rational, to: Rational): Long = TODO("#508")
