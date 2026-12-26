package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A frame rate change keeps the duration and drops or repeats frames.
 *
 * The encoder's time base has one tick per output frame. The transcoder used to give every input
 * frame its own tick and push a frame that landed on a taken tick to the next one, so 60 frames
 * encoded at 25 fps played for 2.4 seconds. Now it chooses frames against the input timeline the
 * way FFmpeg's `fps` filter does, and the encoder refuses a frame on a taken tick instead of moving
 * it.
 *
 * `ffmpeg -vf fps=<rate>` over the same input is the oracle: the output shows the same input
 * frames, in the same order, as the oracle's does. Each input frame has its own grey level, so a
 * decoded frame says which input frame it shows.
 */
internal class TranscodeFrameRateTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /**
     * Transcodes [input] at [rate], and asserts the output: [expectedCount] frames one tick apart,
     * showing the same input frames that `ffmpeg -vf fps` shows. The counts in the tests are the
     * input's duration times [rate], so a right count is a kept duration.
     */
    private fun assertConverted(input: String, rate: Rational, expectedCount: Int): Pair<String, List<Int>> {
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(input = input, output = output, spec = TranscodeFixtures.videoSpec(rate))
        }
        val shown = TranscodeFixtures.decodedFrameIndices(output)
        assertEquals(expectedCount, shown.size, "frames in the output at $rate fps: $shown")
        assertEquals(expectedCount, MediaOracle.videoFrameCount(output), "frames ffprobe counts in the output")
        val reference = path("mkv")
        MediaOracle.reference(input, listOf("-vf", "fps=$rate", "-c:v", "mpeg4", "-q:v", "2"), reference)
        assertEquals(TranscodeFixtures.decodedFrameIndices(reference), shown, "the input frames ffmpeg's fps filter shows")
        // Matroska stores milliseconds, so each time is within half of one of the exact tick.
        val times = TranscodeFixtures.decodedFrameTimes(output)
        val tick = 1_000_000.0 * rate.den / rate.num
        times.forEachIndexed { index, time ->
            assertTrue(abs(time - times.first() - index * tick) <= 1_000.0, "frame $index at $time us is off its tick")
        }
        return output to shown
    }

    /** DirectShow writes 30 pictures a second as 33333 units of 100 ns. MPEG-4 has 16 bits for each part of a rate. */
    @Test
    fun anAviWithARateOfLargePartsIsEncodedToMpeg4() {
        for (rate in listOf("1000000/33333", "10000000/333667", "2997003/100000")) {
            val input = path("avi")
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=64x48:r=$rate", "-frames:v", "90", "-c:v", "mjpeg"), input)
            val output = path("mp4")
            runBlocking { Transcoder.transcode(input, output, VideoEncoderSpec(CodecId.Mpeg4)) }
            assertEquals(90, MediaOracle.videoFrameCount(output), rate)
            val length = MediaSource.open(output).use { checkNotNull(it.durationMicros) }
            assertTrue(abs(length - 3_000_000) < 10_000, "$rate: $length")
        }
    }

    /** The nearest rate that MPEG-4 holds has a longer tick here, so two pictures want the same one after 48 minutes. */
    @Test
    fun aLongAviWithARateOfLargePartsIsEncodedToItsEnd() {
        val input = path("avi")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "color=gray:s=16x16:r=1000000/41667", "-frames:v", "72000", "-c:v", "ffv1"), input)
        val output = path("mp4")
        runBlocking { Transcoder.transcode(input, output, VideoEncoderSpec(CodecId.Mpeg4)) }
        // The slower rate has room for one picture less.
        assertEquals(71_999, MediaOracle.videoFrameCount(output))
    }

    /** The issue's reproduction. Red when every input frame gets its own tick: 60 frames, 2.36 s. */
    @Test
    fun sixtyToTwentyFiveDropsFramesAndKeepsTheDuration() {
        val input = path("mkv")
        TranscodeFixtures.writeConstantRateVideo(input, Rational(60, 1), frames = 60)
        val (output, shown) = assertConverted(input, Rational(25, 1), expectedCount = 25)
        assertTrue(shown.zipWithNext().all { (a, b) -> b > a }, "a slower output only drops frames: $shown")
        val inputDuration = MediaSource.open(input).use { checkNotNull(it.durationMicros) }
        val outputDuration = MediaSource.open(output).use { checkNotNull(it.durationMicros) }
        assertTrue(abs(outputDuration - inputDuration) <= 40_000L, "the input lasts $inputDuration us and the output $outputDuration us")
    }

    /** One second at 24 fps is 60 frames at 60 fps, each input frame shown two or three times. */
    @Test
    fun twentyFourToSixtyRepeatsFrames() {
        val input = path("mkv")
        TranscodeFixtures.writeConstantRateVideo(input, Rational(24, 1), frames = 24)
        val (_, shown) = assertConverted(input, Rational(60, 1), expectedCount = 60)
        assertEquals((0 until 24).toList(), shown.distinct(), "every input frame is shown, in order")
        assertTrue(shown.groupingBy { it }.eachCount().values.all { it in 2..3 }, "each frame shows two or three times: $shown")
    }

    /** 59.94 fps to 23.976 fps keeps two frames in five. */
    @Test
    fun ntscSixtyToNtscTwentyFourKeepsTwoFramesInFive() {
        val input = path("mkv")
        TranscodeFixtures.writeConstantRateVideo(input, Rational(60_000, 1_001), frames = 60)
        assertConverted(input, Rational(24_000, 1_001), expectedCount = 24)
    }

    /**
     * Frames at uneven times: bursts lose frames and gaps repeat the frame before them. The input
     * is written with a one-millisecond time base, so every timestamp keeps its own tick.
     *
     * Each frame says it lasts that one millisecond, so the last one, 300 ms after the frame before
     * it, holds for the gap rather than for its stated duration. FFmpeg's command line does that
     * from 7.1 on; 6.1 and 7.0 end the stream where the last frame starts, 8 ticks sooner, so only
     * a 7.1 or later `ffmpeg` is the oracle here (#163).
     */
    @Test
    fun variableRateInputBecomesConstantRate() {
        val input = path("mkv")
        val times = listOf(0L, 10, 50, 60, 70, 200, 210, 400, 420, 440, 700, 1_000).map { it * 1_000L }
        TranscodeFixtures.writeVideo(input, Rational(1_000, 1), times)
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(input = input, output = output, spec = TranscodeFixtures.videoSpec(Rational(25, 1)))
        }
        val shown = TranscodeFixtures.decodedFrameIndices(output)
        val reference = path("mkv")
        if (MediaOracle.ffmpegAtLeast(7, 1)) {
            MediaOracle.reference(input, listOf("-vf", "fps=25", "-c:v", "mpeg4", "-q:v", "2"), reference)
            assertEquals(TranscodeFixtures.decodedFrameIndices(reference), shown, "the input frames ffmpeg's fps filter shows")
        }
        // Tick 0 is 0 to 40 ms: the frame at 10 ms replaces the one at 0 ms. The gap after 70 ms
        // repeats that frame until the frame at 210 ms, which replaced the one at 200 ms.
        assertEquals(listOf(1, 2, 4, 4, 4, 6, 6, 6, 6, 6), shown.take(10), "the first ten ticks")
        // The last frame starts at tick 25, 1 s, and holds for the 300 ms gap before it, to tick 32.
        assertEquals(List(8) { 11 }, shown.drop(25), "the ticks from the last frame's start")
    }

    /**
     * Two frames 10,000 seconds apart ask for 250,000 copies of the first at 25 fps. The progress
     * callback stops the transcode after 300 of them, and the output ends near there. Red when the
     * gap was filled without a cancellation check: the stop waited for all 250,000.
     */
    @Test
    fun aStopInsideALongGapEndsTheTranscodeThere() {
        val input = path("mkv")
        TranscodeFixtures.writeVideo(input, Rational(1_000, 1), listOf(0L, 10_000L * 1_000_000L))
        val output = path("mkv")
        assertFailsWith<EnoughFrames> {
            runBlocking {
                Transcoder.transcode(
                    input = input,
                    output = output,
                    spec = TranscodeFixtures.videoSpec(Rational(25, 1)),
                    onProgress = { if (it.framesEncoded >= 300L) throw EnoughFrames() },
                )
            }
        }
        val written = videoPacketCount(output)
        assertTrue(written in 300 until 25_000, "the output holds $written of the gap's 250,000 frames")
    }

    /**
     * An encoder driven directly refuses the second of two frames on one tick, instead of moving
     * it later. Red when it moved them: 60 frames at 60 fps timestamps played for 2.4 seconds.
     */
    @Test
    fun anEncoderRefusesTwoFramesOnOneTick() {
        val output = path("mkv")
        val refusal = assertFailsWith<FFmpegException> {
            MediaSink.open(output).use { sink ->
                val encoder = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)))
                runBlocking {
                    encoder.drive(
                        (0 until 60).asFlow().map { index ->
                            Frame.ofVideo(
                                bytes = ByteArray(TranscodeFixtures.WIDTH * TranscodeFixtures.HEIGHT * 3 / 2),
                                width = TranscodeFixtures.WIDTH,
                                height = TranscodeFixtures.HEIGHT,
                                pixelFormat = PixelFormat.Yuv420p,
                                ptsMicros = index * 1_000_000L / 60L,
                            )
                        },
                    )
                }
            }
        }
        assertIs<FFmpegError.InvalidArgument>(refusal.error, refusal.message)
        assertTrue(refusal.message.contains("tick"), "the refusal says why: ${refusal.message}")
    }

    private class EnoughFrames : RuntimeException("the test has seen enough frames")

    /** Counts [path]'s video packets without decoding them. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun videoPacketCount(path: String): Int = MediaSource.open(path).use { source ->
        val video = checkNotNull(source.primaryVideo) { "$path has no video stream" }
        source.openPacketReader(listOf(video)).use { reader ->
            var count = 0
            while (true) {
                (reader.read() ?: break).close()
                count++
            }
            count
        }
    }
}
