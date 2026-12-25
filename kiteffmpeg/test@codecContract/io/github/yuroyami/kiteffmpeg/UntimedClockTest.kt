package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

/** The times [UntimedClock] counts for a stream that states none (#362). */
internal class UntimedClockTest {
    @Test
    fun aClockCountsPicturesWithoutAddingUpItsRounding() {
        val clock = UntimedClock(Rational(1, 1000), Rational(30_000, 1001)) { 500 }
        val times = List(301) { clock.nextPicture(FrameInfo.NOPTS, 0) }
        assertEquals(listOf(500L, 533, 567, 600), times.take(4))
        assertEquals(500L + 10_010, times[300])
        assertEquals(20_000L, clock.nextPicture(20_000, 40))
        assertEquals(20_040L, clock.nextPicture(FrameInfo.NOPTS, 0))
    }

    @Test
    fun aClockWithoutAStartWaitsForAStatedTime() {
        val clock = UntimedClock(Rational(1, 1000), Rational(25, 1)) { FrameInfo.NOPTS }
        assertEquals(FrameInfo.NOPTS, clock.nextPicture(FrameInfo.NOPTS, 0))
        assertEquals(80L, clock.nextPicture(80, 0))
        assertEquals(120L, clock.nextPicture(FrameInfo.NOPTS, 0))
    }

    @Test
    fun aClockCountsSoundInSamples() {
        val clock = UntimedClock(Rational(1, 1000), null) { 0 }
        assertEquals(listOf(0L, 21, 43, 64), List(4) { clock.nextSound(FrameInfo.NOPTS, 1024, 48_000) })
    }

    /** The eyes of a spatial video show the same moment, so only the first one counts (#560). */
    @Test
    fun theSecondEyeHasTheTimeOfTheFirst() {
        val clock = UntimedClock(Rational(1, 1000), Rational(25, 1)) { 0 }
        fun time(id: Int, pts: Long = FrameInfo.NOPTS) = clock.timeFor(
            FrameInfo(0, MediaType.Video, pts, Rational(1, 1000), view = VideoView(id)),
        )
        assertEquals(listOf<Long?>(0, 0, 40, 40, 80, 80), listOf(time(3), time(7), time(3), time(7), time(3), time(7)))
        assertEquals(listOf(null, null, 540L, 540L), listOf(time(3, 500), time(7, 500), time(3), time(7)))
    }
}
