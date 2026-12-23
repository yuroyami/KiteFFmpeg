package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What stands for the rate of a stream that has none, as a cover picture has (#505). */
class FrameRateFallbackTest {
    private fun stream(rate: Rational?): StreamInfo = StreamInfo(
        index = 0,
        type = MediaType.Video,
        codec = CodecId.Mjpeg,
        timeBase = Rational(1, 90_000),
        durationMicros = 0,
        bitrateBps = 0,
        video = rate?.let { VideoStreamInfo(64, 64, PixelFormat.Yuv420p, it, Rational(1, 1)) },
    )

    @Test
    fun aRateOfZeroIsNoRate() {
        assertEquals(Rational(25, 1), stream(Rational(0, 1)).frameRateOr25)
        assertEquals(Rational(25, 1), stream(null).frameRateOr25)
        assertEquals(Rational(30_000, 1001), stream(Rational(30_000, 1001)).frameRateOr25)
        assertNull(Rational(0, 1).knownRate())
        assertNull(untimedFrameMicros(1, Rational(0, 1)))
    }
}
