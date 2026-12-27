package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.math.log10
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** An encode in two passes, the first of which only measures (#442). */
class TwoPassContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    /** A zoom, a pattern and a still part, so one bit rate suits none of them. Null without the oracle that makes it. */
    private fun clip(): String {
        val made = path("mp4")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc=s=640x360:r=25:d=3,select=eq(n\\,0),loop=-1:1,setpts=N/25/TB,trim=duration=4",
                "-f", "lavfi", "-i", "mandelbrot=s=640x360:r=25,trim=duration=4",
                "-f", "lavfi", "-i", "testsrc2=s=640x360:r=25:d=4",
                "-filter_complex", "[0]format=yuv420p,setsar=1[a];[1]format=yuv420p,setsar=1[b];[2]format=yuv420p,setsar=1[c];[b][c][a]concat=n=3",
                "-c:v", "mpeg4", "-q:v", "1",
            ),
            made,
        )
        return made
    }

    /** The average PSNR of [path] against [original], as FFmpeg's own filter measures it. */
    private fun psnr(path: String, original: String): Double {
        val errors = runMediaOracle(
            "ffmpeg",
            listOf(
                "-v", "error", "-i", path, "-i", original,
                "-lavfi", "[0]settb=1/25,setpts=N[a];[1]settb=1/25,setpts=N[b];[a][b]psnr=stats_file=-", "-f", "null", "-",
            ),
        )!!.trim().lines().map { it.substringAfter("mse_avg:").substringBefore(' ').toDouble() }
        assertEquals(300, errors.size)
        return 10 * log10(255.0 * 255.0 / errors.average())
    }

    private fun sizeOf(path: String): Int = readContractBytes(path).size

    @Test
    fun twoPassesSpendTheSameBitsBetter(): Unit = runBlocking {
        if (!FFmpeg.hasEncoder("libvpx-vp9")) return@runBlocking skipped("no libvpx-vp9 encoder in this build")
        val input = clip()
        val spec = VideoEncoderSpec(CodecId.Vp9, bitrateBps = 400_000L, options = mapOf("cpu-used" to "4", "row-mt" to "1"))
        val target = 400_000 / 8 * 12
        val results = listOf(1, 2).map { passes ->
            val output = path("webm")
            Transcoder.transcode(input, output, spec = spec, passes = passes)
            val size = sizeOf(output)
            assertTrue(size in target * 65 / 100..target * 135 / 100, "$passes passes wrote $size bytes for $target")
            size to psnr(output, input)
        }
        println("two pass contract: $results")
        assertTrue(results[1].second > results[0].second + 0.3, "$results")
    }

    @Test
    fun ffmpegsOwnEncoderHasASecondPassAndTheProgressCountsBoth(): Unit = runBlocking {
        val input = clip()
        val reports = mutableListOf<TranscodeProgress>()
        val output = path("mkv")
        Transcoder.transcode(
            input, output, spec = VideoEncoderSpec(CodecId.Mpeg4, bitrateBps = 400_000L), passes = 2, onProgress = { reports += it },
        )
        assertEquals(300, MediaOracle.videoFrameCount(output))
        assertEquals(600L, reports.last().framesEncoded)
        assertEquals(1.0, reports.last().fraction)
        assertContentEquals(reports.map { it.fraction!! }.sorted(), reports.map { it.fraction!! })
        assertContentEquals(reports.map { it.framesEncoded }.sorted(), reports.map { it.framesEncoded })
    }

    @Test
    fun anEncoderWithoutASecondPassIsNamedBeforeThereIsAnOutput(): Unit = runBlocking {
        for (encoder in listOf("h264_nvenc", "hevc_vaapi", "png").filter(FFmpeg::hasEncoder)) {
            val output = path("mkv")
            val refused = assertFailsWith<FFmpegException>(encoder) {
                Transcoder.transcode(
                    "missing.mp4", output, passes = 2, spec = VideoEncoderSpec(FFmpeg.codecOf(EncoderId(encoder))!!, encoder = EncoderId(encoder)),
                )
            }
            assertIs<FFmpegError.Unsupported>(refused.error)
            assertTrue(encoder in refused.message.orEmpty(), refused.message)
            assertTrue(runCatching { readContractBytes(output) }.isFailure, "an output exists")
        }
        // The encoders that a codec alone would try.
        val refused = assertFailsWith<FFmpegException> {
            requireEncoderAbilities(VideoEncoderSpec(CodecId.H264), passes = 2, placesKeyframes = false, HardwareHost.Linux)
        }
        assertIs<FFmpegError.Unsupported>(refused.error)
    }

    @Test
    fun anInputThatOpensOnceIsRefused(): Unit = runBlocking {
        val film = readContractBytes(path("mkv").also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), frames = 25) })
        val options = TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4))
        val calls = listOf<suspend (String, String) -> Unit>(
            { input, output -> Transcoder.transcode(MediaInput.path(input), MediaOutput.path(output), options.copy(passes = 2)) },
            { input, output -> Transcoder.transcodeToSize(MediaInput.path(input), MediaOutput.path(output), maxBytes = 100_000, options) },
        )
        if (!contractInputIsPipe) skipped("this host makes no named pipe")
        for (call in calls) for (isNamed in listOf(false, contractInputIsPipe).distinct()) {
            val input = if (isNamed) contractPausedInput(film, film.size).also { paths += it.path; it.resume() }.path else "pipe:0"
            val output = path("mkv")
            // The second open of a named pipe waited for ever, and a cancel cannot end that. So the call is no child of this test.
            val refused = CoroutineScope(Dispatchers.Default).async { assertFailsWith<FFmpegException>(input) { call(input, output) } }
            assertIs<FFmpegError.InvalidArgument>(withTimeout(20_000L) { refused.await() }.error)
            assertTrue(runCatching { readContractBytes(output) }.isFailure, "an output exists")
        }
    }

    @Test
    fun aNumberOfPassesThatDoesNotExistIsRefused(): Unit = runBlocking {
        for (passes in listOf(0, 3)) {
            assertFailsWith<IllegalArgumentException> {
                Transcoder.transcode("missing.mp4", path("mkv"), spec = VideoEncoderSpec(CodecId.Mpeg4), passes = passes)
            }
        }
        assertFailsWith<IllegalArgumentException> { Transcoder.transcode("missing.mp4", path("mkv"), videoCopy = true, passes = 2) }
        // Two trim handles at one place come from a user, so the refusal is a typed one (#519).
        for ((start, end) in listOf(1_000_000L to 1_000_000L, 2_000_000L to 1_000_000L, -1L to 1_000_000L)) {
            val cut = assertFailsWith<FFmpegException> { Transcoder.transcode("missing.mp4", path("mkv"), videoCopy = true, startMicros = start, endMicros = end) }
            assertTrue(cut.error is FFmpegError.InvalidArgument, "a transcode of $start to $end: ${cut.error}")
            val copy = assertFailsWith<FFmpegException> { Remuxer.remux("missing.mp4", path("mkv"), startMicros = start, endMicros = end) }
            assertTrue(copy.error is FFmpegError.InvalidArgument, "a remux of $start to $end: ${copy.error}")
        }
    }
}
