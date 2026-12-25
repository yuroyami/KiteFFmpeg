package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [waveform] of files that the FFmpeg program wrote (#572). */
class WaveformFilesTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    /** Three seconds of a tone that is silent in its middle second. */
    private fun sound(extension: String, vararg output: String): String {
        val path = contractOutputPath(extension).also(paths::add)
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "sine=frequency=500:sample_rate=48000:duration=3,volume='if(between(t,1,2),0,4)':eval=frame", "-bitexact") + output,
            path,
        )
        return path
    }

    private fun shape(path: String): List<WaveformPoint> = runBlocking { MediaSource.open(path).use { it.waveform(30).toList() } }

    @Test
    fun aFlacHasTheShapeOfTheFileItWasMadeFrom() = assertEquals(shape(sound("wav")), shape(sound("flac")))

    /** A Matroska written to a pipe states no length, as the recording of a browser does, and an ADTS file states a guess. */
    @Test
    fun aFileThatStatesNoLengthIsMeasured() {
        val live = sound("mka", "-c:a", "libopus", "-live", "1")
        val raw = sound("aac", "-c:a", "aac")
        MediaSource.open(live).use { assertEquals(null, it.durationMicros) }
        for (path in listOf(live, raw)) {
            val points = shape(path)
            assertEquals(30, points.size)
            assertTrue(points.subList(12, 18).all { it.levels[0].mean < 0.01f }, "$path: the silence is $points")
            assertTrue((points.subList(2, 8) + points.subList(22, 28)).all { it.levels[0].mean > 0.2f }, "$path: the tone is $points")
        }
    }

    /** A sound that starts a second after the picture leaves the first slices silent. */
    @Test
    fun aLateSoundKeepsItsPlaceOnTheTimeline() {
        val path = contractOutputPath("mp4").also(paths::add)
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "color=size=64x64:rate=25:duration=3", "-itsoffset", "1", "-f", "lavfi", "-i", "sine=duration=2",
                "-map", "0:v", "-map", "1:a", "-c:v", "libx264", "-c:a", "aac",
            ),
            path,
        )
        val points = shape(path).map { it.levels[0].mean }
        assertTrue(points.take(9).all { it < 0.001f }, "$points")
        assertTrue(points.subList(11, 29).all { abs(it - points[15]) < 0.02f && it > 0.01f }, "$points")
    }
}
