package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

/** How an input's clock goes on where it starts again (#361). */
internal class ContinuousClockTest {
    private val tick = Rational(1, 1000)
    private val clock = ContinuousClock()
    private val video = stream(0, MediaType.Video)
    private val audio = stream(1, MediaType.Audio)
    private val subtitles = stream(2, MediaType.Subtitle)

    private fun stream(index: Int, type: MediaType) =
        StreamInfo(index, type, CodecId.Aac, tick, durationMicros = null, bitrateBps = 0L)

    private fun placed(stream: StreamInfo, dts: Long, duration: Long = 40): Long = dts + clock.shiftFor(stream, dts, duration)

    @Test
    fun aClockThatGrowsIsLeftAlone() {
        for (i in 0L until 100) assertEquals(i * 40, placed(video, i * 40))
        // A gap in a recording is a gap in the output.
        assertEquals(9_000, placed(video, 9_000))
        assertEquals(3_950, placed(audio, 3_950))
    }

    /** The last sound of the first part comes after the first picture of the second. */
    @Test
    fun eachStreamGoesOnAcrossARestart() {
        for (i in 0L until 100) {
            assertEquals(i * 40, placed(video, i * 40))
            if (i < 98) assertEquals(i * 40, placed(audio, i * 40))
        }
        assertEquals(4_000, placed(video, 0))
        assertEquals(3_920, placed(audio, 3_920))
        assertEquals(3_960, placed(audio, 3_960))
        assertEquals(4_000, placed(audio, 0))
        assertEquals(4_040, placed(video, 40))
        assertEquals(4_010, placed(subtitles, 10))
        assertEquals(4_040, placed(audio, 40))
    }

    @Test
    fun aJumpFarAheadIsARestartToo() {
        assertEquals(0, placed(video, 0))
        assertEquals(0, placed(audio, 0))
        assertEquals(40, placed(video, 50_000_000))
        assertEquals(40, placed(audio, 50_000_000))
        assertEquals(80, placed(video, 50_000_040))
    }

    @Test
    fun aPacketWithoutATimeUsesTheClockOfItsStream() {
        placed(video, 4_000)
        placed(video, 0)
        assertEquals(4_040, clock.shiftFor(video, FrameInfo.NOPTS, 0))
    }
}
