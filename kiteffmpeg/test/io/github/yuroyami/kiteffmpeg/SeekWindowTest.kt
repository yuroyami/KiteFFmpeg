package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The window a seek hands `avformat_seek_file`, whose derived direction follows the nearer side. */
@OptIn(KiteFFmpegLowLevelApi::class)
class SeekWindowTest {

    private fun window(direction: SeekDirection, floor: Long?): SeekWindow = seekWindow(5_000L, direction, floor, origin = 0L)

    @Test
    fun forwardIsFlooredAtTheTarget() {
        assertEquals(SeekWindow(5_000L, 5_000L, Long.MAX_VALUE), window(SeekDirection.Forward, null))
        assertEquals(SeekWindow(5_000L, 5_000L, Long.MAX_VALUE), window(SeekDirection.Forward, 1_000L))
    }

    /** FFmpeg refuses a window that does not hold its target, so the target moves with the floor (#462). */
    @Test
    fun aForwardFloorAfterTheTargetBecomesTheTarget() {
        assertEquals(SeekWindow(7_000L, 7_000L, Long.MAX_VALUE), window(SeekDirection.Forward, 7_000L))
    }

    @Test
    fun backwardIsCappedAtTheTarget() {
        assertEquals(SeekWindow(Long.MIN_VALUE, 5_000L, 5_000L), window(SeekDirection.Backward, null))
        assertEquals(SeekWindow(1_000L, 5_000L, 5_000L), window(SeekDirection.Backward, 1_000L))
        assertEquals(SeekWindow(5_000L, 5_000L, 5_000L), window(SeekDirection.Backward, 5_000L))
    }

    @Test
    fun anyIsOpenOnBothSidesUnlessFloored() {
        assertEquals(SeekWindow(Long.MIN_VALUE, 5_000L, Long.MAX_VALUE), window(SeekDirection.Any, null))
        assertEquals(SeekWindow(1_000L, 5_000L, Long.MAX_VALUE), window(SeekDirection.Any, 1_000L))
    }

    @Test
    fun aFloorAfterTheTargetRefusesTheOtherDirectionsAndNamesBothTimes() {
        for (direction in listOf(SeekDirection.Backward, SeekDirection.Any)) {
            val refusal = assertFailsWith<IllegalArgumentException> { window(direction, 7_000L) }
            assertTrue("7000" in refusal.message.orEmpty() && "5000" in refusal.message.orEmpty(), refusal.message)
        }
    }

    @Test
    fun theWindowIsOnTheContainersTimeline() {
        assertEquals(SeekWindow(1_400L, 1_500L, 1_500L), seekWindow(500L, SeekDirection.Backward, 400L, origin = 1_000L))
    }
}
