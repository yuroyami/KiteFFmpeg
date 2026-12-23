package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Times that a container rounded go back to the frame that they belong to (#508). */
class RescaleTest {
    private val rates = listOf(
        Rational.Fps24, Rational.Fps25, Rational.Fps30, Rational.Fps60, Rational.Fps2997, Rational.Fps2398,
    )

    @Test
    fun threeHundredFrameTimesGiveEachFrameItsOwnTick() {
        val units = listOf(Rational.Microseconds, Rational(1, 1000), Rational(1, 90_000))
        for (rate in rates) for (unit in units) {
            // The nearest tick of the unit, or the one before it, as a container that cuts off writes it.
            val ticksPerFrame = unit.den.toDouble() * rate.den / rate.num
            for (rounding in listOf(0.0, 0.5)) {
                val times = List(300) { (it * ticksPerFrame + rounding).toLong() }
                assertEquals(List(300) { it.toLong() }, times.map { it.rescale(unit, rate.inverse) }, "$rate in $unit")
            }
        }
    }

    @Test
    fun aHalfGoesAwayFromZeroOnBothSides() {
        val halves = Rational(1, 2)
        val whole = Rational(1, 1)
        assertEquals(listOf(-2L, -1L, -1L, 0L, 1L, 1L, 2L), (-3L..3L).map { it.rescale(halves, whole) })
    }

    @Test
    fun aLargeTimeDoesNotOverflowOnTheWay() {
        val value = 4_000_000_000_000_000_000L
        assertEquals(value, value.rescale(Rational(1, 90_000), Rational(1, 90_000)))
        assertEquals(value / 3, value.rescale(Rational(1, 90_000), Rational(1, 30_000)))
        assertEquals(Long.MAX_VALUE, Long.MAX_VALUE.rescale(Rational.Microseconds, Rational.Microseconds))
        assertEquals(-Long.MAX_VALUE, (-Long.MAX_VALUE).rescale(Rational.Microseconds, Rational.Microseconds))
        assertEquals(-3_600_000_000L, (-324_000_000L).rescale(Rational(1, 90_000), Rational.Microseconds))
    }

    @Test
    fun whatHasNoAnswerIsRefusedAndAMissingTimeStaysMissing() {
        assertFailsWith<ArithmeticException> { Long.MAX_VALUE.rescale(Rational(1, 1), Rational.Microseconds) }
        assertFailsWith<IllegalArgumentException> { 1L.rescale(Rational.Microseconds, Rational.Zero) }
        assertEquals(FrameInfo.NOPTS, FrameInfo.NOPTS.rescale(Rational.Microseconds, Rational(1, 30)))
        assertEquals(0L, 5L.rescale(Rational.Zero, Rational.Microseconds))
    }
}
