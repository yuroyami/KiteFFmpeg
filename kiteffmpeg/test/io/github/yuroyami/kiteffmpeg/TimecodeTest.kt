package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimecodeTest {
    private val ntsc = Rational.Fps2997

    /** SMPTE ST 12-1: the first two numbers of each minute are skipped, except in every tenth minute. */
    @Test
    fun aDropFrameHourSkipsTheNumbersOfTheStandard() {
        for ((rate, count) in listOf(ntsc to 30, Rational.Fps5994 to 60)) {
            var number = 0L
            for (minute in 0 until 61) for (second in 0 until 60) for (frame in 0 until count) {
                if (second == 0 && frame < count / 15 && minute % 10 != 0) {
                    assertFailsWith<IllegalArgumentException> { Timecode.of(minute / 60, minute % 60, 0, frame, rate, dropFrame = true) }
                    continue
                }
                val timecode = Timecode.ofFrame(number, rate, dropFrame = true)
                val said = listOf(timecode.hours, timecode.minutes, timecode.seconds, timecode.frames)
                if (said != listOf(minute / 60, minute % 60, second, frame)) error("picture $number is $timecode, not at $minute:$second:$frame")
                if (Timecode.of(minute / 60, minute % 60, second, frame, rate, dropFrame = true).frameNumber != number) error("$timecode is not picture $number")
                number++
            }
        }
        assertEquals(107_892L, Timecode.of(1, 0, 0, 0, ntsc, dropFrame = true).frameNumber)
        // One hour of the timecode is one hour of the clock, to four thousandths of a second.
        assertEquals(3_599_996_400L, Timecode.of(1, 0, 0, 0, ntsc, dropFrame = true).toMicros())
        assertEquals(3_603_600_000L, Timecode.of(1, 0, 0, 0, ntsc).toMicros())
    }

    @Test
    fun textIsReadAndWritten() {
        assertEquals("01:02:03:12", Timecode.parse("01:02:03:12", Rational.Fps25).toString())
        assertEquals(Timecode.of(1, 2, 3, 12, ntsc, dropFrame = true), Timecode.parse("01:02:03;12", ntsc))
        assertEquals("01:02:03;12", Timecode.parse("01:02:03.12", ntsc).toString())
        for (text in listOf("", "1:2:3:4", "01:02:03:25", "24:00:00:00", "01:60:00:00", "01:02:03", "01:02:03;12")) {
            assertNull(Timecode.parse(text, Rational.Fps25), text)
        }
        assertNull(Timecode.parse("00:01:00;01", ntsc), "a skipped number")
        // Some files state the rate as a decimal number.
        assertTrue(checkNotNull(Timecode.parse("00:01:00;02", Rational(2997, 100))).isDropFrame)
    }

    @Test
    fun aDayStartsAgain() {
        val last = Timecode.of(23, 59, 59, 29, ntsc, dropFrame = true)
        assertEquals("00:00:00;00", (last + 1).toString())
        assertEquals("23:59:59;29", (Timecode.ofFrame(0, ntsc, dropFrame = true) - 1).toString())
        assertEquals("00:00:00:00", (Timecode.of(23, 59, 59, 24, Rational.Fps25) + 1).toString())
        // A day has 2,160,000 pictures at 25, and the step alone is more than a Long holds.
        assertEquals(1000 + Long.MAX_VALUE % 2_160_000, (Timecode.ofFrame(1000, Rational.Fps25) + Long.MAX_VALUE).frameNumber)
        assertEquals((1000 - Long.MIN_VALUE.mod(2_160_000L)).mod(2_160_000L), (Timecode.ofFrame(1000, Rational.Fps25) - Long.MIN_VALUE).frameNumber)
    }

    @Test
    fun theOrderAgreesWithEquality() {
        val one = Timecode.of(0, 0, 10, 0, Rational.Fps25)
        val other = Timecode.of(0, 0, 5, 0, Rational.Fps50)
        assertTrue(one != other && one < other)
        assertEquals(0, one.compareTo(Timecode.of(0, 0, 10, 0, Rational.Fps25)))
    }

    @Test
    fun aTimeInTheFileNamesThePictureOnTheScreen() {
        for (rate in listOf(Rational.Fps2398, Rational.Fps25, ntsc, Rational.Fps60)) {
            val start = Timecode.of(10, 0, 0, 0, rate)
            for (picture in 0L..5_000L) {
                val shows = picture.rescale(rate.inverse, Rational.Microseconds)
                if (start.afterMicros(shows) != start + picture) error("picture $picture at $rate is ${start.afterMicros(shows)}")
                if (start.afterMicros(shows + 10_000) != start + picture) error("behind picture $picture at $rate")
            }
        }
    }

    @Test
    fun impossibleNumbersAndRatesAreRefused() {
        assertFailsWith<IllegalArgumentException> { Timecode.of(0, 0, 0, 25, Rational.Fps25) }
        assertFailsWith<IllegalArgumentException> { Timecode.of(0, 0, 0, 0, Rational.Fps25, dropFrame = true) }
        assertFailsWith<IllegalArgumentException> { Timecode.of(0, 0, 0, 0, Rational.Fps30, dropFrame = true) }
        assertFailsWith<IllegalArgumentException> { Timecode.ofFrame(0, Rational(0, 1)) }
    }
}
