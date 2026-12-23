package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A spec that names only the codec keeps the size, the pixel shape and the rate of the source (#454). */
class SourceShapeContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    /** A clip that the host's ffmpeg makes from [arguments], or null without one. */
    private fun clip(vararg arguments: String, extension: String = "mp4"): String? {
        val made = path(extension)
        val done = MediaOracle.generate(arguments.toList() + listOf("-c:v", "mpeg4", "-q:v", "4", "-pix_fmt", "yuv420p"), made)
        if (!done) println("source shape contract degraded: no host ffmpeg to make the clip")
        return made.takeIf { done }
    }

    private fun picture(size: String, rate: String, seconds: String = "0.6") =
        arrayOf("-f", "lavfi", "-i", "testsrc=s=$size:r=$rate:d=$seconds")

    /** The size, the pixel shape and the rate of the picture in [path], as ffprobe says them. */
    private fun shapeOf(path: String): String? = runMediaOracle(
        "ffprobe",
        listOf("-v", "error", "-select_streams", "v", "-show_entries", "stream=width,height,sample_aspect_ratio,avg_frame_rate", "-of", "csv=p=0", path),
    )?.trim()

    private val codecOnly = VideoEncoderSpec(CodecId.Mpeg4)

    @Test
    fun theSizeThePixelShapeAndTheRateFollowTheSource(): Unit = runBlocking {
        for ((size, rate) in listOf("1080x1920" to "30", "1920x800" to "24000/1001", "320x240" to "25", "322x182" to "60")) {
            val input = clip(*picture(size, rate)) ?: return@runBlocking
            val output = path("mp4")
            Transcoder.transcode(input, output, spec = codecOnly)
            assertEquals(shapeOf(input), shapeOf(output), "$size at $rate")
            assertEquals(MediaOracle.videoFrameCount(input), MediaOracle.videoFrameCount(output), "pictures of $size at $rate")
        }
        val wide = clip(*picture("720x576", "25"), "-vf", "setsar=16/11") ?: return@runBlocking
        val output = path("mp4")
        Transcoder.transcode(wide, output, spec = codecOnly)
        assertEquals("720,576,16:11,25/1", shapeOf(output))
    }

    /** The pixel shape that only the container of the source states reaches the output (#364). */
    @Test
    fun aTranscodeKeepsThePixelShapeOfTheContainer(): Unit = runBlocking {
        val input = materializeContractMedia(DecodeContractMedia.anamorphic, sha256Hex(DecodeContractMedia.anamorphic)).also(paths::add)
        for (extension in listOf("mp4", "mkv")) {
            val output = path(extension)
            Transcoder.transcode(input, output, spec = codecOnly)
            MediaSource.open(output).use { made ->
                val video = made.primaryVideo!!
                assertEquals(Rational(64, 45), video.video!!.sampleAspectRatio, extension)
                assertEquals(setOf(Rational(64, 45)), made.decodedFrames(video).toList().map { frame -> frame.use { it.info.sampleAspectRatio } }.toSet(), extension)
            }
            shapeOf(output)?.let { assertEquals("64:45", it.split(',')[2], extension) }
        }
    }

    @Test
    fun theSizeIsThatOfThePictureThatLeavesTheFilter(): Unit = runBlocking {
        val input = clip(*picture("640x360", "25")) ?: return@runBlocking
        for ((filter, shape) in listOf("scale=320:-2" to "320,180,1:1,25/1", "[in]transpose=1[out]" to "360,640,1:1,25/1")) {
            val output = path("mp4")
            Transcoder.transcode(input, output, spec = codecOnly, videoFilter = filter)
            assertEquals(shape, shapeOf(output), filter)
        }
    }

    @Test
    fun aRateWithAPictureMissingNowAndThenIsNotTheAverage(): Unit = runBlocking {
        val input = clip(*picture("160x120", "30", "4"), "-vf", "select='not(eq(mod(n,40),20))'", "-fps_mode", "vfr", extension = "mkv") ?: return@runBlocking
        val output = path("mp4")
        Transcoder.transcode(input, output, spec = codecOnly)
        assertEquals("160,120,1:1,30/1", shapeOf(output))
        assertEquals(120, MediaOracle.videoFrameCount(output))
    }

    @Test
    fun theLargestSizeShrinksThePictureAndKeepsItsShape(): Unit = runBlocking {
        val limit = codecOnly.copy(maxSize = VideoSize(640, 360))
        for ((size, shape) in listOf("1080x1920" to "202,360", "1920x800" to "640,266", "320x240" to "320,240", "641x361" to "640,360")) {
            val input = clip(*picture(size, "25"), "-pix_fmt", "yuv420p") ?: return@runBlocking
            val output = path("mp4")
            Transcoder.transcode(input, output, spec = limit)
            assertEquals(shape, shapeOf(output)?.split(',')?.take(2)?.joinToString(","), size)
        }
        val input = clip(*picture("1280x720", "25")) ?: return@runBlocking
        for (filter in listOf("hflip", "[in]hflip[out]")) {
            val output = path("mp4")
            Transcoder.transcode(input, output, spec = limit, videoFilter = filter)
            assertEquals("640,360,1:1,25/1", shapeOf(output), filter)
        }
    }

    @Test
    fun anInputThatOpensOnceGivesItsDeclaredSize(): Unit = runBlocking {
        val input = clip(*picture("640x360", "25"), "-f", "mpegts", extension = "ts") ?: return@runBlocking
        val stream = MediaSource.open(input).use { it.streams.single() }
        for ((filter, size) in listOf(null to VideoSize(640, 360), "scale=320:180,transpose=1" to VideoSize(180, 320))) {
            val once = InputEnd("a pipe", path = "pipe:0", opener = { MediaSource.open(input) })
            val plan = MediaSource.open(input).use { source ->
                videoPlan(once, source, stream, TranscodeRequest(
                    spec = codecOnly, videoFilter = filter, videoCopy = false, audioSpec = null, audioFilter = null, audioCopy = false,
                    subtitleCopy = false, subtitleCodec = null, startMicros = 0L, endMicros = Long.MAX_VALUE, metadata = emptyMap(),
                    videoDecoding = VideoDecoding.Software,
                ), device = null)
            }
            assertEquals(size, VideoSize(plan.spec.width!!, plan.spec.height!!), "$filter")
        }
    }

    @Test
    fun aSinkNamesTheFieldItIsMissing() {
        val whole = VideoEncoderSpec(CodecId.Mpeg4, width = 64, height = 48, frameRate = Rational.Fps25)
        for ((spec, field) in listOf(
            whole.copy(width = null) to "width",
            whole.copy(height = null) to "height",
            whole.copy(frameRate = null) to "frameRate",
            whole.copy(maxSize = VideoSize(32, 32)) to "maxSize",
        )) {
            MediaSink.open(path("mp4")).use { sink ->
                val refused = assertFailsWith<FFmpegException> { sink.addVideoEncoder(spec) }
                assertIs<FFmpegError.InvalidArgument>(refused.error)
                assertTrue("VideoEncoderSpec.$field" in refused.message.orEmpty(), refused.message)
                // The sink is still good.
                sink.addVideoEncoder(whole)
            }
        }
    }

    @Test
    fun aLimitBesideASizeIsRefused(): Unit = runBlocking {
        val refused = assertFailsWith<FFmpegException> {
            Transcoder.transcode("missing.mp4", path("mp4"), spec = codecOnly.copy(width = 64, maxSize = VideoSize(32, 32)))
        }
        assertIs<FFmpegError.InvalidArgument>(refused.error)
    }
}
