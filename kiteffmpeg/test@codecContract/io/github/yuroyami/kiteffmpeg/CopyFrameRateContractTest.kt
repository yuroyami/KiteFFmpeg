package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A copied stream states the frame rate of its source, which the muxers read from the stream (#360). */
internal class CopyFrameRateContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun rateOf(path: String): Rational = MediaSource.open(path).use { checkNotNull(it.primaryVideo?.video).frameRate }

    @Test
    fun aCopyIntoMatroskaKeepsTheFrameRate() {
        for (rate in listOf(Rational(25, 1), Rational(30, 1), Rational(60, 1), Rational(30_000, 1001))) {
            val input = path("mp4").also { TranscodeFixtures.writeConstantRateVideo(it, rate, frames = 90) }
            assertEquals(rate, rateOf(input), "the source states its rate")
            val output = path("mkv")
            runBlocking { Remuxer.remux(input, output) }
            assertTrue(kotlin.math.abs(rate.asDouble - rateOf(output).asDouble) < 0.001, "$rate became ${rateOf(output)}")
        }
    }

    @Test
    fun aCopyOfAMovWithATimeCodeTrackCanBeOpened() {
        val input = path("mov")
        MediaSink.open(input).use { sink ->
            sink.setMetadata(mapOf("timecode" to "01:00:00:00"))
            val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)))
            for (i in 0 until 50) video.encode(TranscodeFixtures.texturedPicture(i, i * 40_000L))
        }
        fun timeCode(path: String): String? =
            MediaSource.open(path).use { source -> source.streams.firstNotNullOfOrNull { it.metadata["timecode"] } }
        assertEquals("01:00:00:00", timeCode(input), "the source has a time code")
        for (extension in listOf("mov", "mp4")) {
            val output = path(extension)
            runBlocking {
                val video = MediaSource.open(input).use { source -> source.streams.first { it.type == MediaType.Video }.index }
                Remuxer.remux(input, output, streamIndices = if (extension == "mov") null else listOf(video))
            }
            assertEquals(50, readPackets(output, MediaType.Video).size, "the $extension copy holds every picture")
            assertEquals("01:00:00:00", timeCode(output), "the $extension copy has the time code")
        }
    }
}
