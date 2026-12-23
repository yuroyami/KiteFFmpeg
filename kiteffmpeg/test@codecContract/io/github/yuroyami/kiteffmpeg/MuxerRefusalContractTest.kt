package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A container that cannot hold a stream is [FFmpegError.MuxerNotFound] and names the stream, however
 * FFmpeg words its reason (#446).
 */
internal class MuxerRefusalContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** MPEG-4 video, when [video] asks for it, and AAC audio, half a second of each. */
    private fun input(video: Boolean): String {
        val file = path("mkv")
        MediaSink.open(file).use { sink ->
            val pictures = if (video) sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1))) else null
            val sound = sink.addAudioEncoder(AudioEncoderSpec(codec = CodecId.Aac, sampleRate = 48_000, channels = 1))
            repeat(12) { pictures?.encode(TranscodeFixtures.texturedPicture(it, it * 40_000L)) }
            repeat(24) {
                sound.encode(Frame.ofAudio(ByteArray(2048), 1024, 48_000, 1, SampleFormat.S16, ptsMicros = it * 1024L * 1_000_000 / 48_000))
            }
        }
        return file
    }

    private fun refusal(input: String, extension: String): FFmpegException =
        assertFailsWith(extension) { runBlocking { Remuxer.remux(input, path(extension), streamIndices = indicesOf(input)) } }

    private fun indicesOf(input: String): List<Int> = MediaSource.open(input).use { source -> source.streams.map { it.index } }

    @Test
    fun eachContainerThatCannotHoldAStreamIsMuxerNotFoundAndNamesTheStream() {
        val both = input(video = true)
        val audio = input(video = false)
        val cases = listOf(
            Triple(both, "webm", listOf("stream 0", "mpeg4", "stream 1", "aac")),
            Triple(audio, "webm", listOf("stream 0", "aac")),
            Triple(both, "wav", listOf("stream 0", "mpeg4")),
            Triple(audio, "mp3", listOf("stream 0", "aac")),
            Triple(both, "srt", listOf("stream 0", "mpeg4")),
            // FFmpeg does not say which codecs its FLAC muxer takes, so the log line is all there is.
            Triple(audio, "flac", listOf("FLAC audio stream")),
        )
        for ((file, extension, parts) in cases) {
            val failure = refusal(file, extension)
            assertIs<FFmpegError.MuxerNotFound>(failure.error, "$extension was ${failure.error}")
            val message = failure.error.message
            parts.forEach { assertTrue(it in message, "$extension does not name $it: $message") }
            assertTrue(failure.logged.isNotEmpty(), "$extension lost FFmpeg's lines")
        }
    }

    @Test
    fun aRefusedEncoderIsNamedToo() {
        val failure = assertFailsWith<FFmpegException> {
            MediaSink.open(path("webm")).use { it.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1))) }
        }
        assertIs<FFmpegError.MuxerNotFound>(failure.error, "was ${failure.error}")
        assertTrue("mpeg4" in failure.error.message, failure.error.message)
    }

    /**
     * FFmpeg answers that Matroska cannot hold H.263, and then writes it under the codec tag of an
     * AVI file. So the answer is asked for only after a header failed, and it knows those tags.
     */
    @Test
    fun matroskaStillTakesACodecItHoldsUnderAnAviTag() {
        val spec = TranscodeFixtures.videoSpec(Rational(25, 1)).copy(codec = CodecId("h263"), width = 176, height = 144, encoder = null)
        if (!FFmpeg.hasEncoder("h263")) return println("muxer refusal contract degraded: no h263 encoder")
        val file = path("mkv")
        MediaSink.open(file).use { sink ->
            sink.addVideoEncoder(spec).encode(Frame.ofVideo(ByteArray(176 * 144 * 3 / 2), 176, 144, PixelFormat.Yuv420p, ptsMicros = 0))
        }
        assertEquals(CodecId("h263"), MediaSource.open(file).use { it.primaryVideo?.codec })
        assertEquals(true, muxerHolds("matroska", CodecId("h263")))
    }

    @Test
    fun theQuestionTellsNoFromUnknown() {
        assertEquals(true, muxerHolds("mp4", CodecId.Aac))
        assertEquals(false, muxerHolds("mp4", CodecId("subrip")))
        assertEquals(false, muxerHolds("webm", CodecId.H264))
        assertEquals(false, muxerHolds("matroska", CodecId("none")))
        assertEquals(false, muxerHolds("wav", CodecId.H264))
        assertEquals(null, muxerHolds("ogg", CodecId.H264))
        assertEquals(null, muxerHolds("mp4", CodecId("no_such_codec")))
        val failure = assertFailsWith<FFmpegException> { muxerHolds("no_such_muxer", CodecId.Aac) }
        assertIs<FFmpegError.MuxerNotFound>(failure.error, "was ${failure.error}")
    }
}
