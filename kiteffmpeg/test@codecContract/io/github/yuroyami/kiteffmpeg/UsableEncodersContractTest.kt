package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Which encoders open on this machine, and the choice of a sink whose spec names none (#477). */
class UsableEncodersContractTest {
    private val outputs = mutableListOf<String>()

    private fun outputFile(): String = contractOutputPath("mkv").also(outputs::add)

    @AfterTest
    fun deleteOutputs(): Unit = outputs.forEach(::deleteContractPath)

    @Test
    fun aFormatWithASoftwareEncoderListsIt() {
        assertEquals(EncoderId("mpeg4"), FFmpeg.usableEncoders(CodecId.Mpeg4, 1280, 720).first())
    }

    @Test
    fun everyAnswerIsAnEncoderOfTheBuildInTheOrderThatIsTried() {
        for (codec in listOf(CodecId.H264, CodecId.Hevc, CodecId.Av1, CodecId.Vp9)) {
            val usable = FFmpeg.usableEncoders(codec, 1280, 720)
            val built = FFmpeg.encodersFor(codec)
            assertTrue(built.containsAll(usable), "${codec.name}: $usable of $built")
            val order = encoderCandidates(platformHardwareHost(), codec).map { it.encoder }.distinct().ifEmpty { built }
            assertEquals(order.filter { it in usable }, usable, codec.name)
        }
    }

    @Test
    fun aFormatThatNothingWritesHasNone() {
        assertEquals(emptyList(), FFmpeg.usableEncoders(CodecId("vc1"), 1280, 720))
    }

    @Test
    fun aPixelFormatThatNoEncoderTakesHasNone() {
        assertEquals(emptyList(), FFmpeg.usableEncoders(CodecId.Mpeg4, 1280, 720, PixelFormat("rgb24")))
    }

    @Test
    fun aPictureWithoutASizeIsRefused() {
        val failure = assertFailsWith<FFmpegException> { FFmpeg.usableEncoders(CodecId.H264, 0, 720) }
        assertIs<FFmpegError.InvalidArgument>(failure.error)
    }

    /** Linux and Windows try a list of hardware encoders. Without a GPU none opens, and the sink stays usable. */
    @Test
    fun aSinkWithNoEncoderNamedOpensTheFirstThatWorksOrNamesThemAll() {
        val candidates = encoderCandidates(platformHardwareHost(), CodecId.H264).map { it.encoder }.distinct()
        if (candidates.isEmpty()) return println("no list of encoders on this system, so nothing is tried in turn")
        val path = outputFile()
        val spec = VideoEncoderSpec(CodecId.H264, 1280, 720, frameRate = Rational(30, 1))
        val usable = FFmpeg.usableEncoders(CodecId.H264, 1280, 720)
        MediaSink.open(path).use { sink ->
            if (usable.isEmpty()) {
                val refusal = assertIs<FFmpegError.EncoderUnavailable>(assertFailsWith<FFmpegException> { sink.addVideoEncoder(spec) }.error)
                assertEquals(candidates, refusal.encoders)
                candidates.forEach { assertTrue(it.name in refusal.message, refusal.message) }
            } else {
                sink.addVideoEncoder(spec)
            }
            sink.addVideoEncoder(spec.copy(codec = CodecId.Mpeg4)).encode(grey())
        }
        MediaSource.open(path).use { source ->
            assertEquals(CodecId.Mpeg4, source.streams.last().codec)
        }
    }

    @Test
    fun aSinkWhoseSpecNamesAnEncoderFailsWithTheErrorOfThatEncoder() {
        if (platformHardwareHost() != HardwareHost.Linux || EncoderId.H264Nvenc in FFmpeg.usableEncoders(CodecId.H264, 1280, 720)) return
        MediaSink.open(outputFile()).use { sink ->
            val spec = VideoEncoderSpec(CodecId.H264, 1280, 720, frameRate = Rational(30, 1), encoder = EncoderId.H264Nvenc)
            val failure = assertFailsWith<FFmpegException> { sink.addVideoEncoder(spec) }
            assertTrue(failure.error !is FFmpegError.EncoderUnavailable, "${failure.error}")
            sink.addVideoEncoder(spec.copy(codec = CodecId.Mpeg4, encoder = null)).encode(grey())
        }
    }

    private fun grey() = Frame.ofVideo(ByteArray(1280 * 720 * 3 / 2) { 128.toByte() }, 1280, 720, PixelFormat.Yuv420p, ptsMicros = 0)
}
