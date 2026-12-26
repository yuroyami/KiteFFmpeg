package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.CodecId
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
            // A program writes a third like this.
            "0.3333333333333333" to Rational(1, 3), "8.333333333333334" to Rational(25, 3), "1/0.3333333333333333" to Rational(3, 1), "25.00000000" to Rational(25, 1),
            "24000.000000/1001.000000" to Rational(24_000, 1001), "29.9999" to Rational(299_999, 10_000),
            "90000" to Rational(90_000, 1), "120000/1001" to Rational(120_000, 1001),
        )) assertEquals(rate, rateOrNull(text), text)
    }

    @Test
    fun mpeg4GetsARateThatItsTimeBaseHolds() {
        for ((text, rate) in listOf("29.9999" to Rational(30, 1), "24.9999" to Rational(25, 1), "10000000/333333" to Rational(30, 1), "30000/1001" to Rational(30_000, 1001))) {
            assertEquals(rate, rateFor(CodecId.Mpeg4, checkNotNull(rateOrNull(text))), text)
        }
        assertEquals(Rational(120_000, 1001), rateFor(CodecId.H264, Rational(120_000, 1001)))
    }

    @Test
    fun theRatesOfNtscGetTheirFraction() {
        for ((text, whole) in listOf("23.976" to 24, "23.98" to 24, "29.97" to 30, "59.94" to 60, "14.985" to 15)) {
            assertEquals(Rational(whole * 1000, 1001), rateOrNull(text), text)
        }
    }

    @Test
    fun whatIsNoRateIsRefused() {
        for (text in listOf("", ".", "0", "0/1", "1/0", "1/0.0", "-5", "1/-2.5", "NaN", "1/2/3", "many", "0x10", "10f", "100000000")) assertEquals(null, rateOrNull(text), text)
    }
}
