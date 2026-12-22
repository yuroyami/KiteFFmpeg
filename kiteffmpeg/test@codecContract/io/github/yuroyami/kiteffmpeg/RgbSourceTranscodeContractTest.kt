package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A PNG goes into a YUV encoder with the matrix and the range its samples were converted with (#389).
 * FFmpeg tags the decoded picture as RGB in full range. Copied to the encoder, that tag stopped the
 * VP9 encoder and stood over 4:2:0 samples in an MPEG-4 file.
 */
class RgbSourceTranscodeContractTest {

    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** A clip of PNG pictures, as an animated PNG or an RGB screen recording is. */
    private fun redPng(): String {
        val rgba = ByteArray(WIDTH * HEIGHT * 4) { if (it % 4 == 0 || it % 4 == 3) 0xFF.toByte() else 0 }
        val path = path("mkv")
        MediaSink.open(path).use { sink ->
            val encoder = sink.addVideoEncoder(
                VideoEncoderSpec(CodecId.Png, WIDTH, HEIGHT, pixelFormat = PixelFormat.Rgba, frameRate = Rational(25, 1)),
            )
            val frames = List(3) { Frame.ofVideo(rgba, WIDTH, HEIGHT, PixelFormat.Rgba, ptsMicros = it * 40_000L) }
            runBlocking { encoder.drive(frames.asFlow()) }
        }
        return path
    }

    private fun transcodeRed(codec: CodecId, extension: String) {
        val output = path(extension)
        runBlocking {
            Transcoder.transcode(redPng(), output, spec = VideoEncoderSpec(codec, WIDTH, HEIGHT, frameRate = Rational(25, 1)))
        }
        MediaSource.open(output).use { source ->
            val declared = checkNotNull(source.primaryVideo?.video).color
            assertNotEquals(ColorMatrix.Rgb, declared.matrix, "${codec.name} declares RGB over YUV samples")
            val frames = runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList() }
            try {
                val info = frames.first().info
                assertEquals(ColorMatrix.Smpte170m, info.color.matrix)
                assertEquals(false, info.color.fullRange)
                val bytes = frames.first().copyPlanesToByteArray()
                val luma = WIDTH * HEIGHT
                val samples = listOf(bytes[luma / 2 + WIDTH / 2], bytes[luma + luma / 8], bytes[luma + luma / 4 + luma / 8])
                    .map { it.toInt() and 0xFF }
                val expected = listOf(81, 90, 240)
                assertTrue(samples.zip(expected).all { (a, b) -> abs(a - b) <= 3 }, "BT.601 red is $expected, not $samples")
            } finally {
                frames.forEach(Frame::close)
            }
        }
    }

    @Test
    fun aPngIsTranscodedToMpeg4WithoutTheRgbTag() = transcodeRed(CodecId.Mpeg4, "mkv")

    @Test
    fun aPngIsTranscodedToVp9() {
        if (!FFmpeg.hasEncoder("libvpx-vp9")) {
            println("skipped: this build has no VP9 encoder")
            return
        }
        transcodeRed(CodecId.Vp9, "webm")
    }

    private companion object {
        const val WIDTH = 320
        const val HEIGHT = 180
    }
}
