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

    /** Every reader of a JPEG takes BT.601 in full range, so the green of an HD picture has to be made with it. */
    @Test
    fun aJpegIsMadeWithTheMatrixItsReadersTake() {
        val rgba = ByteArray(1280 * 720 * 4) { if (it % 4 == 1 || it % 4 == 3) 0xFF.toByte() else 0 }
        val still = path("mkv")
        val output = path("mkv")
        MediaSink.open(still).use { sink ->
            val encoder = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Png, 1280, 720, pixelFormat = PixelFormat.Rgba, frameRate = Rational(25, 1)))
            runBlocking { encoder.drive(listOf(Frame.ofVideo(rgba, 1280, 720, PixelFormat.Rgba, ptsMicros = 0L)).asFlow()) }
        }
        runBlocking { Transcoder.transcode(still, output, spec = VideoEncoderSpec(CodecId.Mjpeg, pixelFormat = PixelFormat("yuvj420p"))) }
        MediaSource.open(output).use { source ->
            val planes = runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList() }.first().use { it.copyPlanesToByteArray() }
            // BT.601 gives 150 for pure green, and BT.709 gives 182.
            assertTrue(abs((planes[0].toInt() and 0xFF) - 150) <= 1, "the luma of green is ${planes[0].toInt() and 0xFF}")
        }
    }

    /** A film that states no colour is in limited range, and in BT.709 when it is that large. A JPEG has to convert both. */
    @Test
    fun aJpegOfAFilmWithoutColourTagsKeepsItsContrast() {
        val size = 1280 * 720
        // White, and the red of BT.709, whose luma a JPEG has at 76.
        for ((yuv, expected) in listOf(listOf(235, 128, 128) to 255, listOf(63, 102, 240) to 76)) {
            val picture = ByteArray(size * 3 / 2) { yuv[if (it < size) 0 else if (it < size * 5 / 4) 1 else 2].toByte() }
            val output = path("mkv")
            MediaSink.open(output).use { sink ->
                val encoder = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mjpeg, 1280, 720, pixelFormat = PixelFormat("yuvj420p"), frameRate = Rational(25, 1)))
                runBlocking { encoder.drive(listOf(Frame.ofVideo(picture, 1280, 720, PixelFormat.Yuv420p, ptsMicros = 0L)).asFlow()) }
            }
            MediaSource.open(output).use { source ->
                val luma = runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList() }.first().use { it.copyPlanesToByteArray()[0].toInt() and 0xFF }
                assertTrue(abs(luma - expected) <= 2, "the luma is $luma, not $expected")
            }
        }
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
            skipped("no libvpx-vp9 encoder in this build")
            return
        }
        transcodeRed(CodecId.Vp9, "webm")
    }

    private companion object {
        const val WIDTH = 320
        const val HEIGHT = 180
    }
}
