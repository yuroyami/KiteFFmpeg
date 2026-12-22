package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The close of a sink under its encoders. A frame that comes after the close is closed (#449).
 */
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

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 64
        const val FPS = 25
        const val RATE = 48_000
    }
}
