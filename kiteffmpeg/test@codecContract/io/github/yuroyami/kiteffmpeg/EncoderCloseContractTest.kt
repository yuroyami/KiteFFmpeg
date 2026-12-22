package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The close of an encoder and of its sink, in either order. A frame that comes after the close is
 * closed (#449), and what the codec and the converter hold still reaches the file (#399).
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class EncoderCloseContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun videoSpec(codec: String = "mpeg4") =
        VideoEncoderSpec(CodecId(codec), WIDTH, HEIGHT, frameRate = Rational(FPS, 1), bitrateBps = 200_000)

    private fun videoFrame(index: Int): Frame = Frame.ofVideo(
        ByteArray(WIDTH * HEIGHT * 3 / 2) { (index * 3 + it % WIDTH).toByte() },
        WIDTH, HEIGHT, PixelFormat.Yuv420p, index * 1_000_000L / FPS,
    )

    private fun audioFrame(index: Int, size: Int, format: SampleFormat = SampleFormat.FltP, rate: Int = RATE): Frame {
        val bytes = if (format == SampleFormat.S16 || format == SampleFormat("s16p")) 2 else 4
        return Frame.ofAudio(ByteArray(size * 2 * bytes), size, rate, 2, format, index.toLong() * size * 1_000_000L / rate)
    }

    private fun packets(path: String): Int = MediaSource.open(path).use { source ->
        source.openPacketReader(source.streams).use { reader ->
            var count = 0
            while (true) (reader.read() ?: break).use { count++ }
            count
        }
    }

    private fun samples(path: String): Int = MediaSource.open(path).use { source ->
        var total = 0
        runBlocking { source.decodedFrames(source.primaryAudio!!).collect { frame -> frame.use { total += it.info.sampleCount } } }
        total
    }

    /** A drive whose flow closes the sink between two frames leaves no frame open. */
    private fun closedInTheMiddle(drive: suspend (MediaSink, Flow<Frame>) -> Unit, frame: (Int) -> Frame) {
        val before = FFmpeg.nativeObjectCounts().liveFrames
        val sink = MediaSink.open(path("mkv"))
        assertFailsWith<IllegalStateException> {
            runBlocking {
                drive(sink, flow {
                    emit(frame(0))
                    sink.close()
                    emit(frame(1))
                })
            }
        }
        assertEquals(before, FFmpeg.nativeObjectCounts().liveFrames, "the refused frame is closed")
    }

    @Test
    fun aVideoFrameThatComesAfterTheSinkClosedIsClosed() =
        closedInTheMiddle({ sink, frames -> sink.addVideoEncoder(videoSpec()).drive(frames) }, ::videoFrame)

    @Test
    fun anAudioFrameThatComesAfterTheSinkClosedIsClosed() = closedInTheMiddle(
        { sink, frames -> sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, RATE, 2)).drive(frames) },
    ) { audioFrame(it, 1024) }

    @Test
    fun aVideoEncoderClosedBeforeItsSinkWritesEveryFrame() {
        val opened = listOf("mpeg4", "vp9", "mjpeg", "h264", "hevc").filter { codec ->
            val path = path("mkv")
            val sink = MediaSink.open(path)
            val encoder = try {
                sink.addVideoEncoder(videoSpec(codec))
            } catch (_: FFmpegException) {
                sink.close()
                return@filter false
            }
            sink.use { encoder.use { video -> repeat(FRAMES) { video.encode(videoFrame(it)) } } }
            assertEquals(FRAMES, packets(path), "$codec: every frame is in the file")
            true
        }
        assertTrue("mpeg4" in opened, "the build has the mpeg4 encoder: $opened")
    }

    @Test
    fun anAudioEncoderClosedBeforeItsSinkWritesEverySample() {
        val opened = listOf("aac", "mp3", "opus", "flac", "ac3", "pcm_s16le").filter { codec ->
            /** Writes the same blocks and ends them with [end]. */
            fun write(path: String, end: (AudioEncoder) -> Unit): Int = MediaSink.open(path).use { sink ->
                val audio = sink.addAudioEncoder(AudioEncoderSpec(CodecId(codec), RATE, 2))
                val size = audio.frameSize.takeIf { it > 0 } ?: 1024
                repeat(BLOCKS) { audio.encode(audioFrame(it, size)) }
                end(audio)
                size * BLOCKS
            }
            if (codecLookups.encodersFor(CodecId(codec)).isEmpty()) return@filter false
            val finished = path("mkv")
            val closed = path("mkv")
            val written = write(finished) { it.finish() }
            write(closed) { it.close() }
            assertEquals(packets(finished), packets(closed), "$codec: a close writes the packets that a finish writes")
            assertEquals(samples(finished), samples(closed), "$codec: a close writes the samples that a finish writes")
            assertTrue(samples(closed) >= written, "$codec: ${samples(closed)} samples of $written")
            true
        }
        assertTrue("aac" in opened, "the build has the aac encoder: $opened")
    }

    /** PCM takes any chunk size, so the converter from 44.1 kHz holds the tail of the input. */
    @Test
    fun aSinkClosedAloneWritesTheSamplesOfTheConverterAndFreesIt() {
        val expected = BLOCKS * 441 * RATE / 44_100
        val before = FFmpeg.nativeObjectCounts()
        val endings = mapOf<String, (AudioEncoder) -> Unit>("the sink" to {}, "the encoder" to { it.close() })
        for ((closer, end) in endings) {
            val path = path("wav")
            MediaSink.open(path).use { sink ->
                val audio = sink.addAudioEncoder(AudioEncoderSpec(CodecId("pcm_s16le"), RATE, 2))
                repeat(BLOCKS) { audio.encode(audioFrame(it, 441, rate = 44_100)) }
                end(audio)
            }
            val written = samples(path)
            assertTrue(abs(written - expected) <= 2, "closed by $closer: wrote $written samples of $expected")
        }
        assertEquals(before.liveFrames, FFmpeg.nativeObjectCounts().liveFrames, "no frame stays open")
    }

    /** A refused frame is the caller's mistake and not a failure of the codec, so the rest is kept. */
    @Test
    fun anEncoderThatRefusedAFrameStillWritesTheOthersAtItsClose() {
        val path = path("mkv")
        MediaSink.open(path).use { sink ->
            val video = sink.addVideoEncoder(videoSpec())
            repeat(FRAMES) { video.encode(videoFrame(it)) }
            assertFailsWith<IllegalArgumentException> { video.encode(audioFrame(0, 1024)) }
            video.close()
            video.close()
        }
        assertEquals(FRAMES, packets(path))
    }

    /** The failure is told once, by the call that met it, and the close only frees. */
    @Test
    fun anEncoderWhoseWriteFailedIsOnlyFreedAtItsClose() {
        val sink = MediaSink.open(FailingSink(), "matroska", mapOf("flush_packets" to "1"))
        val video = sink.addVideoEncoder(videoSpec())
        assertFailsWith<FFmpegException> { repeat(FRAMES) { video.encode(videoFrame(it)) } }
        video.close()
        assertFailsWith<FFmpegException> { sink.close() }
    }

    private class FailingSink : MediaByteSink {
        override val seekable: Boolean = false
        private var written = 0
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            written += length
            check(written < 2_000) { "the disk is full" }
        }
        override fun seek(position: Long): Unit = error("a sink that cannot seek is never asked to")
        override fun close(): Unit = Unit
    }

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 64
        const val FPS = 25
        const val RATE = 48_000
        const val FRAMES = 60
        const val BLOCKS = 100
    }
}
