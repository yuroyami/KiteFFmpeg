package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.FadeDirection
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The times of a filter count from the start of the content, as every time does that a transcode takes. A file whose
 * clock starts at 40 seconds gives what the same file from 0 gives.
 */
internal class FilterClockContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Three seconds of picture and sound whose clock starts at [startMicros]. */
    private fun film(extension: String, startMicros: Long): String = path(extension).also { file ->
        MediaSink.open(file, options = if (extension == "ts") mapOf("output_ts_offset" to "${startMicros}us") else emptyMap()).use { sink ->
            val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)))
            val audio = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Ac3, sampleRate = RATE, channels = 1, bitrateBps = 128_000))
            for (index in 0 until PICTURES) {
                video.encode(TranscodeFixtures.texturedPicture(20, index * 40_000L))
                audio.encode(Frame.ofAudio(tone(index), BLOCK, RATE, 1, SampleFormat.S16, ptsMicros = index * 40_000L))
            }
        }
    }

    private fun tone(block: Int): ByteArray = ByteArray(BLOCK * 2).also { bytes ->
        for (i in 0 until BLOCK) {
            val sample = if (((block * BLOCK + i) / 48) % 2 == 0) 8_000 else -8_000
            bytes[2 * i] = sample.toByte()
            bytes[2 * i + 1] = (sample shr 8).toByte()
        }
    }

    /** The mean brightness of each picture and the loudest sample of each tenth of a second of [input], filtered from [startMicros]. */
    private fun filtered(input: String, startMicros: Long, addSound: Boolean = true): Pair<List<Int>, List<Int>> {
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(
                MediaInput.path(input), MediaOutput.path(output),
                TranscodeOptions(
                    spec = TranscodeFixtures.videoSpec(Rational(25, 1)),
                    videoFilter = videoFilters { fade(FadeDirection.Out, durationMicros = 400_000, startMicros = 2_000_000) },
                    audioSpec = if (addSound) TranscodeFixtures.pcmSpec(RATE, 1) else null,
                    audioFilter = if (addSound) audioFilters { afade(FadeDirection.Out, durationMicros = 400_000, startMicros = 2_000_000) } else null,
                    startMicros = startMicros,
                ),
            )
        }
        val light = mutableListOf<Int>()
        val loud = mutableListOf<Int>()
        MediaSource.open(output).use { source ->
            runBlocking {
                source.decodedFrames(source.primaryVideo!!).collect { frame ->
                    frame.use {
                        val plane = it.copyPlanesToByteArray()
                        light += (0 until TranscodeFixtures.WIDTH * TranscodeFixtures.HEIGHT).sumOf { at -> plane[at].toInt() and 0xFF } / (TranscodeFixtures.WIDTH * TranscodeFixtures.HEIGHT)
                    }
                }
            }
        }
        if (addSound) {
            val samples = TranscodeFixtures.decodedS16Samples(output)
            samples.toList().chunked(RATE / 10).forEach { part -> loud += part.maxOf { abs(it.toInt()) } }
        }
        return light to loud
    }

    private fun assertFadesAtTwoSeconds(input: String, startMicros: Long) {
        val (light, loud) = filtered(input, startMicros)
        val first = ((2_000_000 - startMicros) / 40_000).toInt()
        assertEquals(PICTURES - (startMicros / 40_000).toInt(), light.size, "$input from $startMicros: pictures")
        assertTrue(light.take(first).all { it > 70 }, "$input from $startMicros is dark before its fade: $light")
        assertTrue(light.drop(first + 11).all { it < 20 }, "$input from $startMicros is light after its fade: $light")
        val tenth = first * 4 / 10
        assertTrue(loud.subList(1, tenth - 1).all { it > 6_000 }, "$input from $startMicros is silent before its fade: $loud")
        assertTrue(loud.subList(tenth + 5, loud.size).all { it < 200 }, "$input from $startMicros is loud after its fade: $loud")
    }

    @Test
    fun aFadeOfAFileFromZeroStartsAtItsTime() {
        val input = film("mkv", 0)
        assertFadesAtTwoSeconds(input, startMicros = 0)
        assertFadesAtTwoSeconds(input, startMicros = 1_000_000)
    }

    @Test
    fun aFadeOfAFileThatStartsLateCountsFromItsContent() {
        val input = film("ts", 40_000_000)
        assertTrue(MediaSource.open(input).use { it.startTimeMicros } >= 40_000_000)
        assertFadesAtTwoSeconds(input, startMicros = 0)
        assertFadesAtTwoSeconds(input, startMicros = 1_000_000)
    }

    /** Copied sound beside filtered pictures stays on the clock of the file, so the two have to meet again. */
    @Test
    fun filteredPicturesStayWithTheCopiedSound() {
        val input = film("ts", 40_000_000)
        for (startMicros in listOf(0L, 1_000_000L)) {
            val starts = listOf(null, videoFilters { hflip() }).map { chain ->
                val output = path("mkv")
                runBlocking {
                    Transcoder.transcode(
                        MediaInput.path(input), MediaOutput.path(output),
                        TranscodeOptions(spec = TranscodeFixtures.videoSpec(Rational(25, 1)), videoFilter = chain, audioCopy = true, startMicros = startMicros),
                    )
                }
                MediaSource.open(output).use { source ->
                    source.streams.map { it.startTimeMicros } to source.durationMicros
                }
            }
            assertEquals(starts[0], starts[1], "from $startMicros")
        }
    }

    private companion object {
        const val RATE = 48_000
        const val BLOCK = 1_920
        const val PICTURES = 75
    }
}
