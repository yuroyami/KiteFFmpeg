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
    private fun filtered(input: String, startMicros: Long, fadeMicros: Long = 2_000_000, clock: FilterClock = FilterClock.Content): Pair<List<Int>, List<Int>> {
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(
                MediaInput.path(input), MediaOutput.path(output),
                TranscodeOptions(
                    spec = TranscodeFixtures.videoSpec(Rational(25, 1)),
                    videoFilter = videoFilters { fade(FadeDirection.Out, durationMicros = 400_000, startMicros = fadeMicros) },
                    audioSpec = TranscodeFixtures.pcmSpec(RATE, 1),
                    audioFilter = audioFilters { afade(FadeDirection.Out, durationMicros = 400_000, startMicros = fadeMicros) },
                    startMicros = startMicros,
                    filterClock = clock,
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
        TranscodeFixtures.decodedS16Samples(output).toList().chunked(RATE / 10).forEach { part -> loud += part.maxOf { abs(it.toInt()) } }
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

    /** A fade into a part is the same text wherever the part lies. */
    @Test
    fun theClockCanStartWithTheCut() {
        for (input in listOf(film("mkv", 0), film("ts", 40_000_000))) {
            val (light, loud) = filtered(input, startMicros = 800_000, fadeMicros = 1_200_000, clock = FilterClock.Cut)
            assertEquals(PICTURES - 20, light.size, input)
            assertTrue(light.take(30).all { it > 70 } && light.drop(41).all { it < 20 }, "$input: $light")
            assertTrue(loud.subList(1, 11).all { it > 6_000 } && loud.subList(17, loud.size).all { it < 200 }, "$input: $loud")
        }
    }

    /** A region that is hidden at the wrong time shows a face (#573). */
    @Test
    fun aHiddenRegionCountsFromTheContentOrTheCut() {
        for (input in listOf(film("mkv", 0), film("ts", 40_000_000))) for (clock in FilterClock.entries) {
            val output = path("mkv")
            runBlocking {
                Transcoder.transcode(
                    MediaInput.path(input), MediaOutput.path(output),
                    TranscodeOptions(
                        spec = TranscodeFixtures.videoSpec(Rational(25, 1)),
                        videoFilter = videoFilters {
                            hideRegion(0, 0, TranscodeFixtures.WIDTH, TranscodeFixtures.HEIGHT, blockSize = 1024, startMicros = 1_200_000, endMicros = 1_600_000)
                        },
                        startMicros = 800_000,
                        filterClock = clock,
                    ),
                )
            }
            val hidden = mutableListOf<Int>()
            var index = 0
            MediaSource.open(output).use { source ->
                runBlocking {
                    source.decodedFrames(source.primaryVideo!!).collect { frame ->
                        frame.use {
                            val plane = it.copyPlanesToByteArray()
                            val luma = List(TranscodeFixtures.WIDTH * TranscodeFixtures.HEIGHT) { at -> plane[at].toInt() and 0xFF }
                            if (luma.max() - luma.min() < 8) hidden += index
                        }
                        index++
                    }
                }
            }
            assertEquals(if (clock == FilterClock.Cut) (30..39).toList() else (10..19).toList(), hidden, "$input, $clock")
        }
    }

    /** Both filters move their stream by the same time, so the output has to start with both. */
    @Test
    fun filtersThatStartTheTimesAtZeroKeepThePictureWithTheSound() {
        for (input in listOf(film("mkv", 0), film("ts", 40_000_000))) {
            for (moved in listOf("PTS-STARTPTS", "PTS-0.5/TB")) {
                val output = path("mkv")
                runBlocking {
                    Transcoder.transcode(
                        MediaInput.path(input), MediaOutput.path(output),
                        TranscodeOptions(
                            spec = TranscodeFixtures.videoSpec(Rational(25, 1)), videoFilter = videoFilters { raw("setpts=$moved") },
                            audioSpec = TranscodeFixtures.pcmSpec(RATE, 1), audioFilter = audioFilters { raw("asetpts=$moved") },
                            startMicros = 1_000_000,
                        ),
                    )
                }
                MediaSource.open(output).use { source ->
                    assertTrue(source.streams.all { it.startTimeMicros < 45_000 }, "$input, $moved: ${source.streams.map { it.startTimeMicros }}")
                }
                assertEquals(PICTURES - 25, TranscodeFixtures.decodedFrameTimes(output).size, "$input, $moved")
            }
        }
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
