package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A remux and a transcode hold the whole of an input whose clock starts again part way (#361). */
internal class RestartedClockContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** One clip of four seconds stored twice, as `cat a.ts a.ts` writes it, or null without an `ffmpeg`. */
    private fun joined(vararg video: String): String? {
        val clip = path("ts")
        val made = MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=4", "-f", "lavfi", "-i", "sine=r=48000:d=4", "-c:v", *video, "-c:a", "aac", "-shortest"),
            clip,
        )
        val twice = path("ts")
        return twice.takeIf {
            made && MediaOracle.generate(listOf("-f", "data", "-i", "concat:$clip|$clip", "-map", "0", "-c", "copy", "-f", "data"), it)
        }
    }

    private fun assertHoldsBoth(output: String, input: String, packets: Boolean) {
        val times = TranscodeFixtures.decodedFrameTimes(output)
        assertTrue(times.size in 200..201, "$output shows ${times.size} pictures")
        assertTrue(times.last() in 7_900_000L..8_100_000L, "the last picture shows at ${times.last()} us")
        times.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue(b - a in 1L..85_000L, "picture ${i + 1} comes ${b - a} us after the one before it") }
        val samples = TranscodeFixtures.decodedSampleCount(output)
        assertTrue(abs(samples - 2 * 4 * 48_000L) <= 4 * 1024, "$output holds $samples samples")
        if (packets) {
            for (type in listOf(MediaType.Video, MediaType.Audio)) {
                assertEquals(readPackets(input, type).size, readPackets(output, type).size, "$type packets of $output")
            }
        }
    }

    @Test
    fun aRemuxOfJoinedFilesHoldsBoth() {
        for (bFrames in listOf("0", "2")) {
            val input = joined("libx264", "-g", "25", "-bf", bFrames) ?: return println("restarted clock contract degraded: no ffmpeg")
            for (extension in listOf("mp4", "mkv")) {
                val output = path(extension)
                runBlocking { Remuxer.remux(input, output) }
                assertHoldsBoth(output, input, packets = true)
            }
        }
    }

    @Test
    fun aTranscodeOfJoinedFilesHoldsBoth() {
        val input = joined("libx264", "-g", "25", "-bf", "2") ?: return
        val output = path("mp4")
        runBlocking {
            Transcoder.transcode(input, output, spec = TranscodeFixtures.videoSpec(Rational(25, 1)), audioSpec = TranscodeFixtures.pcmSpec(48_000, 1))
        }
        assertHoldsBoth(output, input, packets = false)
    }

    /** A reader gives what the file says, for a caller with a clock of its own. */
    @Test
    fun aPacketReaderKeepsTheTimesOfTheFile() {
        val input = joined("libx264", "-g", "25", "-bf", "0") ?: return
        val times = readPackets(input, MediaType.Video).mapNotNull { it.dtsMicros }
        assertEquals(1, times.zipWithNext().count { (a, b) -> b < a })
    }

    /** Where two clips of a list join, the sound steps back, because it ended after the picture. */
    @Test
    fun aRemuxOfAListOfClipsHoldsAll() {
        val clips = listOf(2, 3).map { seconds ->
            val clip = path("mp4")
            val made = MediaOracle.generate(
                listOf(
                    "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=$seconds", "-f", "lavfi", "-i", "sine=r=48000:d=$seconds.05",
                    "-c:v", "libx264", "-bf", "0", "-c:a", "aac",
                ),
                clip,
            )
            if (!made) return
            clip
        }
        val text = "ffconcat version 1.0\n" + clips.joinToString("") { "file '$it'\n" }
        val list = materializeContractMedia(text.encodeToByteArray(), sha256Hex(text.encodeToByteArray())).also(paths::add)
        val output = path("mp4")
        runBlocking { Remuxer.remux(list, mapOf("safe" to "0"), output) }
        assertEquals(125, TranscodeFixtures.decodedFrameTimes(output).size)
        assertEquals(clips.sumOf { readPackets(it, MediaType.Audio).size }, readPackets(output, MediaType.Audio).size)
    }
}
