package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A transcode that may write no more than a number of bytes (#575). */
class TranscodeToSizeContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    /** Noise over a pattern, so the pictures take whatever they are given. */
    private fun clip(seconds: Int, size: String = "640x360", rate: String = "8M"): String = path("mp4").also {
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=$size:r=25:d=$seconds,noise=alls=40:allf=t", "-f", "lavfi", "-i", "sine=d=$seconds",
                "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-b:v", rate, "-c:a", "aac", "-b:a", "128k",
            ),
            it,
        )
    }

    private val options = TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId.Aac))

    private fun sizeOf(path: String): Long = readContractBytes(path).size.toLong()

    private fun fit(input: String, limit: Long, options: TranscodeOptions = this.options, extension: String = "mp4"): Pair<String, FittedTranscode> {
        val output = path(extension)
        val made = runBlocking { Transcoder.transcodeToSize(MediaInput.path(input), MediaOutput.path(output), limit, options) }
        assertEquals(sizeOf(output), made.sizeBytes)
        return output to made
    }

    @Test
    fun aClipUsesTheLimitAndStaysUnderIt() {
        val input = clip(10)
        for (limit in listOf(1_000_000L, 2_500_000L, 5_000_000L)) for (extension in listOf("mp4", "mkv")) {
            val (output, made) = fit(input, limit, extension = extension)
            assertTrue(made.sizeBytes in limit * 8 / 10..limit, "$extension under $limit: $made")
            MediaSource.open(output).use { source ->
                val picture = checkNotNull(source.primaryVideo?.video)
                assertEquals(VideoSize(picture.width, picture.height), made.videoSize)
                assertEquals(10.0, checkNotNull(source.durationMicros) / 1e6, 0.1)
            }
        }
    }

    @Test
    fun aLongClipGetsASmallerPicture() {
        val input = clip(60)
        val limit = 1_500_000L
        val (_, made) = fit(input, limit)
        assertTrue(made.sizeBytes in limit * 8 / 10..limit, "$made")
        assertEquals(VideoSize(256, 144), made.videoSize)
        // A picture whose size the caller chose is not touched.
        assertFailsWith<FFmpegException> { fit(input, limit, options.copy(spec = VideoEncoderSpec(CodecId.Mpeg4, width = 640, height = 360))) }
    }

    @Test
    fun aLimitThatCannotBeReachedFailsBeforeAnOutputExists() {
        val input = clip(10)
        val output = path("mp4")
        val refusal = assertFailsWith<FFmpegException> {
            runBlocking { Transcoder.transcodeToSize(MediaInput.path(input), MediaOutput.path(output), 10_000, options) }
        }
        assertIs<FFmpegError.InvalidArgument>(refusal.error)
        assertFailsWith<FFmpegException> { MediaSource.open(output).close() }
    }

    @Test
    fun aSmallSourceIsNotMadeLarger() {
        val input = clip(5, "320x180", "300k")
        val (_, made) = fit(input, 25_000_000)
        assertTrue(made.sizeBytes <= sizeOf(input), "$made for ${sizeOf(input)}")
    }

    @Test
    fun aByteSinkGetsTheFileOnceAndIsClosed() {
        class Pipe(private val broken: Boolean = false) : MediaByteSink {
            var count = 0L
            var closed = 0
            override val seekable: Boolean get() = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (broken) error("full")
                count += length
            }
            override fun seek(position: Long) = error("a pipe")
            override fun close() { closed++ }
        }
        val input = MediaInput.path(clip(5))
        val pipe = Pipe()
        val made = runBlocking { Transcoder.transcodeToSize(input, MediaOutput.bytes(pipe, "mp4"), 800_000, options) }
        assertEquals(pipe.count, made.sizeBytes)
        assertTrue(made.sizeBytes in 640_000..800_000, "$made")
        assertEquals(1, pipe.closed)
        for ((sink, limit) in listOf(Pipe(broken = true) to 800_000L, Pipe() to 1_000L)) {
            assertFailsWith<Exception> { runBlocking { Transcoder.transcodeToSize(input, MediaOutput.bytes(sink, "mp4"), limit, options) } }
            assertEquals(1, sink.closed)
        }
    }

    @Test
    fun soundAloneAndACutAndAFilterFitToo() {
        val input = clip(20)
        val (_, sound) = fit(input, 130_000, TranscodeOptions(audioSpec = AudioEncoderSpec(CodecId.Aac)), "m4a")
        assertNull(sound.videoSize)
        assertTrue(sound.sizeBytes <= 130_000, "$sound")
        val cut = options.copy(startMicros = 5_000_000, endMicros = 10_000_000)
        val (_, part) = fit(input, 900_000, cut)
        assertTrue(part.sizeBytes in 720_000..900_000, "$part")
        // Twice as long as the plan thinks, so the first attempt writes too much.
        val (_, slow) = fit(input, 900_000, cut.copy(videoFilter = videoFilters { raw("setpts=2*PTS") }, audioSpec = null))
        assertTrue(slow.sizeBytes in 720_000..900_000, "$slow")
    }

    /** libvpx refuses a second pass in its real-time mode, so there is one. */
    @Test
    fun anEncoderInRealTimeHasOnePass() {
        if (!FFmpeg.hasEncoder("libvpx-vp9")) return skipped("no libvpx-vp9 encoder in this build")
        val spec = VideoEncoderSpec(CodecId.Vp9, options = mapOf("deadline" to "realtime", "cpu-used" to "8"))
        val (_, made) = fit(clip(5), 1_000_000, options.copy(spec = spec, audioSpec = null), "webm")
        assertTrue(made.sizeBytes in 800_000..1_000_000, "$made")
    }

    @Test
    fun whatHasNoAnswerIsRefused() {
        val input = clip(1)
        val wrong = listOf(
            TranscodeOptions(), TranscodeOptions(videoCopy = true), options.copy(spec = VideoEncoderSpec(CodecId.Mpeg4, bitrateBps = 1_000_000)),
        )
        for (each in wrong) {
            assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { fit(input, 1_000_000, each) }.error)
        }
        assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { fit(input, 0) }.error)
        assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { fit("pipe:0", 1_000_000) }.error)
        assertFalse(runCatching { fit(input, 1_000_000, options) }.isFailure)
    }
}
