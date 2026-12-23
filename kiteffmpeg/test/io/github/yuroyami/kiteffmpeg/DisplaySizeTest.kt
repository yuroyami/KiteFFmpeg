package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The size on screen, from the four things a container says about it (#428). */
class DisplaySizeTest {
    private fun stream(
        width: Int = 1920,
        height: Int = 1080,
        shape: Rational = Rational(1, 1),
        crop: VideoCrop? = null,
        turn: Int = 0,
    ) = StreamInfo(
        0, MediaType.Video, CodecId.H264, Rational.Microseconds, null, null, rotationDegrees = turn,
        video = VideoStreamInfo(width, height, PixelFormat.Yuv420p, Rational.Fps25, shape, crop = crop),
    )

    @Test
    fun aPhoneVideoStandsUpright() {
        assertEquals(VideoSize(1920, 1080), stream().displaySize())
        for (turn in listOf(90, 270, -90)) assertEquals(VideoSize(1080, 1920), stream(turn = turn).displaySize())
        assertEquals(VideoSize(1920, 1080), stream(turn = 180).displaySize())
    }

    @Test
    fun thePixelShapeBelongsToTheStoredPictureAndComesAfterTheCrop() {
        // A PAL DVD in 16:9, and the same picture on its side.
        assertEquals(VideoSize(1024, 576), stream(720, 576, Rational(64, 45)).displaySize())
        assertEquals(VideoSize(576, 1024), stream(720, 576, Rational(64, 45), turn = 90).displaySize())
        assertEquals(VideoSize(1920, 1080), stream(1920, 1088, crop = VideoCrop(top = 0, bottom = 8, left = 0, right = 0)).displaySize())
        assertEquals(VideoSize(1400, 576), stream(720, 576, Rational(2, 1), VideoCrop(0, 0, 8, 12)).displaySize())
    }

    @Test
    fun whatHasNoPictureHasNoSize() {
        assertNull(StreamInfo(0, MediaType.Audio, CodecId.Aac, Rational.Microseconds, null, null).displaySize())
        assertNull(stream(0, 0).displaySize())
        assertNull(stream(16, 16, crop = VideoCrop(8, 8, 0, 0)).displaySize())
        assertEquals(VideoSize(1920, 1080), stream(shape = Rational.Zero).displaySize(), "an unknown shape is square")
    }
}
