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

    /** The first packet of AAC in an MP4 primes the decoder, and a seek to the start passed over it. */
    @Test
    fun anMp4IsLoudFromItsFirstSample() {
        val path = contractOutputPath("m4a").also(paths::add)
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=frequency=1000:sample_rate=48000:duration=1,volume=4", "-c:a", "aac", "-b:a", "192k"), path)
        val points = runBlocking { MediaSource.open(path).use { it.waveform(200).toList() } }
        val loud = points[100].levels[0].highest
        for (point in points.take(5)) assertTrue(point.levels[0].highest > loud * 0.7f, "$point is not near $loud")
    }

    /** Neither does a film pass over it, with reordered pictures or without, and neither does a Matroska file. */
    @Test
    fun aFilmIsLoudFromItsFirstSample() {
        for ((extension, reordered) in listOf("mp4" to 0, "mp4" to 2, "mov" to 0, "mkv" to 0, "mkv" to 2)) {
            val path = contractOutputPath(extension).also(paths::add)
            MediaOracle.generate(
                listOf(
                    "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=2", "-f", "lavfi", "-i", "sine=frequency=1000:sample_rate=48000:duration=2,volume=4",
                    "-c:v", "libx264", "-bf", "$reordered", "-g", "25", "-c:a", "aac", "-b:a", "192k",
                ),
                path,
            )
            val points = runBlocking { MediaSource.open(path).use { it.waveform(400).toList() } }
            val loud = points[200].levels[0].highest
            // The timeline of a Matroska file starts with the packet that primes the decoder, 21 ms before the sound.
            val first = if (extension == "mkv") 5 else 0
            for (point in points.subList(first, first + 5)) assertTrue(point.levels[0].highest > loud * 0.7f, "$extension with $reordered: $point is not near $loud")
        }
    }

    @Test
    fun aSoundWithoutAnyPacketKeepsItsChannels() {
        val points = mutableListOf<WaveformPoint>().also { all -> runBlocking { WaveformShape(3, 1_000_000L, mix = false, channels = 2).finish { all += it } } }
        assertEquals(listOf(2, 2, 2), points.map { it.levels.size })
    }

    /** The open does not see the sound of a recording that starts after what it reads. */
    @Test
    fun aSoundThatTheOpenDoesNotSeeKeepsItsPlace() {
        val path = contractOutputPath("ts").also(paths::add)
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=30", "-itsoffset", "12", "-f", "lavfi", "-i", "sine=duration=18",
                "-map", "0:v", "-map", "1:a", "-c:v", "mpeg2video", "-b:v", "4M", "-ac", "2", "-c:a", "aac", "-muxdelay", "0",
            ),
            path,
        )
        for (mix in listOf(true, false)) {
            val points = runBlocking { MediaSource.open(path).use { it.waveform(30, mix = mix).toList() } }
            assertEquals(if (mix) 1 else 2, points[20].levels.size)
            assertTrue(points.take(11).all { it.levels[0].mean == 0f }, "$points")
            assertTrue(points.subList(13, 29).all { it.levels[0].mean > 0.01f }, "$points")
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
