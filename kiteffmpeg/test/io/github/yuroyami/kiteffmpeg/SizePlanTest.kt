package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The sums of a transcode to a size (#575). */
class SizePlanTest {
    private fun clip(seconds: Double, picture: VideoSize? = VideoSize(1920, 1080), sounds: Int = 1, soundBps: Long? = null, bytes: Long? = null) =
        FittedClip(seconds, picture, 30.0, sounds, soundBps, bytes)

    @Test
    fun theRatesFillTheLimitAndThePictureFollowsThem() {
        for (seconds in listOf(10.0, 300.0)) for (megabytes in listOf(5L, 10L, 25L)) {
            val limit = megabytes * 1_000_000
            val plan = planForSize(clip(seconds), limit, CodecId.H264, mayShrink = true)
            val used = (checkNotNull(plan.videoBps) + checkNotNull(plan.soundBps)) * seconds / 8
            assertTrue(used <= limit, "$seconds s in $limit")
            if (!plan.isAmple) assertTrue(used >= limit * 0.85, "$seconds s in $limit: $used")
        }
        assertNull(planForSize(clip(10.0), 5_000_000, CodecId.H264, mayShrink = true).largest)
        assertEquals(VideoSize(256, 144), planForSize(clip(300.0), 5_000_000, CodecId.H264, mayShrink = true).largest)
        assertNull(planForSize(clip(60.0), 25_000_000, CodecId.H264, mayShrink = false).largest)
    }

    @Test
    fun whatDoesNotFitIsRefused() {
        for (picture in listOf(VideoSize(1920, 1080), null)) {
            val refusal = assertFailsWith<FFmpegException> { planForSize(clip(300.0, picture), 10_000, CodecId.H264, mayShrink = true) }
            assertIs<FFmpegError.InvalidArgument>(refusal.error)
        }
        assertFailsWith<FFmpegException> { planForSize(clip(300.0), 5_000_000, CodecId.H264, mayShrink = false) }
        assertFailsWith<FFmpegException> { planForSize(clip(60.0, soundBps = 1_500_000), 5_000_000, CodecId.H264, mayShrink = true) }
    }

    @Test
    fun aSmallSourceKeepsItsRateAndItsPicture() {
        val free = planForSize(clip(10.0), 5_000_000, CodecId.H264, mayShrink = true)
        for (bytes in listOf(700_000L, 9_000L)) {
            val plan = planForSize(clip(10.0, bytes = bytes), 5_000_000, CodecId.H264, mayShrink = true)
            assertTrue(checkNotNull(plan.videoBps) * 10 / 8 <= 700_000, "$bytes: ${plan.videoBps}")
            assertEquals(free.videoBps, plan.mostVideoBps)
            assertEquals(free.soundBps, plan.soundBps)
            assertNull(plan.largest)
        }
    }

    @Test
    fun theSoundGetsWhatItsChannelsNeedAndNoMoreThanItHas() {
        fun sound(channels: Int, picture: VideoSize?, source: Long? = null) =
            planForSize(FittedClip(20.0, picture, 30.0, 1, null, null, channels, source), 25_000_000, CodecId.H264, mayShrink = true).soundBps
        assertEquals(384_000, sound(6, VideoSize(1920, 1080)))
        assertEquals(256_000, sound(2, null))
        assertEquals(64_000, sound(2, null, source = 64_000))
    }

    @Test
    fun aRefusedRateGoesUpToWhatTheSizeAllows() {
        val search = RateSearch(1_000_000, 10_000, mayRaise = false, most = 90_000)
        assertTrue(search.refused() && search.raise() && search.raise())
        assertEquals(90_000, search.rate)
        assertTrue(!search.raise())
    }

    @Test
    fun theSearchEndsUnderTheLimit() {
        // An encoder that writes 40 percent too much, one that writes a third, and one that ignores the rate.
        fun run(first: Long, bytes: (Long) -> Long): List<Long> {
            val search = RateSearch(1_000_000, first, mayRaise = true)
            return buildList { do { add(50_000 + bytes(search.rate)) } while (search.next(last(), last() - 50_000)) }
        }
        assertEquals(2, run(100_000) { it * 14 }.size)
        assertTrue(run(100_000) { it * 14 }.last() in 800_000..1_000_000)
        assertTrue(run(100_000) { it * 33 / 10 }.last() in 800_000..1_000_000)
        assertEquals(MOST_ATTEMPTS, run(100_000) { 2_000_000 }.size)
        // One that writes eight times as much at twice the rate.
        for (first in listOf(60_000L, 100_000L, 190_000L)) assertTrue(run(first) { it * it / 100_000 * it / 300_000 * 2 }.last() in 800_000..1_000_000)
        // More was too much, so the last one is the first one again.
        val jumpy = run(100_000) { if (it > 100_000) 1_200_000 else 500_000 }
        assertEquals(550_000L, jumpy.last())
    }
}
