package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A still picture shows what the frame shows: the colours of a JPEG (#371), and the transparency and
 * the depth of a PNG (#379).
 */
class ImageEncodeContractTest {

    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** The picture an image reader sees in [bytes], and what it says about itself. */
    private fun <T> decoded(bytes: ByteArray, read: (Frame) -> T): T {
        val path = materializeContractMedia(bytes, sha256Hex(bytes)).also(paths::add)
        return MediaSource.open(path).use { source ->
            val video = checkNotNull(source.primaryVideo) { "the image has no picture" }
            val frames = runBlocking { source.decodedFrames(video).toList() }
            try {
                read(frames.first())
            } finally {
                frames.forEach(Frame::close)
            }
        }
    }

    /** The colour in the middle of a yuv420p JPEG, by JFIF: BT.601 in full range. */
    private fun middleOfJpeg(jpeg: ByteArray): List<Int> = decoded(jpeg) { frame ->
        val width = frame.info.width
        val height = frame.info.height
        val bytes = frame.copyPlanesToByteArray()
        val luma = width * height
        fun at(i: Int) = bytes[i].toInt() and 0xFF
        val y = at(height / 2 * width + width / 2)
        val site = height / 4 * (width / 2) + width / 4
        val cb = at(luma + site) - 128
        val cr = at(luma + luma / 4 + site) - 128
        listOf(y + 1.402 * cr, y - 0.344136 * cb - 0.714136 * cr, y + 1.772 * cb).map { (it + 0.5).toInt().coerceIn(0, 255) }
    }

    private fun assertShows(expected: List<Int>, actual: List<Int>, what: String) {
        assertTrue(expected.zip(actual).all { (a, b) -> abs(a - b) <= 3 }, "$what shows $actual, not $expected")
    }

    @Test
    fun aJpegOfHdVideoHasTheColoursOfTheVideo() {
        // 60, 179, 113 in BT.709 limited range, which an undeclared 1280x720 frame is read as.
        val luma = 1280 * 720
        val picture = ByteArray(luma * 3 / 2) { (if (it < luma) 144 else if (it < luma * 5 / 4) 111 else 78).toByte() }
        val jpeg = Frame.ofVideo(picture, 1280, 720, PixelFormat.Yuv420p, ptsMicros = 0L).use { it.encodeImage(CodecId.Mjpeg) }
        assertShows(listOf(60, 179, 113), middleOfJpeg(jpeg), "the JPEG")
    }

    @Test
    fun aJpegOfALargeRgbFrameHasItsColours() {
        val red = ByteArray(1280 * 720 * 4) { if (it % 4 == 0 || it % 4 == 3) 0xFF.toByte() else 0 }
        val jpeg = Frame.ofVideo(red, 1280, 720, PixelFormat.Rgba, ptsMicros = 0L).use { it.encodeImage(CodecId.Mjpeg) }
        assertShows(listOf(255, 0, 0), middleOfJpeg(jpeg), "the JPEG")
    }

    @Test
    fun aPngKeepsTransparency() {
        val bgra = ByteArray(16 * 16 * 4) { byteArrayOf(10, 20, 30, 128.toByte())[it % 4] }
        val png = Frame.ofVideo(bgra, 16, 16, PixelFormat.Bgra, ptsMicros = 0L).use { it.encodeImage(CodecId.Png) }
        decoded(png) { frame ->
            assertEquals(PixelFormat.Rgba, frame.info.pixelFormat)
            assertEquals(listOf(30, 20, 10, 128), frame.copyPlanesToByteArray().take(4).map { it.toInt() and 0xFF })
        }
    }

    @Test
    fun aPngKeepsTenBits() {
        val samples = 32 * 32 * 3 / 2
        val picture = ByteArray(samples * 2) { if (it % 2 == 0) 0 else 2 }
        val png = Frame.ofVideo(picture, 32, 32, PixelFormat("yuv420p10le"), ptsMicros = 0L).use { it.encodeImage(CodecId.Png) }
        decoded(png) { assertEquals(PixelFormat("rgb48be"), it.info.pixelFormat) }
    }
}
