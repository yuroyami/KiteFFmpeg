package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A cut of a video whose pictures last for seconds shows what the video shows there (#406). */
internal class LongPictureCutContractTest {
    private val paths = mutableListOf<String>()

    private fun path(): String = contractOutputPath("mkv").also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Pictures 0, 1 and 2 at 0 s, 3 s and 8 s. */
    private val slides = path().also { TranscodeFixtures.writeVideo(it, Rational(25, 1), listOf(0L, 3_000_000L, 8_000_000L)) }

    /** Which picture each picture of the cut shows. */
    private fun cut(startMicros: Long, endMicros: Long, filter: String? = null, input: String = slides): List<Int> {
        val output = path()
        runBlocking {
            Transcoder.transcode(
                input = input, output = output, spec = TranscodeFixtures.videoSpec(Rational(25, 1)),
                videoFilter = filter, startMicros = startMicros, endMicros = endMicros,
            )
        }
        return TranscodeFixtures.decodedFrameIndices(output)
    }

    @Test
    fun theLastPictureStopsAtTheEndOfTheCut() {
        val expected = List(75) { 0 } + List(13) { 1 }
        assertEquals(expected, cut(0L, 3_500_000L))
        assertEquals(expected, cut(0L, 3_500_000L, filter = "hflip"), "through a filter that keeps the times")
    }

    @Test
    fun aCutInsideOnePictureShowsIt() {
        assertEquals(List(38) { 0 }, cut(1_000_000L, 2_500_000L))
        assertEquals(List(38) { 0 }, cut(1_000_000L, 2_500_000L, filter = "hflip"))
    }

    @Test
    fun aCutThatStartsInsideAPictureStartsWithIt() {
        assertEquals(List(50) { 0 } + List(13) { 1 }, cut(1_000_000L, 3_500_000L))
    }

    @Test
    fun aCutFromAfterTheLastPictureStartedShowsTheRestOfIt() {
        assertEquals(List(25) { 1 }, cut(4_000_000L, 5_000_000L))
    }

    @Test
    fun aFilterThatMovesTimeKeepsItsLength() {
        // Twice as slow: three seconds of the first picture become six.
        assertEquals(List(150) { 0 }, cut(0L, 3_500_000L, filter = "setpts=2*PTS").takeWhile { it == 0 })
    }

    @Test
    fun aCutOfAConstantRateHoldsTheSamePictures() {
        val constant = path().also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), 50) }
        assertEquals((10..34).toList(), cut(400_000L, 1_400_000L, input = constant))
        // Picture 10 is on screen at 410 ms, and picture 35 comes 10 ms before the end.
        assertEquals((10..34).toList(), cut(410_000L, 1_410_000L, input = constant))
    }
}
