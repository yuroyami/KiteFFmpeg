package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

/** The times a muxer takes, from times it would refuse (#361). */
internal class GrowingDtsTest {
    private fun placed(step: Int, vararg packets: Pair<Long, Long>): Pair<List<Pair<Long, Long>>, Long> {
        val growing = GrowingDts(step)
        val out = ArrayList<Pair<Long, Long>>()
        for ((pts, dts) in packets) growing.place(pts, dts) { shown, decoded -> out += shown to decoded }
        return out to growing.moved
    }

    @Test
    fun timesThatGrowStayAsTheyAre() {
        val packets = arrayOf(2L to 0L, 6L to 1L, 4L to 2L, 3L to 3L)
        assertEquals(packets.toList() to 0L, placed(1, *packets))
    }

    @Test
    fun aTimeThatGoesBackIsLiftedByTheSmallestStep() {
        assertEquals(listOf(10L to 10L, 11L to 11L, 12L to 12L, 20L to 13L) to 3L, placed(1, 10L to 10L, 8L to 8L, 9L to 9L, 20L to 10L))
        assertEquals(listOf(10L to 10L, 10L to 10L, 10L to 10L) to 1L, placed(0, 10L to 10L, 8L to 8L, 10L to 10L))
    }

    @Test
    fun aPictureThatShowsBeforeItDecodesGetsOneTime() {
        assertEquals(listOf(0L to 0L, 4L to 4L, 6L to 6L) to 1L, placed(1, 0L to 0L, 4L to 5L, 6L to 6L))
        assertEquals(listOf(3L to 3L) to 1L, placed(1, 3L to 5L))
    }

    @Test
    fun aMissingTimeAndAContainerWithoutTimesAreLeftAlone() {
        val none = FrameInfo.NOPTS
        assertEquals(listOf(none to none, none to 5L) to 0L, placed(1, none to none, none to 5L))
        assertEquals(listOf(5L to 5L, 3L to 3L) to 0L, placed(-1, 5L to 5L, 3L to 3L))
    }
}
