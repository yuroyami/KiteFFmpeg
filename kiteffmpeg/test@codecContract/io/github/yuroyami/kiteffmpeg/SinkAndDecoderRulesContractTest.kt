package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * What a decoder, an encoder, a sink and a source refuse, and what a close must still write. The
 * JVM and the native backend each hold their own copy of these checks, so both run them (#326).
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class SinkAndDecoderRulesContractTest {

    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun yuvFrame(width: Int, height: Int, index: Int): ByteArray {
        val y = ByteArray(width * height) { i -> ((i + index * 7) % 200 + 20).toByte() }
        val u = ByteArray(width * height / 4) { 100.toByte() }
        val v = ByteArray(width * height / 4) { (140 + index % 40).toByte() }
        return y + u + v
    }

    /** An MPEG-4 stream of [frames] frames, 64x64 at 30 fps, and with [audio] a PCM stream too. */
    private fun writeMedia(path: String, frames: Int, audio: Boolean = false) {
        MediaSink.open(path).use { sink ->
            val video = sink.addVideoEncoder(
                VideoEncoderSpec(CodecId("mpeg4"), width = 64, height = 64, frameRate = Rational(30, 1), bitrateBps = 500_000),
            )
            val sound = if (audio) {
                sink.addAudioEncoder(AudioEncoderSpec(CodecId.PcmS16, sampleRate = 48_000, channels = 1, sampleFormat = SampleFormat.S16))
            } else {
                null
            }
            repeat(frames) { i ->
                video.encode(Frame.ofVideo(yuvFrame(64, 64, i), 64, 64, PixelFormat.Yuv420p, i * 1_000_000L / 30))
                sound?.encode(Frame.ofAudio(ByteArray(3_200) { (it % 97).toByte() }, 1_600, 48_000, 1, SampleFormat.S16, i * 1_000_000L / 30))
            }
            video.finish()
            sound?.finish()
        }
    }

    @Test
    fun aWrongDecoderOptionKeyReproducesTheEinvalPath() {
        val path = path("mkv")
        writeMedia(path, frames = 5)
        MediaSource.open(path).use { src ->
            val video = src.primaryVideo ?: error("no video stream written")
            val failure = assertFailsWith<FFmpegException> {
                src.openDecoder(
                    video,
                    options = DecoderOptions(options = mapOf("definitely_not_an_avoption" to "1")),
                ).close()
            }
            assertTrue(
                failure.message.orEmpty().contains("av_opt_set"),
                "the wrong key must fail at the funnel, got: ${failure.message}",
            )
        }
    }

    @Test
    fun theScrubbingPresetMeasurablySkipsNonKeyframes() {
        val path = path("mkv")
        writeMedia(path, frames = 60)

        fun decodeAll(options: DecoderOptions?): Int {
            var received = 0
            MediaSource.open(path).use { src ->
                val video = src.primaryVideo ?: error("no video stream written")
                src.openDecoder(video, options = options).use { decoder ->
                    src.openPacketReader(listOf(video)).use { reader ->
                        while (true) {
                            val packet = reader.read() ?: break
                            packet.use {
                                while (!decoder.send(it)) {
                                    decoder.receive()?.close() ?: error("refused packet, no output")
                                    received++
                                }
                            }
                            while (true) {
                                val frame = decoder.receive() ?: break
                                frame.close()
                                received++
                            }
                        }
                    }
                    decoder.send(null)
                    while (true) {
                        val frame = decoder.receive() ?: break
                        frame.close()
                        received++
                    }
                }
            }
            return received
        }

        val full = decodeAll(null)
        val scrubbed = decodeAll(DecoderOptions.Scrubbing)
        assertTrue(full >= 60, "the full decode must deliver every frame, got $full")
        assertTrue(scrubbed in 1 until full, "scrubbing decoded $scrubbed of $full; the skip pair did nothing")
    }

    /**
     * A packet routed to the wrong decoder used to reach FFmpeg, come back as INVALIDDATA,
     * and be swallowed as consumed, so the input vanished and nothing said why.
     */
    @Test
    fun aDecoderRefusesAPacketFromAnotherStream() {
        val path = path("mkv")
        writeMedia(path, frames = 10, audio = true)
        MediaSource.open(path).use { src ->
            val video = src.primaryVideo ?: error("no video stream")
            val audio = src.primaryAudio ?: error("no audio stream")
            val reader = src.openPacketReader(listOf(video, audio))
            val decoder = src.openDecoder(video)
            try {
                // The first packet belonging to the OTHER stream.
                var foreign: Packet? = null
                while (foreign == null) {
                    val packet = reader.read() ?: break
                    if (packet.streamIndex == audio.index) foreign = packet else packet.close()
                }
                val wrong = foreign ?: error("the fixture produced no audio packet")
                wrong.use {
                    assertFailsWith<FFmpegException> { decoder.send(it) }
                }
            } finally {
                decoder.close()
                reader.close()
            }
        }
    }

    /**
     * The encoder must reach the frame through the checked accessor. Through the raw pointer, the
     * freed AVFrame of a closed frame reaches FFmpeg.
     */
    @Test
    fun anEncoderRefusesAClosedFrame() {
        val sink = MediaSink.open(path("mkv"))
        try {
            val video = sink.addVideoEncoder(
                VideoEncoderSpec(
                    codec = CodecId("mpeg4"),
                    width = 32, height = 32,
                    frameRate = Rational(30, 1),
                    bitrateBps = 200_000,
                )
            )
            val closed = Frame.ofVideo(
                bytes = yuvFrame(32, 32, 0),
                width = 32, height = 32,
                pixelFormat = PixelFormat.Yuv420p,
                ptsMicros = 0,
            )
            closed.close()
            assertFailsWith<IllegalStateException> { runBlocking { video.drive(flowOf(closed)) } }
        } finally {
            sink.close()
        }
    }

    /** Pixel formats are reconciled. Geometry is not: a size mismatch is a config error to report. */
    @Test
    fun encoderRejectsAFrameOfTheWrongSize() {
        MediaSink.open(path("mp4")).use { sink ->
            val enc = sink.addVideoEncoder(
                VideoEncoderSpec(
                    codec = CodecId("mpeg4"),
                    width = 64, height = 64,
                    frameRate = Rational(30, 1),
                    bitrateBps = 500_000,
                )
            )
            assertFailsWith<FFmpegException> {
                runBlocking {
                    enc.drive(flowOf(Frame.ofVideo(yuvFrame(32, 32, 0), 32, 32, PixelFormat.Yuv420p, 0L)))
                }
            }
        }
    }

    /**
     * close() must drain the encoders, not just free them. Encoders with reordering enabled hold
     * frames back, so a sink closed without an explicit finish() used to drop the tail silently.
     */
    @Test
    fun closeFlushesBufferedEncoderFramesWithoutAnExplicitFinish() {
        val path = path("mp4")
        val frames = 20
        MediaSink.open(path).use { sink ->
            val enc = sink.addVideoEncoder(
                VideoEncoderSpec(
                    codec = CodecId("mpeg4"),
                    width = 64, height = 64,
                    frameRate = Rational(30, 1),
                    bitrateBps = 500_000,
                    // Force the encoder to buffer: with B-frames it cannot emit a packet until it
                    // has seen the following frames, so a missing EOF drain loses the tail.
                    options = mapOf("bf" to "2"),
                )
            )
            repeat(frames) { i ->
                enc.encode(Frame.ofVideo(yuvFrame(64, 64, i), 64, 64, PixelFormat.Yuv420p, i * 1_000_000L / 30))
            }
            // Deliberately no finish() call. close() is responsible from here.
        }
        MediaSource.open(path).use { src ->
            val video = src.primaryVideo ?: error("no video stream written")
            val decoded = runBlocking { src.decodedFrames(video).toList() }
            try {
                assertEquals(frames, decoded.size, "close() did not flush every buffered frame")
            } finally {
                decoded.forEach { it.close() }
            }
        }
    }

    /**
     * A trim window that selects nothing must still leave a valid container behind. The header is
     * only written lazily on the first packet, so without an eager write the call used to return
     * cleanly having created no file at all.
     */
    @Test
    fun transcodeWithAnEmptyTrimWindowStillWritesAValidFile() {
        val src = path("mp4")
        val dst = path("mp4")
        writeMedia(src, frames = 30)   // 1 second of content
        runBlocking {
            Transcoder.transcode(
                input = src,
                output = dst,
                spec = VideoEncoderSpec(
                    codec = CodecId("mpeg4"),
                    width = 64, height = 64,
                    frameRate = Rational(30, 1),
                    bitrateBps = 500_000,
                ),
                // Entirely past the end of the media.
                startMicros = 10_000_000L,
                endMicros = 11_000_000L,
            )
        }
        // The file must exist and be a readable container. The muxer decides whether a track
        // with zero samples survives (mp4 drops empty tracks in av_write_trailer). Asserting
        // on the stream list would assert on libavformat's policy, not on this fix. The
        // regression being guarded is "no file at all, and no error".
        MediaSource.open(dst).use { out ->
            assertTrue(out.formatName.isNotEmpty(), "empty-window output is not a readable container")
        }
    }

    /**
     * A reader owns the demuxer cursor. Seeking the source behind its back moved the cursor
     * while the reader's caller believed it was reading forward, and nothing told that caller the
     * packets afterwards came from somewhere else.
     */
    @Test
    fun seekingASourceWithAnOpenReaderIsRejected() {
        val path = path("mkv")
        writeMedia(path, frames = 10, audio = true)
        MediaSource.open(path).use { src ->
            val video = src.primaryVideo ?: error("no video stream written")
            val reader = src.openPacketReader(listOf(video))
            val failure = assertFailsWith<IllegalStateException> { runBlocking { src.seekMicros(0) } }
            assertTrue(
                failure.message!!.contains("PacketReader.seek"),
                "the rejection must name the call to use instead, got: ${failure.message}",
            )
            reader.close()
            // With the reader closed the cursor is the source's again.
            runBlocking { src.seekMicros(0) }
        }
    }
}
