package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A frame made from RGBA bytes is converted for the encoder, and the pixels must be made with the
 * colour the encoder declares (#195). Before, the matrix came from the height alone and the range
 * from the frame, so a 640x360 video declared BT.709 held BT.601 pixels, and one declared full
 * range held 16 to 235.
 */
class EncoderColorConversionContractTest {

    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val width = 640
    private val height = 360

    /** Encodes three frames of one RGBA colour with [color] declared, and answers the decoded Y, U and V. */
    private fun encodedYuv(red: Int, green: Int, blue: Int, color: ColorInfo): List<Int> {
        val path = contractOutputPath("mkv").also(paths::add)
        val rgba = ByteArray(width * height * 4) { i ->
            when (i % 4) { 0 -> red; 1 -> green; 2 -> blue; else -> 255 }.toByte()
        }
        MediaSink.open(path).use { sink ->
            val encoder = sink.addVideoEncoder(
                VideoEncoderSpec(
                    codec = CodecId("mpeg4"), width = width, height = height, frameRate = Rational(10, 1),
                    bitrateBps = 4_000_000L, color = color,
                ),
            )
            runBlocking {
                encoder.drive(flowOf(*Array(3) { Frame.ofVideo(rgba, width, height, PixelFormat.Rgba, ptsMicros = it * 100_000L) }))
            }
        }
        return decodedYuv(path)
    }

    /** The Y, U and V in the middle of the first picture of a yuv420p file. */
    private fun decodedYuv(path: String): List<Int> =
        MediaSource.open(path).use { source ->
            val frames = runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList() }
            try {
                val bytes = frames.first().copyPlanesToByteArray()
                val luma = width * height
                listOf(bytes[luma / 2 + width / 2], bytes[luma + luma / 8], bytes[luma + luma / 4 + luma / 8]).map { it.toInt() and 0xFF }
            } finally {
                frames.forEach(Frame::close)
            }
        }

    private fun near(expected: List<Int>, actual: List<Int>) =
        expected.zip(actual).all { (e, a) -> abs(e - a) <= 2 }

    @Test
    fun redDeclaredBt709AtStandardDefinitionSizeIsBt709Red() {
        val yuv = encodedYuv(255, 0, 0, ColorInfo(matrix = ColorMatrix.Bt709))
        assertTrue(near(listOf(63, 102, 240), yuv), "BT.709 limited red is 63, 102, 240, not $yuv")
    }

    @Test
    fun blackDeclaredFullRangeIsZero() {
        val yuv = encodedYuv(0, 0, 0, ColorInfo(matrix = ColorMatrix.Bt709, fullRange = true, rangeSpecified = true))
        assertTrue(yuv[0] <= 2, "full range black is 0, not ${yuv[0]}")
    }

    private fun spec(color: ColorInfo?) = VideoEncoderSpec(
        codec = CodecId("mpeg4"), width = width, height = height, frameRate = Rational(10, 1),
        bitrateBps = 4_000_000L, color = color,
    )

    /** Encodes flat yuv420p frames of [samples] into a file that declares [color]. */
    private fun yuvFile(samples: List<Int>, color: ColorInfo): String {
        val path = contractOutputPath("mkv").also(paths::add)
        val luma = width * height
        val bytes = ByteArray(luma * 3 / 2) { i ->
            samples[if (i < luma) 0 else if (i < luma * 5 / 4) 1 else 2].toByte()
        }
        MediaSink.open(path).use { sink ->
            val encoder = sink.addVideoEncoder(spec(color))
            runBlocking {
                encoder.drive(flowOf(*Array(3) { Frame.ofVideo(bytes, width, height, PixelFormat.Yuv420p, ptsMicros = it * 100_000L) }))
            }
        }
        return path
    }

    private fun transcoded(input: String, color: ColorInfo): String {
        val output = contractOutputPath("mkv").also(paths::add)
        runBlocking { Transcoder.transcode(input, output, spec = spec(color)) }
        return output
    }

    /** The frames have the encoder's pixel format already, and still change to the colour it declares (#383). */
    @Test
    fun aYuvFrameWithAnotherMatrixIsConverted() {
        val bt601 = yuvFile(listOf(81, 90, 240), ColorInfo(matrix = ColorMatrix.Smpte170m))
        val yuv = decodedYuv(transcoded(bt601, ColorInfo(matrix = ColorMatrix.Bt709)))
        assertTrue(near(listOf(63, 102, 240), yuv), "BT.709 red is 63, 102, 240, and the output declares BT.709 and holds $yuv")
    }

    @Test
    fun aYuvFrameWithAnotherRangeIsConverted() {
        val full = ColorInfo(matrix = ColorMatrix.Bt709, fullRange = true, rangeSpecified = true)
        val limited = ColorInfo(matrix = ColorMatrix.Bt709, fullRange = false, rangeSpecified = true)
        val white = decodedYuv(transcoded(yuvFile(listOf(255, 128, 128), full), limited))
        assertTrue(near(listOf(235, 128, 128), white), "limited range white is 235, not $white")
        val back = decodedYuv(transcoded(yuvFile(listOf(235, 128, 128), limited), full))
        assertTrue(near(listOf(255, 128, 128), back), "full range white is 255, not $back")
    }

    /** What a frame leaves unsaid counts as what the encoder declares. */
    @Test
    fun aYuvFrameThatDeclaresNothingKeepsItsSamples() {
        val color = ColorInfo(matrix = ColorMatrix.Bt709, fullRange = true, rangeSpecified = true)
        val yuv = decodedYuv(yuvFile(listOf(81, 90, 240), color))
        assertTrue(near(listOf(81, 90, 240), yuv), "the samples were 81, 90, 240 and are $yuv")
    }
}
