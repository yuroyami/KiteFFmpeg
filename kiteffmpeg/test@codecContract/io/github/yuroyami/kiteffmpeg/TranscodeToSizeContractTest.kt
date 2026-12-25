package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import io.github.yuroyami.kiteffmpeg.dsl.EncryptionKey
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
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
        // The size this encoder writes jumps by more than ten percent between two rates that are close, and on another CPU at other rates. So the
        // search can use up its six attempts, and then it answers with the largest rate that fitted.
        assertTrue(slow.sizeBytes <= 900_000 && slow.attempts > 1, "$slow")
        assertTrue(slow.sizeBytes >= 720_000 || slow.attempts == MOST_ATTEMPTS && slow.sizeBytes >= 450_000, "$slow")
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

    private fun generated(extension: String, vararg arguments: String): String = path(extension).also { MediaOracle.generate(listOf(*arguments), it) }

    /** The still picture takes a hundredth of what the limit allows, and is no reason for a smaller one. */
    @Test
    fun aFilmThatFitsKeepsItsPicture() {
        val still = generated("mp4", "-f", "lavfi", "-i", "testsrc=s=1280x720:r=30:d=0.1,tpad=stop_mode=clone:stop_duration=10", "-f", "lavfi", "-i", "sine=d=10", "-pix_fmt", "yuv420p", "-c:v", "libx264", "-c:a", "aac")
        for (spec in listOf(VideoEncoderSpec(CodecId.Mpeg4), VideoEncoderSpec(CodecId.Mpeg4, width = 1280, height = 720))) {
            val (_, made) = fit(still, 25_000_000, options.copy(spec = spec))
            assertEquals(VideoSize(1280, 720), made.videoSize, "$made")
            assertTrue(checkNotNull(made.audioBitrateBps) > 60_000, "$made")
        }
    }

    /** The shape of the output counts, not the stored one. */
    @Test
    fun aTurnedFilmGetsItsShareOfThePixels() {
        val filter = videoFilters { raw("transpose=1") }
        val (_, made) = fit(clip(20, "1280x720"), 2_000_000, options.copy(videoFilter = filter))
        val size = checkNotNull(made.videoSize)
        assertTrue(size.height > size.width && size.width >= 360, "$made")
    }

    /** The first of two passes reads no sound, and the picture is as long as the sound. */
    @Test
    fun aSongWithACoverBecomesAFilmInTwoPasses() {
        val cover = generated("png", "-f", "lavfi", "-i", "testsrc2=s=320x320", "-frames:v", "1")
        val song = generated("mp3", "-f", "lavfi", "-i", "sine=d=8", "-i", cover, "-map", "0", "-map", "1", "-c:a", "libmp3lame", "-c:v", "copy", "-disposition:v", "attached_pic")
        val output = path("mp4")
        runBlocking { Transcoder.transcode(MediaInput.path(song), MediaOutput.path(output), options.copy(passes = 2)) }
        val (fitted, _) = fit(song, 5_000_000)
        for (file in listOf(output, fitted)) assertEquals(8.0, MediaSource.open(file).use { checkNotNull(it.durationMicros) / 1e6 }, 0.3)
    }

    /** What a browser records states neither its rate nor its length, and FFmpeg takes the clock for the rate. */
    @Test
    fun aBrowserRecordingKeepsItsRate() {
        val whole = readContractBytes(generated("webm", "-f", "lavfi", "-i", "testsrc=s=320x240:r=30:d=4", "-c:v", "libvpx", "-live", "1"))
        // The element DefaultDuration, 23 E3 83, becomes one that means nothing (Void with the same length).
        val at = (0 until whole.size - 3).first { whole[it] == 0x23.toByte() && whole[it + 1] == 0xE3.toByte() && whole[it + 2] == 0x83.toByte() }
        val length = whole[at + 3].toInt() and 0x7F
        whole[at] = 0xEC.toByte()
        whole[at + 1] = (0x80 or (length + 2)).toByte()
        val recording = path("webm").also { writeContractBytes(it, whole) }
        val output = path("mp4")
        runBlocking { Transcoder.transcode(MediaInput.path(recording), MediaOutput.path(output), TranscodeOptions(VideoEncoderSpec(CodecId.Mpeg4))) }
        assertEquals(120, MediaOracle.videoFrameCount(output))
        val (_, made) = fit(recording, 300_000, TranscodeOptions(VideoEncoderSpec(CodecId.Mpeg4)))
        assertTrue(made.sizeBytes <= 300_000)
    }

    @Test
    fun aRateThatTheCallerSetIsTriedOnce() {
        val song = generated("wav", "-f", "lavfi", "-i", "sine=d=5")
        val sound = TranscodeOptions(audioSpec = AudioEncoderSpec(CodecId.Aac, bitrateBps = 128_000))
        assertEquals(1, fit(song, 5_000_000, sound, "m4a").second.attempts)
        assertFailsWith<FFmpegException> { fit(song, 20_000, sound, "m4a") }
    }

    @Test
    fun anEncryptedOutputIsMeasuredToo() {
        val output = path("mp4")
        val key = EncryptionKey(ByteArray(16) { it.toByte() }, ByteArray(16) { (it + 1).toByte() })
        val made = runBlocking {
            Transcoder.transcodeToSize(MediaInput.path(clip(4)), MediaOutput.path(output, MuxOptions(encryption = key)), 1_000_000, options)
        }
        assertTrue(made.videoSize != null && made.sizeBytes <= 1_000_000, "$made")
    }
}
