package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The places [PictureOrder] gives to the pictures of a stream without times (#362). */
internal class PictureOrderTest {
    private class Given(val packet: Int, val decoded: Long, val shown: Long)

    /** Runs the pictures [numbers], in decode order, where a keyframe is a 0. */
    private fun run(numbers: List<Int?>, delay: Int = 0, keyframes: Set<Int> = emptySet()): List<Given> {
        val given = ArrayList<Given>()
        val order = PictureOrder<Int>(delay) { packet, decoded, shown -> given += Given(packet, decoded, shown) }
        numbers.forEachIndexed { i, number -> order.add(i, number, isKeyframe = number == 0 || i in keyframes) }
        order.finish()
        assertEquals(numbers.indices.toList(), given.map { it.packet }, "in decode order")
        assertTrue(given.all { it.decoded <= it.shown }, "nothing decodes after it shows")
        assertEquals(given.map { it.decoded }, given.map { it.decoded }.sorted(), "the decode times grow")
        return given
    }

    @Test
    fun picturesThatShowAsTheyDecodeKeepTheirPlaces() {
        val given = run(List(100) { 2 * (it % 25) })
        assertEquals(List(100) { it.toLong() }, given.map { it.shown })
        assertEquals(List(100) { it.toLong() }, given.map { it.decoded })
    }

    @Test
    fun picturesOfClosedGroupsGetTheirPlacesAcrossTheKeyframes() {
        // I P B B P, twenty times, with the numbers two apart as x264 writes them.
        val given = run(List(100) { listOf(0, 6, 2, 4, 8)[it % 5] })
        assertEquals(List(100) { i -> i / 5 * 5L + listOf(0, 3, 1, 2, 4)[i % 5] }, given.map { it.shown })
        assertEquals(-1L, given.first().decoded)
    }

    @Test
    fun aKeyframeOfAnOpenGroupDoesNotStartTheCountAgain() {
        // The second keyframe has number 6, and the two pictures after it show before it.
        assertEquals(listOf(0L, 3, 1, 2, 6, 4, 5), run(listOf(0, 3, 1, 2, 6, 4, 5), keyframes = setOf(4)).map { it.shown })
    }

    @Test
    fun oneLongGroupIsGivenOutAsItComes() {
        val pictures = 3000
        var heldAtMost = 0
        var given = 0
        val shown = ArrayList<Long>()
        val order = PictureOrder<Int>(1) { _, _, place -> given++; shown += place }
        // I, then P B B again and again, with one keyframe.
        val numbers = listOf(0) + (0 until pictures / 3).flatMap { listOf(3 * it + 3, 3 * it + 1, 3 * it + 2) }
        numbers.forEachIndexed { i, number ->
            order.add(i, number, isKeyframe = i == 0)
            heldAtMost = maxOf(heldAtMost, i + 1 - given)
        }
        order.finish()
        assertEquals(numbers.map { it.toLong() }, shown)
        assertTrue(heldAtMost < 32, "$heldAtMost packets were held at once")
    }

    @Test
    fun theDelayThatTheStreamStatesIsKeptWhenTheFirstPicturesNeedLess() {
        assertEquals(-2L, run(List(40) { it }, delay = 2).first().decoded)
    }

    @Test
    fun picturesWithoutANumberShowAsTheyDecode() {
        assertEquals(List(30) { it.toLong() }, run(List(30) { null }).map { it.shown })
    }
}
