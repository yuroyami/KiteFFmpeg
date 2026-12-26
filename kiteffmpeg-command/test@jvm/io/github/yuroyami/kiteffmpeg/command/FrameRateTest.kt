package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.Rational
import kotlin.test.Test
import kotlin.test.assertEquals

/** The frame rates that a command can state, as exact as ffmpeg takes them. */
class FrameRateTest {
    @Test
    fun aRateIsNotRounded() {
        for ((text, rate) in listOf(
            "25" to Rational(25, 1), "2.0" to Rational(2, 1), "5.0" to Rational(5, 1), "12.5" to Rational(25, 2), "0.0004" to Rational(1, 2500),
            "30000/1001" to Rational(30_000, 1001), "30000/1001.0" to Rational(30_000, 1001), "24/1.001" to Rational(24_000, 1001),
            "1/2.5" to Rational(2, 5), "1/0.5" to Rational(2, 1), "1/1.5" to Rational(2, 3), "50/1.5" to Rational(100, 3), "1/30.0" to Rational(1, 30),
            "1e1/2" to Rational(5, 1), "1 / 2" to Rational(1, 2), ".5" to Rational(1, 2),
        )) assertEquals(rate, rateOrNull(text), text)
    }

    @Test
    fun theRatesOfNtscGetTheirFraction() {
        for ((text, whole) in listOf("23.976" to 24, "23.98" to 24, "29.97" to 30, "59.94" to 60, "14.985" to 15)) {
            assertEquals(Rational(whole * 1000, 1001), rateOrNull(text), text)
        }
    }

    @Test
    fun whatIsNoRateIsRefused() {
        for (text in listOf("", ".", "0", "0/1", "1/0", "1/0.0", "-5", "1/-2.5", "NaN", "1/2/3", "many", "0x10")) assertEquals(null, rateOrNull(text), text)
    }
}
